package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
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
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.dto.StudentImportResultResponse;
import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.PasswordResetToken;
import cz.fit.tsm.model.ServerOperation;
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
import cz.fit.tsm.dto.StudentImportDiff;
import cz.fit.tsm.service.StudentImportDiffService;
import cz.fit.tsm.service.csv.StudentCsvParser;

/**
 * Tests the upload (enqueue) side of {@link StudentImportService}: a valid CSV
 * creates a PENDING IMPORT_STUDENTS operation and NO users — users are created
 * only when an admin approves (see {@link StudentImportApprovalTest}).
 */
class StudentImportServiceTest {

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

		when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID))
				.thenReturn(Optional.of(new Course(TEACHER_ID, "OS", null, "2026", null)));
		when(operationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));
		when(diffService.diff(any(), any())).thenReturn(new StudentImportDiff(List.of(), List.of(), List.of(), List.of()));

		StudentRowImporter rowImporter = new StudentRowImporter(
				userRepository, enrollmentRepository, passwordEncoder, tokenService,
				new org.springframework.mock.env.MockEnvironment());
		service = new StudentImportService(rowImporter, courseRepository, new StudentCsvParser(),
				operationRepository, operationCourseRepository, diffService, userRepositoryForImport,
				enrollmentRepository, Mockito.mock(CourseMutationGuard.class),
				Mockito.mock(PendingOperationGuard.class), Mockito.mock(StudentEmailService.class),
				Mockito.mock(AuditService.class), Mockito.mock(StudentProvisioningService.class),
				Mockito.mock(jakarta.persistence.EntityManager.class));
	}

	private static InputStream csv(String content) {
		return new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));
	}

	@Test
	void requestImport_createsPendingOp_noUsers() {
		String file = """
				first_name,last_name,admission_number,school_email,since_when
				Sam,Student,A100,sam@example.com,2024
				Pat,Pupil,A101,pat@example.com,2023
				""";

		StudentImportResultResponse preview = service.requestImport(COURSE_ID, TEACHER_ID, csv(file));

		// A PENDING IMPORT_STUDENTS op is saved and linked to the course.
		ArgumentCaptor<ServerOperation> op = ArgumentCaptor.forClass(ServerOperation.class);
		verify(operationRepository).save(op.capture());
		assertEquals(ServerOperationType.IMPORT_STUDENTS, op.getValue().getType());
		assertEquals(ServerOperationStatus.PENDING, op.getValue().getStatus());
		verify(operationCourseRepository).save(any());

		// No users or enrolments are created at upload time.
		verify(userRepository, never()).save(any(User.class));
		verify(enrollmentRepository, never()).save(any());

		// Preview shows the two valid rows as pending for approval, nothing created yet.
		assertEquals(0, preview.created());
		assertEquals(2, preview.pending());
	}

	@Test
	void requestImport_reportsParseErrorsInPreview() {
		String file = """
				first_name,last_name,admission_number,school_email,since_when
				Sam,Student,A100,not-an-email,2024
				Pat,Pupil,A101,pat@example.com,2023
				""";

		StudentImportResultResponse preview = service.requestImport(COURSE_ID, TEACHER_ID, csv(file));

		assertEquals(1, preview.pending());
		assertEquals(1, preview.errors());
		verify(userRepository, never()).save(any(User.class));
	}

	@Test
	void requestImport_notCourseOwnerThrows404() {
		when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID)).thenReturn(Optional.empty());

		String file = """
				first_name,last_name,admission_number,school_email,since_when
				Sam,Student,A100,sam@example.com,2024
				""";

		ResponseStatusException ex = assertThrows404(() -> service.requestImport(COURSE_ID, TEACHER_ID, csv(file)));
		assertEquals(404, ex.getStatusCode().value());
	}

	@Test
	void requestImport_previewIncludesDiff() {
		StudentImportDiff knownDiff = new StudentImportDiff(
			List.of("addedLogin"),
			List.of("removedLogin"),
			List.of("changedLogin"),
			List.of("unchangedLogin"));
		when(diffService.diff(any(), any())).thenReturn(knownDiff);

		String file = """
		first_name,last_name,admission_number,school_email,since_when
		Sam,Student,A100,sam@example.com,2024
		""";

		StudentImportResultResponse preview = service.requestImport(COURSE_ID, TEACHER_ID, csv(file));

		assertEquals(knownDiff, preview.diff());
		assertEquals(List.of("addedLogin"), preview.diff().added());
		assertEquals(List.of("removedLogin"), preview.diff().removed());
	}

	private static ResponseStatusException assertThrows404(Runnable runnable) {
		try {
			runnable.run();
		}
		catch (ResponseStatusException ex) {
			return ex;
		}
		throw new AssertionError("Expected ResponseStatusException");
	}
}
