package cz.fit.tsm.service;

import java.time.Instant;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.model.EnrollmentStatus;
import cz.fit.tsm.model.Project;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.ProjectRepository;

/**
 * Manages projects within a course (F7). A team-project groups students into
 * teams; each team later becomes one Linux group via the approve →
 * client-applies → report-back spine.
 */
@Service
public class ProjectService {

	private static final Logger log = LoggerFactory.getLogger(ProjectService.class);

	/** The project type for team-projects (teams become Linux groups). */
	private static final String TYPE_TEAM = "TEAM";

	private final ProjectRepository projectRepository;
	private final CourseRepository courseRepository;
	private final EnrollmentRepository enrollmentRepository;

	public ProjectService(ProjectRepository projectRepository, CourseRepository courseRepository,
			EnrollmentRepository enrollmentRepository) {
		this.projectRepository = projectRepository;
		this.courseRepository = courseRepository;
		this.enrollmentRepository = enrollmentRepository;
	}

	/**
	 * Creates a team-project in a course the teacher owns. Creates no teams — the
	 * teacher imports a {@code team_name,admission_number} CSV afterwards. The
	 * course must already have at least
	 * {@link CourseRoster#MIN_ACTIVE_STUDENTS} actively-enrolled students —
	 * coursework cannot be set in a course with no (or a single) student.
	 *
	 * @throws ResponseStatusException 404 if the course does not exist or is not
	 *                                 owned by this teacher; 422 if the course has
	 *                                 fewer than the minimum active students.
	 */
	@Transactional
	public Project createTeamProject(UUID courseId, UUID teacherId, String name, Instant deadline) {
		courseRepository.findByIdAndTeacherId(courseId, teacherId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Course not found"));

		CourseRoster.requireMinimumActiveStudents(
				enrollmentRepository.countByCourseIdAndStatus(courseId, EnrollmentStatus.ACTIVE));

		Project saved = projectRepository.save(new Project(courseId, name, TYPE_TEAM, deadline));
		log.info("createTeamProject: project={} course={} teacher={}", saved.getId(), courseId, teacherId);
		return saved;
	}
}
