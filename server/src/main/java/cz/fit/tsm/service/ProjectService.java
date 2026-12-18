package cz.fit.tsm.service;

import java.time.Instant;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.model.Project;
import cz.fit.tsm.repository.CourseRepository;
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

	public ProjectService(ProjectRepository projectRepository, CourseRepository courseRepository) {
		this.projectRepository = projectRepository;
		this.courseRepository = courseRepository;
	}

	/**
	 * Creates a team-project in a course the teacher owns. Creates no teams — the
	 * teacher imports a {@code team_name,admission_number} CSV afterwards.
	 *
	 * @throws ResponseStatusException 404 if the course does not exist or is not
	 *                                 owned by this teacher.
	 */
	@Transactional
	public Project createTeamProject(UUID courseId, UUID teacherId, String name, Instant deadline) {
		courseRepository.findByIdAndTeacherId(courseId, teacherId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Course not found"));

		Project saved = projectRepository.save(new Project(courseId, name, TYPE_TEAM, deadline));
		log.info("createTeamProject: project={} course={} teacher={}", saved.getId(), courseId, teacherId);
		return saved;
	}
}
