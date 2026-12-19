package cz.fit.tsm.service;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.Enrollment;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationCourse;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.ServerOperationCourseRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.UserRepository;

/**
 * F12 archive/unarchive. Archiving a course hides it from the teacher's active
 * list AND locks its student Linux accounts (usermod --lock) so finished courses
 * are out of the way without losing any data; unarchive reverses it.
 *
 * <p>Mirrors {@link FolderProvisioningService#requestProvisioning} (empty-payload,
 * course-linked op; logins resolved LIVE at serialization) and
 * {@link StudentAccountDeletionService} (per-login best-effort client work). The
 * course only leaves the active list once the client confirms the accounts are
 * locked — so when there are ACTIVE students to lock, an {@code ARCHIVE_COURSE}
 * op is enqueued and {@code archived_at} is stamped later on completion. When
 * there are NO ACTIVE accounts to lock, there is nothing for the client to do, so
 * this performs a pure metadata flip (stamp {@code archived_at} immediately, no op).
 */
@Service
public class CourseArchiveService {

	private static final Logger log = LoggerFactory.getLogger(CourseArchiveService.class);

	/** Outcome of a request so the caller (teacher bean) can message correctly. */
	public enum ArchiveRequestResult {
		/** An ARCHIVE/UNARCHIVE op was enqueued; the flip happens on completion. */
		QUEUED_OP,
		/** No ACTIVE accounts to lock/unlock; archived_at flipped immediately. */
		FLIPPED
	}

	private final CourseRepository courseRepository;
	private final UserRepository userRepository;
	private final EnrollmentRepository enrollmentRepository;
	private final ServerOperationRepository operationRepository;
	private final ServerOperationCourseRepository operationCourseRepository;
	private final CourseMutationGuard mutationGuard;
	private final PendingOperationGuard pendingGuard;

	public CourseArchiveService(CourseRepository courseRepository,
			UserRepository userRepository,
			EnrollmentRepository enrollmentRepository,
			ServerOperationRepository operationRepository,
			ServerOperationCourseRepository operationCourseRepository,
			CourseMutationGuard mutationGuard,
			PendingOperationGuard pendingGuard) {
		this.courseRepository = courseRepository;
		this.userRepository = userRepository;
		this.enrollmentRepository = enrollmentRepository;
		this.operationRepository = operationRepository;
		this.operationCourseRepository = operationCourseRepository;
		this.mutationGuard = mutationGuard;
		this.pendingGuard = pendingGuard;
	}

	/**
	 * Archive a course. If there is at least one ACTIVE enrolled student (an
	 * account to lock), enqueue a PENDING {@code ARCHIVE_COURSE} op linked to the
	 * course and return {@link ArchiveRequestResult#QUEUED_OP}. Otherwise stamp
	 * {@code archived_at} immediately (metadata flip) and return
	 * {@link ArchiveRequestResult#FLIPPED}.
	 *
	 * @throws ResponseStatusException 404 if the course is not owned by the teacher.
	 */
	@Transactional
	public ArchiveRequestResult requestArchive(UUID courseId, UUID teacherId) {
		Course course = courseRepository.findByIdAndTeacherId(courseId, teacherId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Course not found"));
		// Block a double-archive / mutation while an archive op is already in flight.
		mutationGuard.assertCourseMutable(course);

		List<String> activeLogins = activeEnrolledLogins(courseId);
		if (activeLogins.isEmpty()) {
			course.archive(Instant.now());
			courseRepository.save(course);
			log.info("requestArchive: metadata flip (no active accounts) course={} teacher={}",
					courseId, teacherId);
			return ArchiveRequestResult.FLIPPED;
		}

		enqueue(ServerOperationType.ARCHIVE_COURSE, courseId, teacherId);
		return ArchiveRequestResult.QUEUED_OP;
	}

	/**
	 * Unarchive a course — the mirror of {@link #requestArchive}. If there is at
	 * least one ACTIVE enrolled student (an account to unlock), enqueue a PENDING
	 * {@code UNARCHIVE_COURSE} op. Otherwise clear {@code archived_at} immediately.
	 *
	 * <p>Unlike archive, this is NOT short-circuited away when {@code archived_at}
	 * is already null: that is deliberate so a partial-lock straggler (an account
	 * left locked by a failed archive run) can be retried by re-requesting unarchive.
	 *
	 * @throws ResponseStatusException 404 if the course is not owned by the teacher.
	 */
	@Transactional
	public ArchiveRequestResult requestUnarchive(UUID courseId, UUID teacherId) {
		Course course = courseRepository.findByIdAndTeacherId(courseId, teacherId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Course not found"));

		// §3.5b: reject an unarchive that overlaps an in-flight archive/unarchive
		// op (a completed op does NOT block — straggler-retry stays allowed). We
		// deliberately do NOT assert !isArchived() here: unarchive acts on an
		// archived course, and a straggler retry is valid even when archived_at
		// is already null.
		mutationGuard.assertNoInFlightArchiveOp(course);

		List<String> activeLogins = activeEnrolledLogins(courseId);
		if (activeLogins.isEmpty()) {
			course.unarchive();
			courseRepository.save(course);
			log.info("requestUnarchive: metadata flip (no active accounts) course={} teacher={}",
					courseId, teacherId);
			return ArchiveRequestResult.FLIPPED;
		}

		enqueue(ServerOperationType.UNARCHIVE_COURSE, courseId, teacherId);
		return ArchiveRequestResult.QUEUED_OP;
	}

	/** Usernames of currently-ACTIVE students enrolled in the course. */
	private List<String> activeEnrolledLogins(UUID courseId) {
		List<UUID> studentIds = enrollmentRepository.findByCourseId(courseId).stream()
				.map(Enrollment::getStudentId)
				.toList();
		if (studentIds.isEmpty()) {
			return List.of();
		}
		return userRepository.findAllById(studentIds).stream()
				.filter(u -> u.getStatus() == UserStatus.ACTIVE)
				.map(User::getUsername)
				.toList();
	}

	/** Enqueue an empty-payload, course-linked PENDING op (logins resolved live). */
	private void enqueue(ServerOperationType type, UUID courseId, UUID teacherId) {
		// Item 2: no duplicate PENDING request of the same kind for this course.
		pendingGuard.assertNoDuplicatePending(type, courseId, teacherId);
		ServerOperation op = new ServerOperation(type, Map.of(), ServerOperationStatus.PENDING, teacherId);
		ServerOperation saved = operationRepository.save(op);
		operationCourseRepository.save(new ServerOperationCourse(saved.getId(), courseId));
		log.info("enqueue: {} op={} course={} teacher={}", type, saved.getId(), courseId, teacherId);
	}
}
