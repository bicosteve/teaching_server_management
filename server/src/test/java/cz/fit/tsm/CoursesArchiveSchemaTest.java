package cz.fit.tsm;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the F12 archive column on the {@code courses} table in the authoritative
 * {@code init-db.sql} (the schema file is the migration; {@code ddl-auto=none}).
 * A course is archived by stamping {@code archived_at}; a NULL means active, so
 * the column must be a nullable timestamp — not {@code NOT NULL}, which would
 * break every existing (active) course row and the
 * {@code findByTeacherIdAndArchivedAtIsNull...} active-list finder. Mirrors
 * {@code EmailSendLogSchemaTest}/{@code AuditSchemaTest}.
 */
class CoursesArchiveSchemaTest {

	@Test
	void coursesHaveNullableArchivedAtColumn() throws Exception {
		String sql = Files.readString(Path.of("scripts/init-db.sql"));
		String block = tableBlock(sql, "courses");

		assertTrue(block.contains("archived_at TIMESTAMPTZ"),
				"courses.archived_at must be a TIMESTAMPTZ column (archive = stamp a timestamp)");
		assertTrue(!block.contains("archived_at TIMESTAMPTZ NOT NULL"),
				"courses.archived_at must be nullable — NULL means active; NOT NULL would break every active course");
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
