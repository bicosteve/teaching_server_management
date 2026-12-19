package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import cz.fit.tsm.dto.StudentImportDiff;
import cz.fit.tsm.model.Enrollment;
import cz.fit.tsm.model.EnrollmentStatus;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.UserRepository;
import cz.fit.tsm.service.csv.ParsedStudentCsv;
import cz.fit.tsm.service.csv.ParsedStudentRow;

/**
 * Tests for {@link StudentImportDiffService}.
 *
 * <p>Three cases:
 * <ul>
 *   <li>A — mixed roster/CSV: one unchanged, one removed, one added</li>
 *   <li>B — name change in CSV triggers "changed" bucket</li>
 *   <li>C — CSV identical to roster: all unchanged, other buckets empty</li>
 * </ul>
 */
class StudentImportDiffServiceTest {

    private static final UUID COURSE_ID = UUID.randomUUID();

    private EnrollmentRepository enrollmentRepository;
    private UserRepository userRepository;
    private StudentImportDiffService service;

    @BeforeEach
    void setUp() {
        enrollmentRepository = Mockito.mock(EnrollmentRepository.class);
        userRepository = Mockito.mock(UserRepository.class);
        service = new StudentImportDiffService(enrollmentRepository, userRepository);
    }

    // -- helpers --

    /** Build a User with the 9-arg ctor so admissionNumber and sinceWhen are set. */
    private static User student(String admissionNumber, String username, String firstName, String lastName,
            String email, String sinceWhen) {
        return new User(firstName, lastName, email,
                "$2a$10$placeholderplaceholderplaceholderplaceholderplaceho",
                UserRole.STUDENT, username, UserStatus.ACTIVE, admissionNumber, sinceWhen);
    }

    /** Build a ParsedStudentRow for test convenience. */
    private static ParsedStudentRow row(String firstName, String lastName, String admissionNumber,
            String email, String login, String sinceWhen) {
        return new ParsedStudentRow(1, firstName, lastName, admissionNumber, email, login, sinceWhen);
    }

    // -- Case A: mixed roster/CSV --

    @Test
    void diff_mixedRosterCsv_classifiesCorrectly() {
        // Roster: A100 "Al", A200 "Bo"
        UUID s1 = UUID.randomUUID();
        UUID s2 = UUID.randomUUID();
        User a100 = student("A100", "al", "Al", "Novak", "al@fit.cvut.cz", "2022");
        User a200 = student("A200", "bo", "Bo", "Cerny", "bo@fit.cvut.cz", "2021");

        when(enrollmentRepository.findByCourseId(COURSE_ID))
                .thenReturn(List.of(
                        new Enrollment(COURSE_ID, s1),
                        new Enrollment(COURSE_ID, s2)));
        when(userRepository.findAllById(any()))
                .thenReturn(List.of(a100, a200));

        // CSV: A100 identical, A300 new
        ParsedStudentCsv parsed = new ParsedStudentCsv(List.of(
                row("Al", "Novak", "A100", "al@fit.cvut.cz", "al", "2022"),
                row("Cy", "Dvorak", "A300", "cy@fit.cvut.cz", "cy", "2023")), List.of());

        StudentImportDiff diff = service.diff(COURSE_ID, parsed);

        assertEquals(List.of("cy"), diff.added());
        assertEquals(List.of("bo"), diff.removed());
        assertEquals(List.of(), diff.changed());
        assertEquals(List.of("al"), diff.unchanged());
    }

    // -- F17: a previously-WITHDRAWN student is no longer a roster member --

    @Test
    void diff_withdrawnStudentAbsentFromCsv_notReportedAsRemoved() {
        // S1: a student WITHDRAWN in a prior import, still absent from the new CSV,
        // must NOT be re-reported as "removed" — otherwise each import re-withdraws
        // the row and clobbers its status_updated_at audit timestamp. WITHDRAWN
        // students are not on the roster, so they cannot be "removed" again.
        UUID active = UUID.randomUUID();
        UUID withdrawn = UUID.randomUUID();
        User al = student("A100", "al", "Al", "Novak", "al@fit.cvut.cz", "2022");

        Enrollment eActive = new Enrollment(COURSE_ID, active);
        Enrollment eWithdrawn = new Enrollment(COURSE_ID, withdrawn);
        eWithdrawn.withdraw(java.time.Instant.now());
        when(enrollmentRepository.findByCourseId(COURSE_ID))
                .thenReturn(List.of(eActive, eWithdrawn));
        // The service must pass only the ACTIVE student's id to findAllById once
        // WITHDRAWN rows are filtered out of the roster — mock the real semantics
        // (bo is NOT fetched because he is no longer a roster member).
        when(userRepository.findAllById(List.of(active)))
                .thenReturn(List.of(al));

        // CSV contains only the ACTIVE student (A100). The WITHDRAWN "bo" is absent,
        // but must NOT appear in removed.
        ParsedStudentCsv parsed = new ParsedStudentCsv(List.of(
                row("Al", "Novak", "A100", "al@fit.cvut.cz", "al", "2022")), List.of());

        StudentImportDiff diff = service.diff(COURSE_ID, parsed);

        assertEquals(List.of(), diff.removed());
        assertEquals(List.of("al"), diff.unchanged());
    }

    // -- Case B: name change triggers "changed" --

    @Test
    void diff_nameChange_classifiesAsChanged() {
        UUID s1 = UUID.randomUUID();
        User a100 = student("A100", "al", "Al", "Novak", "al@fit.cvut.cz", "2022");

        when(enrollmentRepository.findByCourseId(COURSE_ID))
                .thenReturn(List.of(new Enrollment(COURSE_ID, s1)));
        when(userRepository.findAllById(any()))
                .thenReturn(List.of(a100));

        // CSV: A100 with different first name
        ParsedStudentCsv parsed = new ParsedStudentCsv(List.of(
                row("Alois", "Novak", "A100", "al@fit.cvut.cz", "al", "2022")), List.of());

        StudentImportDiff diff = service.diff(COURSE_ID, parsed);

        assertEquals(List.of(), diff.added());
        assertEquals(List.of(), diff.removed());
        assertEquals(List.of("al"), diff.changed());
        assertEquals(List.of(), diff.unchanged());
    }

    // -- Case C: identical CSV → all unchanged --

    @Test
    void diff_identicalCsv_allUnchanged() {
        UUID s1 = UUID.randomUUID();
        UUID s2 = UUID.randomUUID();
        User a100 = student("A100", "al", "Al", "Novak", "al@fit.cvut.cz", "2022");
        User a200 = student("A200", "bo", "Bo", "Cerny", "bo@fit.cvut.cz", "2021");

        when(enrollmentRepository.findByCourseId(COURSE_ID))
                .thenReturn(List.of(
                        new Enrollment(COURSE_ID, s1),
                        new Enrollment(COURSE_ID, s2)));
        when(userRepository.findAllById(any()))
                .thenReturn(List.of(a100, a200));

        // CSV identical to roster
        ParsedStudentCsv parsed = new ParsedStudentCsv(List.of(
                row("Al", "Novak", "A100", "al@fit.cvut.cz", "al", "2022"),
                row("Bo", "Cerny", "A200", "bo@fit.cvut.cz", "bo", "2021")), List.of());

        StudentImportDiff diff = service.diff(COURSE_ID, parsed);

        assertEquals(List.of(), diff.added());
        assertEquals(List.of(), diff.removed());
        assertEquals(List.of(), diff.changed());
        assertEquals(List.of("al", "bo"), diff.unchanged());
    }

    // -- Case D: sinceWhen-only change triggers "changed" (locks tracked-field set) --

    @Test
    void diff_sinceWhenOnlyChange_classifiesAsChanged() {
        UUID s1 = UUID.randomUUID();
        User a100 = student("A100", "al", "Al", "Novak", "al@fit.cvut.cz", "2022");

        when(enrollmentRepository.findByCourseId(COURSE_ID))
                .thenReturn(List.of(new Enrollment(COURSE_ID, s1)));
        when(userRepository.findAllById(any()))
                .thenReturn(List.of(a100));

        // CSV: A100 with different sinceWhen, all name fields identical
        ParsedStudentCsv parsed = new ParsedStudentCsv(List.of(
                row("Al", "Novak", "A100", "al@fit.cvut.cz", "al", "2024")), List.of());

        StudentImportDiff diff = service.diff(COURSE_ID, parsed);

        assertEquals(List.of(), diff.added());
        assertEquals(List.of(), diff.removed());
        assertEquals(List.of("al"), diff.changed());
        assertEquals(List.of(), diff.unchanged());
    }

    // -- Case E: null-admission roster user → no NPE, lands in removed --

    @Test
    void diff_nullAdmissionRosterUser_noNpe_classifiesAsRemoved() {
        UUID s1 = UUID.randomUUID();
        UUID sNull = UUID.randomUUID();
        User a100 = student("A100", "al", "Al", "Novak", "al@fit.cvut.cz", "2022");
        // Build a User with null admissionNumber via the 9-arg ctor
        User nullAdmission = new User("Null", "User", "null@fit.cvut.cz",
                "$2a$10$placeholderplaceholderplaceholderplaceholderplaceho",
                UserRole.STUDENT, "nulluser", UserStatus.ACTIVE, null, "2020");

        when(enrollmentRepository.findByCourseId(COURSE_ID))
                .thenReturn(List.of(
                        new Enrollment(COURSE_ID, s1),
                        new Enrollment(COURSE_ID, sNull)));
        when(userRepository.findAllById(any()))
                .thenReturn(List.of(a100, nullAdmission));

        // CSV only mentions A100
        ParsedStudentCsv parsed = new ParsedStudentCsv(List.of(
                row("Al", "Novak", "A100", "al@fit.cvut.cz", "al", "2022")), List.of());

        StudentImportDiff diff = service.diff(COURSE_ID, parsed);

        assertEquals(List.of(), diff.added());
        assertEquals(List.of("nulluser"), diff.removed());
        assertEquals(List.of(), diff.changed());
        assertEquals(List.of("al"), diff.unchanged());
    }
}
