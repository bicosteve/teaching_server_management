package cz.fit.tsm.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * F18: the root cron's watcher reports a locked-out student by login. The server
 * re-validates the login ({@code StudentLogin}) and that it resolves to a STUDENT
 * before creating anything — this request carries only the login.
 */
public record SshLockoutReportRequest(@NotBlank String login) {
}
