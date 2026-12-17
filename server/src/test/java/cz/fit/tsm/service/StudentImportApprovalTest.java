package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import cz.fit.tsm.dto.ImportOutcome;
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
import cz.fit.tsm.repository.ServerOperationProjectRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.UserRepository;
import cz.fit.tsm.service.csv.ParsedStudentCsv;
import cz.fit.tsm.service.csv.ParsedStudentRow;
import cz.fit.tsm.service.csv.StudentCsvParser;

/**
 * Tests the approval (execute) side of {@link StudentImportService}: decoding a
 * PENDING operation's payload and creating the users at approval time. One
 * failing row never rolls back the batch — the good rows still import.
 */
class StudentImportApprovalTest {

	private static final UUID COURSE_ID = UUID.randomUUID();

	private UserRepository userRepository;
	private EnrollmentRepository enrollmentRepository;
	private ServerOperationCourseRepository operationCourseRepository;
	private PasswordEncoder passwordEncoder;
	private PasswordResetTokenService tokenService;
	private StudentImportService service;

	@BeforeEach
	void setUp() {
		userRepository = Mockito.mock(UserRepository.class);
		enrollmentRepository = Mockito.mock(EnrollmentRepository.class);
		operationCourseRepository = Mockito.mock(ServerOperationCourseRepository.class);
		passwordEncoder = new BCryptPasswordEncoder();
		tokenService = Mockito.mock(PasswordResetTokenService.class);

		when(userRepository.findByAdmissionNumber(anyString())).thenReturn(Optional.empty());
		when(userRepository.findByEmail(anyString())).thenReturn(Optional.empty());
		when(userRepository.findByUsernameIgnoreCase(anyString())).thenReturn(Optional.empty());
		when(enrollmentRepository.existsByCourseIdAndStudentId(any(), any())).thenReturn(false);
		when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
		when(tokenService.issueFor(any())).thenAnswer(inv ->
			new PasswordResetToken(inv.getArgument(0), "tok-" + inv.getArgument(0),
				java.time.Instant.now().plusSeconds(3600)));
		when(tokenService.setPasswordUrl(anyString()))
			.thenAnswer(inv -> "http://localhost:8080/set-password?token=" + inv.getArgument(0));

		StudentRowImporter rowImporter = new StudentRowImporter(
			userRepository, enrollmentRepository, passwordEncoder, tokenService);
		service = new StudentImportService(rowImporter, Mockito.mock(CourseRepository.class),
			new StudentCsvParser(), Mockito.mock(ServerOperationRepository.class), operationCourseRepository);
	}

	private ServerOperation pendingImportOp(ParsedStudentCsv parsed) {
		Map<String, Object> payload = StudentImportPayload.encode(parsed);
		return new ServerOperation(ServerOperationType.IMPORT_STUDENTS, payload,
			ServerOperationStatus.APPROVED, UUID.randomUUID());
	}

	private static User existing(String admissionNumber, String email, String username) {
		User u = new User("Old", "Name", email, "$2a$10$oldhasholdhasholdhasholdhasholdhasholdhasholdha",
			UserRole.STUDENT, username, UserStatus.ACTIVE, admissionNumber, "2020");
		setId(u, UUID.randomUUID());
		return u;
	}

	private static void setId(User u, UUID id) {
		try {
			java.lang.reflect.Field f = User.class.getDeclaredField("id");
			f.setAccessible(true);
			f.set(u, id);
		}
		catch (ReflectiveOperationException e) {
			throw new RuntimeException(e);
		}
	}

	@Test
	void executeApproved_createsUsersAndIssuesLinks() {
		ParsedStudentCsv parsed = new ParsedStudentCsv(List.of(
			new ParsedStudentRow(1, "Ann", "Lee", "A100", "ann@x.com", "ann", "2024"),
			new ParsedStudentRow(2, "Bo", "Ng", "A101", "bo@x.com", "bo", "2024")), List.of());

		StudentImportService.ImportExecutionResult result =
			service.executeApproved(COURSE_ID, pendingImportOp(parsed));

		assertEquals(2, result.response().created());
		assertEquals(2, result.credentials().size());
		verify(userRepository, Mockito.times(2)).save(any(User.class));
		for (var cred : result.credentials()) {
			assertTrue(cred.setPasswordUrl().contains("/set-password?token="));
		}
	}

	@Test
	void executeApproved_rowConflict_partialSucceeds() {
		// Review Focus: one login is now taken by a DIFFERENT user between upload
		// and approval. That row errors; the other still imports; batch not rolled back.
		when(userRepository.findByUsernameIgnoreCase("taken"))
			.thenReturn(Optional.of(existing("A900", "other@x.com", "Taken")));

		ParsedStudentCsv parsed = new ParsedStudentCsv(List.of(
			new ParsedStudentRow(1, "Ann", "Lee", "A100", "ann@x.com", "taken", "2024"),
			new ParsedStudentRow(2, "Bo", "Ng", "A101", "bo@x.com", "bo", "2024")), List.of());

		StudentImportService.ImportExecutionResult result =
			service.executeApproved(COURSE_ID, pendingImportOp(parsed));

		assertEquals(1, result.response().created());
		assertEquals(1, result.response().errors());
		assertEquals(ImportOutcome.ERROR, result.response().rows().stream()
			.filter(r -> r.rowNumber() == 1).findFirst().orElseThrow().outcome());
		assertEquals(1, result.credentials().size());
	}

	@Test
	void executeApproved_reportsEnrolledForExistingUser() {
		// Identity matches on admission_number A100; the login may change on re-import.
		when(userRepository.findByAdmissionNumber("A100"))
			.thenReturn(Optional.of(existing("A100", "sam@x.com", "oldlogin")));

		ParsedStudentCsv parsed = new ParsedStudentCsv(List.of(
			new ParsedStudentRow(1, "Sam", "Student", "A100", "sam@x.com", "newlogin", "2024")), List.of());

		StudentImportService.ImportExecutionResult result =
			service.executeApproved(COURSE_ID, pendingImportOp(parsed));

		assertEquals(0, result.response().created());
		assertEquals(1, result.response().updated());
		assertEquals(0, result.credentials().size());
	}

	/**
	 * Verifies that approving an IMPORT_STUDENTS operation does NOT execute the
	 * import server-side — no users are created and StudentImportService is not
	 * called. The import moves to the feedback-success path in a later task.
	 */
	@Test
	void approve_doesNotCreateUsers() {
		ServerOperationRepository opRepo = Mockito.mock(ServerOperationRepository.class);
		ServerOperationCourseRepository opCourseRepo = Mockito.mock(ServerOperationCourseRepository.class);
		ServerOperationProjectRepository opProjectRepo = Mockito.mock(ServerOperationProjectRepository.class);
		CourseRepository courseRepo = Mockito.mock(CourseRepository.class);
		UserRepository userRepo = Mockito.mock(UserRepository.class);
		StudentImportService importService = Mockito.mock(StudentImportService.class);
		TeamImportService teamImportService = Mockito.mock(TeamImportService.class);
		TeamProvisioningView teamProvisioningView = Mockito.mock(TeamProvisioningView.class);

		UUID opId = UUID.randomUUID();
		UUID adminId = UUID.randomUUID();
		ServerOperation op = new ServerOperation(
				ServerOperationType.IMPORT_STUDENTS, Map.of(),
				ServerOperationStatus.PENDING, UUID.randomUUID());
		setIdViaReflection(op, opId);

		when(opRepo.findById(opId)).thenReturn(Optional.of(op));
		when(opCourseRepo.findByOperationId(opId)).thenReturn(Optional.empty());

		ServerOperationService svc = new ServerOperationService(
				opRepo, opCourseRepo, opProjectRepo, courseRepo, userRepo, importService, teamImportService,
				teamProvisioningView);

		svc.approve(opId, adminId);

		assertEquals(ServerOperationStatus.APPROVED, op.getStatus());
		verify(userRepo, never()).save(any(User.class));
		verify(importService, never()).executeApproved(any(), any());
	}

	/**
	 * Verifies that the 3-arg executeApproved overload only imports rows whose
	 * login is in the provisionedLogins set; unprovisioned logins are recorded
	 * as ERROR and never reach the row importer (no User save).
	 */
	@Test
	void executeApproved_provisionedFilter_skipsUnprovisionedLogin() {
		ParsedStudentCsv parsed = new ParsedStudentCsv(List.of(
			new ParsedStudentRow(1, "Ann", "Lee", "A100", "ann@x.com", "ann", "2024"),
			new ParsedStudentRow(2, "Bo", "Ng", "A101", "bo@x.com", "bo", "2024")), List.of());

		StudentImportService.ImportExecutionResult result =
			service.executeApproved(COURSE_ID, pendingImportOp(parsed), List.of("ann"));

		// Only Ann was created, Bo was skipped
		assertEquals(1, result.response().created());
		assertEquals(1, result.response().errors());
		assertEquals(1, result.credentials().size());
		assertEquals("ann", result.credentials().get(0).login());
		assertTrue(result.credentials().get(0).setPasswordUrl().contains("/set-password?token="));

		// Exactly one User save (Ann only)
		verify(userRepository, Mockito.times(1)).save(any(User.class));

		// Bo's row is ERROR with the notProvisioned messageKey
		var boRow = result.response().rows().stream()
			.filter(r -> r.rowNumber() == 2)
			.findFirst().orElseThrow();
		assertEquals(ImportOutcome.ERROR, boRow.outcome());
		assertEquals("c5.import.row.notProvisioned", boRow.messageKey());
		assertEquals("bo", boRow.login());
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
}
