package cz.fit.tsm.dto;

/**
 * A newly created student's login and plaintext generated password, for the
 * teacher's one-time credentials download. Held only in the session (Task 5),
 * never persisted — the database stores only the BCrypt hash.
 */
public record GeneratedCredential(String login, String password) {
}
