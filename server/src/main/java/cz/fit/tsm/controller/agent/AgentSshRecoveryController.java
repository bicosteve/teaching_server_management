package cz.fit.tsm.controller.agent;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import cz.fit.tsm.dto.OperationExecutionFeedbackRequest;
import cz.fit.tsm.dto.ServerOperationResponse;
import cz.fit.tsm.dto.SshLockoutReportRequest;
import cz.fit.tsm.dto.SshRecoveryView;
import cz.fit.tsm.security.UserPrincipal;
import cz.fit.tsm.service.ServerOperationService;
import cz.fit.tsm.service.SshRecoveryService;
import jakarta.validation.Valid;

/**
 * F18: the AGENT-only surface the root SSH-recovery cron drives. Guarded by
 * {@code hasRole("AGENT")} ({@code /api/agent/**} in SecurityConfig) — deliberately
 * NOT the broad {@code /api/admin/**}, so a leaked cron token can do only these
 * three things and nothing else on the admin API.
 *
 * <ul>
 *   <li>{@code POST /ssh-lockouts} — the watcher reports a locked student. The
 *       service validates + applies idempotency/cooldown; suppression is a benign
 *       200 the cron ignores, an invalid login is a 400.</li>
 *   <li>{@code GET /recoveries} — the applier drains APPROVED recoveries as PII-free
 *       {@code {id, login}}.</li>
 *   <li>{@code POST /recoveries/{id}/feedback} — the applier reports the unlock
 *       result; success issues the token + recovery email + audit.</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/agent")
public class AgentSshRecoveryController {

    private static final Logger log = LoggerFactory.getLogger(AgentSshRecoveryController.class);

    private final SshRecoveryService sshRecoveryService;
    private final ServerOperationService serverOperationService;

    public AgentSshRecoveryController(SshRecoveryService sshRecoveryService,
            ServerOperationService serverOperationService) {
        this.sshRecoveryService = sshRecoveryService;
        this.serverOperationService = serverOperationService;
    }

    @PostMapping(path = "/ssh-lockouts", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, String> reportLockout(@AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody SshLockoutReportRequest request) {
        log.info("reportLockout: agent={} login={}", principal.getId(), request.login());
        SshRecoveryService.ReportResult result = sshRecoveryService.reportLockout(request.login());
        // Suppression is benign: the cron treats any 2xx as "handled, move on".
        return Map.of("status", result.name());
    }

    @GetMapping("/recoveries")
    public List<SshRecoveryView> listRecoveries(@AuthenticationPrincipal UserPrincipal principal) {
        log.info("listRecoveries: agent={}", principal.getId());
        return sshRecoveryService.listPendingRecoveries();
    }

    @PostMapping(path = "/recoveries/{operationId}/feedback", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ServerOperationResponse feedback(@AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID operationId,
            @Valid @RequestBody OperationExecutionFeedbackRequest request) {
        log.info("feedback: agent={} op={} success={}", principal.getId(), operationId, request.success());
        return serverOperationService.reportExecutionFeedback(
                operationId, request.success(), request.executionResult(), request.provisionedLogins());
    }
}
