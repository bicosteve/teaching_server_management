package cz.fit.tsm.service;

import java.util.UUID;

/**
 * Supplies the id of the seeded "System (SSH recovery)" service account (F18).
 *
 * <p>That account is the actor for every automatic SSH-lockout recovery: it
 * stamps {@code requestedBy}/{@code approvedBy} on the auto-created, auto-approved
 * {@code RECOVER_SSH_LOCKOUT} operations and is the F15 audit actor, so the log
 * reads honestly as an automatic recovery rather than a human action. The real
 * find-or-seed implementation lives in {@link SshRecoveryAgentComponent} (Task 4).
 */
public interface SshRecoveryAgent {

    /** The seeded agent user's id. Never null once the component has resolved it. */
    UUID id();
}
