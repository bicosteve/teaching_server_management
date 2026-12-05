package cz.fit.tsm.service;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.dto.UserResponse;
import cz.fit.tsm.model.Enrollment;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.UserRepository;

/**
 * Read-only roster query backing the teacher's "Manage Students" view (PR #18
 * C2): lists the students currently enrolled in a course, ordered by username,
 * after verifying the caller owns the course. Loaded fresh on each render so the
 * roster never depends on a transient import summary.
 */
@Service
public class EnrollmentQueryService {

	private final CourseRepository courseRepository;
	private final EnrollmentRepository enrollmentRepository;
	private final UserRepository userRepository;

	public EnrollmentQueryService(CourseRepository courseRepository,
			EnrollmentRepository enrollmentRepository, UserRepository userRepository) {
		this.courseRepository = courseRepository;
		this.enrollmentRepository = enrollmentRepository;
		this.userRepository = userRepository;
	}

	/**
	 * The students currently enrolled in {@code courseId}, ordered by username.
	 * Verifies the teacher owns the course (404 otherwise); returns an empty list
	 * when the course has no enrolments.
	 */
	@Transactional(readOnly = true)
	public List<UserResponse> listEnrolled(UUID courseId, UUID teacherId) {
		courseRepository.findByIdAndTeacherId(courseId, teacherId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Course not found"));

		List<UUID> studentIds = enrollmentRepository.findByCourseId(courseId).stream()
				.map(Enrollment::getStudentId)
				.toList();
		if (studentIds.isEmpty()) {
			return List.of();
		}

		return userRepository.findAllById(studentIds).stream()
				.map(UserResponse::from)
				.sorted(Comparator.comparing(UserResponse::username,
						Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)))
				.toList();
	}
}
