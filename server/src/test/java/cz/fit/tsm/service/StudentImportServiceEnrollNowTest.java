package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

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
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.ServerOperationCourseRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.UserRepository;
import cz.fit.tsm.service.csv.StudentCsvParser;

/**
 * Tests {@link StudentImportService#enrollNow}: the teacher's immediate-enroll
 * path. Unlike {@code requestImport} (which enqueues a PENDING op for admin
 * approval), {@code enrollNow} creates/enrols the students right away and
 * records a single already-COMPLETED IMPORT_STUDENTS operation for audit — no
 * admin approval step, and the duplicate-pending guard is never consulted.
 */
class StudentImportServiceEnrollNowTest {

	private static final UUID COURSE_ID = UUID.randomUUID();
	private static final UUID TEACHER_ID = UUID.randomUUID();

	private UserRepository userRepository;
	private EnrollmentRepository enrollmentRepository;
	private CourseRepository courseRepository;
	private ServerOperationRepository operationRepository;
	private ServerOperationCourseRepository operationCourseRepository;
	private PasswordEncoder passwordEncoder;
	private PasswordResetTokenService tokenService;
	private StudentImportDiffService diffService;
	private UserRepository userRepositoryForImport;
	private PendingOperationGuard pendingGuard;
	private StudentEmailService emailService;
	private AuditService auditService;
	private StudentImportService service;

	@BeforeEach
	void setUp() {
		userRepository = Mockito.mock(UserRepository.class);
		enrollmentRepository = Mockito.mock(EnrollmentRepository.class);
		courseRepository = Mockito.mock(CourseRepository.class);
		operationRepository = Mockito.mock(ServerOperationRepository.class);
		operationCourseRepository = Mockito.mock(ServerOperationCourseRepository.class);
		passwordEncoder = new BCryptPasswordEncoder();
		tokenService = Mockito.mock(PasswordResetTokenService.class);
		diffService = Mockito.mock(StudentImportDiffService.class);
		userRepositoryForImport = Mockito.mock(UserRepository.class);
		pendingGuard = Mockito.mock(PendingOperationGuard.class);
		emailService = Mockito.mock(StudentEmailService.class);
		auditService = Mockito.mock(AuditService.class);

		when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID))
				.thenReturn(Optional.of(new Course(TEACHER_ID, "OS", null, "2026", null)));
		// Mirror a real persist: assign a DB-generated id on first save so audit logging
		// (which reads op.getId()) sees a non-null id, as it would in production.
		when(operationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> {
			ServerOperation op = inv.getArgument(0);
			if (op.getId() == null) {
				java.lang.reflect.Field f = ServerOperation.class.getDeclaredField("id");
				f.setAccessible(true);
				f.set(op, UUID.randomUUID());
			}
			return op;
		});
		when(diffService.diff(any(), any()))
				.thenReturn(new StudentImportDiff(List.of(), List.of(), List.of(), List.of()));
		// Row importer stubs: new users get created + a set-password link.
		when(userRepository.findByAdmissionNumber(org.mockito.ArgumentMatchers.anyString()))
				.thenReturn(Optional.empty());
		when(userRepository.findByEmail(org.mockito.ArgumentMatchers.anyString()))
				.thenReturn(Optional.empty());
		when(userRepository.findByUsernameIgnoreCase(org.mockito.ArgumentMatchers.anyString()))
				.thenReturn(Optional.empty());
		when(enrollmentRepository.existsByCourseIdAndStudentId(any(), any())).thenReturn(false);
		when(userRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
		when(tokenService.issueFor(any())).thenAnswer(inv ->
				new PasswordResetToken(inv.getArgument(0), "tok-" + inv.getArgument(0),
						java.time.Instant.now().plusSeconds(3600)));
		when(tokenService.setPasswordUrl(org.mockito.ArgumentMatchers.anyString()))
				.thenAnswer(inv -> "http://localhost:8080/set-password?token=" + inv.getArgument(0));

		StudentRowImporter rowImporter = new StudentRowImporter(
				userRepository, enrollmentRepository, passwordEncoder, tokenService,
				new org.springframework.mock.env.MockEnvironment());
		service = new StudentImportService(rowImporter, courseRepository, new StudentCsvParser(),
				operationRepository, operationCourseRepository, diffService, userRepositoryForImport,
				enrollmentRepository, Mockito.mock(CourseMutationGuard.class), pendingGuard, emailService,
				auditService);
	}

	private static InputStream csv(String content) {
		return new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));
	}

	@Test
	void enrollNow_persistsCompletedOperationAndReturnsOutcome() {
		String file = """
				first_name,last_name,admission_number,school_email,since_when
				Sam,Student,A100,sam@example.com,2024
				Pat,Pupil,A101,pat@example.com,2023
				""";

		StudentImportService.ImportExecutionResult result =
				service.enrollNow(COURSE_ID, TEACHER_ID, csv(file));

		// Nothing is "pending" — the students are enrolled right now.
		assertEquals(0, result.response().pending());
		assertEquals(2, result.credentials().size());

		// A single COMPLETED IMPORT_STUDENTS op is saved, linked to the course.
		ArgumentCaptor<ServerOperation> op = ArgumentCaptor.forClass(ServerOperation.class);
		verify(operationRepository, Mockito.atLeastOnce()).save(op.capture());
		assertEquals(ServerOperationType.IMPORT_STUDENTS, op.getValue().getType());
		assertEquals(ServerOperationStatus.COMPLETED, op.getValue().getStatus());
		verify(operationCourseRepository).save(any());

		// F15: an append-only audit row is written for the teacher's immediate enroll.
		verify(auditService).record(org.mockito.ArgumentMatchers.eq(TEACHER_ID),
				org.mockito.ArgumentMatchers.contains("ENROLLED IMPORT_STUDENTS"));

		// The duplicate-pending guard is NEVER consulted for an immediate enroll.
		verifyNoInteractions(pendingGuard);
	}

	@Test
	void enrollNow_emptyCsv_completesWithNoCredentials() {
		// Header only: zero valid rows, zero errors.
		String file = "first_name,last_name,admission_number,school_email,since_when\n";

		StudentImportService.ImportExecutionResult result =
				service.enrollNow(COURSE_ID, TEACHER_ID, csv(file));

		assertEquals(0, result.credentials().size());
		assertEquals(0, result.response().pending());

		// The op is still recorded COMPLETED (audit trail even for an empty import).
		ArgumentCaptor<ServerOperation> op = ArgumentCaptor.forClass(ServerOperation.class);
		verify(operationRepository, Mockito.atLeastOnce()).save(op.capture());
		assertEquals(ServerOperationStatus.COMPLETED, op.getValue().getStatus());
	}

	@Test
	void enrollNow_oneRowThrows_otherRowsStillEnroll_opCompleted() {
		// Make the FIRST student's save blow up; the batch must survive — the second
		// row still enrols, and the import still completes. NOTE: this is a unit test
		// with a raw (unproxied) StudentRowImporter, so it proves the batch-level
		// try/catch continues past a failed row; it does NOT exercise the per-row
		// REQUIRES_NEW rollback (that needs a proxied integration test — see follow-up).
		when(userRepository.save(org.mockito.ArgumentMatchers.argThat(
				u -> u != null && "Sam".equals(u.getFirstName()))))
				.thenThrow(new RuntimeException("boom"));

		String file = """
				first_name,last_name,admission_number,school_email,since_when
				Sam,Student,A100,sam@example.com,2024
				Pat,Pupil,A101,pat@example.com,2023
				""";

		StudentImportService.ImportExecutionResult result =
				service.enrollNow(COURSE_ID, TEACHER_ID, csv(file));

		assertEquals(1, result.response().errors());
		assertEquals(1, result.credentials().size());

		ArgumentCaptor<ServerOperation> op = ArgumentCaptor.forClass(ServerOperation.class);
		verify(operationRepository, Mockito.atLeastOnce()).save(op.capture());
		assertEquals(ServerOperationStatus.COMPLETED, op.getValue().getStatus());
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
		when(userRepositoryForImport.findByUsername("gonestudent")).thenReturn(Optional.of(gone));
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

		service.enrollNow(COURSE_ID, TEACHER_ID, csv(file));

		// The absent student's enrollment is withdrawn and saved.
		verify(enrollmentRepository).save(org.mockito.ArgumentMatchers.argThat(
				e -> e.getStatus() == cz.fit.tsm.model.EnrollmentStatus.WITHDRAWN));
	}
}
