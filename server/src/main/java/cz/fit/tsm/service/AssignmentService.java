package cz.fit.tsm.service;

import java.time.Instant;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.model.Assignment;
import cz.fit.tsm.repository.AssignmentRepository;
import cz.fit.tsm.repository.CourseRepository;

/**
 * Manages individual (per-student) assignments within a course. An assignment
 * is the individual counterpart to a team {@link cz.fit.tsm.model.Project} —
 * the two share only the folder tree, never entities or submission rows.
 */
@Service
public class AssignmentService {

	private static final Logger log = LoggerFactory.getLogger(AssignmentService.class);

	private final AssignmentRepository assignmentRepository;
	private final CourseRepository courseRepository;

	public AssignmentService(AssignmentRepository assignmentRepository, CourseRepository courseRepository) {
		this.assignmentRepository = assignmentRepository;
		this.courseRepository = courseRepository;
	}

	/**
	 * Creates an assignment in a course the teacher owns, with a required
	 * deadline.
	 *
	 * @throws ResponseStatusException 404 if the course does not exist or is not
	 *                                 owned by this teacher.
	 */
	@Transactional
	public Assignment createAssignment(UUID courseId, UUID teacherId, String name, String description,
			Instant deadline) {
		courseRepository.findByIdAndTeacherId(courseId, teacherId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Course not found"));

		Assignment saved = assignmentRepository.save(new Assignment(courseId, name, description, deadline));
		log.info("createAssignment: assignment={} course={} teacher={}", saved.getId(), courseId, teacherId);
		return saved;
	}
}
