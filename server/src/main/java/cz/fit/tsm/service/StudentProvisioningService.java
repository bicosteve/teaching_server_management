package cz.fit.tsm.service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.Enrollment;
import cz.fit.tsm.model.EnrollmentStatus;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationCourse;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.ServerOperationCourseRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.UserRepository;
import cz.fit.tsm.service.StudentProvisioningPayload.Target;
import cz.fit.tsm.service.StudentProvisioningView.Snapshot;
import cz.fit.tsm.validation.StudentLogin;
import jakarta.persistence.EntityManager;

/**
 * Owns the OS-only {@code PROVISION_STUDENTS} lifecycle: enqueueing targets for
 * approved registration rows, explicit provisioning-only recovery requests and
 * validating/finalizing execution feedback. It never creates or updates web
 * users, enrollments, credentials or email batches and never owns course status.
 */
@Service
public class StudentProvisioningService {

	private static final Logger log = LoggerFactory.getLogger(StudentProvisioningService.class);

	private static final List<ServerOperationStatus> IN_FLIGHT_STATUSES = List.of(ServerOperationStatus.PENDING,
			ServerOperationStatus.APPROVED);

	private final ServerOperationRepository serverOperationRepository;
	private final ServerOperationCourseRepository serverOperationCourseRepository;
	private final CourseRepository courseRepository;
	private final UserRepository userRepository;
	private final EnrollmentRepository enrollmentRepository;
	private final StudentProvisioningView studentProvisioningView;
	private final CourseMutationGuard courseMutationGuard;
	private final EntityManager entityManager;

	public StudentProvisioningService(ServerOperationRepository serverOperationRepository,
			ServerOperationCourseRepository serverOperationCourseRepository,
			CourseRepository courseRepository,
			UserRepository userRepository,
			EnrollmentRepository enrollmentRepository,
			StudentProvisioningView studentProvisioningView,
			CourseMutationGuard courseMutationGuard,
			EntityManager entityManager) {
		this.serverOperationRepository = serverOperationRepository;
		this.serverOperationCourseRepository = serverOperationCourseRepository;
		this.courseRepository = courseRepository;
		this.userRepository = userRepository;
		this.enrollmentRepository = enrollmentRepository;
		this.studentProvisioningView = studentProvisioningView;
		this.courseMutationGuard = courseMutationGuard;
		this.entityManager = entityManager;
	}

	/**
	 * Enqueues Linux provisioning for the successfully registered logins as part
	 * of the caller's registration transaction. Missing or ambiguous identity for
	 * a supposedly successful row is an invariant failure that rolls back the
	 * registration transaction.
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public Optional<ServerOperation> enqueueRegistered(UUID courseId, UUID requesterId, UUID registrationId,
			Collection<String> successfulLogins) {
		if (successfulLogins == null || successfulLogins.isEmpty()) {
			return Optional.empty();
		}
		List<Target> targets = new ArrayList<>();
		Set<String> seen = new HashSet<>();
		for (String login : successfulLogins) {
			if (!StudentLogin.matches(login)) {
				throw new IllegalStateException("Invalid login for a successfully registered student row");
			}
			if (!seen.add(login)) {
				throw new IllegalStateException("Duplicate login for a successfully registered student row");
			}
			User user = userRepository.findByUsername(login)
					.orElseThrow(() -> new IllegalStateException(
							"Registered student identity missing for login " + login));
			if (user.getRole() != UserRole.STUDENT || user.getStatus() != UserStatus.ACTIVE
					|| !login.equals(user.getUsername())) {
				throw new IllegalStateException(
						"Registered student identity ambiguous for login " + login);
			}
			targets.add(new Target(user.getId(), login));
		}
		Map<String, Object> payload = StudentProvisioningPayload.encode(registrationId, targets);
		ServerOperation operation = new ServerOperation(ServerOperationType.PROVISION_STUDENTS, payload,
				ServerOperationStatus.PENDING, requesterId);
		ServerOperation saved = serverOperationRepository.save(operation);
		serverOperationCourseRepository.save(new ServerOperationCourse(saved.getId(), courseId));
		log.info("enqueueRegistered: queued PROVISION_STUDENTS op={} course={} targets={} registration={}",
				saved.getId(), courseId, targets.size(), registrationId);
		return Optional.of(saved);
	}

	/**
	 * Creates a fresh PENDING provisioning-only recovery request for the course's
	 * current ACTIVE student roster, serialized against concurrent recovery requests
	 * with the course-row lock. Never uploads CSV, modifies enrollment or issues
	 * credentials.
	 */
	@Transactional
	public ServerOperation requestRecovery(UUID courseId, UUID teacherId) {
		Course course = courseRepository.lockById(courseId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Course not found"));
		entityManager.refresh(course);
		if (!teacherId.equals(course.getTeacherId())) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Course not found");
		}
		courseMutationGuard.assertCourseMutable(course);
		if (serverOperationRepository.existsOfTypeWithStatusInForCourse(ServerOperationType.PROVISION_STUDENTS,
				courseId, IN_FLIGHT_STATUSES)) {
			throw new ResponseStatusException(HttpStatus.CONFLICT,
					"Student provisioning is already awaiting approval or execution");
		}
		List<Enrollment> activeEnrollments = enrollmentRepository.findByCourseIdAndStatus(courseId,
				EnrollmentStatus.ACTIVE);
		Map<String, Target> byLogin = new TreeMap<>(Comparator.naturalOrder());
		for (Enrollment enrollment : activeEnrollments) {
			User user = userRepository.findById(enrollment.getStudentId()).orElse(null);
			if (user == null || user.getRole() != UserRole.STUDENT || user.getStatus() != UserStatus.ACTIVE
					|| !StudentLogin.matches(user.getUsername())) {
				continue;
			}
			byLogin.putIfAbsent(user.getUsername(), new Target(user.getId(), user.getUsername()));
		}
		if (byLogin.isEmpty()) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "No active students to provision");
		}
		Map<String, Object> payload = StudentProvisioningPayload.encode(null, new ArrayList<>(byLogin.values()));
		ServerOperation operation = new ServerOperation(ServerOperationType.PROVISION_STUDENTS, payload,
				ServerOperationStatus.PENDING, teacherId);
		ServerOperation saved = serverOperationRepository.save(operation);
		serverOperationCourseRepository.save(new ServerOperationCourse(saved.getId(), courseId));
		log.info("requestRecovery: queued PROVISION_STUDENTS op={} course={} targets={}", saved.getId(), courseId,
				byLogin.size());
		return saved;
	}

	/**
	 * Joins the generic feedback transaction to finalize a {@code PROVISION_STUDENTS}
	 * operation. Locks the course row then the operation row (consistent order with
	 * recovery), refreshes both, revalidates the operation is still APPROVED and
	 * records a structured OS-only result. Never touches web rows, credentials,
	 * email or course status.
	 */
	@Transactional
	public void applyFeedback(UUID operationId, boolean success, String summary, List<String> confirmations) {
		Optional<ServerOperationCourse> link = serverOperationCourseRepository.findByOperationId(operationId);
		UUID courseId = link.map(ServerOperationCourse::getCourseId).orElse(null);
		Course course = null;
		if (courseId != null) {
			course = courseRepository.lockById(courseId).orElse(null);
			if (course != null) {
				entityManager.refresh(course);
			}
		}
		Optional<String> lockedStatus = serverOperationRepository.lockStatusById(operationId);
		if (lockedStatus.isEmpty()) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Operation not found");
		}
		if (!ServerOperationStatus.APPROVED.name().equals(lockedStatus.get())) {
			throw new ResponseStatusException(HttpStatus.CONFLICT,
					"Only approved operations can receive execution feedback");
		}
		ServerOperation operation = serverOperationRepository.findById(operationId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Operation not found"));
		entityManager.refresh(operation);
		Snapshot snapshot;
		if (courseId == null || course == null) {
			String blockedReason = courseId == null ? "invalid_target_configuration" : "course_not_found";
			snapshot = new Snapshot(courseId, course == null ? null : course.getName(),
					course == null ? null : course.getAcademicYear(), List.of(), List.of(), Map.of(), blockedReason);
		}
		else {
			snapshot = studentProvisioningView.resolve(courseId, operation.getPayload());
		}
		StudentProvisioningResult.Outcome outcome = StudentProvisioningResult.evaluate(snapshot, success, summary,
				confirmations);
		if (outcome.completed()) {
			operation.markCompleted(outcome.executionResult());
		}
		else {
			operation.markFailed(outcome.executionResult());
		}
		serverOperationRepository.save(operation);
		log.info("applyFeedback: op={} success={} completed={}", operationId, success, outcome.completed());
	}
}
