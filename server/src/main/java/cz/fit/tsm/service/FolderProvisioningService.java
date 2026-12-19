package cz.fit.tsm.service;

import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationCourse;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.ServerOperationCourseRepository;
import cz.fit.tsm.repository.ServerOperationRepository;

/**
 * Enqueues a teacher-requested PROVISION_FOLDERS operation (F8). The op carries
 * an empty payload: the provisioning block is resolved LIVE at serialization by
 * {@link FolderProvisioningView} when the client polls the APPROVED op. This
 * mirrors {@link TeamImportService#requestImport}'s course-ownership check and
 * PENDING-op + {@link ServerOperationCourse} link.
 */
@Service
public class FolderProvisioningService {

	private static final Logger log = LoggerFactory.getLogger(FolderProvisioningService.class);

	private final CourseRepository courseRepository;
	private final ServerOperationRepository operationRepository;
	private final ServerOperationCourseRepository operationCourseRepository;
	private final CourseMutationGuard mutationGuard;
	private final PendingOperationGuard pendingGuard;

	public FolderProvisioningService(CourseRepository courseRepository,
			ServerOperationRepository operationRepository,
			ServerOperationCourseRepository operationCourseRepository,
			CourseMutationGuard mutationGuard,
			PendingOperationGuard pendingGuard) {
		this.courseRepository = courseRepository;
		this.operationRepository = operationRepository;
		this.operationCourseRepository = operationCourseRepository;
		this.mutationGuard = mutationGuard;
		this.pendingGuard = pendingGuard;
	}

	/**
	 * Enqueues a PENDING PROVISION_FOLDERS operation for the course, linked via
	 * {@link ServerOperationCourse}.
	 *
	 * @return the new operation id
	 * @throws ResponseStatusException 404 if the course does not exist or is not
	 *     owned by this teacher
	 */
	@Transactional
	public UUID requestProvisioning(UUID courseId, UUID teacherId) {
		cz.fit.tsm.model.Course course = courseRepository.findByIdAndTeacherId(courseId, teacherId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Course not found"));
		// F12 read-only guard: reject folder provisioning on an archived / mid-archive course.
		mutationGuard.assertCourseMutable(course);
		// Item 2: no duplicate PENDING request of the same kind for this course.
		pendingGuard.assertNoDuplicatePending(ServerOperationType.PROVISION_FOLDERS, courseId, teacherId);

		ServerOperation operation = new ServerOperation(
				ServerOperationType.PROVISION_FOLDERS,
				Map.of(),
				ServerOperationStatus.PENDING,
				teacherId);
		ServerOperation saved = operationRepository.save(operation);
		operationCourseRepository.save(new ServerOperationCourse(saved.getId(), courseId));
		log.info("requestProvisioning: enqueued PROVISION_FOLDERS op={} course={} teacher={}",
				saved.getId(), courseId, teacherId);
		return saved.getId();
	}
}
