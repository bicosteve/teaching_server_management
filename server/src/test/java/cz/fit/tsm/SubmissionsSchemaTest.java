package cz.fit.tsm;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the dual-track shape of the {@code submissions} table in the
 * authoritative {@code init-db.sql} (the schema file is the migration;
 * {@code ddl-auto=none}). The gate runs with no live DB, so this asserts over
 * the DDL text rather than inserting rows: {@code project_id} must be nullable,
 * {@code assignment_id} must exist and be indexed, and the CHECK must enforce
 * exactly one of {team-project drop, individual-assignment drop}.
 */
class SubmissionsSchemaTest {

	@Test
	void submissionsIsDualTrack() throws Exception {
		String sql = Files.readString(Path.of("scripts/init-db.sql"));
		String block = submissionsBlock(sql);

		// project_id is no longer NOT NULL on submissions (scoped to the
		// submissions CREATE TABLE so the teams/team_members project_id columns
		// do not trip this guard).
		assertFalse(block.contains("project_id UUID NOT NULL"),
				"submissions.project_id must be nullable (dual-track)");

		// assignment_id column present within submissions, referencing assignments
		assertTrue(block.contains("assignment_id UUID REFERENCES assignments (id)"),
				"submissions must have a nullable assignment_id FK");

		// dual-track CHECK: both track-exclusivity clauses present
		assertTrue(block.contains("assignment_id IS NOT NULL AND student_id IS NOT NULL"),
				"CHECK must enforce the individual-assignment track");
		assertTrue(block.contains("project_id IS NOT NULL AND team_id IS NOT NULL"),
				"CHECK must enforce the team-project track");

		// assignment_id is indexed like every sibling FK
		assertTrue(sql.contains("idx_submissions_assignment_id ON submissions (assignment_id)"),
				"submissions.assignment_id must be indexed");
	}

	/** Extracts the text of the {@code submissions} CREATE TABLE statement. */
	private static String submissionsBlock(String sql) {
		int start = sql.indexOf("CREATE TABLE IF NOT EXISTS submissions (");
		assertTrue(start >= 0, "submissions table must exist");
		int end = sql.indexOf(");", start);
		assertTrue(end >= 0, "submissions table must be terminated");
		return sql.substring(start, end);
	}
}
