package cz.fit.tsm.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;

import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.Enrollment;
import cz.fit.tsm.model.EnrollmentStatus;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.UserRepository;

/**
 * Resolves the {@code provisioning} block for an ARCHIVE_COURSE/UNARCHIVE_COURSE
 * operation LIVE from the database at serialization time (F12). The block is
 * never persisted on the op: logins reflect the current DB state when the client
 * polls — exactly like {@link StudentDeletionView} and {@link FolderProvisioningView}.
 *
 * <p>The block carries ONLY {@code "logins"}: the usernames of students who are
 * currently {@code ACTIVE} and enrolled in the linked course — the accounts the
 * client will {@code usermod --lock} (archive) or {@code --unlock} (unarchive).
 * MARKED_FOR_REMOVAL (queued for deletion) and INACTIVE (already un-enrolled)
 * students are excluded. Only the login is emitted — no email, name, or
 * admission_number — the N-series PII invariant.
 */
@Component
public class CourseArchiveView {

	private final CourseRepository courseRepository;
	private final EnrollmentRepository enrollmentRepository;
	private final UserRepository userRepository;

	public CourseArchiveView(CourseRepository courseRepository,
			EnrollmentRepository enrollmentRepository,
			UserRepository userRepository) {
		this.courseRepository = courseRepository;
		this.enrollmentRepository = enrollmentRepository;
		this.userRepository = userRepository;
	}

	/**
	 * Builds the PII-free provisioning block for the given course.
	 *
	 * @param courseId the linked course
	 * @return a map with a single key {@code "logins"} → list of ACTIVE enrolled
	 *         usernames, or {@code null} if the course does not exist
	 */
	public Map<String, Object> build(UUID courseId) {
		Course course = courseRepository.findById(courseId).orElse(null);
		if (course == null) {
			return null;
		}

		List<UUID> studentIds = enrollmentRepository.findByCourseId(courseId).stream()
				.map(Enrollment::getStudentId)
				.toList();
		List<String> activeLogins = studentIds.isEmpty() ? List.of()
				: userRepository.findAllById(studentIds).stream()
						.filter(u -> u.getStatus() == UserStatus.ACTIVE)
						// F17: do NOT lock a student still ACTIVE in another course —
						// their account is needed there, so archiving THIS course must
						// not disable them. (Only students ACTIVE nowhere else are locked.)
						.filter(u -> !enrollmentRepository.existsByStudentIdAndStatusAndCourseIdNot(
								u.getId(), EnrollmentStatus.ACTIVE, courseId))
						.map(User::getUsername)
						.toList();

		Map<String, Object> block = new LinkedHashMap<>();
		block.put("logins", List.copyOf(activeLogins));
		return block;
	}
}
