package cz.fit.tsm.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import cz.fit.tsm.model.Assignment;
import cz.fit.tsm.model.Enrollment;
import cz.fit.tsm.model.Project;
import cz.fit.tsm.model.Submission;
import cz.fit.tsm.model.Team;
import cz.fit.tsm.model.User;
import cz.fit.tsm.repository.AssignmentRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.ProjectRepository;
import cz.fit.tsm.repository.SubmissionRepository;
import cz.fit.tsm.repository.TeamRepository;
import cz.fit.tsm.repository.UserRepository;

/**
 * Per-course submission status table (F11). Driven by the <em>current live
 * roster</em> — enrolled students per assignment, current teams per project —
 * left-joined against {@code submissions}. A departed student whose stale row
 * survives in {@code submissions} is excluded (not in the live roster); a
 * newly-enrolled student with no folder appears as not-submitted.
 *
 * <p>On-time is {@code submittedAt != null && !submittedAt.isAfter(deadline)}
 * so a submission exactly at the deadline counts as on-time.
 */
@Component
public class SubmissionStatusView {

	public record StudentRow(String login, boolean submitted, boolean onTime) {
	}

	public record TeamRow(String teamName, boolean submitted, boolean onTime) {
	}

	public record AssignmentStatus(String name, Instant deadline, List<StudentRow> rows) {
	}

	public record ProjectStatus(String name, Instant deadline, List<TeamRow> rows) {
	}

	public record CourseStatus(List<AssignmentStatus> assignments, List<ProjectStatus> projects) {
	}

	private final AssignmentRepository assignmentRepository;
	private final ProjectRepository projectRepository;
	private final TeamRepository teamRepository;
	private final EnrollmentRepository enrollmentRepository;
	private final UserRepository userRepository;
	private final SubmissionRepository submissionRepository;

	public SubmissionStatusView(AssignmentRepository assignmentRepository,
			ProjectRepository projectRepository,
			TeamRepository teamRepository,
			EnrollmentRepository enrollmentRepository,
			UserRepository userRepository,
			SubmissionRepository submissionRepository) {
		this.assignmentRepository = assignmentRepository;
		this.projectRepository = projectRepository;
		this.teamRepository = teamRepository;
		this.enrollmentRepository = enrollmentRepository;
		this.userRepository = userRepository;
		this.submissionRepository = submissionRepository;
	}

	public CourseStatus build(UUID courseId) {
		List<Assignment> assignments = assignmentRepository.findByCourseId(courseId);
		List<Project> projects = projectRepository.findByCourseId(courseId);

		// Live roster: enrolled students (login order preserved).
		List<UUID> enrolledIds = enrollmentRepository.findByCourseId(courseId).stream()
				.map(Enrollment::getStudentId)
				.toList();
		Map<UUID, String> loginById = userRepository.findAllById(enrolledIds).stream()
				.collect(Collectors.toMap(User::getId, User::getUsername));

		List<AssignmentStatus> assignmentStatuses = new ArrayList<>();
		if (!assignments.isEmpty()) {
			// submissions keyed by (assignmentId -> studentId -> submittedAt)
			Map<UUID, Map<UUID, Instant>> byAssignment = submissionRepository
					.findByAssignmentIdIn(assignments.stream().map(Assignment::getId).toList()).stream()
					.collect(Collectors.groupingBy(Submission::getAssignmentId,
							Collectors.toMap(Submission::getStudentId, Submission::getSubmittedAt,
									(left, right) -> left)));
			for (Assignment assignment : assignments) {
				Map<UUID, Instant> submitted = byAssignment.getOrDefault(assignment.getId(), Map.of());
				List<StudentRow> rows = new ArrayList<>();
				for (UUID studentId : enrolledIds) {
					String login = loginById.get(studentId);
					if (login == null) {
						continue;
					}
					Instant submittedAt = submitted.get(studentId);
					rows.add(new StudentRow(login, submittedAt != null,
							onTime(submittedAt, assignment.getDeadline())));
				}
				assignmentStatuses.add(new AssignmentStatus(assignment.getName(),
						assignment.getDeadline(), rows));
			}
		}

		List<ProjectStatus> projectStatuses = new ArrayList<>();
		if (!projects.isEmpty()) {
			Map<UUID, Map<UUID, Instant>> byProject = submissionRepository
					.findByProjectIdIn(projects.stream().map(Project::getId).toList()).stream()
					.collect(Collectors.groupingBy(Submission::getProjectId,
							Collectors.toMap(Submission::getTeamId, Submission::getSubmittedAt,
									(left, right) -> left)));
			for (Project project : projects) {
				Map<UUID, Instant> submitted = byProject.getOrDefault(project.getId(), Map.of());
				List<TeamRow> rows = new ArrayList<>();
				for (Team team : teamRepository.findByProjectId(project.getId())) {
					Instant submittedAt = submitted.get(team.getId());
					rows.add(new TeamRow(team.getName(), submittedAt != null,
							onTime(submittedAt, project.getDeadline())));
				}
				projectStatuses.add(new ProjectStatus(project.getName(), project.getDeadline(), rows));
			}
		}

		return new CourseStatus(assignmentStatuses, projectStatuses);
	}

	private static boolean onTime(Instant submittedAt, Instant deadline) {
		return submittedAt != null && deadline != null && !submittedAt.isAfter(deadline);
	}
}
