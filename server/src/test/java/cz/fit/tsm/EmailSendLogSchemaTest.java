package cz.fit.tsm;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the F6 {@code email_send_log} table in the authoritative {@code init-db.sql}
 * (the schema file is the migration; {@code ddl-auto=none}). Asserts the per-recipient
 * send log keeps the shape the {@code EmailSendLog} entity maps and the window reads
 * back by batch: FK to the operation with ON DELETE CASCADE (log is per-batch, not an
 * audit trail), a status CHECK, and an index on {@code operation_id}. Mirrors
 * {@code AuditSchemaTest}/{@code FirewallSchemaTest}.
 */
class EmailSendLogSchemaTest {

	@Test
	void emailSendLogTableExists() throws Exception {
		String sql = Files.readString(Path.of("scripts/init-db.sql"));
		String block = tableBlock(sql, "email_send_log");

		assertTrue(block.contains("operation_id UUID NOT NULL REFERENCES server_operations (id) ON DELETE CASCADE"),
				"email_send_log.operation_id must be a non-null FK to server_operations with ON DELETE CASCADE");
		assertTrue(block.contains("login TEXT NOT NULL"),
				"email_send_log.login must be NOT NULL");
		assertTrue(block.contains("status TEXT NOT NULL CHECK (status IN ('SENT', 'FAILED'))"),
				"email_send_log.status must be CHECK-constrained to SENT/FAILED");
		assertTrue(block.contains("sent_at TIMESTAMPTZ NOT NULL"),
				"email_send_log.sent_at must be a NOT NULL timestamp");
		assertTrue(sql.contains("idx_email_send_log_operation_id ON email_send_log (operation_id)"),
				"email_send_log.operation_id must be indexed");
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
