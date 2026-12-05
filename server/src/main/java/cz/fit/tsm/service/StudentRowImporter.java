package cz.fit.tsm.service;

import java.util.Optional;
import java.util.UUID;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import cz.fit.tsm.dto.GeneratedCredential;
import cz.fit.tsm.dto.ImportOutcome;
import cz.fit.tsm.dto.StudentImportRowOutcome;
import cz.fit.tsm.model.Enrollment;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.UserRepository;
import cz.fit.tsm.service.csv.ParsedStudentRow;

/**
 * Imports a single validated student row in its own transaction.
 *
 * <p>Each call to {@link #importRow} runs with
 * {@link Propagation#REQUIRES_NEW} so one row's failure (e.g. a constraint
 * violation) rolls back only that row — the good rows imported before and after
 * it still commit. The orchestrating {@link StudentImportService} loops over the
 * rows and collects the outcomes.
 */
@Component
public class StudentRowImporter {

	private final UserRepository userRepository;
	private final EnrollmentRepository enrollmentRepository;
	private final PasswordEncoder passwordEncoder;
	private final PasswordGenerator passwordGenerator;

	public StudentRowImporter(UserRepository userRepository, EnrollmentRepository enrollmentRepository,
			PasswordEncoder passwordEncoder, PasswordGenerator passwordGenerator) {
		this.userRepository = userRepository;
		this.enrollmentRepository = enrollmentRepository;
		this.passwordEncoder = passwordEncoder;
		this.passwordGenerator = passwordGenerator;
	}

	/**
	 * Result of importing one row: the per-row outcome and, only when a new user
	 * was created, the plaintext credential for the teacher's one-time file.
	 */
	public record ImportRowResult(StudentImportRowOutcome outcome, GeneratedCredential credential) {
	}

	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public ImportRowResult importRow(UUID courseId, ParsedStudentRow row) {
		// Identity is keyed on email (the import's stable key).
		Optional<User> existing = userRepository.findByEmail(row.email());

		// The requested login must be free, or held by this same user. The check is
		// case-insensitive and runs for BOTH create and update: the username unique
		// index is case-sensitive, so without this a case-only variant (e.g. "Taken"
		// vs "taken") would silently create a near-duplicate login on the create path.
		Optional<User> loginHolder = userRepository.findByUsernameIgnoreCase(row.login());
		boolean heldByDifferentUser = loginHolder.isPresent()
				&& !(existing.isPresent() && loginHolder.get().getEmail().equals(existing.get().getEmail()));
		if (heldByDifferentUser) {
			return new ImportRowResult(
					new StudentImportRowOutcome(row.rowNumber(), ImportOutcome.ERROR, "f1.import.row.loginTaken",
							row.login()),
					null);
		}

		if (existing.isPresent()) {
			return updateExisting(courseId, row, existing.get());
		}
		return createNew(courseId, row);
	}

	private ImportRowResult createNew(UUID courseId, ParsedStudentRow row) {
		String plaintext = passwordGenerator.generate();
		User user = new User(row.firstName(), row.lastName(), row.email(),
				passwordEncoder.encode(plaintext), UserRole.STUDENT, row.login(), UserStatus.ACTIVE);
		User saved = userRepository.save(user);
		enrol(courseId, saved.getId());
		return new ImportRowResult(
				new StudentImportRowOutcome(row.rowNumber(), ImportOutcome.CREATED, "f1.import.row.created",
						row.login()),
				new GeneratedCredential(row.login(), plaintext));
	}

	private ImportRowResult updateExisting(UUID courseId, ParsedStudentRow row, User user) {
		// Login-conflict is already checked in importRow (covers both paths).
		user.updateProfile(row.firstName(), row.lastName(), row.login());
		user.activate();
		userRepository.save(user);

		boolean alreadyEnrolled = enrollmentRepository.existsByCourseIdAndStudentId(courseId, user.getId());
		if (alreadyEnrolled) {
			return new ImportRowResult(
					new StudentImportRowOutcome(row.rowNumber(), ImportOutcome.UPDATED_ALREADY_ENROLLED,
							"f1.import.row.updatedAlreadyEnrolled", row.login()),
					null);
		}
		enrol(courseId, user.getId());
		return new ImportRowResult(
				new StudentImportRowOutcome(row.rowNumber(), ImportOutcome.UPDATED_ENROLLED,
						"f1.import.row.updatedEnrolled", row.login()),
				null);
	}

	private void enrol(UUID courseId, UUID studentId) {
		if (!enrollmentRepository.existsByCourseIdAndStudentId(courseId, studentId)) {
			enrollmentRepository.save(new Enrollment(courseId, studentId));
		}
	}
}
