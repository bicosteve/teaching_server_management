package cz.fit.tsm;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the F9/F10 tables in the authoritative {@code init-db.sql} (the schema
 * file is the migration; {@code ddl-auto=none}). The gate runs with no live DB
 * and all firewall tests are pure Mockito unit tests, so without this assertion
 * over the DDL text the two new JPA tables could ship missing from the schema
 * and only fail at runtime. Mirrors {@code SubmissionsSchemaTest}.
 *
 * <p>The {@code firewall_rules} row is the source of truth for a team's rules;
 * {@code server_operation_teams} links a {@code WRITE_FIREWALL_RULES} operation
 * back to its team so write feedback can flip {@code last_write_status}.
 */
class FirewallSchemaTest {

	@Test
	void firewallRulesTableExists() throws Exception {
		String sql = Files.readString(Path.of("scripts/init-db.sql"));
		String block = tableBlock(sql, "firewall_rules");

		// One row per team: team_id is a unique, non-null FK to teams, cascading
		// on team deletion so orphan rule rows cannot linger.
		assertTrue(block.contains("team_id UUID NOT NULL UNIQUE REFERENCES teams (id) ON DELETE CASCADE"),
				"firewall_rules.team_id must be a unique non-null FK to teams with ON DELETE CASCADE");

		// The two rule payloads are free-form TEXT (empty is valid).
		assertTrue(block.contains("iptables_rules TEXT"),
				"firewall_rules must have an iptables_rules TEXT column");
		assertTrue(block.contains("hosts_allow TEXT"),
				"firewall_rules must have a hosts_allow TEXT column");

		// Status + timestamp back the staleness guard and are non-null in the entity.
		assertTrue(block.contains("last_write_status TEXT NOT NULL"),
				"firewall_rules.last_write_status must be NOT NULL");
		assertTrue(block.contains("updated_at TIMESTAMPTZ NOT NULL"),
				"firewall_rules.updated_at must be a NOT NULL timestamp");
	}

	@Test
	void serverOperationTeamsLinkTableExists() throws Exception {
		String sql = Files.readString(Path.of("scripts/init-db.sql"));
		String block = tableBlock(sql, "server_operation_teams");

		// Mirrors the sibling link tables (server_operation_courses/_projects):
		// operation_id is the PK and both FKs cascade on parent deletion.
		assertTrue(block.contains("operation_id UUID PRIMARY KEY REFERENCES server_operations (id) ON DELETE CASCADE"),
				"server_operation_teams.operation_id must be the PK FK to server_operations ON DELETE CASCADE");
		assertTrue(block.contains("team_id UUID NOT NULL REFERENCES teams (id) ON DELETE CASCADE"),
				"server_operation_teams.team_id must be a non-null FK to teams ON DELETE CASCADE");

		// Indexed like every sibling link-table FK.
		assertTrue(sql.contains("idx_server_operation_teams_team_id ON server_operation_teams (team_id)"),
				"server_operation_teams.team_id must be indexed");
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
