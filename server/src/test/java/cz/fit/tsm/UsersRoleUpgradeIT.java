package cz.fit.tsm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.datasource.init.ScriptException;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/**
 * Exercises the opt-in upgrade against real PostgreSQL, including transactional
 * DDL rollback. Uses one private schema per test, never a live database.
 */
@EnabledIfEnvironmentVariable(named = "TSM_IT_DATASOURCE_URL", matches = ".+")
@EnabledIfEnvironmentVariable(named = "TSM_IT_DISPOSABLE_DB", matches = "true")
class UsersRoleUpgradeIT {

	private static final Path UPGRADE = Path.of("scripts/upgrades/tsm-04-agent-role.sql");
	private static final String LEGACY_CHECK = "CHECK (role IN ('ADMIN', 'TEACHER', 'STUDENT', 'TA'))";
	private String schema;
	private Connection connection;

	@BeforeEach
	void initializeLegacySchema() throws SQLException {
		schema = "it_agent_" + UUID.randomUUID().toString().replace("-", "");
		connection = connect();
		execute(connection, "CREATE SCHEMA " + schema);
		execute(connection, "SET search_path TO " + schema + ", public");
		ScriptUtils.executeSqlScript(connection, new FileSystemResource("scripts/init-db.sql"));
		execute(connection, "ALTER TABLE users DROP CONSTRAINT users_role_check, "
				+ "ADD CONSTRAINT users_role_check " + LEGACY_CHECK);
	}

	@AfterEach
	void removePrivateSchema() throws SQLException {
		if (connection != null) {
			try (Connection owned = connection) {
				execute(owned, "ROLLBACK");
				// The schema name is generated above, never external input.
				execute(connection, "DROP SCHEMA " + schema + " CASCADE");
			}
		}
	}

	@Test
	void upgradesLegacyConstraintPreservingExistingUsers() throws SQLException {
		for (String role : List.of("ADMIN", "TEACHER", "STUDENT", "TA")) {
			insertRole(role);
		}
		List<String> before = userSnapshot();

		applyUpgrade();

		assertEquals(before, userSnapshot(), "widening the CHECK must not change any existing user column");
		for (String role : List.of("ADMIN", "TEACHER", "STUDENT", "TA", "AGENT")) {
			insertRole(role);
		}
		assertValidated();
	}

	@Test
	void reapplyingUpgradeKeepsExistingAgent() throws SQLException {
		applyUpgrade();
		insertRole("AGENT");
		List<String> before = userSnapshot();

		applyUpgrade();

		assertEquals(before, userSnapshot());
		assertValidated();
		assertRejected("SUPERUSER", "23514");
	}

	@Test
	void upgradeRejectsUnknownAndNullRoles() throws SQLException {
		applyUpgrade();

		assertRejected("SUPERUSER", "23514");
		assertRejected("agent", "23514");
		assertRejected(null, "23502");
		assertValidated();
	}

	@Test
	void failedValidationRestoresOriginalConstraint() throws SQLException {
		// Simulate a drifted legacy install with an unvalidated CHECK and bad old data.
		execute(connection, "ALTER TABLE users DROP CONSTRAINT users_role_check");
		insertRole("SUPERUSER");
		execute(connection, "ALTER TABLE users ADD CONSTRAINT users_role_check " + LEGACY_CHECK + " NOT VALID");
		String beforeConstraint = constraintSnapshot();
		List<String> beforeUsers = userSnapshot();

		assertUpgradeFails("23514");

		assertEquals(beforeConstraint, constraintSnapshot(), "failed validation must roll back the DROP as well");
		assertEquals(beforeUsers, userSnapshot());
		assertRejected("AGENT", "23514");
		assertRejected("SUPERUSER", "23514");
	}

	@Test
	@Timeout(20)
	void lockTimeoutLeavesOriginalConstraintIntact() throws SQLException {
		insertRole("STUDENT");
		String beforeConstraint = constraintSnapshot();
		List<String> beforeUsers = userSnapshot();
		try (Connection reader = connect()) {
			reader.setAutoCommit(false);
			execute(reader, "LOCK TABLE " + schema + ".users IN ACCESS SHARE MODE");
			try {
				assertUpgradeFails("55P03"); // Real five-second lock timeout, no timing-only assertion.
			} finally {
				reader.rollback();
			}
		}

		assertEquals(beforeConstraint, constraintSnapshot());
		assertEquals(beforeUsers, userSnapshot());
		assertRejected("AGENT", "23514");
	}

	@Test
	void missingExpectedConstraintFailsWithoutSilentlyChangingSchema() throws SQLException {
		execute(connection, "ALTER TABLE users RENAME CONSTRAINT users_role_check TO custom_role_check");
		insertRole("STUDENT");
		List<String> before = userSnapshot();

		assertUpgradeFails("42704");

		assertEquals(before, userSnapshot());
		assertRejected("AGENT", "23514");
	}

	private static Connection connect() throws SQLException {
		return DriverManager.getConnection(System.getenv("TSM_IT_DATASOURCE_URL"),
				System.getenv("TSM_IT_DATASOURCE_USERNAME"), System.getenv("TSM_IT_DATASOURCE_PASSWORD"));
	}

	private void applyUpgrade() {
		assertTrue(Files.isRegularFile(UPGRADE), "the explicit users-role upgrade script must exist");
		ScriptUtils.executeSqlScript(connection, new FileSystemResource(UPGRADE));
	}

	private void assertUpgradeFails(String sqlState) throws SQLException {
		var failure = assertThrows(ScriptException.class, this::applyUpgrade);
		Throwable cause = failure;
		while (cause != null && !(cause instanceof SQLException)) {
			cause = cause.getCause();
		}
		assertNotNull(cause, "upgrade must fail in PostgreSQL, not in script loading");
		assertEquals(sqlState, ((SQLException) cause).getSQLState());
		execute(connection, "ROLLBACK"); // An operator would disconnect or explicitly roll back after failure.
	}

	private void assertRejected(String role, String sqlState) {
		assertEquals(sqlState, assertThrows(SQLException.class, () -> insertRole(role)).getSQLState());
	}

	private void insertRole(String role) throws SQLException {
		UUID id = UUID.randomUUID();
		try (var statement = connection.prepareStatement(
				"INSERT INTO users (id, first_name, last_name, email, password_hash, role, username, status, "
						+ "created_at, admission_number, since_when) "
						+ "VALUES (?, 'Test', 'Upgrade', ?, 'test-only-hash', ?, ?, 'ACTIVE', "
						+ "'2026-01-02T03:04:05Z', ?, '2025')")) {
			statement.setObject(1, id);
			statement.setString(2, id + "@example.invalid");
			statement.setString(3, role);
			statement.setString(4, "it-upgrade-" + id);
			statement.setString(5, id.toString());
			statement.executeUpdate();
		}
	}

	private List<String> userSnapshot() throws SQLException {
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT row_to_json(u)::text FROM users u ORDER BY id")) {
			List<String> result = new ArrayList<>();
			while (rows.next()) {
				result.add(rows.getString(1));
			}
			return result;
		}
	}

	private String constraintSnapshot() throws SQLException {
		try (var statement = connection.createStatement();
				var row = statement.executeQuery("SELECT pg_get_constraintdef(oid) || ':' || convalidated "
						+ "FROM pg_constraint WHERE conrelid = 'users'::regclass AND conname = 'users_role_check'")) {
			assertTrue(row.next());
			return row.getString(1);
		}
	}

	private void assertValidated() throws SQLException {
		assertTrue(constraintSnapshot().endsWith(":true"), "upgrade must validate existing rows, not only future INSERTs");
	}

	private static void execute(Connection target, String sql) throws SQLException {
		try (var statement = target.createStatement()) {
			statement.execute(sql);
		}
	}
}
