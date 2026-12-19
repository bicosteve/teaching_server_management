package cz.fit.tsm.dto;

import java.util.UUID;

/**
 * F18: a pending SSH-lockout recovery, as the root cron's applier needs it —
 * only the operation id and the student login. Deliberately PII-free: no names,
 * no emails. The applier unlocks {@code login} on the Linux box and posts
 * feedback against {@code id}.
 */
public record SshRecoveryView(UUID id, String login) {
}
