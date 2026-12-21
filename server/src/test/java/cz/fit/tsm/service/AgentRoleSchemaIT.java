package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.UserRepository;

/**
 * TSM-04: the real schema must accept the service account's AGENT role, not just
 * the Java enum. Initialize PostgreSQL from scripts/init-db.sql before running.
 * Requires a disposable database and explicit acknowledgement, like the team ITs.
 */
@SpringBootTest(properties = {
		"spring.profiles.active=test",
		"spring.datasource.url=${TSM_IT_DATASOURCE_URL}",
		"spring.datasource.username=${TSM_IT_DATASOURCE_USERNAME}",
		"spring.datasource.password=${TSM_IT_DATASOURCE_PASSWORD}",
		"app.jwt.secret=integration-test-secret-at-least-32-characters",
		"app.jwt.expiration-ms=3600000",
		"app.jwt.refresh-expiration-ms=86400000",
		"logging.level.cz.fit.tsm=INFO" })
@EnabledIfEnvironmentVariable(named = "TSM_IT_DATASOURCE_URL", matches = ".+")
@EnabledIfEnvironmentVariable(named = "TSM_IT_DISPOSABLE_DB", matches = "true")
@Transactional
class AgentRoleSchemaIT {

	@Autowired private UserRepository userRepository;
	@Autowired private PasswordEncoder passwordEncoder;
	@Autowired private JdbcTemplate jdbcTemplate;

	/** A missing allowed role must fail an actual INSERT, not just a source-text check. */
	@ParameterizedTest
	@ValueSource(strings = { "ADMIN", "TEACHER", "STUDENT", "TA", "AGENT" })
	void initializedSchemaAcceptsSupportedRoles(String role) {
		UUID id = assertDoesNotThrow(() -> insertRole(role));
		assertEquals(role, jdbcTemplate.queryForObject("select role from users where id = ?", String.class, id));
	}

	/** Removing the CHECK/NOT NULL or accepting lowercase roles must break this boundary. */
	@ParameterizedTest
	@ValueSource(strings = { "SUPERUSER", "agent" })
	@NullSource
	void initializedSchemaRejectsUnsupportedOrNullRoles(String role) {
		var failure = assertThrows(DataIntegrityViolationException.class, () -> insertRole(role));
		var cause = assertInstanceOf(java.sql.SQLException.class, failure.getMostSpecificCause());
		assertEquals(role == null ? "23502" : "23514", cause.getSQLState());
	}

	private UUID insertRole(String role) {
		UUID id = UUID.randomUUID();
		String login = "it-role-" + id;
		jdbcTemplate.update("insert into users (id, first_name, last_name, email, password_hash, role, username, status) "
				+ "values (?, 'Test', 'Role', ?, 'test-only-hash', ?, ?, 'ACTIVE')", id, login + "@example.invalid", role, login);
		return id;
	}

	/** Removing AGENT from the database's role constraint must break real seeding. */
	@Test
	void sshRecoveryAgentCanBeSeededAgainstInitializedSchema() {
		String username = "it-agent-" + UUID.randomUUID();
		String password = "test-only-agent-password";
		SshRecoveryAgentComponent agent = new SshRecoveryAgentComponent(
				userRepository, passwordEncoder, username, password);

		UUID id = assertDoesNotThrow(() -> {
			UUID seeded = agent.id();
			userRepository.flush(); // Surface deferred INSERT/constraint errors in this assertion.
			return seeded;
		}, "the initialized schema must accept the AGENT service role");

		var saved = userRepository.findById(id).orElseThrow();
		assertEquals(UserRole.AGENT, saved.getRole());
		assertEquals(UserStatus.ACTIVE, saved.getStatus());
		assertTrue(passwordEncoder.matches(password, saved.getPasswordHash()));
	}
}
