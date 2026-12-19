package cz.fit.tsm.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Component;

import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationCourse;
import cz.fit.tsm.model.EnrollmentStatus;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.ServerOperationCourseRepository;
import cz.fit.tsm.repository.UserRepository;

/**
 * Resolves the {@code provisioning} block for a DELETE_STUDENTS operation LIVE
 * from the database at serialization time. The block is never persisted: it
 * reflects the current DB state when the client polls.
 *
 * <p>The block carries ONLY {@code "logins"} — a list of usernames for students
 * who are STILL {@code MARKED_FOR_REMOVAL} and still enrolled in the linked
 * course. This is the PII invariant (N-series): no {@code admission_number},
 * email, or name is emitted.
 *
 * <p>Task 6 will call {@link #build(ServerOperation)} from the serialization
 * path. The method resolves the linked course via {@code ServerOperationCourse}
 * and the target logins from the operation's payload, filtering each against
 * live DB state.
 */
@Component
public class StudentDeletionView {

	private final UserRepository userRepository;
	private final CourseRepository courseRepository;
	private final EnrollmentRepository enrollmentRepository;
	private final ServerOperationCourseRepository operationCourseRepository;

	public StudentDeletionView(UserRepository userRepository,
			CourseRepository courseRepository,
			EnrollmentRepository enrollmentRepository,
			ServerOperationCourseRepository operationCourseRepository) {
		this.userRepository = userRepository;
		this.courseRepository = courseRepository;
		this.enrollmentRepository = enrollmentRepository;
		this.operationCourseRepository = operationCourseRepository;
	}

	/**
	 * Builds a PII-free provisioning block for the given DELETE_STUDENTS
	 * operation. Resolves the linked course and the target logins from the
	 * payload, returning ONLY those still marked for removal AND enrolled.
	 *
	 * @param op a DELETE_STUDENTS ServerOperation
	 * @return a map with a single key {@code "logins"} → list of valid usernames
	 */
	@SuppressWarnings("unchecked")
	public Map<String, Object> build(ServerOperation op) {
		// Resolve the linked course.
		Optional<ServerOperationCourse> opCourse = operationCourseRepository.findByOperationId(op.getId());
		if (opCourse.isEmpty()) {
			return Map.of("logins", List.of());
		}
		UUID courseId = opCourse.get().getCourseId();
		Course course = courseRepository.findById(courseId).orElse(null);
		if (course == null) {
			return Map.of("logins", List.of());
		}

		// Resolve target logins from the payload.
		Object rawLogins = op.getPayload().get("logins");
		if (!(rawLogins instanceof List<?> list)) {
			return Map.of("logins", List.of());
		}

		// Filter to those still MARKED_FOR_REMOVAL and enrolled.
		List<String> validLogins = new ArrayList<>();
		for (Object item : list) {
			String login = String.valueOf(item);
			User u = userRepository.findByUsername(login).orElse(null);
			if (u == null) {
				continue;
			}
			if (u.getStatus() != UserStatus.MARKED_FOR_REMOVAL) {
				continue;
			}
			if (!enrollmentRepository.existsByCourseIdAndStudentId(courseId, u.getId())) {
				continue;
			}
			// F17: skip if the student is still ACTIVE in ANOTHER course — their OS
			// account is still needed there, so deregistering them HERE must not
			// delete it. (The server still flips THIS enrollment to WITHDRAWN at
			// completion; only the userdel is suppressed.)
			if (enrollmentRepository.existsByStudentIdAndStatusAndCourseIdNot(
					u.getId(), EnrollmentStatus.ACTIVE, courseId)) {
				continue;
			}
			// Only the login — no admission_number, email, or name (PII invariant).
			validLogins.add(login);
		}

		return Map.of("logins", List.copyOf(validLogins));
	}
}
