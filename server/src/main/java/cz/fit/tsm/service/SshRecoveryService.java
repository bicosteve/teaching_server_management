package cz.fit.tsm.service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationStudent;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.ServerOperationStudentRepository;
import cz.fit.tsm.dto.SshRecoveryView;
import cz.fit.tsm.repository.UserRepository;
import cz.fit.tsm.validation.StudentLogin;

/**
 * F18: records an SSH-lockout recovery request reported by the root cron's
 * watcher half, with the idempotency and cooldown that keep repeated lockouts
 * from flooding a student's inbox.
 *
 * <p>Validation (N3): the reported login must pass {@link StudentLogin#matches}
 * and resolve to an existing {@link UserRole#STUDENT} user; anything else is a
 * 400 and nothing is created — the watcher is expected to pre-filter, this is
 * defence in depth so a stale/wrong/forged login never becomes an operation.
 *
 * <p>A valid, non-suppressed report creates one {@code RECOVER_SSH_LOCKOUT}
 * operation already {@code APPROVED} (auto-approval — the whole point of
 * "automatic"), stamped with the agent account as both requester and approver so
 * the audit attributes the recovery to the automated agent, plus a
 * {@link ServerOperationStudent} link row so later lookups don't parse JSON.
 *
 * <p>Suppression (N4): a report is suppressed when the student already has an
 * un-finished recovery (PENDING/APPROVED) in flight, or when one COMPLETED
 * within the cooldown window. A re-lock inside the window is still unlocked by
 * the applier, but no new operation — and therefore no new email — is created.
 */
@Service
public class SshRecoveryService {

    private static final Logger log = LoggerFactory.getLogger(SshRecoveryService.class);

    /** Outcome of a lockout report, so the agent endpoint can treat suppression as benign. */
    public enum ReportResult {
        CREATED,
        SUPPRESSED_IN_PROGRESS,
        SUPPRESSED_COOLDOWN
    }

    private final ServerOperationRepository serverOperationRepository;
    private final ServerOperationStudentRepository serverOperationStudentRepository;
    private final UserRepository userRepository;
    private final SshRecoveryAgent agent;
    private final Duration cooldown;

    public SshRecoveryService(ServerOperationRepository serverOperationRepository,
            ServerOperationStudentRepository serverOperationStudentRepository,
            UserRepository userRepository,
            SshRecoveryAgent agent,
            @Value("${app.ssh-recovery.cooldown:PT24H}") Duration cooldown) {
        this.serverOperationRepository = serverOperationRepository;
        this.serverOperationStudentRepository = serverOperationStudentRepository;
        this.userRepository = userRepository;
        this.agent = agent;
        this.cooldown = cooldown;
    }

    /**
     * Records a reported SSH lockout for {@code login}. Rejects (400) a login
     * that fails the student-login grammar or does not resolve to an existing
     * STUDENT. Otherwise creates an auto-approved {@code RECOVER_SSH_LOCKOUT}
     * operation — unless suppressed by an in-flight recovery or the cooldown.
     */
    @Transactional
    public ReportResult reportLockout(String login) {
        if (!StudentLogin.matches(login)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid login");
        }
        User user = userRepository.findByUsername(login)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown student"));
        if (user.getRole() != UserRole.STUDENT) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Not a student account");
        }

        List<ServerOperation> prior = serverOperationRepository.findRecoveryOpsForStudent(user.getId());
        Instant now = Instant.now();
        for (ServerOperation op : prior) {
            ServerOperationStatus status = op.getStatus();
            if (status == ServerOperationStatus.PENDING || status == ServerOperationStatus.APPROVED) {
                log.info("reportLockout: suppressed (recovery already in flight) for login={}", login);
                return ReportResult.SUPPRESSED_IN_PROGRESS;
            }
            if (status == ServerOperationStatus.COMPLETED
                    && op.getExecutedAt() != null
                    && op.getExecutedAt().isAfter(now.minus(cooldown))) {
                log.info("reportLockout: suppressed (within {} cooldown) for login={}", cooldown, login);
                return ReportResult.SUPPRESSED_COOLDOWN;
            }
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
        ServerOperation saved = serverOperationRepository.save(op);
        serverOperationStudentRepository.save(
                new ServerOperationStudent(saved.getId(), user.getId()));
        log.info("reportLockout: created auto-approved RECOVER_SSH_LOCKOUT for login={}", login);
        return ReportResult.CREATED;
    }

    /**
     * The APPROVED recovery operations the applier must drain, as PII-free
     * {@code {id, login}} views (login read from the operation payload). No names,
     * no emails leave the server to the cron.
     */
    @Transactional(readOnly = true)
    public List<SshRecoveryView> listPendingRecoveries() {
        return serverOperationRepository
                .findByTypeAndStatusOrderByCreatedAtDesc(
                        ServerOperationType.RECOVER_SSH_LOCKOUT, ServerOperationStatus.APPROVED)
                .stream()
                .map(op -> new SshRecoveryView(op.getId(),
                        String.valueOf(op.getPayload().get("login"))))
                .toList();
    }
}
