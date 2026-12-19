package cz.fit.tsm.service;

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
 * WRITE side of F5 student-account deletion: validates ownership, marked-status,
 * and enrollment, then enqueues a PENDING DELETE_STUDENTS operation linked to the
 * course. ALL logins are validated before any enqueue — atomic, no partial saves.
 */
@Service
public class StudentAccountDeletionService {

	private static final Logger log = LoggerFactory.getLogger(StudentAccountDeletionService.class);

	private final CourseRepository courseRepository;
	private final UserRepository userRepository;
	private final EnrollmentRepository enrollmentRepository;
	private final ServerOperationRepository operationRepository;
	private final ServerOperationCourseRepository operationCourseRepository;
	private final CourseMutationGuard mutationGuard;
	private final PendingOperationGuard pendingGuard;

	public StudentAccountDeletionService(CourseRepository courseRepository,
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
	 * Validates the teacher owns the course, every login is a currently
	 * MARKED_FOR_REMOVAL student enrolled in that course, then enqueues a
	 * PENDING DELETE_STUDENTS operation linked to the course.
	 *
	 * @throws ResponseStatusException 400 if logins empty / any login invalid,
	 *         404 if the teacher does not own the course.
	 */
	@Transactional
	public ServerOperation requestDeletion(UUID courseId, UUID teacherId, List<String> logins) {
		if (logins == null || logins.isEmpty()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No logins provided");
		}

		// Ownership check (404 if non-owned course).
		Course course = courseRepository.findByIdAndTeacherId(courseId, teacherId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Course not found"));
		// F12 read-only guard: reject deletion on an archived / mid-archive course.
		mutationGuard.assertCourseMutable(course);
		// Item 2: no duplicate PENDING delete-students request for this course.
		pendingGuard.assertNoDuplicatePending(ServerOperationType.DELETE_STUDENTS, courseId, teacherId);

		// Validate ALL logins BEFORE enqueueing — atomic, no partial saves.
		for (String login : logins) {
			User u = userRepository.findByUsername(login)
					.orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
							"Unknown login: " + login));
			if (u.getStatus() != UserStatus.MARKED_FOR_REMOVAL) {
				throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
						"Student not marked for removal: " + login);
			}
			if (!enrollmentRepository.existsByCourseIdAndStudentId(courseId, u.getId())) {
				throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
						"Student not enrolled in course: " + login);
			}
		}

		// Enqueue the PENDING DELETE_STUDENTS operation (mirror requestImport 100-106).
		Map<String, Object> payload = Map.of("logins", List.copyOf(logins));
		ServerOperation op = new ServerOperation(ServerOperationType.DELETE_STUDENTS,
				payload, ServerOperationStatus.PENDING, teacherId);
		ServerOperation saved = operationRepository.save(op);
		operationCourseRepository.save(new ServerOperationCourse(saved.getId(), courseId));
		log.info("requestDeletion: enqueued DELETE_STUDENTS op={} course={} teacher={} logins={}",
				saved.getId(), courseId, teacherId, logins);

		return saved;
	}
}
