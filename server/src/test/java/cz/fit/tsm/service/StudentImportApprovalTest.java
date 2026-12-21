package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.time.Instant;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.CourseStatus;
import cz.fit.tsm.model.ServerOperationCourse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import cz.fit.tsm.dto.ImportOutcome;
import cz.fit.tsm.dto.IssuedCredential;
import cz.fit.tsm.dto.StudentImportResultResponse;
import cz.fit.tsm.model.PasswordResetToken;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.model.Enrollment;
import cz.fit.tsm.model.EnrollmentStatus;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.ProjectRepository;
import cz.fit.tsm.repository.ServerOperationCourseRepository;
import cz.fit.tsm.repository.ServerOperationProjectRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.UserRepository;
import cz.fit.tsm.service.csv.ParsedStudentCsv;
import cz.fit.tsm.service.csv.ParsedStudentRow;
import cz.fit.tsm.dto.StudentImportDiff;
import cz.fit.tsm.service.StudentImportDiffService;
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
	private StudentImportDiffService diffService;
	private UserRepository userRepositoryForApproval;
	private CourseRepository courseRepository;
	private ServerOperationRepository operationRepository;
	private StudentImportService service;

	@BeforeEach
	void setUp() {
		userRepository = Mockito.mock(UserRepository.class);
		enrollmentRepository = Mockito.mock(EnrollmentRepository.class);
		operationCourseRepository = Mockito.mock(ServerOperationCourseRepository.class);
		passwordEncoder = new BCryptPasswordEncoder();
		tokenService = Mockito.mock(PasswordResetTokenService.class);
		diffService = Mockito.mock(StudentImportDiffService.class);
		userRepositoryForApproval = Mockito.mock(UserRepository.class);
		courseRepository = Mockito.mock(CourseRepository.class);
		operationRepository = Mockito.mock(ServerOperationRepository.class);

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
 when(diffService.diff(any(), any())).thenReturn(new StudentImportDiff(List.of(), List.of(), List.of(), List.of()));

		StudentRowImporter rowImporter = new StudentRowImporter(
			userRepository, enrollmentRepository, passwordEncoder, tokenService,
			new org.springframework.mock.env.MockEnvironment());
		service = new StudentImportService(rowImporter, courseRepository,
			new StudentCsvParser(), operationRepository, operationCourseRepository,
			diffService, userRepositoryForApproval,
			enrollmentRepository,
				org.mockito.Mockito.mock(CourseMutationGuard.class),
				org.mockito.Mockito.mock(PendingOperationGuard.class),
				org.mockito.Mockito.mock(StudentEmailService.class),
				org.mockito.Mockito.mock(AuditService.class),
				org.mockito.Mockito.mock(StudentProvisioningService.class),
				org.mockito.Mockito.mock(jakarta.persistence.EntityManager.class));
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
	StudentDeletionView studentDeletionView = Mockito.mock(StudentDeletionView.class);
		FolderProvisioningView folderProvisioningView = Mockito.mock(FolderProvisioningView.class);
		SubmissionScanView submissionScanView = Mockito.mock(SubmissionScanView.class);
		EnrollmentRepository enrollmentRepo = Mockito.mock(EnrollmentRepository.class);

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
				teamProvisioningView, studentDeletionView, folderProvisioningView, submissionScanView, enrollmentRepo,
				null, null, org.mockito.Mockito.mock(AuditService.class),
				org.mockito.Mockito.mock(StudentEmailService.class),
				org.mockito.Mockito.mock(CourseArchiveView.class),
				org.mockito.Mockito.mock(PasswordResetTokenService.class),
				org.mockito.Mockito.mock(SshRecoveryEmailService.class),
				org.mockito.Mockito.mock(StudentProvisioningService.class),
				org.mockito.Mockito.mock(StudentProvisioningView.class));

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

	@Test
	void executeApproved_marksRemovedStudentsForRemoval() {
		// A student with admission A999 is in the roster but NOT in the CSV → removed
		User removedStudent = existing("A999", "removed@x.com", "removedLogin");
		when(userRepositoryForApproval.findByUsername("removedLogin"))
			.thenReturn(Optional.of(removedStudent));

		// Stub the diff to return this login as removed
		StudentImportDiff diffWithRemoved = new StudentImportDiff(
			List.of(),
			List.of("removedLogin"),
			List.of(),
			List.of());
		when(diffService.diff(any(), any())).thenReturn(diffWithRemoved);

		// CSV has only one student (A100), so A999 is removed
		ParsedStudentCsv parsed = new ParsedStudentCsv(List.of(
			new ParsedStudentRow(1, "Ann", "Lee", "A100", "ann@x.com", "ann", "2024")), List.of());

		service.executeApproved(COURSE_ID, pendingImportOp(parsed));

		// Verify the removed student was saved with MARKED_FOR_REMOVAL status
		verify(userRepositoryForApproval).save(argThat(u -> u.getStatus() == UserStatus.MARKED_FOR_REMOVAL));
		assertEquals(UserStatus.MARKED_FOR_REMOVAL, removedStudent.getStatus());

		// Invariant (spec §6.1 / Q3): removed students are MARKED only — never deleted, never unenrolled.
		verify(userRepositoryForApproval, never()).delete(any());
		verify(userRepositoryForApproval, never()).deleteById(any());
		verify(enrollmentRepository, never()).delete(any());
		verify(enrollmentRepository, never()).deleteById(any());
	}

	@Test
	void executeApproved_removedStudentActiveInAnotherCourse_withdrawsNotMarkedForRemoval() {
		// F17 origin fix: a student dropped from THIS course's CSV but still ACTIVE
		// in another course must NOT be globally MARKED_FOR_REMOVAL (that would lock
		// them out of the other course). Instead this course's enrollment is
		// WITHDRAWN and the account stays ACTIVE.
		User removedStudent = existing("A777", "both@x.com", "bothLogin");
		UUID bothId = UUID.randomUUID();
		setId(removedStudent, bothId);
		when(userRepositoryForApproval.findByUsername("bothLogin"))
				.thenReturn(Optional.of(removedStudent));

		StudentImportDiff diffWithRemoved = new StudentImportDiff(
				List.of(),
				List.of("bothLogin"),
				List.of(),
				List.of());
		when(diffService.diff(any(), any())).thenReturn(diffWithRemoved);

		// bothLogin is ACTIVE in ANOTHER course.
		when(enrollmentRepository.existsByStudentIdAndStatusAndCourseIdNot(
				bothId, EnrollmentStatus.ACTIVE, COURSE_ID)).thenReturn(true);
		// This course's enrollment row (to be withdrawn).
		Enrollment here = new Enrollment(COURSE_ID, bothId);
		when(enrollmentRepository.findByCourseIdAndStudentId(COURSE_ID, bothId))
				.thenReturn(Optional.of(here));

		ParsedStudentCsv parsed = new ParsedStudentCsv(List.of(
				new ParsedStudentRow(1, "Ann", "Lee", "A100", "ann@x.com", "ann", "2024")), List.of());

		service.executeApproved(COURSE_ID, pendingImportOp(parsed));

		// Account stays ACTIVE — NOT marked for removal.
		assertEquals(UserStatus.ACTIVE, removedStudent.getStatus());
		verify(userRepositoryForApproval, never())
				.save(argThat(u -> u.getStatus() == UserStatus.MARKED_FOR_REMOVAL));
		// This course's enrollment is WITHDRAWN (row kept).
		assertEquals(EnrollmentStatus.WITHDRAWN, here.getStatus());
		verify(enrollmentRepository).save(here);
		verify(enrollmentRepository, never()).delete(any());
	}

	@Test
	void executeApproved_reappearingMarkedStudent_isReactivated() {
		// A student who was MARKED_FOR_REMOVAL reappears in the new CSV (added) → restored to ACTIVE
		User backStudent = existing("A888", "back@x.com", "backLogin");
		setId(backStudent, UUID.randomUUID());
		backStudent.markForRemoval();
		when(userRepositoryForApproval.findByUsername("backLogin"))
				.thenReturn(Optional.of(backStudent));

		// Stub the diff to return this login as added (student reappears in CSV)
		StudentImportDiff diffWithAdded = new StudentImportDiff(
				List.of("backLogin"),
				List.of(),
				List.of(),
				List.of());
		when(diffService.diff(any(), any())).thenReturn(diffWithAdded);

		// CSV has the reappearing student
		ParsedStudentCsv parsed = new ParsedStudentCsv(List.of(
				new ParsedStudentRow(1, "Back", "Student", "A888", "back@x.com", "backLogin", "2024")), List.of());

		service.executeApproved(COURSE_ID, pendingImportOp(parsed));

		// Verify the reappearing student was saved with ACTIVE status
		verify(userRepositoryForApproval).save(argThat(u -> u.getStatus() == UserStatus.ACTIVE));
		assertEquals(UserStatus.ACTIVE, backStudent.getStatus());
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

	/**
	 * An ACTIVE student who appears in the {@code unchanged} bucket should NOT be
	 * saved by the un-mark loop (the guard {@code status == MARKED_FOR_REMOVAL}
	 * skips them). This test proves the no-op guard works.
	 */
	@Test
	void executeApproved_reappearingActiveStudent_notReSaved() {
		User activeStudent = existing("A777", "active@x.com", "activeLogin");
		setId(activeStudent, UUID.randomUUID());
		// Status is already ACTIVE from existing(...)
		when(userRepositoryForApproval.findByUsername("activeLogin"))
			.thenReturn(Optional.of(activeStudent));

		// Student appears in unchanged — not in added/removed
		StudentImportDiff diffWithUnchanged = new StudentImportDiff(
			List.of(),
			List.of(),
			List.of(),
			List.of("activeLogin"));
		when(diffService.diff(any(), any())).thenReturn(diffWithUnchanged);

		ParsedStudentCsv parsed = new ParsedStudentCsv(List.of(
			new ParsedStudentRow(1, "Active", "Student", "A777", "active@x.com", "activeLogin", "2024")), List.of());

		service.executeApproved(COURSE_ID, pendingImportOp(parsed));

		// The un-mark loop should NOT save an already-ACTIVE student
		verify(userRepositoryForApproval, never()).save(argThat(u -> "activeLogin".equals(u.getUsername())));
	}

	/**
	 * In a single approved import: student X is in the {@code removed} bucket
	 * (ACTIVE → should be MARKED_FOR_REMOVAL) AND student Y starts as
	 * MARKED_FOR_REMOVAL and is in the {@code added} bucket (→ should be
	 * un-marked to ACTIVE). Both paths coexist correctly.
	 */
	@Test
	void executeApproved_marksRemovedAndUnmarksReappearing_sameImport() {
		// X: currently ACTIVE, will be marked for removal
		User studentX = existing("A666", "x@x.com", "studentX");
		setId(studentX, UUID.randomUUID());
		when(userRepositoryForApproval.findByUsername("studentX"))
			.thenReturn(Optional.of(studentX));

		// Y: already MARKED_FOR_REMOVAL, will be reactivated
		User studentY = existing("A555", "y@x.com", "studentY");
		setId(studentY, UUID.randomUUID());
		studentY.markForRemoval();
		when(userRepositoryForApproval.findByUsername("studentY"))
			.thenReturn(Optional.of(studentY));

		// Diff: X in removed, Y in added
		StudentImportDiff diff = new StudentImportDiff(
			List.of("studentY"),
			List.of("studentX"),
			List.of(),
			List.of());
		when(diffService.diff(any(), any())).thenReturn(diff);

		ParsedStudentCsv parsed = new ParsedStudentCsv(List.of(
			new ParsedStudentRow(1, "Y", "Student", "A555", "y@x.com", "studentY", "2024")), List.of());

		service.executeApproved(COURSE_ID, pendingImportOp(parsed));

		// X should be saved as MARKED_FOR_REMOVAL
		verify(userRepositoryForApproval).save(argThat(u ->
			"studentX".equals(u.getUsername()) && u.getStatus() == UserStatus.MARKED_FOR_REMOVAL));

		// Y should be saved as ACTIVE (un-marked)
		verify(userRepositoryForApproval).save(argThat(u ->
			"studentY".equals(u.getUsername()) && u.getStatus() == UserStatus.ACTIVE));
	}
	// ── Task 5: credential-bearing history selection and late reconciliation ──

	private ServerOperation storedOperation(UUID opId, ServerOperationType type, String result, boolean failed,
			UUID requestedBy, Instant executedAt) {
		ServerOperation op = new ServerOperation(type, Map.of(), ServerOperationStatus.APPROVED, requestedBy);
		setField(op, "id", opId);
		if (failed) {
			op.markFailed(result);
		} else {
			op.markCompleted(result);
		}
		setField(op, "executedAt", executedAt);
		return op;
	}

	private void stubOwnedCourse(UUID teacherId) {
		when(courseRepository.findByIdAndTeacherId(COURSE_ID, teacherId))
			.thenReturn(Optional.of(new Course(teacherId, "C", "D", "2024", CourseStatus.APPROVED)));
	}

	private static void setField(Object target, String name, Object value) {
		try {
			java.lang.reflect.Field f = target.getClass().getDeclaredField(name);
			f.setAccessible(true);
			f.set(target, value);
		} catch (ReflectiveOperationException e) {
			throw new RuntimeException(e);
		}
	}

	@Test
	void failedLegacyEnvelope_roundTripsThroughOwnerDownloadAndEmailBatchSelection() {
		UUID teacher = UUID.randomUUID();
		UUID opId = UUID.randomUUID();
		IssuedCredential cred = new IssuedCredential("ann", "https://set.example/reset?token=one");
		StudentImportService.ImportExecutionResult failed = new StudentImportService.ImportExecutionResult(
				new StudentImportResultResponse(1, 0, 0, 0, 1, List.of(
						new cz.fit.tsm.dto.StudentImportRowOutcome(1, ImportOutcome.CREATED, "ok", "ann"),
						new cz.fit.tsm.dto.StudentImportRowOutcome(2, ImportOutcome.ERROR, "emailTaken", "bob")), null),
				List.of(cred), null);
		ServerOperation op = storedOperation(opId, ServerOperationType.IMPORT_STUDENTS,
				StudentImportExecutionResultCodec.encode(failed), true, teacher, Instant.parse("2026-01-01T00:00:00Z"));
		when(operationCourseRepository.findAllByCourseId(COURSE_ID))
				.thenReturn(List.of(new ServerOperationCourse(opId, COURSE_ID)));
		when(operationRepository.findById(opId)).thenReturn(Optional.of(op));
		stubOwnedCourse(teacher);

		assertEquals(Optional.of(opId), service.latestCredentialImportOperationId(COURSE_ID, teacher));
		assertEquals(List.of(cred), service.credentialsFor(COURSE_ID, teacher));
	}

	@Test
	void newerFailedWithoutCredentialsOrOsOnlyOperation_doesNotMaskEarlierCredentialBatch() {
		UUID teacher = UUID.randomUUID();
		UUID credentialOpId = UUID.randomUUID();
		UUID noCredentialOpId = UUID.randomUUID();
		UUID osOnlyOpId = UUID.randomUUID();
		IssuedCredential cred = new IssuedCredential("ann", "https://set.example/reset?token=one");
		StudentImportService.ImportExecutionResult failed = new StudentImportService.ImportExecutionResult(
				new StudentImportResultResponse(1, 0, 0, 0, 1, List.of(
						new cz.fit.tsm.dto.StudentImportRowOutcome(1, ImportOutcome.CREATED, "ok", "ann")), null),
				List.of(cred), null);
		ServerOperation old = storedOperation(credentialOpId, ServerOperationType.IMPORT_STUDENTS,
				StudentImportExecutionResultCodec.encode(failed), true, teacher, Instant.parse("2026-01-01T00:00:00Z"));
		ServerOperation newerNoCreds = storedOperation(noCredentialOpId, ServerOperationType.IMPORT_STUDENTS,
				"Import execution failed: boom", true, teacher, Instant.parse("2026-01-02T00:00:00Z"));
		ServerOperation osOnly = storedOperation(osOnlyOpId, ServerOperationType.PROVISION_STUDENTS,
				"{\"kind\":\"student_provisioning\",\"version\":1}", false, teacher,
				Instant.parse("2026-01-03T00:00:00Z"));

		when(operationCourseRepository.findAllByCourseId(COURSE_ID)).thenReturn(List.of(
				new ServerOperationCourse(credentialOpId, COURSE_ID),
				new ServerOperationCourse(noCredentialOpId, COURSE_ID),
				new ServerOperationCourse(osOnlyOpId, COURSE_ID)));
		when(operationRepository.findById(credentialOpId)).thenReturn(Optional.of(old));
		when(operationRepository.findById(noCredentialOpId)).thenReturn(Optional.of(newerNoCreds));
		when(operationRepository.findById(osOnlyOpId)).thenReturn(Optional.of(osOnly));
		stubOwnedCourse(teacher);

		assertEquals(Optional.of(credentialOpId), service.latestCredentialImportOperationId(COURSE_ID, teacher));
		assertEquals(List.of(cred), service.credentialsFor(COURSE_ID, teacher));
	}

	@Test
	void existingCompletedLineFormatResult_stillReadableByOwner() {
		UUID teacher = UUID.randomUUID();
		UUID opId = UUID.randomUUID();
		List<IssuedCredential> creds = List.of(
				new IssuedCredential("ann", "https://set.example/reset?token=old"));
		ServerOperation old = storedOperation(opId, ServerOperationType.IMPORT_STUDENTS,
				IssuedCredentialCodec.encode(creds), false, teacher, Instant.parse("2026-01-01T00:00:00Z"));
		when(operationCourseRepository.findAllByCourseId(COURSE_ID))
				.thenReturn(List.of(new ServerOperationCourse(opId, COURSE_ID)));
		when(operationRepository.findById(opId)).thenReturn(Optional.of(old));
		stubOwnedCourse(teacher);

		assertEquals(Optional.of(opId), service.latestCredentialImportOperationId(COURSE_ID, teacher));
		assertEquals(creds, service.credentialsFor(COURSE_ID, teacher));
	}

	@Test
	void wrongOwner_isDeniedBothSelectionAndDownload() {
		UUID other = UUID.randomUUID();
		when(courseRepository.findByIdAndTeacherId(COURSE_ID, other)).thenReturn(Optional.empty());

		ResponseStatusException selection = assertThrows(ResponseStatusException.class,
				() -> service.latestCredentialImportOperationId(COURSE_ID, other));
		ResponseStatusException download = assertThrows(ResponseStatusException.class,
				() -> service.credentialsFor(COURSE_ID, other));

		assertEquals(HttpStatus.NOT_FOUND, selection.getStatusCode());
		assertEquals(HttpStatus.NOT_FOUND, download.getStatusCode());
	}

	@Test
	void executeApproved_lateRosterDiffFailure_preservesIssuedCredentialAndExplicitErrorOutcome() {
		ParsedStudentCsv parsed = new ParsedStudentCsv(List.of(
				new ParsedStudentRow(1, "Ann", "Lee", "A100", "ann@x.com", "ann", "2024")), List.of());
		when(diffService.diff(any(), any())).thenThrow(new RuntimeException("diff boom"));

		StudentImportService.ImportExecutionResult result =
				service.executeApproved(COURSE_ID, pendingImportOp(parsed));

		assertNotNull(result.reconciliationError());
		assertTrue(result.reconciliationError().toLowerCase().contains("reconciliation"));
		assertEquals(1, result.response().created());
		assertEquals(1, result.credentials().size());
		assertEquals("ann", result.credentials().get(0).login());
		assertTrue(result.credentials().get(0).setPasswordUrl().contains("/set-password?token="));
	}

}
