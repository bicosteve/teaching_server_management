package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.dto.ImportOutcome;
import cz.fit.tsm.dto.IssuedCredential;
import cz.fit.tsm.dto.StudentImportResultResponse;
import cz.fit.tsm.dto.StudentImportRowOutcome;
import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.Enrollment;
import cz.fit.tsm.model.EnrollmentStatus;
import cz.fit.tsm.model.CourseStatus;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationCourse;
import cz.fit.tsm.model.ServerOperationProject;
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
import cz.fit.tsm.service.csv.ParsedStudentCsv;
import cz.fit.tsm.service.csv.ParsedStudentRow;
import cz.fit.tsm.service.csv.ParsedTeamCsv;
import cz.fit.tsm.service.csv.ParsedTeamRow;

/**
 * Tests for execution feedback on {@link ServerOperationService}.
 * Task 3: provisionedLogins parameter is threaded through but ignored for non-import ops.
 * Task 4: import-specific feedback tests — users created only for client-provisioned logins.
 */
class ServerOperationFeedbackTest {

	private static final UUID OP_ID = UUID.randomUUID();
	private static final UUID COURSE_ID = UUID.randomUUID();
	private static final UUID ADMIN_ID = UUID.randomUUID();

	private ServerOperationRepository serverOperationRepository;
	private ServerOperationCourseRepository serverOperationCourseRepository;
	private ServerOperationProjectRepository serverOperationProjectRepository;
	private CourseRepository courseRepository;
	private UserRepository userRepository;
	private StudentImportService studentImportService;
	private TeamImportService teamImportService;
	private TeamProvisioningView teamProvisioningView;
	private StudentDeletionView studentDeletionView;
	private FolderProvisioningView folderProvisioningView;
	private SubmissionScanView submissionScanView;
	private EnrollmentRepository enrollmentRepository;
	private StudentEmailService studentEmailService;
	private ServerOperationService service;

	@BeforeEach
	void setUp() {
		serverOperationRepository = Mockito.mock(ServerOperationRepository.class);
		serverOperationCourseRepository = Mockito.mock(ServerOperationCourseRepository.class);
		serverOperationProjectRepository = Mockito.mock(ServerOperationProjectRepository.class);
		courseRepository = Mockito.mock(CourseRepository.class);
		userRepository = Mockito.mock(UserRepository.class);
		studentImportService = Mockito.mock(StudentImportService.class);
		teamImportService = Mockito.mock(TeamImportService.class);
		teamProvisioningView = Mockito.mock(TeamProvisioningView.class);
		studentDeletionView = Mockito.mock(StudentDeletionView.class);
		folderProvisioningView = Mockito.mock(FolderProvisioningView.class);
		submissionScanView = Mockito.mock(SubmissionScanView.class);
		enrollmentRepository = Mockito.mock(EnrollmentRepository.class);
		studentEmailService = Mockito.mock(StudentEmailService.class);

		service = new ServerOperationService(
			serverOperationRepository,
			serverOperationCourseRepository,
			serverOperationProjectRepository,
			courseRepository,
			userRepository,
			studentImportService,
			teamImportService,
			teamProvisioningView,
			studentDeletionView,
			folderProvisioningView,
			submissionScanView,
			enrollmentRepository,
			null,
			null,
			Mockito.mock(AuditService.class),
			studentEmailService,
				Mockito.mock(CourseArchiveView.class),
				Mockito.mock(PasswordResetTokenService.class),
				Mockito.mock(SshRecoveryEmailService.class),
				Mockito.mock(StudentProvisioningService.class),
				Mockito.mock(StudentProvisioningView.class));
	}

	private ServerOperation approvedCreateCourseOp() {
		ServerOperation op = new ServerOperation(
			ServerOperationType.CREATE_COURSE,
			Map.of(),
			ServerOperationStatus.APPROVED,
			UUID.randomUUID());
		setIdViaReflection(op, OP_ID);
		return op;
	}

	private static void setIdViaReflection(Object target, UUID id) {
		try {
			java.lang.reflect.Field f = target.getClass().getDeclaredField("id");
			f.setAccessible(true);
			f.set(target, id);
		} catch (ReflectiveOperationException e) {
			throw new RuntimeException(e);
		}
	}

	@Test
	void feedback_nonImport_ignoresProvisionedLogins() {
		// Given: an approved CREATE_COURSE operation with a linked course
		ServerOperation op = approvedCreateCourseOp();
		Course course = new Course(UUID.randomUUID(), "Test Course", "Desc", "2024", CourseStatus.APPROVED);
		setIdViaReflection(course, COURSE_ID);

		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationCourseRepository.findByOperationId(OP_ID))
			.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));
		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(courseRepository.save(any(Course.class))).thenAnswer(inv -> inv.getArgument(0));
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));

		// When: feedback with provisionedLogins (should be ignored for non-import)
		service.reportExecutionFeedback(OP_ID, true, "ok", List.of("ignored"));

		// Then: operation is COMPLETED and course is marked synced
		assertEquals(ServerOperationStatus.COMPLETED, op.getStatus());
		assertEquals("ok", op.getExecutionResult());
		assertEquals(CourseStatus.SYNCED, course.getStatus());
		verify(courseRepository).save(course);
	}

	// ─── Task 4: Import-specific feedback tests ───

	/**
	 * Full requested confirmation triggers the importer exactly once with the
	 * expected login set; a clean result stays COMPLETED with compatible line-format
	 * credentials.
	 */
	@Test
	void feedbackSuccess_fullConfirmationExecutesOnceAndStoresCompatibleCredentials() {
		ParsedStudentCsv parsed = new ParsedStudentCsv(List.of(
			new ParsedStudentRow(1, "Alice", "A", "A001", "a@x.com", "a", "2024"),
			new ParsedStudentRow(2, "Bob", "B", "A002", "b@x.com", "b", "2024")),
			List.of());
		Map<String, Object> payload = StudentImportPayload.encode(parsed);

		ServerOperation op = new ServerOperation(
			ServerOperationType.IMPORT_STUDENTS, payload,
			ServerOperationStatus.APPROVED, UUID.randomUUID());
		setIdViaReflection(op, OP_ID);

		Course course = new Course(UUID.randomUUID(), "Course", "D", "2024", CourseStatus.APPROVED);
		setIdViaReflection(course, COURSE_ID);

		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationRepository.lockStatusById(OP_ID)).thenReturn(Optional.of("APPROVED"));
		when(serverOperationCourseRepository.findByOperationId(OP_ID))
			.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));

		IssuedCredential credA = new IssuedCredential("a", "http://localhost/set?a");
		IssuedCredential credB = new IssuedCredential("b", "http://localhost/set?b");
		StudentImportService.ImportExecutionResult importResult =
			new StudentImportService.ImportExecutionResult(
				new StudentImportResultResponse(2, 0, 0, 0, 0, List.of(
					new StudentImportRowOutcome(1, ImportOutcome.CREATED, "ok", "a"),
					new StudentImportRowOutcome(2, ImportOutcome.CREATED, "ok", "b")), null),
				List.of(credA, credB));
		when(studentImportService.executeApproved(eq(COURSE_ID), eq(op), any()))
			.thenReturn(importResult);

		service.reportExecutionFeedback(OP_ID, true, "ok", List.of("a", "b"));

		verify(studentImportService, times(1)).executeApproved(eq(COURSE_ID), eq(op),
			argThat((Collection<String> c) -> c != null && c.size() == 2
					&& c.contains("a") && c.contains("b")));
		assertEquals(ServerOperationStatus.COMPLETED, op.getStatus());
		List<IssuedCredential> decoded = IssuedCredentialCodec.decode(op.getExecutionResult());
		assertEquals(2, decoded.size());
		verify(studentEmailService).sendCredentialEmailsAfterCommit(OP_ID, List.of(credA, credB));
		verify(studentEmailService, never()).sendCredentialEmails(any(), any());
	}


	/**
	 * A per-row ERROR after full OS confirmation must FAIL the legacy operation,
	 * not report it fully completed, and must not fail the course.
	 */
	@Test
	void feedbackSuccess_webRowErrorMarksLegacyOperationFailed() {
		ParsedStudentCsv parsed = new ParsedStudentCsv(List.of(
			new ParsedStudentRow(1, "Alice", "A", "A001", "a@x.com", "a", "2024"),
			new ParsedStudentRow(2, "Bob", "B", "A002", "b@x.com", "b", "2024")),
			List.of());
		Map<String, Object> payload = StudentImportPayload.encode(parsed);

		ServerOperation op = new ServerOperation(
			ServerOperationType.IMPORT_STUDENTS, payload,
			ServerOperationStatus.APPROVED, UUID.randomUUID());
		setIdViaReflection(op, OP_ID);

		Course course = new Course(UUID.randomUUID(), "Course", "D", "2024", CourseStatus.APPROVED);
		setIdViaReflection(course, COURSE_ID);

		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationRepository.lockStatusById(OP_ID)).thenReturn(Optional.of("APPROVED"));
		when(serverOperationCourseRepository.findByOperationId(OP_ID))
			.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));

		StudentImportService.ImportExecutionResult importResult =
			new StudentImportService.ImportExecutionResult(
				new StudentImportResultResponse(1, 0, 0, 0, 1, List.of(
					new StudentImportRowOutcome(1, ImportOutcome.ERROR, "some.error", "a"),
					new StudentImportRowOutcome(2, ImportOutcome.CREATED, "ok", "b")), null),
				List.of(new IssuedCredential("b", "http://localhost/set?b")));
		when(studentImportService.executeApproved(any(), any(), any())).thenReturn(importResult);

		service.reportExecutionFeedback(OP_ID, true, "ok", List.of("a", "b"));

		assertEquals(ServerOperationStatus.FAILED, op.getStatus());
		assertNotNull(op.getExecutionResult());
		assertEquals(List.of(new IssuedCredential("b", "http://localhost/set?b")),
				StudentImportExecutionResultCodec.credentials(op.getExecutionResult()));
		verify(studentEmailService).sendCredentialEmailsAfterCommit(OP_ID, importResult.credentials());
		verify(studentEmailService, never()).sendCredentialEmails(any(), any());
		verify(courseRepository, never()).save(any(Course.class));
		assertEquals(CourseStatus.APPROVED, course.getStatus());
	}


	/**
	 * Null confirmation means incomplete feedback: fail closed without importing
	 * any partial or full CSV roster reconciliation.
	 */
	@Test
	void feedbackSuccess_nullProvisionedLogins_marksFailedWithoutImport() {
		ServerOperation op = approvedImportOp();
		stubLinkedCourse(op);

		service.reportExecutionFeedback(OP_ID, true, "ok", null);

		assertEquals(ServerOperationStatus.FAILED, op.getStatus());
		verify(studentImportService, never()).executeApproved(any(), any(), any());
		assertTrue(op.getExecutionResult().contains("Recovery required"));
		verify(courseRepository, never()).save(any(Course.class));
	}

	@Test
	void feedbackSuccess_partialConfirmation_marksFailedPreservesSuccessAndDoesNotImport() {
		assertIncompleteMarksFailed(true, List.of("a"), "a", "b");
	}

	@Test
	void feedbackSuccess_emptyConfirmation_marksFailedWithoutImport() {
		assertIncompleteMarksFailed(true, List.of(), null, "b");
	}

	@Test
	void feedbackSuccess_extraForeignConfirmation_marksFailedWithoutLeakingExtraOrImporting() {
		ServerOperation op = assertIncompleteMarksFailed(true, List.of("a", "b", "foreign"), "a", "b");
		assertFalse(op.getExecutionResult().contains("foreign"));
	}

	@Test
	void feedbackSuccess_duplicateConfirmation_marksFailedWithoutImport() {
		assertIncompleteMarksFailed(true, List.of("a", "a", "b"), "a", "b");
	}

	@Test
	void feedbackFailure_explicitFalse_marksFailedPreservesSuppliedSuccessesAndDoesNotImport() {
		ServerOperation op = assertIncompleteMarksFailed(false, List.of("a", "b"), "a", "b");
		assertTrue(op.getExecutionResult().contains("Recovery required"));
	}


	/**
	 * Failure feedback must NOT trigger any import — no users, no executeApproved
	 * call, explicit recovery text, and the linked course is untouched.
	 */
	@Test
	void feedbackFailure_marksFailed_noUsers() {
		ServerOperation op = new ServerOperation(
			ServerOperationType.IMPORT_STUDENTS, Map.of(),
			ServerOperationStatus.APPROVED, UUID.randomUUID());
		setIdViaReflection(op, OP_ID);
		stubLinkedCourse(op);

		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));

		service.reportExecutionFeedback(OP_ID, false, "useradd failed", null);

		assertEquals(ServerOperationStatus.FAILED, op.getStatus());
		assertTrue(op.getExecutionResult().contains("Recovery required"));
		verify(studentImportService, never()).executeApproved(any(), any(), any());
		verify(courseRepository, never()).save(any(Course.class));
		verify(studentEmailService, never()).sendCredentialEmails(any(), any());
		verify(studentEmailService, never()).sendCredentialEmailsAfterCommit(any(), any());
	}


	@Test
	void feedbackOnNonApprovedImport_rejected() {
		ServerOperation op = new ServerOperation(
			ServerOperationType.IMPORT_STUDENTS, Map.of(),
			ServerOperationStatus.PENDING, UUID.randomUUID());
		setIdViaReflection(op, OP_ID);

		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationRepository.lockStatusById(OP_ID)).thenReturn(Optional.of("PENDING"));

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
			() -> service.reportExecutionFeedback(OP_ID, true, "ok", List.of("a")));

		assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
		verify(studentImportService, never()).executeApproved(any(), any(), any());
		verify(serverOperationCourseRepository, never()).findByOperationId(any());
	}


	@Test
	void feedbackTerminalLockedOperationIsRejectedWithoutSecondImportOrEmail() {
		ServerOperation op = approvedImportOp();
		stubLinkedCourse(op);
		when(serverOperationRepository.lockStatusById(OP_ID)).thenReturn(Optional.of("COMPLETED"));

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
			() -> service.reportExecutionFeedback(OP_ID, true, "ok", List.of("a", "b")));

		assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
		assertEquals(ServerOperationStatus.APPROVED, op.getStatus(), "stale entity must not overwrite terminal row");
		verify(studentImportService, never()).executeApproved(any(), any(), any());
		verify(studentEmailService, never()).sendCredentialEmailsAfterCommit(any(), any());
		verify(studentEmailService, never()).sendCredentialEmails(any(), any());
		verify(serverOperationRepository, never()).save(any(ServerOperation.class));
	}

	@Test
	void repeatedTerminalFeedbackSchedulesNoSecondEmailOrStatusOverwrite() {
		ServerOperation op = approvedImportOp();
		stubLinkedCourse(op);
		IssuedCredential cred = new IssuedCredential("a", "http://localhost/set?a");
		StudentImportService.ImportExecutionResult result = new StudentImportService.ImportExecutionResult(
			new StudentImportResultResponse(2, 0, 0, 0, 0, List.of(
				new StudentImportRowOutcome(1, ImportOutcome.CREATED, "ok", "a"),
				new StudentImportRowOutcome(2, ImportOutcome.CREATED, "ok", "b")), null),
			List.of(cred));
		when(studentImportService.executeApproved(eq(COURSE_ID), eq(op), any())).thenReturn(result);
		when(serverOperationRepository.lockStatusById(OP_ID))
			.thenReturn(Optional.of("APPROVED"), Optional.of("COMPLETED"));

		service.reportExecutionFeedback(OP_ID, true, "ok", List.of("a", "b"));
		ResponseStatusException second = assertThrows(ResponseStatusException.class,
				() -> service.reportExecutionFeedback(OP_ID, true, "ok", List.of("a", "b")));

		assertEquals(HttpStatus.CONFLICT, second.getStatusCode());
		assertEquals(ServerOperationStatus.COMPLETED, op.getStatus());
		verify(studentImportService, times(1)).executeApproved(any(), any(), any());
		verify(studentEmailService, times(1)).sendCredentialEmailsAfterCommit(OP_ID, List.of(cred));
		verify(serverOperationRepository, times(1)).save(op);
	}

	@Test
	void feedbackLocksLegacyOperationBeforeValidationAndImport() {
		ServerOperation op = approvedImportOp();
		stubLinkedCourse(op);
		StudentImportService.ImportExecutionResult result = new StudentImportService.ImportExecutionResult(
			new StudentImportResultResponse(2, 0, 0, 0, 0, List.of(
				new StudentImportRowOutcome(1, ImportOutcome.CREATED, "ok", "a"),
				new StudentImportRowOutcome(2, ImportOutcome.CREATED, "ok", "b")), null),
			List.of());
		when(studentImportService.executeApproved(eq(COURSE_ID), eq(op), any())).thenReturn(result);

		service.reportExecutionFeedback(OP_ID, true, "ok", List.of("a", "b"));

		org.mockito.InOrder ordered = Mockito.inOrder(serverOperationRepository, studentImportService);
		ordered.verify(serverOperationRepository).lockStatusById(OP_ID);
		ordered.verify(studentImportService).executeApproved(eq(COURSE_ID), eq(op), any());
	}

	@Test
	void feedbackSuccess_emptyConfiguredPayload_marksFailedWithoutImport() {
		ServerOperation op = new ServerOperation(
			ServerOperationType.IMPORT_STUDENTS,
			StudentImportPayload.encode(new ParsedStudentCsv(List.of(), List.of())),
			ServerOperationStatus.APPROVED, UUID.randomUUID());
		setIdViaReflection(op, OP_ID);
		stubLinkedCourse(op);

		service.reportExecutionFeedback(OP_ID, true, "ok", List.of());

		assertEquals(ServerOperationStatus.FAILED, op.getStatus());
		assertTrue(op.getExecutionResult().contains("Recovery required"));
		verify(studentImportService, never()).executeApproved(any(), any(), any());
		verify(courseRepository, never()).save(any(Course.class));
	}

	/**
	 * (e) Regression guard: the 3-arg executeApproved overload must be
	 * @Transactional(propagation = REQUIRES_NEW) so that an import failure
	 * during feedback does not mark the feedback transaction rollback-only.
	 */
	@Test
	void executeApproved_isRequiresNew() throws Exception {
		java.lang.reflect.Method method = StudentImportService.class.getDeclaredMethod(
			"executeApproved", UUID.class, ServerOperation.class, Collection.class);
		Transactional tx = method.getAnnotation(Transactional.class);
		if (tx == null) {
			throw new AssertionError("executeApproved(UUID,ServerOperation,Collection) is missing @Transactional");
		}
		assertEquals(Propagation.REQUIRES_NEW, tx.propagation(),
			"executeApproved(UUID,ServerOperation,Collection) must use REQUIRES_NEW propagation");
	}

	/**
	 * PROVISION_FOLDERS success marks the op COMPLETED and records the result,
	 * but performs NO DB mutation — the folders are a client side-effect. In
	 * particular the linked course must NOT be flipped to SYNCED.
	 */
	@Test
	void provisionFolders_success_marksCompleted_noCourseMutation() {
		ServerOperation op = new ServerOperation(
				ServerOperationType.PROVISION_FOLDERS, Map.of(),
				ServerOperationStatus.APPROVED, UUID.randomUUID());
		setIdViaReflection(op, OP_ID);

		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));

		service.reportExecutionFeedback(OP_ID, true, "3 folder(s) created", List.of("ann"));

		assertEquals(ServerOperationStatus.COMPLETED, op.getStatus());
		assertEquals("3 folder(s) created", op.getExecutionResult());
		// No course sync: folder provisioning never touches course state.
		verify(courseRepository, never()).save(any(Course.class));
	}

	/**
	 * PROVISION_FOLDERS failure marks the op FAILED and records the result,
	 * with no course mutation.
	 */
	@Test
	void provisionFolders_failure_marksFailed_noCourseMutation() {
		ServerOperation op = new ServerOperation(
				ServerOperationType.PROVISION_FOLDERS, Map.of(),
				ServerOperationStatus.APPROVED, UUID.randomUUID());
		setIdViaReflection(op, OP_ID);

		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));

		service.reportExecutionFeedback(OP_ID, false, "sudo failed", List.of());

		assertEquals(ServerOperationStatus.FAILED, op.getStatus());
		verify(courseRepository, never()).save(any(Course.class));
	}

	/**
	 * Approving a PROVISION_FOLDERS op must NOT touch the linked course's
	 * status. Unlike IMPORT_TEAMS (which links a project, so the course sync
	 * is a no-op), PROVISION_FOLDERS links the course DIRECTLY — so the
	 * generic approve-path syncLinkedCourseStatus(APPROVED) would otherwise
	 * knock a live SYNCED course down to APPROVED and strand it there (the
	 * feedback branch deliberately never re-syncs). Folder provisioning never
	 * owns course status.
	 */
	@Test
	void provisionFolders_approve_leavesLinkedCourseSynced() {
		ServerOperation op = new ServerOperation(
				ServerOperationType.PROVISION_FOLDERS, Map.of(),
				ServerOperationStatus.PENDING, UUID.randomUUID());
		setIdViaReflection(op, OP_ID);

		Course course = new Course(UUID.randomUUID(), "PA1", null, "2026/2027", CourseStatus.SYNCED);
		setIdViaReflection(course, COURSE_ID);

		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));
		when(serverOperationCourseRepository.findByOperationId(OP_ID))
				.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));

		service.approve(OP_ID, ADMIN_ID);

		assertEquals(ServerOperationStatus.APPROVED, op.getStatus());
		// Course must remain SYNCED: folder provisioning never owns course status.
		assertEquals(CourseStatus.SYNCED, course.getStatus());
		verify(courseRepository, never()).save(any(Course.class));
	}

	/**
	 * Symmetric to approve: rejecting a PROVISION_FOLDERS op must also leave
	 * the directly-linked course untouched (no REJECTED flip).
	 */
	@Test
	void provisionFolders_reject_leavesLinkedCourseSynced() {
		ServerOperation op = new ServerOperation(
				ServerOperationType.PROVISION_FOLDERS, Map.of(),
				ServerOperationStatus.PENDING, UUID.randomUUID());
		setIdViaReflection(op, OP_ID);

		Course course = new Course(UUID.randomUUID(), "PA1", null, "2026/2027", CourseStatus.SYNCED);
		setIdViaReflection(course, COURSE_ID);

		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));
		when(serverOperationCourseRepository.findByOperationId(OP_ID))
				.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));

		service.reject(OP_ID, ADMIN_ID);

		assertEquals(ServerOperationStatus.REJECTED, op.getStatus());
		assertEquals(CourseStatus.SYNCED, course.getStatus());
		verify(courseRepository, never()).save(any(Course.class));
	}

	// ---- F12 archive/unarchive completion hook + feedback-time read-only guard ----

	private ServerOperation approvedOp(ServerOperationType type) {
		ServerOperation op = new ServerOperation(type, Map.of(), ServerOperationStatus.APPROVED, UUID.randomUUID());
		setIdViaReflection(op, OP_ID);
		return op;
	}

	/** ARCHIVE_COURSE success stamps archived_at on the linked course. */
	@Test
	void archiveCourse_success_stampsArchivedAt() {
		ServerOperation op = approvedOp(ServerOperationType.ARCHIVE_COURSE);
		Course course = new Course(UUID.randomUUID(), "PA1", null, "2026/2027", CourseStatus.SYNCED);
		setIdViaReflection(course, COURSE_ID);

		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));
		when(serverOperationCourseRepository.findByOperationId(OP_ID))
				.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));

		service.reportExecutionFeedback(OP_ID, true, "2 account(s) locked", List.of("xnovak01", "xsvo02"));

		assertEquals(ServerOperationStatus.COMPLETED, op.getStatus());
		assertEquals(true, course.isArchived());
		verify(courseRepository).save(course);
	}

	/** F17: ARCHIVE_COURSE success flips this course's ACTIVE enrollments to COMPLETED. */
	@Test
	void archiveCourse_success_completesActiveEnrollments() {
		ServerOperation op = approvedOp(ServerOperationType.ARCHIVE_COURSE);
		Course course = new Course(UUID.randomUUID(), "PA1", null, "2026/2027", CourseStatus.SYNCED);
		setIdViaReflection(course, COURSE_ID);

		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));
		when(serverOperationCourseRepository.findByOperationId(OP_ID))
				.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));

		Enrollment a = new Enrollment(COURSE_ID, UUID.randomUUID());
		Enrollment b = new Enrollment(COURSE_ID, UUID.randomUUID());
		when(enrollmentRepository.findByCourseIdAndStatus(COURSE_ID, EnrollmentStatus.ACTIVE))
				.thenReturn(List.of(a, b));

		service.reportExecutionFeedback(OP_ID, true, "2 account(s) locked", List.of("xnovak01", "xsvo02"));

		assertEquals(ServerOperationStatus.COMPLETED, op.getStatus());
		assertEquals(true, course.isArchived());
		// Both ACTIVE enrollments are now COMPLETED and saved (rows kept).
		assertEquals(EnrollmentStatus.COMPLETED, a.getStatus());
		assertEquals(EnrollmentStatus.COMPLETED, b.getStatus());
		verify(enrollmentRepository).save(a);
		verify(enrollmentRepository).save(b);
	}

	/** ARCHIVE_COURSE failure leaves archived_at null (course stays in the active list). */
	@Test
	void archiveCourse_failure_leavesArchivedAtNull() {
		ServerOperation op = approvedOp(ServerOperationType.ARCHIVE_COURSE);
		Course course = new Course(UUID.randomUUID(), "PA1", null, "2026/2027", CourseStatus.SYNCED);
		setIdViaReflection(course, COURSE_ID);

		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));
		when(serverOperationCourseRepository.findByOperationId(OP_ID))
				.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));

		service.reportExecutionFeedback(OP_ID, false, "usermod failed", List.of());

		assertEquals(ServerOperationStatus.FAILED, op.getStatus());
		assertEquals(false, course.isArchived());
		verify(courseRepository, never()).save(any(Course.class));
	}

	/**
	 * A failing client run of the read-only SCAN_SUBMISSIONS must not push the linked course to
	 * FAILED: the scan links the course directly but never owns its status. Regression for the
	 * generic failure branch, which used to flip every directly-linked course.
	 */
	@Test
	void scanSubmissions_failure_marksFailed_courseStatusUntouched() {
		ServerOperation op = approvedOp(ServerOperationType.SCAN_SUBMISSIONS);
		Course course = new Course(UUID.randomUUID(), "PA1", null, "2026/2027", CourseStatus.SYNCED);
		setIdViaReflection(course, COURSE_ID);

		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));
		when(serverOperationCourseRepository.findByOperationId(OP_ID))
				.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));

		service.reportExecutionFeedback(OP_ID, false, "scan could not read the folders", List.of());

		assertEquals(ServerOperationStatus.FAILED, op.getStatus());
		assertEquals(CourseStatus.SYNCED, course.getStatus());
		verify(courseRepository, never()).save(any(Course.class));
	}

	/** UNARCHIVE_COURSE success clears archived_at on the linked course. */
	@Test
	void unarchiveCourse_success_clearsArchivedAt() {
		ServerOperation op = approvedOp(ServerOperationType.UNARCHIVE_COURSE);
		Course course = new Course(UUID.randomUUID(), "PA1", null, "2026/2027", CourseStatus.SYNCED);
		setIdViaReflection(course, COURSE_ID);
		course.archive(java.time.Instant.now());

		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));
		when(serverOperationCourseRepository.findByOperationId(OP_ID))
				.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));

		service.reportExecutionFeedback(OP_ID, true, "2 account(s) unlocked", List.of("xnovak01", "xsvo02"));

		assertEquals(ServerOperationStatus.COMPLETED, op.getStatus());
		assertEquals(false, course.isArchived());
		verify(courseRepository).save(course);
	}

	/**
	 * F17: UNARCHIVE_COURSE success reactivates the enrollments that archiving
	 * COMPLETED, and leaves WITHDRAWN enrollments (deliberate removals) untouched.
	 */
	@Test
	void unarchiveCourse_success_reactivatesCompletedLeavesWithdrawn() {
		ServerOperation op = approvedOp(ServerOperationType.UNARCHIVE_COURSE);
		Course course = new Course(UUID.randomUUID(), "PA1", null, "2026/2027", CourseStatus.SYNCED);
		setIdViaReflection(course, COURSE_ID);
		course.archive(java.time.Instant.now());

		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));
		when(serverOperationCourseRepository.findByOperationId(OP_ID))
				.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));

		// Two COMPLETED-by-archive enrollments; the unarchive must reactivate them.
		Enrollment c1 = new Enrollment(COURSE_ID, UUID.randomUUID());
		c1.complete(java.time.Instant.now());
		Enrollment c2 = new Enrollment(COURSE_ID, UUID.randomUUID());
		c2.complete(java.time.Instant.now());
		when(enrollmentRepository.findByCourseIdAndStatus(COURSE_ID, EnrollmentStatus.COMPLETED))
				.thenReturn(List.of(c1, c2));

		service.reportExecutionFeedback(OP_ID, true, "2 account(s) unlocked", List.of("xnovak01", "xsvo02"));

		assertEquals(ServerOperationStatus.COMPLETED, op.getStatus());
		assertEquals(false, course.isArchived());
		assertEquals(EnrollmentStatus.ACTIVE, c1.getStatus());
		assertEquals(EnrollmentStatus.ACTIVE, c2.getStatus());
		verify(enrollmentRepository).save(c1);
		verify(enrollmentRepository).save(c2);
		// Only COMPLETED rows are queried — WITHDRAWN are left untouched (never fetched).
		verify(enrollmentRepository, never())
				.findByCourseIdAndStatus(COURSE_ID, EnrollmentStatus.WITHDRAWN);
	}

	/** Approving an ARCHIVE_COURSE op must NOT touch the linked course's status. */
	@Test
	void archiveCourse_approve_leavesCourseStatusUnchanged() {
		ServerOperation op = new ServerOperation(
				ServerOperationType.ARCHIVE_COURSE, Map.of(),
				ServerOperationStatus.PENDING, UUID.randomUUID());
		setIdViaReflection(op, OP_ID);
		Course course = new Course(UUID.randomUUID(), "PA1", null, "2026/2027", CourseStatus.SYNCED);
		setIdViaReflection(course, COURSE_ID);

		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));
		when(serverOperationCourseRepository.findByOperationId(OP_ID))
				.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));

		service.approve(OP_ID, ADMIN_ID);

		assertEquals(ServerOperationStatus.APPROVED, op.getStatus());
		assertEquals(CourseStatus.SYNCED, course.getStatus());
		verify(courseRepository, never()).save(any(Course.class));
	}

	/**
	 * Review Focus #3: a mutating op (DELETE_STUDENTS) reported against an
	 * already-archived course must be skipped — NOT applied — closing the race
	 * where an op was approved just before the course archived. The student must
	 * not be deactivated and the enrollment must not be deleted.
	 */
	@Test
	void mutatingOp_againstArchivedCourse_isSkipped_noMutation() {
		ServerOperation op = approvedOp(ServerOperationType.DELETE_STUDENTS);
		Course course = new Course(UUID.randomUUID(), "PA1", null, "2026/2027", CourseStatus.SYNCED);
		setIdViaReflection(course, COURSE_ID);
		course.archive(java.time.Instant.now()); // already archived

		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));
		when(serverOperationCourseRepository.findByOperationId(OP_ID))
				.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));

		service.reportExecutionFeedback(OP_ID, true, "deleted", List.of("xgone01"));

		// Must NOT have deactivated anyone or deleted enrollments.
		verify(userRepository, never()).save(any());
		verify(enrollmentRepository, never()).deleteByCourseIdAndStudentId(any(), any());
		assertEquals(ServerOperationStatus.FAILED, op.getStatus());
	}

	// ---- Student-team approval-time race resolver (IMPORT_TEAMS) ----

	@Test
 void failedTeamReconciliationDoesNotImportEvenWhenSomeLoginsWereConfirmed() {
     ServerOperation op = approvedTeamsOpWithMemberS();
     when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
     when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));
     service.reportExecutionFeedback(OP_ID, false, "gpasswd removal failed", List.of("s"));
     assertEquals(ServerOperationStatus.FAILED, op.getStatus());
     verify(teamImportService, never()).executeApproved(any(), any(), any());
 }

 private static final UUID PROJECT_ID = UUID.randomUUID();
	private static final UUID STUDENT_S_ID = UUID.randomUUID();

	/** An APPROVED IMPORT_TEAMS op whose payload contains member S (admission A_S). */
	private ServerOperation approvedTeamsOpWithMemberS() {
		ParsedTeamCsv parsed = new ParsedTeamCsv(List.of(
				new ParsedTeamRow(1, "teamname", "A_S")),
				List.of());
		Map<String, Object> payload = TeamImportPayload.encode(parsed);
		ServerOperation op = new ServerOperation(
				ServerOperationType.IMPORT_TEAMS, payload,
				ServerOperationStatus.APPROVED, UUID.randomUUID());
		setIdViaReflection(op, OP_ID);
		return op;
	}

	private User studentS() {
		User u = new User("Sam", "Student", "s@x.com", "hash",
				UserRole.STUDENT, "s", UserStatus.ACTIVE, "A_S", "2024");
		setIdViaReflection(u, STUDENT_S_ID);
		return u;
	}

	/**
	 * Approval-time race: member S is already provisioned on an earlier-approved
	 * team in the same course, so executing THIS op would double-assign S. The
	 * import transaction must reject it — op FAILED with the
	 * memberAlreadyTeamed key.
	 */
	@Test
	void secondApprovalRejectedWhenMemberAlreadyProvisioned() {
		ServerOperation op = approvedTeamsOpWithMemberS();
		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));
		when(serverOperationProjectRepository.findByOperationId(OP_ID))
				.thenReturn(Optional.of(new ServerOperationProject(OP_ID, PROJECT_ID)));
		// Conflict checking now belongs to the import transaction.
		when(teamImportService.executeApproved(eq(PROJECT_ID), eq(op), any()))
				.thenThrow(new TeamImportConflictException());

		service.reportExecutionFeedback(OP_ID, true, "ok", List.of("s"));

		verify(teamImportService).executeApproved(eq(PROJECT_ID), eq(op), any());
		assertEquals(ServerOperationStatus.FAILED, op.getStatus());
		assertEquals("operation.skipped.memberAlreadyTeamed", op.getExecutionResult());
	}

	/**
	 * No conflict: S is on no provisioned team, so the op proceeds normally —
	 * executeApproved IS called and the op completes.
	 */
	@Test
	void approvalProceedsWhenNoConflict() {
		ServerOperation op = approvedTeamsOpWithMemberS();
		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));
		when(serverOperationProjectRepository.findByOperationId(OP_ID))
				.thenReturn(Optional.of(new ServerOperationProject(OP_ID, PROJECT_ID)));

		service.reportExecutionFeedback(OP_ID, true, "ok", List.of("s"));

		verify(teamImportService).executeApproved(eq(PROJECT_ID), eq(op), any());
		assertEquals(ServerOperationStatus.COMPLETED, op.getStatus());
	}

	/**
	 * Any other execution failure rolls back the import transaction and records FAILED
	 * with the generic prefix, not the memberAlreadyTeamed key.
	 */
	@Test
	void importExecutionFailureMarksFailedWithMessage() {
		ServerOperation op = approvedTeamsOpWithMemberS();

		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));
		when(serverOperationProjectRepository.findByOperationId(OP_ID))
				.thenReturn(Optional.of(new ServerOperationProject(OP_ID, PROJECT_ID)));
		when(teamImportService.executeApproved(eq(PROJECT_ID), eq(op), any()))
				.thenThrow(new IllegalStateException("boom"));

		service.reportExecutionFeedback(OP_ID, true, "ok", List.of("s"));

		assertEquals(ServerOperationStatus.FAILED, op.getStatus());
		assertEquals("Import execution failed: boom", op.getExecutionResult());
	}


	private ServerOperation approvedImportOp() {
		ParsedStudentCsv parsed = new ParsedStudentCsv(List.of(
			new ParsedStudentRow(1, "Alice", "A", "A001", "a@x.com", "a", "2024"),
			new ParsedStudentRow(2, "Bob", "B", "A002", "b@x.com", "b", "2024")),
			List.of());
		ServerOperation op = new ServerOperation(
			ServerOperationType.IMPORT_STUDENTS, StudentImportPayload.encode(parsed),
			ServerOperationStatus.APPROVED, UUID.randomUUID());
		setIdViaReflection(op, OP_ID);
		return op;
	}

	private void stubLinkedCourse(ServerOperation op) {
		Course course = new Course(UUID.randomUUID(), "Course", "D", "2024", CourseStatus.APPROVED);
		setIdViaReflection(course, COURSE_ID);
		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationRepository.lockStatusById(OP_ID)).thenReturn(Optional.of("APPROVED"));
		when(serverOperationCourseRepository.findByOperationId(OP_ID))
			.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));
	}

	private ServerOperation assertIncompleteMarksFailed(boolean success, List<String> supplied,
			String expectedSuccess, String expectedUnconfirmed) {
		ServerOperation op = approvedImportOp();
		stubLinkedCourse(op);
		service.reportExecutionFeedback(OP_ID, success, "client summary", supplied);
		assertEquals(ServerOperationStatus.FAILED, op.getStatus());
		verify(studentImportService, never()).executeApproved(any(), any(), any());
		assertTrue(op.getExecutionResult().contains("Recovery required"));
		if (expectedSuccess != null) {
			assertTrue(op.getExecutionResult().contains(expectedSuccess));
		}
		if (expectedUnconfirmed != null) {
			assertTrue(op.getExecutionResult().contains(expectedUnconfirmed));
		}
		verify(courseRepository, never()).save(any(Course.class));
		verify(studentEmailService, never()).sendCredentialEmails(any(), any());
		verify(studentEmailService, never()).sendCredentialEmailsAfterCommit(any(), any());
		return op;
	}

}
