package cz.fit.tsm.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import cz.fit.tsm.model.Assignment;
import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.Enrollment;
import cz.fit.tsm.model.Project;
import cz.fit.tsm.model.Team;
import cz.fit.tsm.model.User;
import cz.fit.tsm.repository.AssignmentRepository;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.ProjectRepository;
import cz.fit.tsm.repository.TeamRepository;
import cz.fit.tsm.repository.UserRepository;

/**
 * Resolves the {@code scan} block for a SCAN_SUBMISSIONS operation LIVE from
 * the database at serialization time (F11). Mirrors {@link FolderProvisioningView}
 * but carries each assignment/project/team's <em>stable UUID</em> (as a String)
 * so ingest resolves the exact DB row despite one-way slugging.
 *
 * <p>The block carries only what the client needs to derive paths and attribute
 * results: {@code course_name} + {@code academic_year} (for the slug segments),
 * an {@code assignments} list (each {@code {id, name, logins}}) and a
 * {@code projects} list (each {@code {id, name, teams:[{id, team_name}]}}).
 * It carries only {@code login} and {@code id}/{@code name} — no email, real
 * name, or admission_number — the N-series PII invariant.
 *
 * <p>Assignment logins are the course's <em>enrolled</em> students. The team
 * track carries team id + name only — the team submission folder is one shared
 * drop keyed by the team slug, so member logins are not needed for the scan.
 */
@Component
public class SubmissionScanView {

	private final CourseRepository courseRepository;
	private final AssignmentRepository assignmentRepository;
	private final ProjectRepository projectRepository;
	private final TeamRepository teamRepository;
	private final EnrollmentRepository enrollmentRepository;
	private final UserRepository userRepository;

	public SubmissionScanView(CourseRepository courseRepository,
			AssignmentRepository assignmentRepository,
			ProjectRepository projectRepository,
			TeamRepository teamRepository,
			EnrollmentRepository enrollmentRepository,
			UserRepository userRepository) {
		this.courseRepository = courseRepository;
		this.assignmentRepository = assignmentRepository;
		this.projectRepository = projectRepository;
		this.teamRepository = teamRepository;
		this.enrollmentRepository = enrollmentRepository;
		this.userRepository = userRepository;
	}

	public Map<String, Object> build(UUID courseId) {
		Course course = courseRepository.findById(courseId).orElse(null);
		if (course == null) {
			return null;
		}

		// Resolve enrolled student logins once (for every assignment).
		List<UUID> enrolledIds = enrollmentRepository.findByCourseId(courseId).stream()
				.map(Enrollment::getStudentId)
				.toList();
		Map<UUID, String> loginById = userRepository.findAllById(enrolledIds).stream()
				.collect(Collectors.toMap(User::getId, User::getUsername));
		List<String> enrolledLogins = enrolledIds.stream()
				.map(loginById::get)
				.filter(login -> login != null)
				.toList();

		List<Map<String, Object>> assignmentBlocks = new ArrayList<>();
		for (Assignment assignment : assignmentRepository.findByCourseId(courseId)) {
			Map<String, Object> block = new LinkedHashMap<>();
			block.put("id", assignment.getId().toString());
			block.put("name", assignment.getName());
			block.put("logins", new ArrayList<>(enrolledLogins));
			assignmentBlocks.add(block);
		}

		List<Map<String, Object>> projectBlocks = new ArrayList<>();
		for (Project project : projectRepository.findByCourseId(courseId)) {
			List<Map<String, Object>> teamBlocks = new ArrayList<>();
			for (Team team : teamRepository.findByProjectId(project.getId())) {
				Map<String, Object> teamBlock = new LinkedHashMap<>();
				teamBlock.put("id", team.getId().toString());
				teamBlock.put("team_name", team.getName());
				teamBlocks.add(teamBlock);
			}

			Map<String, Object> projectBlock = new LinkedHashMap<>();
			projectBlock.put("id", project.getId().toString());
			projectBlock.put("name", project.getName());
			projectBlock.put("teams", teamBlocks);
			projectBlocks.add(projectBlock);
		}

		Map<String, Object> block = new LinkedHashMap<>();
		block.put("course_name", course.getName());
		block.put("academic_year", course.getAcademicYear());
		block.put("assignments", assignmentBlocks);
		block.put("projects", projectBlocks);
		return block;
	}
}
