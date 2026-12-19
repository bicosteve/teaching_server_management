package cz.fit.tsm.service;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.dto.SubmissionScanResultRequest;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationCourse;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.model.Submission;
import cz.fit.tsm.model.User;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.ServerOperationCourseRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.SubmissionRepository;
import cz.fit.tsm.repository.UserRepository;

/**
 * Submission tracking (F11). Two responsibilities:
 *
 * <ul>
 * <li><b>Trigger</b> — {@link #requestScan} enqueues a teacher-requested,
 * ownership-checked PENDING {@code SCAN_SUBMISSIONS} op linked to its course
 * (mirrors {@link FolderProvisioningService#requestProvisioning}). The scan
 * block is resolved LIVE at serialization by {@link SubmissionScanView}.</li>
 * <li><b>Ingest</b> — {@link #ingest} upserts {@code submissions} rows from the
 * client's structured, id-keyed scan result. The POST arrives as ADMIN (the
 * client's token), so there is no per-course teacher-ownership check here —
 * ownership is enforced on the trigger. {@code submitted:false} clears any
 * stale row so the table reflects current disk truth. Idempotent.</li>
 * </ul>
 */
@Service
public class SubmissionScanService {

	private static final Logger log = LoggerFactory.getLogger(SubmissionScanService.class);

	private final CourseRepository courseRepository;
	private final ServerOperationRepository operationRepository;
	private final ServerOperationCourseRepository operationCourseRepository;
	private final SubmissionRepository submissionRepository;
	private final UserRepository userRepository;
	private final PendingOperationGuard pendingGuard;

	public SubmissionScanService(CourseRepository courseRepository,
			ServerOperationRepository operationRepository,
			ServerOperationCourseRepository operationCourseRepository,
			SubmissionRepository submissionRepository,
			UserRepository userRepository,
			PendingOperationGuard pendingGuard) {
		this.courseRepository = courseRepository;
		this.operationRepository = operationRepository;
		this.operationCourseRepository = operationCourseRepository;
		this.submissionRepository = submissionRepository;
		this.userRepository = userRepository;
		this.pendingGuard = pendingGuard;
	}

	/**
	 * Enqueues a PENDING SCAN_SUBMISSIONS operation for the course, linked via
	 * {@link ServerOperationCourse}.
	 *
	 * @return the new operation id
	 * @throws ResponseStatusException 404 if the course does not exist or is not
	 *                                 owned by this teacher
	 */
	@Transactional
	public UUID requestScan(UUID courseId, UUID teacherId) {
		courseRepository.findByIdAndTeacherId(courseId, teacherId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Course not found"));
		// Item 2: no duplicate PENDING scan request for this course by the same teacher.
		pendingGuard.assertNoDuplicatePending(ServerOperationType.SCAN_SUBMISSIONS, courseId, teacherId);

		ServerOperation operation = new ServerOperation(
				ServerOperationType.SCAN_SUBMISSIONS,
				Map.of(),
				ServerOperationStatus.PENDING,
				teacherId);
		ServerOperation saved = operationRepository.save(operation);
		operationCourseRepository.save(new ServerOperationCourse(saved.getId(), courseId));
		log.info("requestScan: enqueued SCAN_SUBMISSIONS op={} course={} teacher={}",
				saved.getId(), courseId, teacherId);
		return saved.getId();
	}

	/**
	 * Upserts {@code submissions} rows from the client's id-keyed scan result.
	 * A {@code submitted:false} entry clears any existing row for its key.
	 */
	@Transactional
	public void ingest(UUID operationId, SubmissionScanResultRequest request) {
		int upserts = 0;
		int clears = 0;
		for (SubmissionScanResultRequest.Entry entry : request.results()) {
			if ("project".equals(entry.track())) {
				if (ingestTeam(entry)) {
					upserts++;
				}
				else {
					clears++;
				}
			}
			else {
				Integer outcome = ingestAssignment(entry);
				if (outcome == null) {
					continue;
				}
				if (outcome == 1) {
					upserts++;
				}
				else {
					clears++;
				}
			}
		}
		log.info("ingest: op={} upserts={} clears={}", operationId, upserts, clears);
	}

	/**
	 * @return 1 when a row was upserted, 0 when cleared, {@code null} when the
	 *         student login could not be resolved (skipped, like F8 skip-missing).
	 */
	private Integer ingestAssignment(SubmissionScanResultRequest.Entry entry) {
		Optional<User> student = userRepository.findByUsername(entry.studentLogin());
		if (student.isEmpty()) {
			log.warn("ingest: unknown student login={} assignment={}", entry.studentLogin(),
					entry.assignmentId());
			return null;
		}
		UUID studentId = student.get().getId();
		Optional<Submission> existing = submissionRepository
				.findByAssignmentIdAndStudentId(entry.assignmentId(), studentId);
		if (entry.submitted()) {
			Submission row = existing
					.map(s -> {
						s.setSubmittedAt(entry.submittedAt());
						s.setStoragePath(entry.storagePath());
						return s;
					})
					.orElseGet(() -> Submission.forAssignment(entry.assignmentId(), studentId,
							entry.storagePath(), entry.submittedAt()));
			submissionRepository.save(row);
			return 1;
		}
		existing.ifPresent(submissionRepository::delete);
		return 0;
	}

	/**
	 * @return true when a team row was upserted, false when cleared.
	 */
	private boolean ingestTeam(SubmissionScanResultRequest.Entry entry) {
		Optional<Submission> existing = submissionRepository
				.findByProjectIdAndTeamId(entry.projectId(), entry.teamId());
		if (entry.submitted()) {
			Submission row = existing
					.map(s -> {
						s.setSubmittedAt(entry.submittedAt());
						s.setStoragePath(entry.storagePath());
						return s;
					})
					.orElseGet(() -> Submission.forTeam(entry.projectId(), entry.teamId(),
							entry.storagePath(), entry.submittedAt()));
			submissionRepository.save(row);
			return true;
		}
		existing.ifPresent(submissionRepository::delete);
		return false;
	}
}
