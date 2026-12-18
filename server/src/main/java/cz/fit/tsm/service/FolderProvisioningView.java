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
import cz.fit.tsm.model.TeamMembership;
import cz.fit.tsm.model.User;
import cz.fit.tsm.repository.AssignmentRepository;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.ProjectRepository;
import cz.fit.tsm.repository.TeamMembershipRepository;
import cz.fit.tsm.repository.TeamRepository;
import cz.fit.tsm.repository.UserRepository;

/**
 * Resolves the {@code provisioning} block for a PROVISION_FOLDERS operation
 * LIVE from the database at serialization time (F8). The block is never
 * persisted: logins reflect the current DB state when the client polls.
 *
 * <p>The block carries only what the client needs to derive paths and create
 * folders: {@code course_name} + {@code academic_year} (for the year/course
 * slug segments), an {@code assignments} list (each {@code {name, logins}})
 * and a {@code projects} list (each {@code {name, teams:[{team_name, logins}]}}).
 * It carries only {@code login} — no email, name, or admission_number — the
 * N-series PII invariant.
 *
 * <p>Assignment logins are the course's <em>enrolled</em> students; team logins
 * are the team's members. A member who is not enrolled still appears under
 * their team but not under an assignment. This component — not the DTO —
 * touches the repositories.
 */
@Component
public class FolderProvisioningView {

	private final CourseRepository courseRepository;
	private final AssignmentRepository assignmentRepository;
	private final ProjectRepository projectRepository;
	private final TeamRepository teamRepository;
	private final TeamMembershipRepository teamMembershipRepository;
	private final EnrollmentRepository enrollmentRepository;
	private final UserRepository userRepository;

	public FolderProvisioningView(CourseRepository courseRepository,
			AssignmentRepository assignmentRepository,
			ProjectRepository projectRepository,
			TeamRepository teamRepository,
			TeamMembershipRepository teamMembershipRepository,
			EnrollmentRepository enrollmentRepository,
			UserRepository userRepository) {
		this.courseRepository = courseRepository;
		this.assignmentRepository = assignmentRepository;
		this.projectRepository = projectRepository;
		this.teamRepository = teamRepository;
		this.teamMembershipRepository = teamMembershipRepository;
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
			block.put("name", assignment.getName());
			block.put("logins", new ArrayList<>(enrolledLogins));
			assignmentBlocks.add(block);
		}

		List<Map<String, Object>> projectBlocks = new ArrayList<>();
		for (Project project : projectRepository.findByCourseId(courseId)) {
			List<TeamMembership> memberships = teamMembershipRepository.findByProjectId(project.getId());
			Map<UUID, List<UUID>> membersByTeam = memberships.stream()
					.collect(Collectors.groupingBy(TeamMembership::getTeamId,
							Collectors.mapping(TeamMembership::getStudentId, Collectors.toList())));
			Map<UUID, String> memberLoginById = userRepository
					.findAllById(memberships.stream().map(TeamMembership::getStudentId).toList())
					.stream()
					.collect(Collectors.toMap(User::getId, User::getUsername, (a, b) -> a));

			List<Map<String, Object>> teamBlocks = new ArrayList<>();
			for (Team team : teamRepository.findByProjectId(project.getId())) {
				List<String> teamLogins = membersByTeam.getOrDefault(team.getId(), List.of()).stream()
						.map(memberLoginById::get)
						.filter(login -> login != null)
						.toList();
				Map<String, Object> teamBlock = new LinkedHashMap<>();
				teamBlock.put("team_name", team.getName());
				teamBlock.put("logins", new ArrayList<>(teamLogins));
				teamBlocks.add(teamBlock);
			}

			Map<String, Object> projectBlock = new LinkedHashMap<>();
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
