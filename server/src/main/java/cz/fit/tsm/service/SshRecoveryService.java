package cz.fit.tsm.service;

import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.UserRepository;
import cz.fit.tsm.validation.StudentLogin;

/**
 * F18: records an SSH-lockout recovery request reported by the root cron's
 * watcher half, and (later tasks) the idempotency/cooldown that keep repeats
 * from flooding a student's inbox.
 *
 * <p>Validation (N3): the reported login must pass {@link StudentLogin#matches}
 * and resolve to an existing {@link UserRole#STUDENT} user; anything else is a
 * 400 and nothing is created — the watcher is expected to pre-filter, this is
 * defence in depth so a stale/wrong/forged login never becomes an operation.
 *
 * <p>A valid report creates one {@code RECOVER_SSH_LOCKOUT} operation already
 * {@code APPROVED} (auto-approval — the whole point of "automatic"), stamped with
 * the agent account as both requester and approver so the audit attributes the
 * recovery to the automated agent.
 */
@Service
public class SshRecoveryService {

    private static final Logger log = LoggerFactory.getLogger(SshRecoveryService.class);

    private final ServerOperationRepository serverOperationRepository;
    private final UserRepository userRepository;
    private final SshRecoveryAgent agent;

    public SshRecoveryService(ServerOperationRepository serverOperationRepository,
            UserRepository userRepository,
            SshRecoveryAgent agent) {
        this.serverOperationRepository = serverOperationRepository;
        this.userRepository = userRepository;
        this.agent = agent;
    }

    /**
     * Records a reported SSH lockout for {@code login}, creating an auto-approved
     * {@code RECOVER_SSH_LOCKOUT} operation. Rejects (400) a login that fails the
     * student-login grammar or does not resolve to an existing STUDENT.
     */
    @Transactional
    public void reportLockout(String login) {
        if (!StudentLogin.matches(login)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid login");
        }
        User user = userRepository.findByUsername(login)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown student"));
        if (user.getRole() != UserRole.STUDENT) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Not a student account");
        }

        UUID agentId = agent.id();
        ServerOperation op = new ServerOperation(
                ServerOperationType.RECOVER_SSH_LOCKOUT,
                Map.of("login", login),
                ServerOperationStatus.APPROVED,
                agentId);
        // Stamp approvedBy/approvedAt consistently (status is already APPROVED): the
        // feedback-time audit attributes the recovery to the agent via getApprovedBy().
        op.markApproved(agentId);
        serverOperationRepository.save(op);
        log.info("reportLockout: created auto-approved RECOVER_SSH_LOCKOUT for login={}", login);
    }
}
