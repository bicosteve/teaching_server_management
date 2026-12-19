package cz.fit.tsm.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import cz.fit.tsm.dto.StudentImportDiff;
import cz.fit.tsm.model.Enrollment;
import cz.fit.tsm.model.EnrollmentStatus;
import cz.fit.tsm.model.User;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.UserRepository;
import cz.fit.tsm.service.csv.ParsedStudentCsv;
import cz.fit.tsm.service.csv.ParsedStudentRow;

/**
 * Classifies a parsed CSV against a course's current roster into
 * added/removed/changed/unchanged buckets (login strings).
 *
 * <p>Pure computation with two repository reads; no writes or status changes.
 * Identity is keyed on {@code admissionNumber} to match the importer's semantics.
 */
@Service
public class StudentImportDiffService {

    private final EnrollmentRepository enrollmentRepository;
    private final UserRepository userRepository;

    public StudentImportDiffService(EnrollmentRepository enrollmentRepository, UserRepository userRepository) {
        this.enrollmentRepository = enrollmentRepository;
        this.userRepository = userRepository;
    }

    /**
     * Diff the parsed CSV against the current roster of the given course.
     *
     * @param courseId the course to diff against
     * @param parsed   the parsed CSV (only valid rows are considered)
     * @return a {@link StudentImportDiff} with login strings in each bucket
     */
    public StudentImportDiff diff(UUID courseId, ParsedStudentCsv parsed) {
        // 1. Load current roster. F17: a WITHDRAWN enrollment means the student
        // already left THIS course (a prior import, or a deregistration), so they
        // are NOT a roster member and must never be re-reported as "removed" — that
        // would re-withdraw the row and clobber its status_updated_at audit stamp on
        // every subsequent import. COMPLETED (archived) rows stay on the roster.
        List<Enrollment> enrollments = enrollmentRepository.findByCourseId(courseId).stream()
                .filter(e -> e.getStatus() != EnrollmentStatus.WITHDRAWN)
                .toList();
        List<UUID> studentIds = enrollments.stream()
                .map(Enrollment::getStudentId)
                .toList();
        List<User> rosterUsers = studentIds.isEmpty() ? List.of()
                : userRepository.findAllById(studentIds);

        // 2. Build lookup maps by admissionNumber
        Map<String, User> rosterByAdmission = rosterUsers.stream()
                .filter(u -> u.getAdmissionNumber() != null)
                .collect(Collectors.toMap(User::getAdmissionNumber, u -> u));
        Set<String> csvAdmissions = parsed.validRows().stream()
                .map(ParsedStudentRow::admissionNumber)
                .collect(Collectors.toSet());

        List<String> added = new ArrayList<>();
        List<String> removed = new ArrayList<>();
        List<String> changed = new ArrayList<>();
        List<String> unchanged = new ArrayList<>();

        // 3. Classify CSV rows
        for (ParsedStudentRow row : parsed.validRows()) {
            User rosterUser = rosterByAdmission.get(row.admissionNumber());
            if (rosterUser == null) {
                // CSV admissionNumber not in roster → added
                added.add(row.login());
            } else if (hasChanged(rosterUser, row)) {
                // In both, but tracked fields differ → changed
                changed.add(row.login());
            } else {
                // In both, identical → unchanged
                unchanged.add(row.login());
            }
        }

        // 4. Find removed: roster admissionNumber not in CSV
        for (User user : rosterUsers) {
            if (!csvAdmissions.contains(user.getAdmissionNumber())) {
                removed.add(user.getUsername());
            }
        }

        return new StudentImportDiff(
                List.copyOf(added),
                List.copyOf(removed),
                List.copyOf(changed),
                List.copyOf(unchanged));
    }

    /**
     * Returns true if any tracked field differs between the roster user and the CSV row.
     * Tracked fields = exactly what {@code User.updateProfile(...)} writes:
     * firstName, lastName, username (login), email, sinceWhen.
     */
    private boolean hasChanged(User user, ParsedStudentRow row) {
        return !equalsSafe(user.getFirstName(), row.firstName())
                || !equalsSafe(user.getLastName(), row.lastName())
                || !equalsSafe(user.getUsername(), row.login())
                || !equalsSafe(user.getEmail(), row.email())
                || !equalsSafe(user.getSinceWhen(), row.sinceWhen());
    }

    private boolean equalsSafe(String a, String b) {
        if (a == null && b == null) return true;
        if (a == null || b == null) return false;
        return a.equals(b);
    }
}
