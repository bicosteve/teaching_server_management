package cz.fit.tsm.service;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;
import java.time.Instant;
import java.util.UUID;

import org.springframework.core.env.Environment;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import cz.fit.tsm.dto.ImportOutcome;
import cz.fit.tsm.dto.IssuedCredential;
import cz.fit.tsm.dto.StudentImportRowOutcome;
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
 * Imports a single validated student row.
 *
 * <p>The legacy approval entry point {@link #importRow} runs with
 * {@link Propagation#REQUIRES_NEW} so one row's failure (e.g. a constraint
 * violation) rolls back only that row — good rows imported before and after it
 * still commit. Immediate registration calls
 * {@link #importRowInRegistration} with {@link Propagation#MANDATORY} instead,
 * joining the caller's registration transaction so web rows, credentials and
 * queued OS work commit or roll back together. The orchestrating
 * {@link StudentImportService} loops over the rows and collects outcomes.
 *
 * <p>A newly created user never receives a plaintext password (PR #18 C3): the
 * stored hash is a throwaway random secret the user can never use, and a
 * one-time set-password token is issued instead, surfaced to the teacher as a
 * link.
 */
@Component
public class StudentRowImporter {

    /**
     * Dev-only convenience password. When the {@code dev} Spring profile is
     * active, newly imported students are created with this known password so a
     * local operator can log in as them immediately, without the set-password
     * link flow. See {@link #devProfileActive}.
     */
    static final String DEV_IMPORT_PASSWORD = "password";

    private final UserRepository userRepository;
    private final EnrollmentRepository enrollmentRepository;
    private final PasswordEncoder passwordEncoder;
    private final PasswordResetTokenService passwordResetTokenService;
    private final Environment environment;
    private final SecureRandom random = new SecureRandom();

    public StudentRowImporter(UserRepository userRepository, EnrollmentRepository enrollmentRepository,
            PasswordEncoder passwordEncoder, PasswordResetTokenService passwordResetTokenService,
            Environment environment) {
        this.userRepository = userRepository;
        this.enrollmentRepository = enrollmentRepository;
        this.passwordEncoder = passwordEncoder;
        this.passwordResetTokenService = passwordResetTokenService;
        this.environment = environment;
    }

    /**
     * Result of importing one row: the per-row outcome and, only when a new user
     * was created, the issued set-password credential (login + link) for the
     * teacher's download. No plaintext password is ever present.
     */
    public record ImportRowResult(StudentImportRowOutcome outcome, IssuedCredential credential) {
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ImportRowResult importRow(UUID courseId, ParsedStudentRow row) {
        return importRowInternal(courseId, row);
    }

    /**
     * Immediate-registration entry point: joins the caller's registration
     * transaction (MANDATORY) so web rows, credentials and queued OS work
     * commit or roll back together. Unexpected failures propagate.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public ImportRowResult importRowInRegistration(UUID courseId, ParsedStudentRow row) {
        return importRowInternal(courseId, row);
    }

    private ImportRowResult importRowInternal(UUID courseId, ParsedStudentRow row) {
        // Identity is keyed on admission_number (C4): the admissions office's stable
        // per-student key. A row matches an existing student by admission_number,
        // never by email -- a student's school email can change between imports.
        Optional<User> existing = userRepository.findByAdmissionNumber(row.admissionNumber());

        // The requested login must be free, or held by this same user. The check is
        // case-insensitive and runs for BOTH create and update: the username unique
        // index is case-sensitive, so without this a case-only variant (e.g. "Taken"
        // vs "taken") would silently create a near-duplicate login on the create path.
        // "Same user" is compared by persisted id (the stable identity), not email.
        Optional<User> loginHolder = userRepository.findByUsernameIgnoreCase(row.login());
        boolean heldByDifferentUser = loginHolder.isPresent()
                && !(existing.isPresent() && loginHolder.get().getId().equals(existing.get().getId()));
        if (heldByDifferentUser) {
            return new ImportRowResult(
                    new StudentImportRowOutcome(row.rowNumber(), ImportOutcome.ERROR, "f1.import.row.loginTaken",
                            row.login()),
                    null);
        }

        // Email stays UNIQUE, so the row's email must be free or already held by
        // this same student (matched by admission_number). This guard runs for BOTH
        // paths: a new admission_number whose email is taken would violate the unique
        // index on insert, and a continuing student re-imported with a DIFFERENT
        // student's email would violate it on update (spec §6). "Same student" is
        // compared by persisted id. Report emailTaken instead of letting the DB
        // constraint blow up the transaction.
        Optional<User> emailHolder = userRepository.findByEmail(row.email());
        boolean emailHeldByDifferentUser = emailHolder.isPresent()
                && !(existing.isPresent() && emailHolder.get().getId().equals(existing.get().getId()));
        if (emailHeldByDifferentUser) {
            return new ImportRowResult(
                    new StudentImportRowOutcome(row.rowNumber(), ImportOutcome.ERROR, "f1.import.row.emailTaken",
                            row.login()),
                    null);
        }

        if (existing.isPresent()) {
            return updateExisting(courseId, row, existing.get());
        }
        return createNew(courseId, row);
    }

    private ImportRowResult createNew(UUID courseId, ParsedStudentRow row) {
        // In prod, store a throwaway random secret the student can never use; they
        // set their own password via the set-password link. No plaintext leaves
        // this method. In the `dev` profile only, store a known convenience
        // password instead so a local operator can log in as the imported student
        // immediately (never reachable in prod — guarded by the profile check).
        String rawPassword = devProfileActive() ? DEV_IMPORT_PASSWORD : unusableSecret();
        User user = new User(row.firstName(), row.lastName(), row.email(),
                passwordEncoder.encode(rawPassword), UserRole.STUDENT, row.login(), UserStatus.ACTIVE,
                row.admissionNumber(), row.sinceWhen());
        User saved = userRepository.save(user);
        enrol(courseId, saved.getId());
        PasswordResetToken token = passwordResetTokenService.issueFor(saved.getId());
        return new ImportRowResult(
                new StudentImportRowOutcome(row.rowNumber(), ImportOutcome.CREATED, "f1.import.row.created",
                        row.login()),
                new IssuedCredential(row.login(), passwordResetTokenService.setPasswordUrl(token.getToken())));
    }

    private ImportRowResult updateExisting(UUID courseId, ParsedStudentRow row, User user) {
        // Login- and email-conflict are already checked in importRow (both paths),
        // so the email written here is guaranteed free or this student's own.
        user.updateProfile(row.firstName(), row.lastName(), row.login(), row.email(), row.sinceWhen());
        user.activate();
        userRepository.save(user);

        boolean alreadyEnrolled = enrollmentRepository.existsByCourseIdAndStudentId(courseId, user.getId());
        if (alreadyEnrolled) {
            // F17: an existing enrollment may be WITHDRAWN (the student was removed from
            // a prior CSV and has now reappeared). Reactivate the kept row so the course
            // roster is coherent again; never create a duplicate row. Only WITHDRAWN is
            // reactivated — a COMPLETED row (the course was archived) must stay COMPLETED;
            // returning the course to ACTIVE is the UNARCHIVE path's job, not an import's.
            enrollmentRepository.findByCourseIdAndStudentId(courseId, user.getId())
                    .filter(enrollment -> enrollment.getStatus() == EnrollmentStatus.WITHDRAWN)
                    .ifPresent(enrollment -> {
                        enrollment.reactivate(Instant.now());
                        enrollmentRepository.save(enrollment);
                    });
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

    /**
     * True only when the {@code dev} Spring profile is active. Gates the known
     * convenience password in {@link #createNew}; prod (any non-dev profile) is
     * unaffected and keeps the unusable-secret + set-password-link behaviour.
     */
    private boolean devProfileActive() {
        for (String profile : environment.getActiveProfiles()) {
            if ("dev".equals(profile)) {
                return true;
            }
        }
        return false;
    }

    private String unusableSecret() {
        byte[] bytes = new byte[24];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
