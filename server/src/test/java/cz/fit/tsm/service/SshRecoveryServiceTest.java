package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.ServerOperationStudentRepository;
import cz.fit.tsm.repository.UserRepository;

/**
 * F18 Task 3: {@link SshRecoveryService#reportLockout} happy path + validation.
 * The agent id is supplied by a mocked {@link SshRecoveryAgent} (Task 4 provides
 * the real one). Idempotency/cooldown are Task 5 — not asserted here.
 */
class SshRecoveryServiceTest {

    private static final UUID AGENT_ID = UUID.randomUUID();
    private static final UUID STUDENT_ID = UUID.randomUUID();

    private ServerOperationRepository serverOperationRepository;
    private ServerOperationStudentRepository serverOperationStudentRepository;
    private UserRepository userRepository;
    private SshRecoveryAgent agent;
    private SshRecoveryService service;

    @BeforeEach
    void setUp() {
        serverOperationRepository = Mockito.mock(ServerOperationRepository.class);
        serverOperationStudentRepository = Mockito.mock(ServerOperationStudentRepository.class);
        userRepository = Mockito.mock(UserRepository.class);
        agent = Mockito.mock(SshRecoveryAgent.class);
        when(agent.id()).thenReturn(AGENT_ID);
        when(serverOperationRepository.save(any(ServerOperation.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        // Default: no prior recovery ops for this student.
        when(serverOperationRepository.findRecoveryOpsForStudent(STUDENT_ID))
                .thenReturn(List.of());
        service = new SshRecoveryService(serverOperationRepository,
                serverOperationStudentRepository, userRepository, agent,
                Duration.ofHours(24));
    }

    private static User student(String login, UserStatus status) {
        User u = new User("Xavier", "Novak", login + "@fit.vut.cz", "hash",
                UserRole.STUDENT, login, status);
        setId(u, STUDENT_ID);
        return u;
    }

    private static void setId(User u, UUID id) {
        try {
            Field f = User.class.getDeclaredField("id");
            f.setAccessible(true);
            f.set(u, id);
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    void reportLockoutCreatesApprovedRecoveryOpStampedByAgent() {
        when(userRepository.findByUsername("xnovak01"))
                .thenReturn(Optional.of(student("xnovak01", UserStatus.ACTIVE)));

        SshRecoveryService.ReportResult result = service.reportLockout("xnovak01");

        assertEquals(SshRecoveryService.ReportResult.CREATED, result);
        verify(serverOperationRepository).save(argThat(op ->
                op.getType() == ServerOperationType.RECOVER_SSH_LOCKOUT
                        && op.getStatus() == ServerOperationStatus.APPROVED
                        && "xnovak01".equals(op.getPayload().get("login"))
                        && AGENT_ID.equals(op.getRequestedBy())
                        && AGENT_ID.equals(op.getApprovedBy())));
        // The student link row is written so later recovery lookups don't parse JSON.
        verify(serverOperationStudentRepository).save(argThat(link ->
                STUDENT_ID.equals(link.getStudentId())));
    }

    @Test
    void suppressesWhenAnUnfinishedRecoveryAlreadyExists() {
        when(userRepository.findByUsername("xnovak01"))
                .thenReturn(Optional.of(student("xnovak01", UserStatus.ACTIVE)));
        when(serverOperationRepository.findRecoveryOpsForStudent(STUDENT_ID))
                .thenReturn(List.of(recoveryOp(ServerOperationStatus.APPROVED, null)));

        SshRecoveryService.ReportResult result = service.reportLockout("xnovak01");

        assertEquals(SshRecoveryService.ReportResult.SUPPRESSED_IN_PROGRESS, result);
        verify(serverOperationRepository, never()).save(any());
        verify(serverOperationStudentRepository, never()).save(any());
    }

    @Test
    void suppressesWhenRecoveryCompletedWithinCooldownWindow() {
        when(userRepository.findByUsername("xnovak01"))
                .thenReturn(Optional.of(student("xnovak01", UserStatus.ACTIVE)));
        // Completed 1 hour ago -> inside the 24h cooldown.
        when(serverOperationRepository.findRecoveryOpsForStudent(STUDENT_ID))
                .thenReturn(List.of(recoveryOp(ServerOperationStatus.COMPLETED,
                        Instant.now().minus(Duration.ofHours(1)))));

        SshRecoveryService.ReportResult result = service.reportLockout("xnovak01");

        assertEquals(SshRecoveryService.ReportResult.SUPPRESSED_COOLDOWN, result);
        verify(serverOperationRepository, never()).save(any());
    }

    @Test
    void createsWhenPriorRecoveryCompletedBeforeCooldownWindow() {
        when(userRepository.findByUsername("xnovak01"))
                .thenReturn(Optional.of(student("xnovak01", UserStatus.ACTIVE)));
        // Completed 25 hours ago -> outside the 24h cooldown; a new recovery is allowed.
        when(serverOperationRepository.findRecoveryOpsForStudent(STUDENT_ID))
                .thenReturn(List.of(recoveryOp(ServerOperationStatus.COMPLETED,
                        Instant.now().minus(Duration.ofHours(25)))));

        SshRecoveryService.ReportResult result = service.reportLockout("xnovak01");

        assertEquals(SshRecoveryService.ReportResult.CREATED, result);
        verify(serverOperationRepository).save(any(ServerOperation.class));
    }

    /** Builds a RECOVER_SSH_LOCKOUT op in a given status with an optional executedAt. */
    private static ServerOperation recoveryOp(ServerOperationStatus status, Instant executedAt) {
        ServerOperation op = new ServerOperation(ServerOperationType.RECOVER_SSH_LOCKOUT,
                java.util.Map.of("login", "xnovak01"), status, AGENT_ID);
        if (executedAt != null) {
            setField(op, "executedAt", executedAt);
        }
        setField(op, "status", status);
        return op;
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
    void rejectsLoginFailingThePattern() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.reportLockout("a;rm -rf /"));
        assertEquals(400, ex.getStatusCode().value());
        verify(userRepository, never()).findByUsername(any());
        verify(serverOperationRepository, never()).save(any());
    }

    @Test
    void rejectsNonStudentUser() {
        User teacher = new User("Teach", "Er", "t@fit.vut.cz", "hash",
                UserRole.TEACHER, "teach01", UserStatus.ACTIVE);
        when(userRepository.findByUsername("teach01")).thenReturn(Optional.of(teacher));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.reportLockout("teach01"));
        assertEquals(400, ex.getStatusCode().value());
        verify(serverOperationRepository, never()).save(any());
    }

    @Test
    void rejectsUnknownLogin() {
        when(userRepository.findByUsername("ghost01")).thenReturn(Optional.empty());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.reportLockout("ghost01"));
        assertEquals(400, ex.getStatusCode().value());
        verify(serverOperationRepository, never()).save(any());
    }
}
