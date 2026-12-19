package cz.fit.tsm.dto;

import java.util.UUID;

import cz.fit.tsm.model.EnrollmentStatus;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserStatus;

/**
 * A single row of a course roster (F17). Carries the student's identity plus
 * TWO status axes: {@code accountStatus} is the GLOBAL account state
 * ({@link UserStatus}) and {@code enrollmentStatus} is this course's
 * per-enrollment state ({@link EnrollmentStatus}: ACTIVE / WITHDRAWN /
 * COMPLETED). The roster tag shows the per-course {@code enrollmentStatus} —
 * the signal that distinguishes "withdrawn from THIS course but still active
 * elsewhere" from a globally inactive account.
 */
public record RosterEntry(
        UUID id,
        String firstName,
        String lastName,
        String email,
        String username,
        UserStatus accountStatus,
        EnrollmentStatus enrollmentStatus) {

    /** Joins a student {@link User} with their enrollment status for a course. */
    public static RosterEntry of(User user, EnrollmentStatus enrollmentStatus) {
        return new RosterEntry(
                user.getId(),
                user.getFirstName(),
                user.getLastName(),
                user.getEmail(),
                user.getUsername(),
                user.getStatus(),
                enrollmentStatus);
    }
}
