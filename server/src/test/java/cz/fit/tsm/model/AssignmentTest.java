package cz.fit.tsm.model;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class AssignmentTest {

	@Test
	void constructorExposesFieldsViaGetters() {
		UUID courseId = UUID.randomUUID();
		Instant deadline = Instant.parse("2026-12-31T23:59:00Z");

		Assignment a = new Assignment(courseId, "Lab 1", "desc", deadline);

		assertEquals(courseId, a.getCourseId());
		assertEquals("Lab 1", a.getName());
		assertEquals("desc", a.getDescription());
		assertEquals(deadline, a.getDeadline());
	}

	@Test
	void descriptionMayBeNull() {
		Assignment a = new Assignment(UUID.randomUUID(), "Lab 1", null, Instant.now());

		assertNull(a.getDescription());
	}
}
