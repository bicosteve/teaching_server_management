package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.Enrollment;
import cz.fit.tsm.model.Project;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.ProjectRepository;
import cz.fit.tsm.repository.UserRepository;

/**
 * Resolves the IMPORT_TEAMS provisioning block LIVE from the DB: logins grouped
 * per team, unknown/unenrolled admission_numbers omitted, and no PII leaked
 * (only {@code login} + names-free course/team parts) — the N-series invariant.
 */
class TeamProvisioningViewTest {

    private static final UUID PROJECT_ID = UUID.randomUUID();
    private static final UUID COURSE_ID = UUID.randomUUID();
    private static final UUID ANN_ID = UUID.randomUUID();
    private static final UUID BOB_ID = UUID.randomUUID();

    private UserRepository userRepository;
    private ProjectRepository projectRepository;
    private CourseRepository courseRepository;
    private EnrollmentRepository enrollmentRepository;
    private TeamProvisioningView view;
 private TeamGroupScope scope;

    private Map<String, Object> payload;

    @BeforeEach
    void setUp() {
        userRepository = Mockito.mock(UserRepository.class);
        projectRepository = Mockito.mock(ProjectRepository.class);
        courseRepository = Mockito.mock(CourseRepository.class);
        enrollmentRepository = Mockito.mock(EnrollmentRepository.class);

        Course course = new Course(UUID.randomUUID(), "OS", null, "2026", null);
        setId(course, COURSE_ID);
        Project project = new Project(COURSE_ID, "Semestral project", "TEAM", java.time.Instant.now());
        when(projectRepository.findById(PROJECT_ID)).thenReturn(Optional.of(project));
        when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));

        // A1 -> ann (enrolled), A2 unknown, A3 -> bob (enrolled).
        User ann = new User("Ann", "Admin", "ann@example.com", "x", UserRole.STUDENT, "ann",
                UserStatus.ACTIVE, "A1", "2026");
        setId(ann, ANN_ID);
        User bob = new User("Bob", "Builder", "bob@example.com", "x", UserRole.STUDENT, "bob",
                UserStatus.ACTIVE, "A3", "2026");
        setId(bob, BOB_ID);
        when(userRepository.findByAdmissionNumber("A1")).thenReturn(Optional.of(ann));
        when(userRepository.findByAdmissionNumber("A2")).thenReturn(Optional.empty());
        when(userRepository.findByAdmissionNumber("A3")).thenReturn(Optional.of(bob));
        when(enrollmentRepository.findByCourseIdAndStudentId(COURSE_ID, ANN_ID))
                .thenReturn(Optional.of(new Enrollment(COURSE_ID, ANN_ID)));
        when(enrollmentRepository.findByCourseIdAndStudentId(COURSE_ID, BOB_ID))
                .thenReturn(Optional.of(new Enrollment(COURSE_ID, BOB_ID)));

        // Positional rows exactly as TeamImportPayload.encode produces them:
        // [rowNumber, teamName, admissionNumber].
        List<Object> rows = List.of(
                Arrays.asList(1, "Alpha", "A1"),
                Arrays.asList(2, "Alpha", "A2"),
                Arrays.asList(3, "Beta", "A3"));
        payload = Map.of("rows", rows, "errors", List.of());

        scope = Mockito.mock(TeamGroupScope.class);
 when(scope.build(PROJECT_ID, java.util.Set.of("Alpha", "Beta")))
 .thenReturn(Map.of("version", 1, "complete", true));
 view = new TeamProvisioningView(userRepository, projectRepository, courseRepository,
                enrollmentRepository, scope);
    }

    @Test
    @SuppressWarnings("unchecked")
    void build_resolvesLoginsPerTeam_omitsUnenrolled_andLeaksNoPii() {
        Map<String, Object> block = view.build(payload, PROJECT_ID);

        assertEquals(Map.of("version", 1, "complete", true), block.get("group_scope"));
 Mockito.verify(scope).build(PROJECT_ID, java.util.Set.of("Alpha", "Beta"));
 assertEquals("OS", block.get("course_name"));
        assertEquals("2026", block.get("academic_year"));

        List<Map<String, Object>> teams = (List<Map<String, Object>>) block.get("teams");
        assertEquals(2, teams.size());

        Map<String, Object> alpha = teams.get(0);
        assertEquals("Alpha", alpha.get("team_name"));
        List<Map<String, Object>> alphaMembers = (List<Map<String, Object>>) alpha.get("members");
        // A2 unknown -> omitted; only ann remains.
        assertEquals(1, alphaMembers.size());
        assertEquals("ann", alphaMembers.get(0).get("login"));

        Map<String, Object> beta = teams.get(1);
        assertEquals("Beta", beta.get("team_name"));
        List<Map<String, Object>> betaMembers = (List<Map<String, Object>>) beta.get("members");
        assertEquals(1, betaMembers.size());
        assertEquals("bob", betaMembers.get(0).get("login"));

        // PII invariant (structural): each resolved member map carries EXACTLY
        // {"login"} and nothing else — no admission_number/email/name field can
        // be present regardless of its value.
        assertEquals(java.util.Set.of("login"), alphaMembers.get(0).keySet());
        assertEquals(java.util.Set.of("login"), betaMembers.get(0).keySet());
    }

    @Test
    @SuppressWarnings("unchecked")
    void build_omitsWithdrawnStudents_butKeepsTheTeam() {
        // The enrollment row stays as history after a withdrawal.
        Enrollment withdrawn = new Enrollment(COURSE_ID, BOB_ID);
        withdrawn.withdraw(java.time.Instant.now());
        when(enrollmentRepository.findByCourseIdAndStudentId(COURSE_ID, BOB_ID)).thenReturn(Optional.of(withdrawn));

        Map<String, Object> block = view.build(payload, PROJECT_ID);

        List<Map<String, Object>> teams = (List<Map<String, Object>>) block.get("teams");
        assertEquals(2, teams.size(), "the team is still created, just without the withdrawn student");
        Map<String, Object> beta = teams.get(1);
        assertEquals("Beta", beta.get("team_name"));
        assertEquals(0, ((List<Map<String, Object>>) beta.get("members")).size());
        // the active student of the other team is untouched
        assertEquals(1, ((List<Map<String, Object>>) teams.get(0).get("members")).size());
    }

    @Test
    @SuppressWarnings("unchecked")
    void build_omitsStudentsWhoseAccountIsNoLongerActive() {
        UUID carlId = UUID.randomUUID();
        User carl = new User("Carl", "Cook", "carl@example.com", "x", UserRole.STUDENT, "carl",
                UserStatus.MARKED_FOR_REMOVAL, "A4", "2026");
        setId(carl, carlId);
        when(userRepository.findByAdmissionNumber("A4")).thenReturn(Optional.of(carl));
        // still ACTIVE in the course, but the account is marked for removal
        when(enrollmentRepository.findByCourseIdAndStudentId(COURSE_ID, carlId))
                .thenReturn(Optional.of(new Enrollment(COURSE_ID, carlId)));
        Map<String, Object> withCarl = Map.of("rows", List.of(
                Arrays.asList(1, "Alpha", "A1"),
                Arrays.asList(2, "Alpha", "A4"),
                Arrays.asList(3, "Beta", "A3")), "errors", List.of());

        Map<String, Object> block = view.build(withCarl, PROJECT_ID);

        List<Map<String, Object>> alphaMembers = (List<Map<String, Object>>)
                ((List<Map<String, Object>>) block.get("teams")).get(0).get("members");
        assertEquals(1, alphaMembers.size());
        assertEquals("ann", alphaMembers.get(0).get("login"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void build_omitsKnownStudentsWithNoEnrollmentInTheCourse() {
        // Bob exists but has no enrollment row in this course at all.
        when(enrollmentRepository.findByCourseIdAndStudentId(COURSE_ID, BOB_ID)).thenReturn(Optional.empty());

        Map<String, Object> block = view.build(payload, PROJECT_ID);

        List<Map<String, Object>> teams = (List<Map<String, Object>>) block.get("teams");
        assertEquals(0, ((List<Map<String, Object>>) teams.get(1).get("members")).size());
    }

    private static void setId(Object target, UUID id) {
        try {
            Field f = target.getClass().getDeclaredField("id");
            f.setAccessible(true);
            f.set(target, id);
        }
        catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
    }
}
