package cz.fit.tsm.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import cz.fit.tsm.model.FirewallRules;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationTeam;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.FirewallRulesRepository;
import cz.fit.tsm.repository.ProjectRepository;
import cz.fit.tsm.repository.ServerOperationCourseRepository;
import cz.fit.tsm.repository.ServerOperationProjectRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.ServerOperationTeamRepository;
import cz.fit.tsm.repository.UserRepository;

class FirewallFeedbackTest {

	private static final UUID OP_ID = UUID.randomUUID();
	private static final UUID TEAM_ID = UUID.randomUUID();

	private ServerOperationRepository serverOperationRepository;
	private ServerOperationTeamRepository serverOperationTeamRepository;
	private FirewallRulesRepository firewallRulesRepository;
	private ServerOperationService service;

	@BeforeEach
	void setUp() {
		serverOperationRepository = Mockito.mock(ServerOperationRepository.class);
		serverOperationTeamRepository = Mockito.mock(ServerOperationTeamRepository.class);
		firewallRulesRepository = Mockito.mock(FirewallRulesRepository.class);

		service = new ServerOperationService(
				serverOperationRepository,
				Mockito.mock(ServerOperationCourseRepository.class),
				Mockito.mock(ServerOperationProjectRepository.class),
				Mockito.mock(CourseRepository.class),
				Mockito.mock(UserRepository.class),
				Mockito.mock(StudentImportService.class),
				Mockito.mock(TeamImportService.class),
				Mockito.mock(TeamProvisioningView.class),
				Mockito.mock(StudentDeletionView.class),
				Mockito.mock(FolderProvisioningView.class),
				Mockito.mock(SubmissionScanView.class),
				Mockito.mock(EnrollmentRepository.class),
				serverOperationTeamRepository,
				firewallRulesRepository,
				Mockito.mock(AuditService.class),
				Mockito.mock(StudentEmailService.class),
				Mockito.mock(CourseArchiveView.class),
				Mockito.mock(PasswordResetTokenService.class),
				Mockito.mock(SshRecoveryEmailService.class),
				Mockito.mock(StudentProvisioningService.class),
				Mockito.mock(StudentProvisioningView.class));
	}

	private ServerOperation approvedFirewallOp(Instant createdAt) {
		ServerOperation op = new ServerOperation(
				ServerOperationType.WRITE_FIREWALL_RULES,
				Map.of(),
				ServerOperationStatus.APPROVED,
				UUID.randomUUID());
		setField(op, "id", OP_ID);
		setField(op, "createdAt", createdAt);
		return op;
	}

	private FirewallRules firewallRow(String status, Instant updatedAt) {
		FirewallRules row = new FirewallRules(TEAM_ID, "ip", "ha");
		row.setLastWriteStatus(status);
		setField(row, "updatedAt", updatedAt);
		return row;
	}

	private void wireLinkAndRow(ServerOperation op, FirewallRules row) {
		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationRepository.save(op)).thenReturn(op);
		when(serverOperationTeamRepository.findByOperationId(OP_ID))
				.thenReturn(Optional.of(new ServerOperationTeam(OP_ID, TEAM_ID)));
		when(firewallRulesRepository.findByTeamId(TEAM_ID)).thenReturn(Optional.of(row));
	}

	@Test
	void feedback_success_setsWritten() {
		Instant opCreated = Instant.now();
		ServerOperation op = approvedFirewallOp(opCreated);
		FirewallRules row = firewallRow("PENDING", opCreated); // not newer than op
		wireLinkAndRow(op, row);

		service.reportExecutionFeedback(OP_ID, true, "ok", null);

		assertThat(row.getLastWriteStatus()).isEqualTo("WRITTEN");
	}

	@Test
	void feedback_failure_setsFailed() {
		Instant opCreated = Instant.now();
		ServerOperation op = approvedFirewallOp(opCreated);
		FirewallRules row = firewallRow("PENDING", opCreated);
		wireLinkAndRow(op, row);

		service.reportExecutionFeedback(OP_ID, false, "disk full", null);

		assertThat(row.getLastWriteStatus()).isEqualTo("FAILED");
	}

	@Test
	void feedback_staleOp_doesNotStomp() {
		Instant opCreated = Instant.parse("2026-01-01T00:00:00Z");
		Instant rowUpdated = Instant.parse("2026-02-01T00:00:00Z"); // a later save superseded this op
		ServerOperation op = approvedFirewallOp(opCreated);
		FirewallRules row = firewallRow("PENDING", rowUpdated);
		wireLinkAndRow(op, row);

		service.reportExecutionFeedback(OP_ID, true, "ok", null);

		// A newer save already superseded this op — its late feedback must not stomp.
		assertThat(row.getLastWriteStatus()).isEqualTo("PENDING");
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
}
