package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import cz.fit.tsm.dto.ImportOutcome;
import cz.fit.tsm.model.Enrollment;
import cz.fit.tsm.model.EnrollmentStatus;
import cz.fit.tsm.model.PasswordResetToken;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.UserRepository;
import cz.fit.tsm.service.csv.ParsedStudentRow;

/**
 * Unit tests for {@link StudentRowImporter} under the C4 identity model: a row is
 * matched to an existing student by {@code admission_number} (not email); email
 * stays UNIQUE, so a row whose email already belongs to a DIFFERENT student is an
 * ERROR; and the login-collision guard compares by persisted {@code id}.
 */
class StudentRowImporterTest {

	private static final UUID COURSE_ID = UUID.randomUUID();

	private UserRepository userRepository;
	private EnrollmentRepository enrollmentRepository;
	private PasswordResetTokenService tokenService;
	private PasswordEncoder passwordEncoder;
	private StudentRowImporter importer;

	@BeforeEach
	void setUp() {
		userRepository = Mockito.mock(UserRepository.class);
		enrollmentRepository = Mockito.mock(EnrollmentRepository.class);
		passwordEncoder = new BCryptPasswordEncoder();
		tokenService = Mockito.mock(PasswordResetTokenService.class);

		when(userRepository.findByAdmissionNumber(anyString())).thenReturn(Optional.empty());
		when(userRepository.findByEmail(anyString())).thenReturn(Optional.empty());
		when(userRepository.findByUsernameIgnoreCase(anyString())).thenReturn(Optional.empty());
		when(enrollmentRepository.existsByCourseIdAndStudentId(any(), any())).thenReturn(false);
		when(userRepository.save(any(User.class))).thenAnswer(inv -> {
			User u = inv.getArgument(0);
			if (u.getId() == null) {
				setId(u, UUID.randomUUID());
			}
			return u;
		});
		when(tokenService.issueFor(any())).thenAnswer(inv ->
				new PasswordResetToken(inv.getArgument(0), "tok", Instant.now().plusSeconds(3600)));
		when(tokenService.setPasswordUrl(anyString()))
				.thenAnswer(inv -> "http://localhost/set-password?token=" + inv.getArgument(0));

		// Default: no active profile (prod-like) — unusable-secret + set-password link.
		importer = new StudentRowImporter(userRepository, enrollmentRepository, passwordEncoder, tokenService,
				new MockEnvironment());
	}

	/** Rebuilds the importer with the given active Spring profiles. */
	private void importerWithProfiles(String... profiles) {
		importer = new StudentRowImporter(userRepository, enrollmentRepository, passwordEncoder, tokenService,
				new MockEnvironment().withProperty("spring.profiles.active", String.join(",", profiles)));
	}

	private static ParsedStudentRow row(int n, String admissionNumber, String email, String login) {
		return new ParsedStudentRow(n, "First", "Last", admissionNumber, email, login, "2024");
	}

	/** Builds a persisted-looking user (with an id) for identity/collision stubs. */
	private static User persisted(UUID id, String admissionNumber, String email, String username) {
		User u = new User("Old", "Name", email, "$2a$10$oldhasholdhasholdhasholdhasholdhasholdhasholdha",
				UserRole.STUDENT, username, UserStatus.ACTIVE, admissionNumber, "2020");
		setId(u, id);
		return u;
	}

	private static void setId(User u, UUID id) {
		try {
			Field f = User.class.getDeclaredField("id");
			f.setAccessible(true);
			f.set(u, id);
		}
		catch (ReflectiveOperationException e) {
			throw new RuntimeException(e);
		}
	}

	@Test
	void newAdmissionNumber_createsUserAndIssuesLink() {
		var result = importer.importRow(COURSE_ID, row(1, "A100", "sam@x.com", "sam"));

		assertEquals(ImportOutcome.CREATED, result.outcome().outcome());
		assertNotNull(result.credential());
		ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
		verify(userRepository).save(saved.capture());
		assertEquals("A100", saved.getValue().getAdmissionNumber());
		assertEquals("2024", saved.getValue().getSinceWhen());
		assertEquals("sam@x.com", saved.getValue().getEmail());
		// Prod-like (no dev profile): the stored hash is an unusable secret, so the
		// known convenience password must NOT authenticate.
		assertEquals(false, passwordEncoder.matches(StudentRowImporter.DEV_IMPORT_PASSWORD,
				saved.getValue().getPasswordHash()));
	}

	@Test
	void devProfile_createsUserWithKnownPassword() {
		// In the `dev` profile only, an imported student gets the known convenience
		// password so a local operator can log in as them immediately.
		importerWithProfiles("dev");

		var result = importer.importRow(COURSE_ID, row(1, "A100", "sam@x.com", "sam"));

		assertEquals(ImportOutcome.CREATED, result.outcome().outcome());
		ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
		verify(userRepository).save(saved.capture());
		// The stored hash authenticates against the known dev password, and the
		// account is already ACTIVE — so login works with no set-password step.
		assertEquals(true, passwordEncoder.matches(StudentRowImporter.DEV_IMPORT_PASSWORD,
				saved.getValue().getPasswordHash()));
		assertEquals(UserStatus.ACTIVE, saved.getValue().getStatus());
	}

	@Test
	void nonDevProfile_preservesUnusableSecret() {
		// A non-dev profile (e.g. prod) must keep the unusable-secret path: the known
		// convenience password must never authenticate an imported student.
		importerWithProfiles("prod");

		importer.importRow(COURSE_ID, row(1, "A100", "sam@x.com", "sam"));

		ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
		verify(userRepository).save(saved.capture());
		assertEquals(false, passwordEncoder.matches(StudentRowImporter.DEV_IMPORT_PASSWORD,
				saved.getValue().getPasswordHash()));
	}

	@Test
	void existingAdmissionNumber_updatesByAdmissionNumberNotEmail() {
		// Same person (A100) whose email CHANGED in admissions. Identity must match
		// on admission_number and the email must be updated on the existing user.
		User existing = persisted(UUID.randomUUID(), "A100", "old@x.com", "oldlogin");
		when(userRepository.findByAdmissionNumber("A100")).thenReturn(Optional.of(existing));

		var result = importer.importRow(COURSE_ID, row(1, "A100", "new@x.com", "newlogin"));

		assertEquals(ImportOutcome.UPDATED_ENROLLED, result.outcome().outcome());
		assertNull(result.credential());
		assertEquals("new@x.com", existing.getEmail());
		assertEquals("newlogin", existing.getUsername());
		assertEquals("2024", existing.getSinceWhen());
	}

	@Test
	void reappearingStudent_withWithdrawnEnrollment_isReactivated() {
		// F17: a student whose enrollment in THIS course was WITHDRAWN (removed from a
		// prior CSV) reappears in the new import. The existing WITHDRAWN row must be
		// REACTIVATED (ACTIVE) — not left stale, and never duplicated.
		UUID studentId = UUID.randomUUID();
		User existing = persisted(studentId, "A100", "a@x.com", "login100");
		when(userRepository.findByAdmissionNumber("A100")).thenReturn(Optional.of(existing));

		// A WITHDRAWN enrollment row already exists for this course+student.
		Enrollment withdrawn = new Enrollment(COURSE_ID, studentId);
		withdrawn.withdraw(Instant.now());
		when(enrollmentRepository.existsByCourseIdAndStudentId(COURSE_ID, studentId)).thenReturn(true);
		when(enrollmentRepository.findByCourseIdAndStudentId(COURSE_ID, studentId))
				.thenReturn(Optional.of(withdrawn));

		importer.importRow(COURSE_ID, row(1, "A100", "a@x.com", "login100"));

		// The existing row is reactivated (ACTIVE) and saved; no new Enrollment created.
		assertEquals(EnrollmentStatus.ACTIVE, withdrawn.getStatus());
		verify(enrollmentRepository).save(withdrawn);
	}

	@Test
	void reappearingStudent_withCompletedEnrollment_isNotReactivated() {
		// S2: a COMPLETED enrollment (the course was ARCHIVED, flipping the row to
		// COMPLETED) must NOT be flipped back to ACTIVE by a re-import. Only WITHDRAWN
		// rows (a deliberately-dropped student reappearing) are reactivated. Returning a
		// course to ACTIVE is the UNARCHIVE path's job, not an import's.
		UUID studentId = UUID.randomUUID();
		User existing = persisted(studentId, "A100", "a@x.com", "login100");
		when(userRepository.findByAdmissionNumber("A100")).thenReturn(Optional.of(existing));

		Enrollment completed = new Enrollment(COURSE_ID, studentId);
		completed.complete(Instant.now());
		when(enrollmentRepository.existsByCourseIdAndStudentId(COURSE_ID, studentId)).thenReturn(true);
		when(enrollmentRepository.findByCourseIdAndStudentId(COURSE_ID, studentId))
				.thenReturn(Optional.of(completed));

		importer.importRow(COURSE_ID, row(1, "A100", "a@x.com", "login100"));

		// The COMPLETED row is left untouched — never reactivated, never saved.
		assertEquals(EnrollmentStatus.COMPLETED, completed.getStatus());
		verify(enrollmentRepository, never()).save(completed);
	}

	@Test
	void newAdmissionNumber_emailTakenByDifferentStudent_isError() {
		// Email stays UNIQUE: a NEW admission_number whose email already belongs to
		// a different student cannot be inserted, so it is reported as an error row.
		when(userRepository.findByAdmissionNumber("A999")).thenReturn(Optional.empty());
		when(userRepository.findByEmail("dup@x.com"))
				.thenReturn(Optional.of(persisted(UUID.randomUUID(), "A100", "dup@x.com", "other")));

		var result = importer.importRow(COURSE_ID, row(1, "A999", "dup@x.com", "newlogin"));

		assertEquals(ImportOutcome.ERROR, result.outcome().outcome());
		assertEquals("f1.import.row.emailTaken", result.outcome().messageKey());
		verify(userRepository, never()).save(any(User.class));
	}

	@Test
	void updateSameAdmissionNumber_keepingOwnEmail_isNotEmailTaken() {
		// The existing student (A100) keeps their own email — the email collision
		// guard must NOT fire against themselves (findByEmail returns the same user).
		UUID id = UUID.randomUUID();
		User existing = persisted(id, "A100", "sam@x.com", "sam");
		when(userRepository.findByAdmissionNumber("A100")).thenReturn(Optional.of(existing));
		when(userRepository.findByEmail("sam@x.com")).thenReturn(Optional.of(existing));

		var result = importer.importRow(COURSE_ID, row(1, "A100", "sam@x.com", "sam"));

		assertEquals(ImportOutcome.UPDATED_ENROLLED, result.outcome().outcome());
	}

	@Test
	void updateChangingEmailToAnotherStudents_isError() {
		// Continuing student A100 is re-imported with an email that now belongs to a
		// DIFFERENT student. Email stays UNIQUE, so writing it would violate the index:
		// report emailTaken rather than let the constraint blow up (spec §6).
		UUID id = UUID.randomUUID();
		User existing = persisted(id, "A100", "sam@x.com", "sam");
		when(userRepository.findByAdmissionNumber("A100")).thenReturn(Optional.of(existing));
		when(userRepository.findByEmail("dup@x.com"))
				.thenReturn(Optional.of(persisted(UUID.randomUUID(), "A200", "dup@x.com", "other")));

		var result = importer.importRow(COURSE_ID, row(1, "A100", "dup@x.com", "sam"));

		assertEquals(ImportOutcome.ERROR, result.outcome().outcome());
		assertEquals("f1.import.row.emailTaken", result.outcome().messageKey());
		verify(userRepository, never()).save(any(User.class));
	}

	@Test
	void loginTakenByDifferentUser_isError() {
		// The derived login is already held by a DIFFERENT user (by id) — error.
		when(userRepository.findByAdmissionNumber("A100")).thenReturn(Optional.empty());
		when(userRepository.findByUsernameIgnoreCase("taken"))
				.thenReturn(Optional.of(persisted(UUID.randomUUID(), "A200", "other@x.com", "taken")));

		var result = importer.importRow(COURSE_ID, row(1, "A100", "sam@x.com", "taken"));

		assertEquals(ImportOutcome.ERROR, result.outcome().outcome());
		assertEquals("f1.import.row.loginTaken", result.outcome().messageKey());
		verify(userRepository, never()).save(any(User.class));
	}

	@Test
	void loginHeldBySameUser_isAllowed() {
		// The login holder IS the same user we matched by admission_number (same id)
		// — re-importing an unchanged student must not trip the login guard.
		UUID id = UUID.randomUUID();
		User existing = persisted(id, "A100", "sam@x.com", "sam");
		when(userRepository.findByAdmissionNumber("A100")).thenReturn(Optional.of(existing));
		when(userRepository.findByUsernameIgnoreCase("sam")).thenReturn(Optional.of(existing));
		when(userRepository.findByEmail("sam@x.com")).thenReturn(Optional.of(existing));

		var result = importer.importRow(COURSE_ID, row(1, "A100", "sam@x.com", "sam"));

		assertEquals(ImportOutcome.UPDATED_ENROLLED, result.outcome().outcome());
	}

	// --- Per-row isolation contract (the seam the batch orchestrator relies on) ---
	//
	// The orchestrator (StudentImportService.executeApprovedInternal and the new
	// enrollNow) loops over rows and catches a thrown importRow so one bad row never
	// aborts the batch. That continue-on-failure behaviour is unit-tested elsewhere.
	// What makes the GOOD rows' writes survive a bad row is that importRow runs in
	// its OWN REQUIRES_NEW transaction, so the bad row's partial writes roll back in
	// a nested transaction without poisoning the others. A full DB rollback proof
	// would need a live Postgres (no integration-DB harness exists in this project).
	// These two guards pin the two halves of the contract that ARE provable without
	// one: (1) the REQUIRES_NEW annotation is present on the exact method that does
	// the work, and (2) a failure propagates OUT of importRow so the loop can catch
	// it per row. Mirrors ServerOperationFeedbackTest.executeApproved_isRequiresNew,
	// which guards the sibling approval entry point the same way.

	@Test
	void importRow_isRequiresNew_soOneRowFailureRollsBackOnlyThatRow() throws Exception {
		Method importRow = StudentRowImporter.class.getDeclaredMethod(
				"importRow", UUID.class, ParsedStudentRow.class);
		Transactional tx = importRow.getAnnotation(Transactional.class);
		assertNotNull(tx, "importRow must be @Transactional so a failed row rolls back on its own");
		assertEquals(Propagation.REQUIRES_NEW, tx.propagation(),
				"importRow must use REQUIRES_NEW so a bad row's rollback never aborts the good rows");
	}

	@Test
	void importRow_whenPersistenceFails_propagatesSoTheBatchCanCatchPerRow() {
		// A failure the pre-checks cannot foresee (e.g. a DB-level violation on save)
		// must surface as a thrown exception, not be swallowed — that is what lets the
		// orchestrator's per-row try/catch record this row as an error and carry on.
		RuntimeException boom = new RuntimeException("constraint violation on insert");
		when(userRepository.save(any(User.class))).thenThrow(boom);

		RuntimeException thrown = assertThrows(RuntimeException.class,
				() -> importer.importRow(COURSE_ID, row(1, "A100", "sam@x.com", "sam")));
		assertSame(boom, thrown, "importRow must propagate the persistence failure unchanged");
	}

	@Test
	void importRowInRegistration_isMandatory_whileLegacyImportRowKeepsRequiresNew() throws Exception {
		Method legacy = StudentRowImporter.class.getDeclaredMethod(
				"importRow", UUID.class, ParsedStudentRow.class);
		Method immediate = StudentRowImporter.class.getDeclaredMethod(
				"importRowInRegistration", UUID.class, ParsedStudentRow.class);
		Transactional immediateTx = immediate.getAnnotation(Transactional.class);
		assertNotNull(immediateTx, "immediate registration row import must be @Transactional");
		assertEquals(Propagation.MANDATORY, immediateTx.propagation(),
				"immediate registration must join the caller's registration transaction");
		Transactional legacyTx = legacy.getAnnotation(Transactional.class);
		assertNotNull(legacyTx);
		assertEquals(Propagation.REQUIRES_NEW, legacyTx.propagation(),
				"legacy approval import keeps per-row isolation");
	}

	@Test
	void importRowInRegistration_performsSameRowImportLogic() {
		var result = importer.importRowInRegistration(COURSE_ID, row(1, "A100", "sam@x.com", "sam"));
		assertEquals(ImportOutcome.CREATED, result.outcome().outcome());
		assertNotNull(result.credential());
		verify(userRepository).save(any(User.class));
	}
}
