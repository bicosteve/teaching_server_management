package cz.fit.tsm.dto;

/**
 * A newly created student's login and the one-time set-password URL issued for
 * them (PR #18 C3). No plaintext password is ever generated or carried — the
 * teacher distributes the link, and the student sets their own password. The
 * database stores only a throwaway BCrypt hash until the student does so.
 */
public record IssuedCredential(String login, String setPasswordUrl) {
}
