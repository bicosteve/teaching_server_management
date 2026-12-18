package cz.fit.tsm;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the F15 {@code audit_logs} table in the authoritative {@code init-db.sql}
 * (the schema file is the migration; {@code ddl-auto=none}). The table already
 * exists as a stub — this asserts it keeps the shape the {@code AuditLog} entity
 * maps, so a future edit cannot silently drop or drift it. Mirrors
 * {@code FirewallSchemaTest}/{@code SubmissionsSchemaTest}.
 */
class AuditSchemaTest {

	@Test
	void auditLogsTableExists() throws Exception {
		String sql = Files.readString(Path.of("scripts/init-db.sql"));
		String block = tableBlock(sql, "audit_logs");

		assertTrue(block.contains("user_id UUID NOT NULL REFERENCES users (id)"),
				"audit_logs.user_id must be a non-null FK to users");
		assertTrue(block.contains("action TEXT NOT NULL"),
				"audit_logs.action must be NOT NULL");
		assertTrue(block.contains("created_at TIMESTAMPTZ NOT NULL"),
				"audit_logs.created_at must be a NOT NULL timestamp");
		assertTrue(sql.contains("idx_audit_logs_user_id ON audit_logs (user_id)"),
				"audit_logs.user_id must be indexed");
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
