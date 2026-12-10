package cz.fit.tsm.service;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.dto.CreateProjectRequest;
import cz.fit.tsm.dto.ProjectResponse;
import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.Project;
import cz.fit.tsm.model.ProjectStatus;
import cz.fit.tsm.model.ProjectType;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.ProjectRepository;

/**
 * CRUD for the projects of a course. Every method checks that the course belongs to the
 * teacher first, so a teacher can never touch someone else's projects by guessing an id.
 *
 * For now this only writes to the database. Creating the folders on the Linux server will
 * come later, through a server operation like the one courses use.
 */
@Service
public class ProjectService {

	private static final Logger log = LoggerFactory.getLogger(ProjectService.class);

	private final ProjectRepository projectRepository;
	private final CourseRepository courseRepository;

	public ProjectService(ProjectRepository projectRepository, CourseRepository courseRepository) {
		this.projectRepository = projectRepository;
		this.courseRepository = courseRepository;
	}

	@Transactional(readOnly = true)
	public List<ProjectResponse> listProjects(UUID courseId, UUID teacherId) {
		requireOwnedCourse(courseId, teacherId);
		return projectRepository.findByCourseIdOrderByNameAsc(courseId).stream()
				.map(ProjectResponse::from)
				.toList();
	}

	@Transactional
	public ProjectResponse createProject(UUID courseId, UUID teacherId, CreateProjectRequest request) {
		requireActiveCourse(courseId, teacherId);
		String name = cleanName(request.name());
		ProjectType type = requireType(request.type());
		checkDeadline(request.deadline(), null);

		// The table has no unique index on (course_id, name), so this check is best effort.
		if (projectRepository.existsByCourseIdAndNameIgnoreCase(courseId, name)) {
			throw duplicateName();
		}

		Project project = projectRepository.save(new Project(
				courseId,
				name,
				trimToNull(request.description()),
				type,
				request.deadline(),
				ProjectStatus.PENDING));
		log.info("createProject: project={} course={} teacher={}", project.getId(), courseId, teacherId);
		return ProjectResponse.from(project);
	}

	@Transactional
	public ProjectResponse updateProject(UUID courseId, UUID projectId, UUID teacherId,
			CreateProjectRequest request) {
		requireActiveCourse(courseId, teacherId);
		Project project = requireProject(projectId, courseId);
		String name = cleanName(request.name());
		ProjectType type = requireType(request.type());
		checkDeadline(request.deadline(), project.getDeadline());

		if (projectRepository.existsByCourseIdAndNameIgnoreCaseAndIdNot(courseId, name, projectId)) {
			throw duplicateName();
		}

		project.updateDetails(name, trimToNull(request.description()), type, request.deadline());
		log.info("updateProject: project={} course={} teacher={}", projectId, courseId, teacherId);
		return ProjectResponse.from(projectRepository.save(project));
	}

	@Transactional
	public void removeProject(UUID courseId, UUID projectId, UUID teacherId) {
		requireActiveCourse(courseId, teacherId);
		Project project = requireProject(projectId, courseId);
		if (project.isLockedForRemoval()) {
			throw new ResponseStatusException(HttpStatus.CONFLICT,
					"This project is already approved, removing it from the server is not supported yet");
		}
		projectRepository.delete(project);
		log.info("removeProject: project={} course={} teacher={}", projectId, courseId, teacherId);
	}

	private Course requireOwnedCourse(UUID courseId, UUID teacherId) {
		return courseRepository.findByIdAndTeacherId(courseId, teacherId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Course not found"));
	}

	private Course requireActiveCourse(UUID courseId, UUID teacherId) {
		Course course = requireOwnedCourse(courseId, teacherId);
		if (course.getArchivedAt() != null) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "This course is archived");
		}
		return course;
	}

	private Project requireProject(UUID projectId, UUID courseId) {
		// looking it up by course too, so an id from another course simply isn't found
		return projectRepository.findByIdAndCourseId(projectId, courseId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Project not found"));
	}

	private static String cleanName(String name) {
		if (name == null || name.isBlank()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Project name is required");
		}
		return name.trim();
	}

	private static ProjectType requireType(ProjectType type) {
		if (type == null) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Project type is required");
		}
		return type;
	}

	// Only complain about the deadline when it actually changed, otherwise editing the
	// description of an old project would fail just because its deadline has passed.
	private static void checkDeadline(Instant newDeadline, Instant currentDeadline) {
		if (newDeadline != null && !newDeadline.equals(currentDeadline) && newDeadline.isBefore(Instant.now())) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The deadline must be in the future");
		}
	}

	private static ResponseStatusException duplicateName() {
		return new ResponseStatusException(HttpStatus.CONFLICT, "This course already has a project with that name");
	}

	private static String trimToNull(String value) {
		if (value == null) {
			return null;
		}
		String trimmed = value.trim();
		return trimmed.isEmpty() ? null : trimmed;
	}
}
