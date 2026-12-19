package cz.fit.tsm.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class CourseArchiveMutatorTest {

	private Course newCourse() {
		return new Course(UUID.randomUUID(), "Course", "Desc", "2024", CourseStatus.SYNCED);
	}

	@Test
	void archive_setsTimestamp_andIsArchived() {
		Course c = newCourse();
		assertFalse(c.isArchived());
		Instant t = Instant.parse("2026-12-19T00:00:00Z");
		c.archive(t);
		assertEquals(t, c.getArchivedAt());
		assertTrue(c.isArchived());
	}

	@Test
	void unarchive_clearsTimestamp() {
		Course c = newCourse();
		c.archive(Instant.now());
		c.unarchive();
		assertNull(c.getArchivedAt());
		assertFalse(c.isArchived());
	}
}
