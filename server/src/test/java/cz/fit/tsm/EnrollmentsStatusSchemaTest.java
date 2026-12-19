package cz.fit.tsm;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the F17 per-course enrollment-lifecycle columns on the {@code enrollments}
 * table in the authoritative {@code init-db.sql} (the schema file is the
 * migration; {@code ddl-auto=none}).
 *
 * <p>Enrollment gains a per-course {@code status} (ACTIVE / WITHDRAWN /
 * COMPLETED) plus a {@code status_updated_at} timestamp so a student's history in
 * one course is recorded independently of every other course. Both must have
 * defaults so existing rows backfill to ACTIVE/now without a data-migration
 * script. Mirrors {@code CoursesArchiveSchemaTest}.
 */
class EnrollmentsStatusSchemaTest {

	@Test
	void enrollmentsHaveStatusColumnDefaultingToActive() throws Exception {
		String sql = Files.readString(Path.of("scripts/init-db.sql"));
		String block = tableBlock(sql, "enrollments");

		assertTrue(block.contains("status VARCHAR NOT NULL DEFAULT 'ACTIVE'"),
				"enrollments.status must be NOT NULL VARCHAR DEFAULT 'ACTIVE' (existing rows backfill to ACTIVE)");
	}

	@Test
	void enrollmentsHaveStatusUpdatedAtColumnDefaultingToNow() throws Exception {
		String sql = Files.readString(Path.of("scripts/init-db.sql"));
		String block = tableBlock(sql, "enrollments");

		assertTrue(block.contains("status_updated_at TIMESTAMPTZ NOT NULL DEFAULT now()"),
				"enrollments.status_updated_at must be NOT NULL TIMESTAMPTZ DEFAULT now() (records when status last changed)");
	}

	/** Extracts the text of a given {@code CREATE TABLE} statement. */
	private static String tableBlock(String sql, String table) {
		int start = sql.indexOf("CREATE TABLE IF NOT EXISTS " + table + " (");
		assertTrue(start >= 0, table + " table must exist");
		int end = sql.indexOf(");", start);
		assertTrue(end >= 0, table + " table must be terminated");
		return sql.substring(start, end);
	}
}
