package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import cz.fit.tsm.model.PasswordResetToken;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.ProjectRepository;
import cz.fit.tsm.repository.ServerOperationCourseRepository;
import cz.fit.tsm.repository.ServerOperationProjectRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.UserRepository;

/**
 * F18 Task 6: the {@code RECOVER_SSH_LOCKOUT} completion branch of
 * {@link ServerOperationService#reportExecutionFeedback}.
 *
 * <p>On the applier's success feedback (the account was already unlocked on the
 * Linux box), the server issues a set-password token, emails the student the
 * one-time link, marks the operation COMPLETED, and audits the recovery. A
 * student with no email on file is NOT a failure: the op still completes, and a
 * distinct "(no email)" audit line records that nothing could be sent. A failure
 * feedback marks the op FAILED, issues no token, sends no email, and does not
 * fire the CONFIRMED audit (that keys off COMPLETED, matching existing behaviour).
 *
 * <p>N1: the server never unlocks anything itself — it only issues the token,
 * emails, and audits. All OS mutation already happened client-side (the cron).
 */
class SshRecoveryFeedbackTest {

    private static final UUID OP_ID = UUID.randomUUID();
    private static final UUID AGENT_ID = UUID.randomUUID();
    private static final UUID STUDENT_ID = UUID.randomUUID();

    private ServerOperationRepository serverOperationRepository;
    private UserRepository userRepository;
    private AuditService auditService;
    private PasswordResetTokenService passwordResetTokenService;
    private SshRecoveryEmailService sshRecoveryEmailService;
    private ServerOperationService service;

    @BeforeEach
    void setUp() {
        serverOperationRepository = Mockito.mock(ServerOperationRepository.class);
        userRepository = Mockito.mock(UserRepository.class);
        auditService = Mockito.mock(AuditService.class);
        passwordResetTokenService = Mockito.mock(PasswordResetTokenService.class);
        sshRecoveryEmailService = Mockito.mock(SshRecoveryEmailService.class);

        when(serverOperationRepository.save(any(ServerOperation.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        service = new ServerOperationService(
                serverOperationRepository,
                Mockito.mock(ServerOperationCourseRepository.class),
                Mockito.mock(ServerOperationProjectRepository.class),
                Mockito.mock(CourseRepository.class),
                userRepository,
                Mockito.mock(StudentImportService.class),
                Mockito.mock(TeamImportService.class),
                Mockito.mock(TeamProvisioningView.class),
                Mockito.mock(StudentDeletionView.class),
                Mockito.mock(FolderProvisioningView.class),
                Mockito.mock(SubmissionScanView.class),
                Mockito.mock(EnrollmentRepository.class),
                null,
                null,
                auditService,
                Mockito.mock(StudentEmailService.class),
                Mockito.mock(CourseArchiveView.class),
                passwordResetTokenService,
                sshRecoveryEmailService,
                Mockito.mock(StudentProvisioningService.class),
                Mockito.mock(StudentProvisioningView.class));
    }

    private ServerOperation approvedRecoveryOp() {
        ServerOperation op = new ServerOperation(
                ServerOperationType.RECOVER_SSH_LOCKOUT,
                Map.of("login", "xnovak01"),
                ServerOperationStatus.APPROVED,
                AGENT_ID);
        op.markApproved(AGENT_ID);
        setField(op, "id", OP_ID);
        return op;
    }

    private User student(String email) {
        User u = new User("Xavier", "Novak", email, "hash",
                UserRole.STUDENT, "xnovak01", UserStatus.ACTIVE);
        setField(u, "id", STUDENT_ID);
        return u;
    }

    private static void setField(Object target, String name, Object value) {
        try {
            Field f = target.getClass().getDeclaredField(name);
            f.setAccessible(true);
            f.set(target, value);
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    void successIssuesTokenEmailsStudentAndAuditsRecovery() {
        ServerOperation op = approvedRecoveryOp();
        when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
        when(userRepository.findByUsername("xnovak01"))
                .thenReturn(Optional.of(student("xnovak01@fit.vut.cz")));
        PasswordResetToken token = Mockito.mock(PasswordResetToken.class);
        when(token.getToken()).thenReturn("tok123");
        when(passwordResetTokenService.issueFor(STUDENT_ID)).thenReturn(token);
        when(passwordResetTokenService.setPasswordUrl("tok123"))
                .thenReturn("https://host/set-password?token=tok123");
        when(sshRecoveryEmailService.sendRecoveryLink(any(), any()))
                .thenReturn(SshRecoveryEmailService.RecoveryEmailOutcome.SENT);

        service.reportExecutionFeedback(OP_ID, true, "unlocked", null);

        assertEquals(ServerOperationStatus.COMPLETED, op.getStatus());
        // S2: the applier's result string is persisted, not discarded.
        assertEquals("unlocked", op.getExecutionResult());
        verify(passwordResetTokenService).issueFor(STUDENT_ID);
        verify(sshRecoveryEmailService).sendRecoveryLink(
                argThat(u -> STUDENT_ID.equals(u.getId())),
                eq("https://host/set-password?token=tok123"));
        // Recovery audit attributed to the agent, PII-light (login only), says RECOVERED.
        verify(auditService).record(eq(AGENT_ID),
                argThat(a -> a.contains("RECOVERED") && a.contains("xnovak01")
                        && !a.toLowerCase().contains("no email")));
        // B1: exactly ONE audit record — the self-audited RECOVERED line. The
        // generic CONFIRMED tail must NOT also fire (that would double the row).
        verify(auditService, times(1)).record(any(), any());
        verify(auditService, never()).record(any(), argThat(a -> a.contains("CONFIRMED")));
    }

    @Test
    void successWithNoEmailStillCompletesAndAuditsDistinctly() {
        ServerOperation op = approvedRecoveryOp();
        when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
        when(userRepository.findByUsername("xnovak01"))
                .thenReturn(Optional.of(student(null)));
        PasswordResetToken token = Mockito.mock(PasswordResetToken.class);
        when(token.getToken()).thenReturn("tok123");
        when(passwordResetTokenService.issueFor(STUDENT_ID)).thenReturn(token);
        when(passwordResetTokenService.setPasswordUrl(any())).thenReturn("https://host/x");
        when(sshRecoveryEmailService.sendRecoveryLink(any(), any()))
                .thenReturn(SshRecoveryEmailService.RecoveryEmailOutcome.NO_EMAIL);

        service.reportExecutionFeedback(OP_ID, true, "unlocked", null);

        assertEquals(ServerOperationStatus.COMPLETED, op.getStatus());
        verify(passwordResetTokenService).issueFor(STUDENT_ID);
        verify(auditService).record(eq(AGENT_ID),
                argThat(a -> a.contains("RECOVERED") && a.toLowerCase().contains("no email")));
        // B1: still exactly one audit record (the "(no email)" line); no CONFIRMED.
        verify(auditService, times(1)).record(any(), any());
        verify(auditService, never()).record(any(), argThat(a -> a.contains("CONFIRMED")));
    }

    @Test
    void failureMarksFailedIssuesNoTokenNoEmailNoConfirmedAudit() {
        ServerOperation op = approvedRecoveryOp();
        when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));

        service.reportExecutionFeedback(OP_ID, false, "unlock failed", null);

        assertEquals(ServerOperationStatus.FAILED, op.getStatus());
        verify(passwordResetTokenService, never()).issueFor(any());
        verify(sshRecoveryEmailService, never()).sendRecoveryLink(any(), any());
        // CONFIRMED audit keys off COMPLETED; a FAILED op must not fire it.
        verify(auditService, never()).record(any(), argThat(a -> a.contains("CONFIRMED")));
    }

    @Test
    void roleChangedToNonStudentSinceReportSkipsEmailButStillCompletes() {
        // S3: between report (STUDENT) and feedback the account was promoted to TA.
        // The completion branch must NOT hand a set-password link to a now-staff
        // account — it issues no token, sends no email, but still completes (the OS
        // account is already unlocked) and audits the anomaly.
        ServerOperation op = approvedRecoveryOp();
        when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
        User ta = new User("Xavier", "Novak", "xnovak01@fit.vut.cz", "hash",
                UserRole.TA, "xnovak01", UserStatus.ACTIVE);
        setField(ta, "id", STUDENT_ID);
        when(userRepository.findByUsername("xnovak01")).thenReturn(Optional.of(ta));

        service.reportExecutionFeedback(OP_ID, true, "unlocked", null);

        assertEquals(ServerOperationStatus.COMPLETED, op.getStatus());
        verify(passwordResetTokenService, never()).issueFor(any());
        verify(sshRecoveryEmailService, never()).sendRecoveryLink(any(), any());
        verify(auditService, times(1)).record(any(), any());
        verify(auditService).record(eq(AGENT_ID),
                argThat(a -> a.contains("RECOVERED") && a.contains("xnovak01")
                    && a.toLowerCase().contains("not a student")));
    }
}
