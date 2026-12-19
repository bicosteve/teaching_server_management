package cz.fit.tsm.model;

/**
 * F17 per-course enrollment lifecycle. This is the per-course truth for a
 * student, independent of their global {@code users.status} account state: a
 * student can be ACTIVE in one course, WITHDRAWN in another, and COMPLETED in a
 * third at the same time, all sharing one OS account that stays alive as long as
 * any course keeps them ACTIVE.
 */
public enum EnrollmentStatus {
	/** Currently enrolled and participating in this course. */
	ACTIVE,
	/** Deregistered / removed from this course (dropped). The row is kept as history. */
	WITHDRAWN,
	/** Finished this course successfully (set when the course is archived). */
	COMPLETED
}
