package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import cz.fit.tsm.dto.ServerOperationResponse;
import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.CourseStatus;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationCourse;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.FirewallRulesRepository;
import cz.fit.tsm.repository.ServerOperationCourseRepository;
import cz.fit.tsm.repository.ServerOperationProjectRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.ServerOperationTeamRepository;
import cz.fit.tsm.repository.UserRepository;

class StudentProvisioningFeedbackTest {

	private static final UUID OP_ID = UUID.randomUUID();
	private static final UUID COURSE_ID = UUID.randomUUID();
	private static final UUID TEACHER_ID = UUID.randomUUID();
	private static final UUID ADMIN_ID = UUID.randomUUID();

	private ServerOperationRepository operationRepository;
	private ServerOperationCourseRepository operationCourseRepository;
	private ServerOperationProjectRepository operationProjectRepository;
	private CourseRepository courseRepository;
	private UserRepository userRepository;
	private StudentImportService studentImportService;
	private TeamImportService teamImportService;
	private TeamProvisioningView teamProvisioningView;
	private StudentDeletionView studentDeletionView;
	private FolderProvisioningView folderProvisioningView;
	private SubmissionScanView submissionScanView;
	private EnrollmentRepository enrollmentRepository;
	private ServerOperationTeamRepository operationTeamRepository;
	private FirewallRulesRepository firewallRulesRepository;
	private AuditService auditService;
	private StudentEmailService studentEmailService;
	private CourseArchiveView courseArchiveView;
	private PasswordResetTokenService passwordResetTokenService;
	private SshRecoveryEmailService sshRecoveryEmailService;
	private StudentProvisioningService studentProvisioningService;
	private StudentProvisioningView studentProvisioningView;
	private ServerOperationService service;

	@BeforeEach
	void setUp() {
		operationRepository = mock(ServerOperationRepository.class);
		operationCourseRepository = mock(ServerOperationCourseRepository.class);
		operationProjectRepository = mock(ServerOperationProjectRepository.class);
		courseRepository = mock(CourseRepository.class);
		userRepository = mock(UserRepository.class);
		studentImportService = mock(StudentImportService.class);
		teamImportService = mock(TeamImportService.class);
		teamProvisioningView = mock(TeamProvisioningView.class);
		studentDeletionView = mock(StudentDeletionView.class);
		folderProvisioningView = mock(FolderProvisioningView.class);
		submissionScanView = mock(SubmissionScanView.class);
		enrollmentRepository = mock(EnrollmentRepository.class);
		operationTeamRepository = mock(ServerOperationTeamRepository.class);
		firewallRulesRepository = mock(FirewallRulesRepository.class);
		auditService = mock(AuditService.class);
		studentEmailService = mock(StudentEmailService.class);
		courseArchiveView = mock(CourseArchiveView.class);
		passwordResetTokenService = mock(PasswordResetTokenService.class);
		sshRecoveryEmailService = mock(SshRecoveryEmailService.class);
		studentProvisioningService = mock(StudentProvisioningService.class);
		studentProvisioningView = mock(StudentProvisioningView.class);
		service = new ServerOperationService(operationRepository, operationCourseRepository,
				operationProjectRepository, courseRepository, userRepository, studentImportService,
				teamImportService, teamProvisioningView, studentDeletionView, folderProvisioningView,
				submissionScanView, enrollmentRepository, operationTeamRepository, firewallRulesRepository,
				auditService, studentEmailService, courseArchiveView, passwordResetTokenService,
				sshRecoveryEmailService, studentProvisioningService, studentProvisioningView);
		when(operationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));
	}

	private static void setId(Object target, String field, UUID id) {
		try {
			java.lang.reflect.Field f = target.getClass().getDeclaredField(field);
			f.setAccessible(true);
			f.set(target, id);
		} catch (ReflectiveOperationException e) {
			throw new RuntimeException(e);
		}
	}

	private ServerOperation provisioningOp(ServerOperationStatus status) {
		Map<String, Object> payload = StudentProvisioningPayload.encode(UUID.randomUUID(),
				List.of(new StudentProvisioningPayload.Target(UUID.randomUUID(), "alice")));
		ServerOperation op = new ServerOperation(ServerOperationType.PROVISION_STUDENTS, payload, status, TEACHER_ID);
		setId(op, "id", OP_ID);
		if (status == ServerOperationStatus.APPROVED) {
			op.markApproved(ADMIN_ID);
		}
		return op;
	}

	private Course linkedCourse() {
		Course course = new Course(TEACHER_ID, "Course", "desc", "2025-2026", CourseStatus.SYNCED);
		setId(course, "id", COURSE_ID);
		return course;
	}

	@Test
	void approvalAndRejectionNeverTouchCourseStatusOrWebState() {
		ServerOperation pending = provisioningOp(ServerOperationStatus.PENDING);
		when(operationRepository.findById(OP_ID)).thenReturn(Optional.of(pending));

		service.approve(OP_ID, ADMIN_ID);

		assertEquals(ServerOperationStatus.APPROVED, pending.getStatus());
		assertEquals(ADMIN_ID, pending.getApprovedBy());
		verify(courseRepository, never()).save(any());
		verifyNoInteractions(userRepository, enrollmentRepository, studentImportService, studentEmailService,
				passwordResetTokenService);

		ServerOperation rejected = provisioningOp(ServerOperationStatus.PENDING);
		when(operationRepository.findById(OP_ID)).thenReturn(Optional.of(rejected));
		service.reject(OP_ID, ADMIN_ID);

		assertEquals(ServerOperationStatus.REJECTED, rejected.getStatus());
		verify(courseRepository, never()).save(any());
		verifyNoInteractions(userRepository, enrollmentRepository, studentImportService, studentEmailService);
	}

	@Test
	void deletionOfPendingProvisioningNeverTouchesCourseOrWebState() {
		ServerOperation pending = provisioningOp(ServerOperationStatus.PENDING);
		when(operationRepository.findByIdAndRequestedBy(OP_ID, TEACHER_ID)).thenReturn(Optional.of(pending));

		service.delete(OP_ID, TEACHER_ID);

		verify(operationRepository).delete(pending);
		verify(courseRepository, never()).save(any());
		verify(courseRepository, never()).delete(any());
		verifyNoInteractions(userRepository, enrollmentRepository, studentImportService, studentEmailService);
	}

	@Test
	void provisioningFeedbackDelegatesToOsServiceWithoutEnrollmentCredentialEmailOrCourseMutation() {
		ServerOperation approved = provisioningOp(ServerOperationStatus.APPROVED);
		when(operationRepository.findById(OP_ID)).thenReturn(Optional.of(approved));

		service.reportExecutionFeedback(OP_ID, true, "done", List.of("alice"));

		verify(studentProvisioningService).applyFeedback(OP_ID, true, "done", List.of("alice"));
		verify(courseRepository, never()).save(any());
		verify(courseRepository, never()).findById(any());
		verify(operationRepository, never()).save(any());
		verify(userRepository, never()).save(any());
		verify(enrollmentRepository, never()).save(any());
		verifyNoInteractions(studentImportService, teamImportService, studentEmailService,
				passwordResetTokenService, sshRecoveryEmailService);
	}

	@Test
	void provisioningFeedbackFailureNeverSyncsCourseStatus() {
		Map<String, Object> payload = Map.of("version", 1, "targets", List.of());
		ServerOperation approved = new ServerOperation(ServerOperationType.PROVISION_STUDENTS, payload,
				ServerOperationStatus.APPROVED, TEACHER_ID);
		setId(approved, "id", OP_ID);
		when(operationRepository.findById(OP_ID)).thenReturn(Optional.of(approved));

		service.reportExecutionFeedback(OP_ID, false, "failed", List.of());

		verify(studentProvisioningService).applyFeedback(OP_ID, false, "failed", List.of());
		verify(courseRepository, never()).save(any());
		verify(operationRepository, never()).save(any());
	}

	@Test
	void serializationAddsLiveProvisioningBlockAndLeavesStoredPayloadImmutable() {
		ServerOperation op = provisioningOp(ServerOperationStatus.PENDING);
		Map<String, Object> originalPayload = Map.copyOf(op.getPayload());
		Course course = linkedCourse();
		Map<String, Object> block = Map.of("name", "Course", "academic_year", "2025-2026",
				"students", List.of(Map.of("login", "alice")), "no_work", false);

		when(operationRepository.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(op));
		when(operationCourseRepository.findAllByOperationIdIn(anyCollection()))
				.thenReturn(List.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(userRepository.findAllById(anyCollection())).thenReturn(List.of());
		when(courseRepository.findAllById(anyCollection())).thenReturn(List.of(course));
		when(studentProvisioningView.build(eq(COURSE_ID), any())).thenReturn(block);

		List<ServerOperationResponse> responses = service.listAll();

		assertEquals(1, responses.size());
		ServerOperationResponse response = responses.getFirst();
		assertEquals(ServerOperationType.PROVISION_STUDENTS, response.type());
		assertEquals(block, response.payload().get("provisioning"));
		assertEquals("Course", response.target());
		assertFalse(op.getPayload().containsKey("provisioning"));
		assertEquals(originalPayload, op.getPayload());
	}

	@Test
	void malformedProvisioningOperationDoesNotBreakListingOtherOperations() {
		ServerOperation malformed = new ServerOperation(ServerOperationType.PROVISION_STUDENTS,
				Map.of("version", 999), ServerOperationStatus.PENDING, TEACHER_ID);
		setId(malformed, "id", OP_ID);
		ServerOperation other = new ServerOperation(ServerOperationType.CREATE_COURSE,
				Map.of("name", "Other"), ServerOperationStatus.PENDING, TEACHER_ID);
		UUID otherId = UUID.randomUUID();
		setId(other, "id", otherId);

		when(operationRepository.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(malformed, other));
		when(operationCourseRepository.findAllByOperationIdIn(anyCollection()))
				.thenReturn(List.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(userRepository.findAllById(anyCollection())).thenReturn(List.of());
		when(courseRepository.findAllById(anyCollection())).thenReturn(List.of());
		Map<String, Object> blocked = Map.of("name", "Course", "academic_year", "2025-2026",
				"students", List.of(), "no_work", false, "blocked_reason", "invalid_target_configuration");
		when(studentProvisioningView.build(eq(COURSE_ID), any())).thenReturn(blocked);

		List<ServerOperationResponse> responses = service.listAll();

		assertEquals(2, responses.size());
		assertEquals(blocked, responses.get(0).payload().get("provisioning"));
		assertEquals(ServerOperationType.CREATE_COURSE, responses.get(1).type());
		assertTrue(responses.get(0).payload().containsKey("provisioning"));
		ArgumentCaptor<Map<String, Object>> payloadCaptor = ArgumentCaptor.forClass(Map.class);
		verify(studentProvisioningView).build(eq(COURSE_ID), payloadCaptor.capture());
		assertEquals(Map.of("version", 999), payloadCaptor.getValue());
	}
}
