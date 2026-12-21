package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import cz.fit.tsm.dto.StudentImportDiff;
import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.PasswordResetToken;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationCourse;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.ServerOperationCourseRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.UserRepository;
import cz.fit.tsm.service.StudentProvisioningPayload.Target;
import cz.fit.tsm.service.csv.StudentCsvParser;
import jakarta.persistence.EntityManager;

/**
 * Tests {@link StudentImportService#enrollNow}: the teacher's immediate-enroll
 * path. Web registration creates/enrols students right away and records a
 * completed IMPORT_STUDENTS credential/audit record, while separate Linux
 * provisioning is queued as a PENDING PROVISION_STUDENTS operation in the same
 * transaction.
 */
class StudentImportServiceEnrollNowTest {

	private static final UUID COURSE_ID = UUID.randomUUID();
	private static final UUID TEACHER_ID = UUID.randomUUID();

	private Course course;
	private UserRepository rowImporterUserRepository;
	private UserRepository serviceUserRepository;
	private UserRepository provisioningUserRepository;
	private EnrollmentRepository enrollmentRepository;
	private CourseRepository courseRepository;
	private ServerOperationRepository operationRepository;
	private ServerOperationCourseRepository operationCourseRepository;
	private PasswordEncoder passwordEncoder;
	private PasswordResetTokenService tokenService;
	private StudentImportDiffService diffService;
	private PendingOperationGuard pendingGuard;
	private StudentEmailService emailService;
	private AuditService auditService;
	private CourseMutationGuard mutationGuard;
	private EntityManager entityManager;
	private StudentProvisioningView provisioningView;
	private StudentProvisioningService studentProvisioningService;
	private StudentRowImporter rowImporter;
	private StudentImportService service;
	private final Map<String, User> savedUsersByLogin = new HashMap<>();

	@BeforeEach
	void setUp() {
		rowImporterUserRepository = mock(UserRepository.class);
		serviceUserRepository = mock(UserRepository.class);
		provisioningUserRepository = mock(UserRepository.class);
		enrollmentRepository = mock(EnrollmentRepository.class);
		courseRepository = mock(CourseRepository.class);
		operationRepository = mock(ServerOperationRepository.class);
		operationCourseRepository = mock(ServerOperationCourseRepository.class);
		passwordEncoder = new BCryptPasswordEncoder();
		tokenService = mock(PasswordResetTokenService.class);
		diffService = mock(StudentImportDiffService.class);
		pendingGuard = mock(PendingOperationGuard.class);
		emailService = mock(StudentEmailService.class);
		auditService = mock(AuditService.class);
		mutationGuard = mock(CourseMutationGuard.class);
		entityManager = mock(EntityManager.class);
		provisioningView = mock(StudentProvisioningView.class);

		course = new Course(TEACHER_ID, "OS", null, "2026", null);
		when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID))
				.thenReturn(Optional.of(course));
		when(courseRepository.lockById(COURSE_ID)).thenReturn(Optional.of(course));
		// Mirror a real persist: assign a DB-generated id on first save so audit
		// logging and queued target identities see non-null ids.
		when(operationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> {
			ServerOperation op = inv.getArgument(0);
			assignId(op);
			return op;
		});
		when(operationCourseRepository.save(any(ServerOperationCourse.class)))
				.thenAnswer(inv -> inv.getArgument(0));
		when(diffService.diff(any(), any()))
				.thenReturn(new StudentImportDiff(List.of(), List.of(), List.of(), List.of()));
		// Row importer stubs: new users get created + a set-password link.
		when(rowImporterUserRepository.findByAdmissionNumber(anyString())).thenReturn(Optional.empty());
		when(rowImporterUserRepository.findByEmail(anyString())).thenReturn(Optional.empty());
		when(rowImporterUserRepository.findByUsernameIgnoreCase(anyString())).thenReturn(Optional.empty());
		when(enrollmentRepository.existsByCourseIdAndStudentId(any(), any())).thenReturn(false);
		when(rowImporterUserRepository.save(any(User.class))).thenAnswer(inv -> {
			User user = inv.getArgument(0);
			assignId(user);
			savedUsersByLogin.put(user.getUsername(), user);
			return user;
		});
		when(tokenService.issueFor(any())).thenAnswer(inv ->
				new PasswordResetToken(inv.getArgument(0), "tok-" + inv.getArgument(0),
						java.time.Instant.now().plusSeconds(3600)));
		when(tokenService.setPasswordUrl(anyString()))
				.thenAnswer(inv -> "http://localhost:8080/set-password?token=" + inv.getArgument(0));
		when(provisioningUserRepository.findByUsername(anyString()))
				.thenAnswer(inv -> Optional.ofNullable(savedUsersByLogin.get(inv.getArgument(0))));

		rowImporter = Mockito.spy(new StudentRowImporter(rowImporterUserRepository, enrollmentRepository,
				passwordEncoder, tokenService, new org.springframework.mock.env.MockEnvironment()));
		studentProvisioningService = new StudentProvisioningService(operationRepository,
				operationCourseRepository, courseRepository, provisioningUserRepository, enrollmentRepository,
				provisioningView, mutationGuard, entityManager);
		service = new StudentImportService(rowImporter, courseRepository, new StudentCsvParser(),
				operationRepository, operationCourseRepository, diffService, serviceUserRepository,
				enrollmentRepository, mutationGuard, pendingGuard, emailService, auditService,
				studentProvisioningService, entityManager);
	}

	private static void assignId(Object target) {
		try {
			java.lang.reflect.Field f = target.getClass().getDeclaredField("id");
			f.setAccessible(true);
			if (f.get(target) == null) {
				f.set(target, UUID.randomUUID());
			}
		}
		catch (ReflectiveOperationException e) {
			throw new RuntimeException(e);
		}
	}

	private static InputStream csv(String content) {
		return new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));
	}

	private List<ServerOperation> savedOperationsOfType(ServerOperationType type) {
		ArgumentCaptor<ServerOperation> saved = ArgumentCaptor.forClass(ServerOperation.class);
		verify(operationRepository, atLeastOnce()).save(saved.capture());
		return saved.getAllValues().stream()
				.filter(op -> op.getType() == type)
				.distinct()
				.collect(Collectors.toList());
	}

	private static final String TWO_STUDENTS = """
			first_name,last_name,admission_number,school_email,since_when
			Sam,Student,A100,sam@example.com,2024
			Pat,Pupil,A101,pat@example.com,2023
			""";

	@Test
	void immediateRegistrationQueuesSeparateLinuxWork() {
		StudentImportService.ImportExecutionResult result = service.enrollNow(COURSE_ID, TEACHER_ID,
				csv("""
						first_name,last_name,admission_number,school_email,since_when
						Sam,Student,A100,sam@example.com,2024
						"""));

		List<ServerOperation> importOps = savedOperationsOfType(ServerOperationType.IMPORT_STUDENTS);
		List<ServerOperation> provisioningOps = savedOperationsOfType(ServerOperationType.PROVISION_STUDENTS);
		assertEquals(1, importOps.size());
		assertEquals(1, provisioningOps.size());
		ServerOperation importOp = importOps.getFirst();
		ServerOperation provisioningOp = provisioningOps.getFirst();
		assertEquals(ServerOperationStatus.COMPLETED, importOp.getStatus());
		assertEquals(ServerOperationStatus.PENDING, provisioningOp.getStatus());
		assertEquals(TEACHER_ID, provisioningOp.getRequestedBy());
		assertEquals(List.of(new Target(savedUsersByLogin.get("sam").getId(), "sam")),
				StudentProvisioningPayload.decode(provisioningOp.getPayload()));
		assertEquals(importOp.getId(), StudentProvisioningPayload.sourceRegistrationId(provisioningOp.getPayload()));
		assertEquals(provisioningOp.getId(), result.response().provisioningOperationId());
		assertEquals(1, result.response().created());
		assertEquals(0, result.response().pending());
	}

	@Test
	void enrollNow_persistsCompletedOperationAndReturnsOutcome() {
		StudentImportService.ImportExecutionResult result =
				service.enrollNow(COURSE_ID, TEACHER_ID, csv(TWO_STUDENTS));

		// Nothing is "pending" — the students are enrolled right now.
		assertEquals(0, result.response().pending());
		assertEquals(2, result.response().created());
		assertEquals(2, result.credentials().size());

		List<ServerOperation> importOps = savedOperationsOfType(ServerOperationType.IMPORT_STUDENTS);
		assertEquals(1, importOps.size());
		ServerOperation completedImport = importOps.getFirst();
		assertEquals(ServerOperationType.IMPORT_STUDENTS, completedImport.getType());
		assertEquals(ServerOperationStatus.COMPLETED, completedImport.getStatus());

		// Credential record remains the existing completed-import credential envelope.
		assertEquals(2, IssuedCredentialCodec.decode(completedImport.getExecutionResult()).size());

		// Separate PENDING Linux work is queued for successful rows only, in row order.
		List<ServerOperation> provisioningOps = savedOperationsOfType(ServerOperationType.PROVISION_STUDENTS);
		assertEquals(1, provisioningOps.size());
		ServerOperation provisioning = provisioningOps.getFirst();
		assertEquals(ServerOperationStatus.PENDING, provisioning.getStatus());
		assertEquals(List.of(
						new Target(savedUsersByLogin.get("sam").getId(), "sam"),
						new Target(savedUsersByLogin.get("pat").getId(), "pat")),
				StudentProvisioningPayload.decode(provisioning.getPayload()));
		assertEquals(completedImport.getId(),
				StudentProvisioningPayload.sourceRegistrationId(provisioning.getPayload()));
		assertEquals(provisioning.getId(), result.response().provisioningOperationId());

		// Two links: web registration + queued OS work.
		verify(operationCourseRepository, times(2)).save(any(ServerOperationCourse.class));
		// F15: an append-only audit row is written for the teacher's immediate enroll.
		verify(auditService).record(eq(TEACHER_ID),
				argThat(action -> action.contains("ENROLLED IMPORT_STUDENTS")));
		// Credential emails are scheduled after commit, never sent synchronously here.
		verify(emailService).sendCredentialEmailsAfterCommit(eq(completedImport.getId()),
				argThat(credentials -> credentials.size() == 2));
		verify(emailService, never()).sendCredentialEmails(any(), any());

		// The duplicate-pending guard is NEVER consulted for an immediate enroll.
		verifyNoInteractions(pendingGuard);
	}

	@Test
	void enrollNow_emptyCsv_completesWithNoCredentialsAndQueuesNothing() {
		String file = "first_name,last_name,admission_number,school_email,since_when\n";

		StudentImportService.ImportExecutionResult result =
				service.enrollNow(COURSE_ID, TEACHER_ID, csv(file));

		assertEquals(0, result.credentials().size());
		assertEquals(0, result.response().pending());
		assertEquals(0, result.response().created());
		assertNull(result.response().provisioningOperationId());

		List<ServerOperation> importOps = savedOperationsOfType(ServerOperationType.IMPORT_STUDENTS);
		assertEquals(1, importOps.size());
		assertEquals(ServerOperationStatus.COMPLETED, importOps.getFirst().getStatus());
		assertTrue(savedOperationsOfType(ServerOperationType.PROVISION_STUDENTS).isEmpty());
		// Only the web operation's course link is saved.
		verify(operationCourseRepository).save(any(ServerOperationCourse.class));
	}

	@Test
	void allErrorCsv_queuesNoLinuxWorkAndKeepsWebResponse() {
		String file = """
				first_name,last_name,admission_number,school_email,since_when
				Sam,Student,A100,not-an-email,sam,2024
				""";

		StudentImportService.ImportExecutionResult result =
				service.enrollNow(COURSE_ID, TEACHER_ID, csv(file));

		assertEquals(0, result.response().created());
		assertEquals(1, result.response().errors());
		assertEquals(0, result.response().pending());
		assertNull(result.response().provisioningOperationId());
		assertTrue(savedOperationsOfType(ServerOperationType.PROVISION_STUDENTS).isEmpty());
		verify(rowImporterUserRepository, never()).save(any(User.class));
	}

	@Test
	void conflictedRowErrorIsExcludedFromQueuedTargets() {
		User existing = new User("Other", "Student", "other@example.com", "hash", UserRole.STUDENT, "taken",
				UserStatus.ACTIVE, "A900", "2023");
		assignId(existing);
		when(rowImporterUserRepository.findByUsernameIgnoreCase("taken")).thenReturn(Optional.of(existing));

		String file = """
				first_name,last_name,admission_number,school_email,since_when
				Sam,Student,A100,sam@example.com,2024
				Taken,Student,A101,taken@example.com,taken,2024
				""";

		StudentImportService.ImportExecutionResult result =
				service.enrollNow(COURSE_ID, TEACHER_ID, csv(file));

		// Response counts remain web counts.
		assertEquals(1, result.response().created());
		assertEquals(1, result.response().errors());
		assertEquals(0, result.response().pending());

		List<ServerOperation> provisioningOps = savedOperationsOfType(ServerOperationType.PROVISION_STUDENTS);
		assertEquals(1, provisioningOps.size());
		ServerOperation provisioning = provisioningOps.getFirst();
		assertEquals(result.response().provisioningOperationId(), provisioning.getId());
		assertEquals(List.of(new Target(savedUsersByLogin.get("sam").getId(), "sam")),
				StudentProvisioningPayload.decode(provisioning.getPayload()));
		assertEquals(1, result.credentials().size());
	}

	@Test
	void unexpectedRowFailurePropagatesAndStopsImmediateRegistration() {
		// Immediate path: unexpected persistence/runtime failure must NOT be
		// converted to a row error or swallowed; it rolls back registration.
		when(rowImporterUserRepository.save(argThat(u -> u != null && "Sam".equals(u.getFirstName()))))
				.thenThrow(new RuntimeException("boom"));

		assertThrows(RuntimeException.class, () -> service.enrollNow(COURSE_ID, TEACHER_ID, csv(TWO_STUDENTS)));

		// Immediate registration uses the MANDATORY row entry point, never legacy REQUIRES_NEW.
		verify(rowImporter).importRowInRegistration(eq(COURSE_ID), argThat(row -> "sam".equals(row.login())));
		verify(rowImporter, never()).importRow(any(), any());
		// The loop stops on the unexpected failure; the second row is never processed.
		verify(rowImporterUserRepository, never())
				.save(argThat(u -> u != null && "Pat".equals(u.getFirstName())));
		// Only the initial pending web operation was saved before the failure; no
		// completed import, no OS queue, no audit and no scheduled email.
		verify(operationRepository, times(1)).save(any(ServerOperation.class));
		assertTrue(savedOperationsOfType(ServerOperationType.PROVISION_STUDENTS).isEmpty());
		verifyNoInteractions(emailService, auditService, pendingGuard);
	}

	@Test
	void lateRosterReconciliationFailurePropagatesAndStopsImmediateRegistration() {
		// A failure in legacy roster reconciliation after immediate rows were
		// processed must propagate (rolling back the registration transaction),
		// never be converted into a recoverable failed result.
		when(diffService.diff(any(), any())).thenThrow(new RuntimeException("diff boom"));

		assertThrows(RuntimeException.class,
				() -> service.enrollNow(COURSE_ID, TEACHER_ID, csv(TWO_STUDENTS)));

		verify(rowImporter).importRowInRegistration(eq(COURSE_ID), argThat(row -> "sam".equals(row.login())));
		verify(operationRepository, times(1)).save(any(ServerOperation.class));
		assertTrue(savedOperationsOfType(ServerOperationType.PROVISION_STUDENTS).isEmpty());
		assertTrue(savedOperationsOfType(ServerOperationType.IMPORT_STUDENTS).stream()
				.allMatch(op -> op.getStatus() == ServerOperationStatus.PENDING));
		verifyNoInteractions(emailService, auditService, pendingGuard);
	}

	@Test
	void existingPendingProvisioningAttemptDoesNotBlockWebRegistration() {
		ServerOperation prior = new ServerOperation(ServerOperationType.PROVISION_STUDENTS,
				StudentProvisioningPayload.encode(UUID.randomUUID(),
						List.of(new Target(UUID.randomUUID(), "prior"))),
				ServerOperationStatus.PENDING, TEACHER_ID);
		operationRepository.save(prior);

		StudentImportService.ImportExecutionResult result = service.enrollNow(COURSE_ID, TEACHER_ID,
				csv("""
						first_name,last_name,admission_number,school_email,since_when
						Sam,Student,A100,sam@example.com,2024
						"""));

		assertEquals(1, result.response().created());
		assertNotNull(result.response().provisioningOperationId());
		// Immediate registration never consults the recovery-only duplicate guard.
		verify(operationRepository, never()).existsOfTypeWithStatusInForCourse(any(), any(), any());
		verify(operationRepository, never()).existsPendingOfTypeForCourseByRequester(any(), any(), any());
		verifyNoInteractions(pendingGuard);
	}

	@Test
	void enrollNow_reimport_withdrawsStudentsMissingFromCsv() {
		// The live diff reports one roster student absent from the new CSV. The
		// re-import must WITHDRAW their enrollment (kept as history), exactly as
		// the former admin-approval path did.
		UUID goneStudentId = UUID.randomUUID();
		cz.fit.tsm.model.User gone = Mockito.mock(cz.fit.tsm.model.User.class);
		when(gone.getId()).thenReturn(goneStudentId);
		when(diffService.diff(any(), any()))
				.thenReturn(new StudentImportDiff(List.of(), List.of("gonestudent"), List.of(), List.of()));
		// The diff-removal loop uses the service's import-level userRepository.
		when(serviceUserRepository.findByUsername("gonestudent")).thenReturn(Optional.of(gone));
		cz.fit.tsm.model.Enrollment goneEnrollment =
				new cz.fit.tsm.model.Enrollment(COURSE_ID, goneStudentId);
		when(enrollmentRepository.findByCourseIdAndStudentId(COURSE_ID, goneStudentId))
				.thenReturn(Optional.of(goneEnrollment));
		when(enrollmentRepository.existsByStudentIdAndStatusAndCourseIdNot(
				any(), any(), any())).thenReturn(false);

		String file = """
				first_name,last_name,admission_number,school_email,since_when
				Sam,Student,A100,sam@example.com,2024
				""";

		StudentImportService.ImportExecutionResult result =
				service.enrollNow(COURSE_ID, TEACHER_ID, csv(file));

		// The absent student's enrollment is withdrawn and saved.
		verify(enrollmentRepository).save(argThat(
				e -> e.getStatus() == cz.fit.tsm.model.EnrollmentStatus.WITHDRAWN));
		// The successful remaining student still queues separate Linux work.
		assertEquals(1, savedOperationsOfType(ServerOperationType.PROVISION_STUDENTS).size());
		assertNotNull(result.response().provisioningOperationId());
	}
}
