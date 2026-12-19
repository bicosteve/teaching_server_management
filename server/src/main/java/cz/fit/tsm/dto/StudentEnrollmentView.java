package cz.fit.tsm.dto;

import java.time.Instant;
import java.util.UUID;

import cz.fit.tsm.model.EnrollmentStatus;

/**
 * One row of a student's own registration-status view: a course the student is
 * (or was) enrolled in, with the student's per-course {@link EnrollmentStatus}
 * (ACTIVE / WITHDRAWN / COMPLETED) and when that status last changed. Unlike the
 * teacher roster, the student view INCLUDES WITHDRAWN courses so a dropped
 * student can see they were removed.
 */
public record StudentEnrollmentView(
		UUID courseId,
		String courseName,
		EnrollmentStatus status,
		Instant statusUpdatedAt) {
}
