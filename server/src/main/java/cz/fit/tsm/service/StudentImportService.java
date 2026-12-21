package cz.fit.tsm.service;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.dto.ImportOutcome;
import cz.fit.tsm.dto.IssuedCredential;
import cz.fit.tsm.dto.StudentImportResultResponse;
import cz.fit.tsm.dto.StudentImportRowOutcome;
import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationCourse;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.UserRepository;
import cz.fit.tsm.repository.ServerOperationCourseRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.service.StudentRowImporter.ImportRowResult;
import cz.fit.tsm.dto.StudentImportDiff;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.model.EnrollmentStatus;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.service.StudentImportDiffService;
import cz.fit.tsm.service.csv.ParsedStudentCsv;
import cz.fit.tsm.service.csv.ParsedStudentRow;
import cz.fit.tsm.service.csv.RowError;
import cz.fit.tsm.service.csv.StudentCsvParser;
import jakarta.persistence.EntityManager;

/**
 * Orchestrates student CSV import for a course:
 *
 * <ul>
 * <li><b>Preview upload</b> ({@link #requestImport}, deprecated): validates the
 * file and enqueues a PENDING {@code IMPORT_STUDENTS} operation without creating
 * users.</li>
 * <li><b>Immediate registration</b> ({@link #enrollNow}): parses the reviewed
 * CSV and, in one transaction, creates/updates and enrols web users, records the
 * COMPLETED credential operation, and queues a separate PENDING
 * {@code PROVISION_STUDENTS} operation for successful rows. Credential emails
 * are scheduled after commit.</li>
 * <li><b>Legacy approved import</b> ({@link #executeApproved}): decodes a PENDING
 * payload and imports each row in its own {@code REQUIRES_NEW} transaction via
 * {@link StudentRowImporter}, so one failing row does not roll back the others.
 * The issued set-password links are encoded into the operation's
 * {@code executionResult}.</li>
 * </ul>
 */
@Service
public class StudentImportService {

	private static final Logger log = LoggerFactory.getLogger(StudentImportService.class);

	private final StudentRowImporter rowImporter;
	private final CourseRepository courseRepository;
	private final StudentCsvParser parser;
	private final ServerOperationRepository operationRepository;
	private final ServerOperationCourseRepository operationCourseRepository;
	private final StudentImportDiffService diffService;
	private final UserRepository userRepository;
	private final EnrollmentRepository enrollmentRepository;
	private final CourseMutationGuard mutationGuard;
	private final PendingOperationGuard pendingGuard;
	private final StudentEmailService emailService;
	private final AuditService auditService;
	private final StudentProvisioningService studentProvisioningService;
	private final EntityManager entityManager;

	public StudentImportService(StudentRowImporter rowImporter, CourseRepository courseRepository,
			StudentCsvParser parser, ServerOperationRepository operationRepository,
			ServerOperationCourseRepository operationCourseRepository,
			StudentImportDiffService diffService, UserRepository userRepository,
			EnrollmentRepository enrollmentRepository, CourseMutationGuard mutationGuard,
			PendingOperationGuard pendingGuard, StudentEmailService emailService,
			AuditService auditService, StudentProvisioningService studentProvisioningService,
			EntityManager entityManager) {
		this.rowImporter = rowImporter;
		this.courseRepository = courseRepository;
		this.parser = parser;
		this.operationRepository = operationRepository;
		this.operationCourseRepository = operationCourseRepository;
		this.diffService = diffService;
		this.userRepository = userRepository;
		this.enrollmentRepository = enrollmentRepository;
		this.mutationGuard = mutationGuard;
		this.pendingGuard = pendingGuard;
		this.emailService = emailService;
		this.auditService = auditService;
		this.studentProvisioningService = studentProvisioningService;
		this.entityManager = entityManager;
	}

	/**
	 * The result of executing an approved import: the summary response (no
	 * plaintext passwords) and the issued set-password credentials for newly
	 * created students, which the teacher downloads as links.
	 */
	public record ImportExecutionResult(StudentImportResultResponse response, List<IssuedCredential> credentials,
			String reconciliationError) {

		public ImportExecutionResult(StudentImportResultResponse response, List<IssuedCredential> credentials) {
			this(response, credentials, null);
		}
	}

	private record RowRun(List<StudentImportRowOutcome> rows, List<IssuedCredential> credentials,
			List<String> successfulLogins, String reconciliationError) {
	}

	/**
	 * Validates an uploaded CSV and enqueues a PENDING IMPORT_STUDENTS operation
	 * for admin approval. Creates no users. Returns a preview: the valid rows as
	 * {@code PENDING} and any parse errors as {@code ERROR}.
	 *
	 * <p><b>No longer wired into either entry point</b> — both the JSF Register
	 * action and the REST import endpoint now call {@link #enrollNow} (teacher owns
	 * registration, no admin approval). Retained only for its unit tests and as the
	 * documented shape that {@code TeamImportService.requestImport} still mirrors.
	 *
	 * @deprecated superseded by {@link #enrollNow}; nothing in production calls this.
	 */
	@Deprecated
	@Transactional
	public StudentImportResultResponse requestImport(UUID courseId, UUID teacherId, InputStream csv) {
		cz.fit.tsm.model.Course course = courseRepository.findByIdAndTeacherId(courseId, teacherId)
			.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Course not found"));
		// F12 read-only guard: reject (re-)import on an archived / mid-archive course.
		mutationGuard.assertCourseMutable(course);
		// Item 2: no duplicate PENDING import for this course by the same teacher.
		pendingGuard.assertNoDuplicatePending(ServerOperationType.IMPORT_STUDENTS, courseId, teacherId);

		ParsedStudentCsv parsed = parser.parse(csv);

		ServerOperation operation = new ServerOperation(
			ServerOperationType.IMPORT_STUDENTS,
			StudentImportPayload.encode(parsed),
			ServerOperationStatus.PENDING,
			teacherId);
		ServerOperation saved = operationRepository.save(operation);
		operationCourseRepository.save(new ServerOperationCourse(saved.getId(), courseId));
		log.info("requestImport: enqueued IMPORT_STUDENTS op={} course={} teacher={} validRows={} errors={}",
			saved.getId(), courseId, teacherId, parsed.validRows().size(), parsed.errors().size());

		StudentImportDiff diff = diffService.diff(courseId, parsed);
		return previewResponse(parsed).withDiff(diff);
	}

	/**
	 * Immediate enroll (teacher owns registration): parses the reviewed CSV and
	 * enrols every valid row RIGHT NOW — no PENDING window, no admin approval.
	 * Records a single, already-COMPLETED {@code IMPORT_STUDENTS} operation so
	 * admins keep an audit trail and the credentials download / F6 credential
	 * emails (both keyed off the latest COMPLETED import) keep working.
	 *
	 * <p>The web changes, credential record and a separate PENDING
	 * {@code PROVISION_STUDENTS} operation for successful rows all join this one
	 * transaction. Linux work is never awaited here, so an earlier pending
	 * provisioning attempt cannot block a later registration. Credential emails
	 * are registered to run only after commit.
	 *
	 * <p>Deliberately does NOT consult the duplicate-pending guard: with no PENDING
	 * import there is nothing to collide with, and re-importing is idempotent via
	 * the live diff (missing students are withdrawn, reappearing ones restored).
	 */
	@Transactional
	public ImportExecutionResult enrollNow(UUID courseId, UUID teacherId, InputStream csv) {
		courseRepository.findByIdAndTeacherId(courseId, teacherId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Course not found"));
		// Serialize registration/recovery for this course and refresh after locking so
		// mutability is evaluated against the current archive state, not the earlier
		// ownership-read snapshot.
		Course course = courseRepository.lockById(courseId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Course not found"));
		entityManager.refresh(course);
		if (!teacherId.equals(course.getTeacherId())) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Course not found");
		}
		mutationGuard.assertCourseMutable(course);

		ParsedStudentCsv parsed = parser.parse(csv);

		// Persist the operation first (PENDING→COMPLETED) so it carries a stable id
		// the credential emails, queue payload and audit log can reference. The
		// payload holds the validated rows, exactly as the legacy path expects.
		ServerOperation operation = new ServerOperation(
				ServerOperationType.IMPORT_STUDENTS,
				StudentImportPayload.encode(parsed),
				ServerOperationStatus.PENDING,
				teacherId);
		ServerOperation saved = operationRepository.save(operation);
		operationCourseRepository.save(new ServerOperationCourse(saved.getId(), courseId));

		// Shared registration loop: immediate rows join this transaction through
		// the MANDATORY row entry point, and unexpected runtime failures propagate
		// to roll back the entire registration rather than becoming row errors.
		RowRun run = runImportRows(courseId, saved, null, true);

		// Record the completed import for audit + credentials download. AuditService
		// joins this transaction, so the audit row commits iff registration does.
		saved.markCompleted(IssuedCredentialCodec.encode(run.credentials()));
		operationRepository.save(saved);

		StudentImportResultResponse response = StudentImportResultResponse.from(run.rows());
		Optional<ServerOperation> queued = studentProvisioningService.enqueueRegistered(
				courseId, teacherId, saved.getId(), run.successfulLogins());
		response = response.withProvisioningOperationId(queued.map(ServerOperation::getId).orElse(null));

		auditService.record(teacherId, "ENROLLED " + ServerOperationType.IMPORT_STUDENTS.name()
				+ " (op " + saved.getId().toString().substring(0, 8) + ")");
		// Register best-effort email delivery only for a committed registration.
		emailService.sendCredentialEmailsAfterCommit(saved.getId(), run.credentials());

		ImportExecutionResult result = new ImportExecutionResult(response, run.credentials());
		log.info("enrollNow: course={} op={} enrolled immediately created={} total={}",
				courseId, saved.getId(), result.credentials().size(), result.response().rows().size());
		return result;
	}

	/**
	 * Executes an approved IMPORT_STUDENTS operation: creates/updates and enrols
	 * each validated row, issuing a one-time set-password link per new student.
	 * One failing row is reported as ERROR without rolling back the batch.
	 *
	 * <p>Runs in its OWN transaction ({@code REQUIRES_NEW}) so that if this method
	 * throws (e.g. a malformed payload), the caller's approval transaction is not
	 * marked rollback-only — {@code ServerOperationService.approve} can then catch
	 * the failure and persist a FAILED operation instead of hitting an
	 * {@code UnexpectedRollbackException} on commit. Per-row work still runs in its
	 * own nested {@code REQUIRES_NEW} transaction via {@link StudentRowImporter}.
	 *
	 * @param provisionedLogins if non-null, only rows whose login is in this set
	 *        are imported; others are recorded as skipped/ERROR.
	 */
	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public ImportExecutionResult executeApproved(UUID courseId, ServerOperation operation,
			Collection<String> provisionedLogins) {
		return executeApprovedInternal(courseId, operation, provisionedLogins);
	}

	/**
	 * Convenience overload that imports all valid rows (no provisioned-logins
	 * filter). Equivalent to {@code executeApproved(courseId, operation, null)}.
	 */
	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public ImportExecutionResult executeApproved(UUID courseId, ServerOperation operation) {
		return executeApprovedInternal(courseId, operation, null);
	}

	private ImportExecutionResult executeApprovedInternal(UUID courseId, ServerOperation operation,
			Collection<String> provisionedLogins) {
		RowRun run = runImportRows(courseId, operation, provisionedLogins, false);
		log.info("executeApproved: course={} op={} created={} total={} reconciliationError={}",
			courseId, operation.getId(), run.credentials().size(), run.rows().size(),
			run.reconciliationError() != null);
		return new ImportExecutionResult(StudentImportResultResponse.from(run.rows()), run.credentials(),
				run.reconciliationError());
	}

	private RowRun runImportRows(UUID courseId, ServerOperation operation,
			Collection<String> provisionedLogins, boolean immediate) {
		List<ParsedStudentRow> validRows = StudentImportPayload.decodeRows(operation.getPayload());
		List<RowError> parseErrors = StudentImportPayload.decodeErrors(operation.getPayload());

		List<StudentImportRowOutcome> rows = new ArrayList<>();
		List<IssuedCredential> credentials = new ArrayList<>();
		List<String> successfulLogins = new ArrayList<>();

		for (RowError error : parseErrors) {
			rows.add(new StudentImportRowOutcome(error.rowNumber(), ImportOutcome.ERROR, error.messageKey(), null));
		}

		for (ParsedStudentRow row : validRows) {
			if (provisionedLogins != null && !provisionedLogins.contains(row.login())) {
				log.info("executeApproved: skipping row {} (login={}) — not in provisionedLogins",
					row.rowNumber(), row.login());
				rows.add(new StudentImportRowOutcome(row.rowNumber(), ImportOutcome.ERROR,
					"c5.import.row.notProvisioned", row.login()));
				continue;
			}
			ImportRowResult result;
			if (immediate) {
				// Immediate registration is one atomic transaction: do not catch
				// runtime/persistence failures into row outcomes.
				result = rowImporter.importRowInRegistration(courseId, row);
			}
			else {
				try {
					result = rowImporter.importRow(courseId, row);
				}
				catch (RuntimeException ex) {
					log.warn("executeApproved: row {} (login={}) failed: {}", row.rowNumber(), row.login(), ex.toString());
					rows.add(new StudentImportRowOutcome(row.rowNumber(), ImportOutcome.ERROR,
						"f1.import.row.importFailed", row.login()));
					continue;
				}
			}
			rows.add(result.outcome());
			if (result.credential() != null) {
				credentials.add(result.credential());
			}
			if (immediate && result.outcome().outcome() != ImportOutcome.ERROR) {
				successfulLogins.add(row.login());
			}
		}

		String reconciliationError = null;
		try {
			// Mark removed students for removal (F5): recompute diff live against current roster
			ParsedStudentCsv decoded = new ParsedStudentCsv(validRows, parseErrors);
			StudentImportDiff diff = diffService.diff(courseId, decoded);
			// One timestamp for the whole import so every row withdrawn by THIS re-import
			// shares a single status_updated_at (consistent audit grouping).
			java.time.Instant withdrawnAt = java.time.Instant.now();
			for (String login : diff.removed()) {
				userRepository.findByUsername(login).ifPresent(u -> {
					// F17: the student left THIS course's roster. Always WITHDRAW their
					// enrollment here (keeping the row as history). Only mark the GLOBAL
					// account for removal when the student is ACTIVE in NO other course —
					// otherwise their OS account is still needed there, so marking them
					// (which blocks authentication everywhere) would wrongly lock them out
					// of the other course. One course letting go never affects the others.
					enrollmentRepository.findByCourseIdAndStudentId(courseId, u.getId())
							.ifPresent(enrollment -> {
								enrollment.withdraw(withdrawnAt);
								enrollmentRepository.save(enrollment);
							});
					if (!enrollmentRepository.existsByStudentIdAndStatusAndCourseIdNot(
							u.getId(), EnrollmentStatus.ACTIVE, courseId)) {
						u.markForRemoval();
						userRepository.save(u);
					}
				});
			}

			// Clear the removal mark for students who reappear in this import (F2↔F5):
			// a previously MARKED_FOR_REMOVAL student present again in the CSV is back,
			// so restore them to ACTIVE. (Symmetric to the mark loop above; reuses the
			// same live-recomputed diff.)
			for (String login : reappearingLogins(diff)) {
				userRepository.findByUsername(login).ifPresent(u -> {
					if (u.getStatus() == UserStatus.MARKED_FOR_REMOVAL) {
						u.activate();
						userRepository.save(u);
					}
				});
			}
		}
		catch (RuntimeException ex) {
			if (immediate) {
				// Immediate registration is atomic: propagate and roll back all rows.
				throw ex;
			}
			log.error("executeApproved: legacy roster reconciliation failed after row imports for op={}: {}",
					operation.getId(), ex.toString());
			reconciliationError = "Legacy roster reconciliation failed after row imports; inspect host and web state "
					+ "and recover manually.";
		}

		rows.sort(Comparator.comparingInt(StudentImportRowOutcome::rowNumber));
		return new RowRun(List.copyOf(rows), List.copyOf(credentials), List.copyOf(successfulLogins),
				reconciliationError);
	}

	/**
	 * The set-password credentials from the latest credential-bearing
	 * {@code IMPORT_STUDENTS} attempt for a teacher's course. A newer failed
	 * attempt without credentials or an OS-only operation never masks the preceding
	 * credential batch. Empty when no credential-bearing attempt exists.
	 */
	@Transactional(readOnly = true)
	public List<IssuedCredential> credentialsFor(UUID courseId, UUID teacherId) {
		requireOwnedCourse(courseId, teacherId);
		return latestCredentialImport(courseId, teacherId)
			.map(ServerOperation::getExecutionResult)
			.map(StudentImportExecutionResultCodec::credentials)
			.orElse(List.of());
	}

	/**
	 * The id of the latest credential-bearing {@code IMPORT_STUDENTS} attempt for a
	 * teacher's course, or empty if none. Used by the F6 send-status window to key
	 * its per-recipient log and by the credential download selection.
	 */
	@Transactional(readOnly = true)
	public Optional<UUID> latestCredentialImportOperationId(UUID courseId, UUID teacherId) {
		requireOwnedCourse(courseId, teacherId);
		return latestCredentialImport(courseId, teacherId).map(ServerOperation::getId);
	}

	private void requireOwnedCourse(UUID courseId, UUID teacherId) {
		courseRepository.findByIdAndTeacherId(courseId, teacherId)
			.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Course not found"));
	}

	private Optional<ServerOperation> latestCredentialImport(UUID courseId, UUID teacherId) {
		return operationCourseRepository.findAllByCourseId(courseId).stream()
			.map(ServerOperationCourse::getOperationId)
			.map(operationRepository::findById)
			.flatMap(Optional::stream)
			.filter(op -> op.getType() == ServerOperationType.IMPORT_STUDENTS)
			.filter(op -> op.getStatus() == ServerOperationStatus.COMPLETED
					|| op.getStatus() == ServerOperationStatus.FAILED)
			.filter(op -> teacherId.equals(op.getRequestedBy()))
			.filter(op -> !StudentImportExecutionResultCodec.credentials(op.getExecutionResult()).isEmpty())
			.max(Comparator.comparing(op -> op.getExecutedAt() != null
				? op.getExecutedAt() : op.getCreatedAt()));
	}

	private static StudentImportResultResponse previewResponse(ParsedStudentCsv parsed) {
		List<StudentImportRowOutcome> rows = new ArrayList<>();
		for (RowError error : parsed.errors()) {
			rows.add(new StudentImportRowOutcome(error.rowNumber(), ImportOutcome.ERROR, error.messageKey(), null));
		}
		for (ParsedStudentRow row : parsed.validRows()) {
			rows.add(new StudentImportRowOutcome(row.rowNumber(), ImportOutcome.PENDING,
				"f1.import.row.pending", row.login()));
		}
		rows.sort(Comparator.comparingInt(StudentImportRowOutcome::rowNumber));
		return StudentImportResultResponse.from(rows);
	}

	/**
	 * Returns the logins of students who reappear in this import (added, changed,
	 * or unchanged) - used to clear the MARKED_FOR_REMOVAL status when a
	 * previously-marked student is present again in the CSV.
	 */
	private static List<String> reappearingLogins(StudentImportDiff diff) {
		List<String> all = new ArrayList<>(diff.added().size() + diff.changed().size() + diff.unchanged().size());
		all.addAll(diff.added());
		all.addAll(diff.changed());
		all.addAll(diff.unchanged());
		return all;
	}
}
