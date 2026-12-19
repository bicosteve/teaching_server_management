package cz.fit.tsm.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;

/**
 * F17: {@link Enrollment} carries a per-course lifecycle status
 * (ACTIVE / WITHDRAWN / COMPLETED) with a timestamp of the last change. A fresh
 * enrollment is ACTIVE; {@code withdraw} / {@code complete} / {@code reactivate}
 * move it between states and stamp {@code statusUpdatedAt}.
 */
class EnrollmentStatusMutatorTest {

	private final UUID courseId = UUID.randomUUID();
	private final UUID studentId = UUID.randomUUID();

	@Test
	void newEnrollment_isActive_withTimestamp() {
		Enrollment e = new Enrollment(courseId, studentId);

		assertEquals(EnrollmentStatus.ACTIVE, e.getStatus());
		assertNotNull(e.getStatusUpdatedAt(), "a new enrollment must have a status timestamp");
	}

	@Test
	void withdraw_setsWithdrawnAndStampsTime() {
		Enrollment e = new Enrollment(courseId, studentId);
		Instant when = Instant.parse("2026-12-19T10:00:00Z");

		e.withdraw(when);

		assertEquals(EnrollmentStatus.WITHDRAWN, e.getStatus());
		assertEquals(when, e.getStatusUpdatedAt());
	}

	@Test
	void complete_setsCompletedAndStampsTime() {
		Enrollment e = new Enrollment(courseId, studentId);
		Instant when = Instant.parse("2026-12-19T11:00:00Z");

		e.complete(when);

		assertEquals(EnrollmentStatus.COMPLETED, e.getStatus());
		assertEquals(when, e.getStatusUpdatedAt());
	}

	@Test
	void reactivate_setsActiveAndStampsTime() {
		Enrollment e = new Enrollment(courseId, studentId);
		e.complete(Instant.parse("2026-12-19T11:00:00Z"));
		Instant when = Instant.parse("2026-12-20T09:00:00Z");

		e.reactivate(when);

		assertEquals(EnrollmentStatus.ACTIVE, e.getStatus());
		assertEquals(when, e.getStatusUpdatedAt());
	}
}
