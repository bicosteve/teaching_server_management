package cz.fit.tsm.service;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationCourse;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.repository.ServerOperationCourseRepository;
import cz.fit.tsm.repository.ServerOperationRepository;

/**
 * F12 read-only enforcement (request-time, §6.9 layer 1). A course is NOT
 * mutable — import/re-import, delete-students, folders, firewall, edit, or a
 * second archive are all rejected with 409 — when it is either:
 *
 * <ul>
 *   <li>already archived ({@code archived_at != null}), or
 *   <li>has an <em>in-flight</em> (PENDING or APPROVED) ARCHIVE_COURSE /
 *       UNARCHIVE_COURSE op linked to it. This closes the concurrent-archive
 *       window (§3.5b): mutations are blocked the moment an archive op is
 *       enqueued, not only after {@code archived_at} is stamped on completion.
 * </ul>
 *
 * <p>A <em>completed</em> archive/unarchive op is not in flight, so it never
 * blocks a straggler-retry unarchive (§3.5c / §6.4).
 */
@Component
public class CourseMutationGuard {

	private final ServerOperationCourseRepository operationCourseRepository;
	private final ServerOperationRepository operationRepository;

	public CourseMutationGuard(ServerOperationCourseRepository operationCourseRepository,
			ServerOperationRepository operationRepository) {
		this.operationCourseRepository = operationCourseRepository;
		this.operationRepository = operationRepository;
	}

	/**
	 * @throws ResponseStatusException 409 if the course is archived or has an
	 *         in-flight archive/unarchive op.
	 */
	public void assertCourseMutable(Course course) {
		if (course.isArchived()) {
			throw new ResponseStatusException(HttpStatus.CONFLICT,
					"Course is archived (read-only)");
		}
		if (hasInFlightArchiveOp(course.getId())) {
			throw new ResponseStatusException(HttpStatus.CONFLICT,
					"An archive/unarchive operation is in progress for this course");
		}
	}

	/**
	 * In-flight-only guard for the unarchive path (§3.5b). Unarchive must NOT be
	 * blocked by {@link Course#isArchived()} — an archived course is exactly what
	 * unarchive acts on, and a straggler-retry unarchive is permitted even when
	 * {@code archived_at} is already null. But two overlapping archive/unarchive
	 * ops must still be rejected, so {@code requestUnarchive} calls this instead
	 * of {@link #assertCourseMutable(Course)}. A completed op is not in flight, so
	 * straggler-retry stays allowed.
	 *
	 * @throws ResponseStatusException 409 if an archive/unarchive op is in flight.
	 */
	public void assertNoInFlightArchiveOp(Course course) {
		if (hasInFlightArchiveOp(course.getId())) {
			throw new ResponseStatusException(HttpStatus.CONFLICT,
					"An archive/unarchive operation is in progress for this course");
		}
	}

	private boolean hasInFlightArchiveOp(UUID courseId) {
		return operationCourseRepository.findAllByCourseId(courseId).stream()
				.map(ServerOperationCourse::getOperationId)
				.map(operationRepository::findById)
				.flatMap(java.util.Optional::stream)
				.anyMatch(CourseMutationGuard::isInFlightArchive);
	}

	private static boolean isInFlightArchive(ServerOperation op) {
		boolean archiveType = op.getType() == ServerOperationType.ARCHIVE_COURSE
				|| op.getType() == ServerOperationType.UNARCHIVE_COURSE;
		boolean inFlight = op.getStatus() == ServerOperationStatus.PENDING
				|| op.getStatus() == ServerOperationStatus.APPROVED;
		return archiveType && inFlight;
	}
}
