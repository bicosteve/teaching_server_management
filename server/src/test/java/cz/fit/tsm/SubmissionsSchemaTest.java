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
 * {@code assignment_id} must exist, and the CHECK must enforce exactly one of
 * {team-project drop, individual-assignment drop}.
 */
class SubmissionsSchemaTest {

	@Test
	void submissionsIsDualTrack() throws Exception {
		String sql = Files.readString(Path.of("scripts/init-db.sql"));

		// project_id is no longer NOT NULL on submissions
		assertFalse(sql.contains("project_id UUID NOT NULL REFERENCES projects (id),\n\tstudent_id UUID REFERENCES users (id),\n\tteam_id"),
				"submissions.project_id must be nullable (dual-track)");

		// assignment_id column present, referencing assignments
		assertTrue(sql.contains("assignment_id UUID REFERENCES assignments (id)"),
				"submissions must have a nullable assignment_id FK");

		// dual-track CHECK: both track-exclusivity clauses present
		assertTrue(sql.contains("assignment_id IS NOT NULL AND student_id IS NOT NULL"),
				"CHECK must enforce the individual-assignment track");
		assertTrue(sql.contains("project_id IS NOT NULL AND team_id IS NOT NULL"),
				"CHECK must enforce the team-project track");
	}
}
