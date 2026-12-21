package cz.fit.tsm.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import cz.fit.tsm.dto.ProjectTeamView;
import cz.fit.tsm.dto.StudentTeamView;
import cz.fit.tsm.model.Project;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationProject;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.model.Team;
import cz.fit.tsm.model.TeamMembership;
import cz.fit.tsm.model.User;
import cz.fit.tsm.repository.ProjectRepository;
import cz.fit.tsm.repository.ServerOperationProjectRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.TeamMembershipRepository;
import cz.fit.tsm.repository.TeamRepository;
import cz.fit.tsm.repository.UserRepository;
import cz.fit.tsm.service.csv.ParsedTeamRow;

/**
 * Read-only projection of the derived student-team state (PR #18). There is no
 * student-team table: a team is either an in-flight {@code IMPORT_TEAMS} operation
 * (members encoded in its jsonb payload, team_name = owner's username) that is
 * PENDING admin approval or APPROVED but not yet executed, or a provisioned
 * {@code teams}/{@code team_members} pair created
 * when the operation is executed. This service unifies both views so the student
 * UI and the team-formation guards can ask "who is already on a team?" and "what
 * is my team?" without caring which state a team is in.
 *
 * <p>Per-project N+1 lookups are accepted here, matching the existing team-import
 * projection pattern; a course has few projects.
 */
@Service
public class StudentTeamQuery {

	private static final List<ServerOperationStatus> IN_FLIGHT_STATUSES =
			List.of(ServerOperationStatus.PENDING, ServerOperationStatus.APPROVED);

	private final ServerOperationRepository serverOperationRepository;
	private final ServerOperationProjectRepository serverOperationProjectRepository;
	private final ProjectRepository projectRepository;
	private final TeamRepository teamRepository;
	private final TeamMembershipRepository teamMembershipRepository;
	private final UserRepository userRepository;

	public StudentTeamQuery(ServerOperationRepository serverOperationRepository,
			ServerOperationProjectRepository serverOperationProjectRepository,
			ProjectRepository projectRepository, TeamRepository teamRepository,
			TeamMembershipRepository teamMembershipRepository, UserRepository userRepository) {
		this.serverOperationRepository = serverOperationRepository;
		this.serverOperationProjectRepository = serverOperationProjectRepository;
		this.projectRepository = projectRepository;
		this.teamRepository = teamRepository;
		this.teamMembershipRepository = teamMembershipRepository;
		this.userRepository = userRepository;
	}

	/**
	 * The students in the course who are already on a team, whether the team is
	 * provisioned or still in flight (pending approval, or approved but not yet
	 * executed). Used by the team-formation guards to
	 * reject a student who is already committed.
	 */
	public Set<UUID> teamedStudentIds(UUID courseId) {
		Set<UUID> result = new LinkedHashSet<>(provisionedStudentIds(courseId));
		result.addAll(inFlightStudentIds(courseId));
		return result;
	}

	/**
	 * Like {@link #teamedStudentIds}, but ignores reservations held by the owner's
	 * own team: provisioned teams named after the owner's username that the owner
	 * belongs to, and in-flight operations the owner requested. Used when the owner edits or re-attaches
	 * their team, so that keeping current teammates is allowed. Reservations held
	 * by any other team still count, so a mere member cannot use this exemption.
	 */
	public Set<UUID> teamedStudentIdsExcludingOwner(UUID courseId, UUID ownerId) {
		String ownerTeamName = userRepository.findById(ownerId).map(User::getUsername).orElse(null);
		Set<UUID> projectIds = courseProjectIds(courseId);
		Set<UUID> result = new LinkedHashSet<>();
		for (UUID projectId : projectIds) {
			Map<UUID, String> namesById = teamRepository.findByProjectId(projectId).stream()
					.collect(Collectors.toMap(Team::getId, Team::getName));
			List<TeamMembership> memberships = teamMembershipRepository.findByProjectId(projectId);
			// The owner's own team: named after the owner AND containing the owner. A same-named
			// team the owner is not on (for example from a teacher CSV) exempts nobody.
			Set<UUID> ownTeamIds = memberships.stream()
					.filter(m -> ownerId.equals(m.getStudentId()))
					.map(TeamMembership::getTeamId)
					.filter(teamId -> ownerTeamName != null && ownerTeamName.equals(namesById.get(teamId)))
					.collect(Collectors.toSet());
			for (TeamMembership membership : memberships) {
				if (!ownTeamIds.contains(membership.getTeamId())) {
					result.add(membership.getStudentId());
				}
			}
		}
		for (ServerOperation op : inFlightOpsInProjects(projectIds)) {
			if (!ownerId.equals(op.getRequestedBy())) {
				addPayloadStudents(op, result);
			}
		}
		return result;
	}

	/**
	 * The students in the course who are on a <em>provisioned</em> team only
	 * (ignores in-flight operations). Contributes to {@link #teamedStudentIds}.
	 */
	public Set<UUID> provisionedStudentIds(UUID courseId) {
		Set<UUID> result = new LinkedHashSet<>();
		for (UUID projectId : courseProjectIds(courseId)) {
			for (TeamMembership membership : teamMembershipRepository.findByProjectId(projectId)) {
				result.add(membership.getStudentId());
			}
		}
		return result;
	}

	/**
	 * Whether an import would assign a student to a different logical team in
	 * this course. On the target project, every team named in the payload is
	 * replaced, so those memberships do not conflict. On other projects, only
	 * the same name as that student's destination represents the same team.
	 *
	 * <p>Check each membership independently: an exempt membership must never
	 * hide a conflicting membership for the same student on another project.
	 * Like the existing guard this considers all decoded rows, not just client
	 * confirmations. It is a feedback-time check, not concurrency control.
	 */
	public boolean hasProvisionedTeamConflict(UUID courseId, UUID targetProjectId, List<ParsedTeamRow> rows) {
		Map<UUID, Set<String>> destinations = new HashMap<>();
		Set<String> replacedNames = new LinkedHashSet<>();
		for (ParsedTeamRow row : rows) {
			replacedNames.add(row.teamName());
			userRepository.findByAdmissionNumber(row.admissionNumber()).ifPresent(user ->
					destinations.computeIfAbsent(user.getId(), ignored -> new LinkedHashSet<>()).add(row.teamName()));
		}
		if (destinations.isEmpty()) {
			return false;
		}
		for (UUID projectId : courseProjectIds(courseId)) {
			Map<UUID, String> namesById = teamRepository.findByProjectId(projectId).stream()
					.collect(Collectors.toMap(Team::getId, Team::getName));
			for (TeamMembership membership : teamMembershipRepository.findByProjectId(projectId)) {
				Set<String> desiredNames = destinations.get(membership.getStudentId());
				if (desiredNames == null) {
					continue;
				}
				String existingName = namesById.get(membership.getTeamId());
				if (projectId.equals(targetProjectId)) {
					if (!replacedNames.contains(existingName)) {
						return true;
					}
				}
				else if (desiredNames.stream().anyMatch(name -> !Objects.equals(name, existingName))) {
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * The student's team for display, if any. Prefers a provisioned membership,
	 * then an in-flight (PENDING or APPROVED) team the student owns, then one the
	 * student is a member of; within each, the newest operation wins. Empty if the student is on no team in the course.
	 */
	public Optional<StudentTeamView> myTeam(UUID studentId, UUID courseId) {
		Set<UUID> projectIds = courseProjectIds(courseId);

		Optional<StudentTeamView> provisioned = provisionedTeamFor(studentId, projectIds);
		if (provisioned.isPresent()) {
			return provisioned;
		}

		List<ServerOperation> inFlightOps = inFlightOpsInProjects(projectIds);

		// Owned in-flight team takes priority over being a member of someone else's.
		for (ServerOperation op : inFlightOps) {
			if (studentId.equals(op.getRequestedBy())) {
				return Optional.of(inFlightView(op, projectOf(op)));
			}
		}
		for (ServerOperation op : inFlightOps) {
			StudentTeamView view = inFlightView(op, projectOf(op));
			boolean isMember = view.members().stream()
					.anyMatch(m -> studentId.equals(m.studentId()));
			if (isMember) {
				return Optional.of(view);
			}
		}
		return Optional.empty();
	}

	/**
	 * All provisioned teams on a project with their members' display info, for the
	 * teacher's read-only "who is on each team" view. Teams with no members still
	 * appear (empty member list). Members are sorted by username and teams by name
	 * for stable output. In-flight (not yet executed) teams are not included — this view
	 * reflects only teams that have been provisioned.
	 */
	public List<ProjectTeamView> teamsForProject(UUID projectId) {
		List<Team> teams = teamRepository.findByProjectId(projectId);
		if (teams.isEmpty()) {
			return List.of();
		}

		List<TeamMembership> memberships = teamMembershipRepository.findByProjectId(projectId);
		Set<UUID> studentIds = memberships.stream()
				.map(TeamMembership::getStudentId)
				.collect(Collectors.toCollection(LinkedHashSet::new));
		Map<UUID, User> usersById = userRepository.findAllById(studentIds).stream()
				.collect(Collectors.toMap(User::getId, Function.identity()));

		Map<UUID, List<TeamMembership>> membershipsByTeam = memberships.stream()
				.collect(Collectors.groupingBy(TeamMembership::getTeamId));

		List<ProjectTeamView> result = new ArrayList<>();
		for (Team team : teams) {
			List<ProjectTeamView.Member> members = membershipsByTeam
					.getOrDefault(team.getId(), List.of()).stream()
					.map(m -> {
						User user = usersById.get(m.getStudentId());
						return user != null
								? new ProjectTeamView.Member(user.getId(), user.getUsername(), fullName(user))
								: new ProjectTeamView.Member(m.getStudentId(), null, null);
					})
					.sorted(Comparator.comparing(ProjectTeamView.Member::username,
							Comparator.nullsLast(Comparator.naturalOrder())))
					.collect(Collectors.toList());
			result.add(new ProjectTeamView(team.getId(), team.getName(), members));
		}
		result.sort(Comparator.comparing(ProjectTeamView::teamName,
				Comparator.nullsLast(Comparator.naturalOrder())));
		return result;
	}

	private Set<UUID> inFlightStudentIds(UUID courseId) {
		Set<UUID> result = new LinkedHashSet<>();
		for (ServerOperation op : inFlightOpsInProjects(courseProjectIds(courseId))) {
			addPayloadStudents(op, result);
		}
		return result;
	}

	private void addPayloadStudents(ServerOperation op, Set<UUID> result) {
		for (ParsedTeamRow row : TeamImportPayload.decodeRows(op.getPayload())) {
			userRepository.findByAdmissionNumber(row.admissionNumber())
					.ifPresent(user -> result.add(user.getId()));
		}
	}

	private Optional<StudentTeamView> provisionedTeamFor(UUID studentId, Set<UUID> projectIds) {
		for (UUID projectId : projectIds) {
			List<TeamMembership> memberships = teamMembershipRepository.findByProjectId(projectId);
			Optional<TeamMembership> mine = memberships.stream()
					.filter(m -> studentId.equals(m.getStudentId()))
					.findFirst();
			if (mine.isEmpty()) {
				continue;
			}
			UUID teamId = mine.get().getTeamId();
			Team team = teamRepository.findByProjectId(projectId).stream()
					.filter(t -> teamId.equals(t.getId()))
					.findFirst()
					.orElse(null);
			List<StudentTeamView.MemberView> members = memberships.stream()
					.filter(m -> teamId.equals(m.getTeamId()))
					.map(m -> memberView(m.getStudentId()))
					.collect(Collectors.toList());
			String teamName = team != null ? team.getName() : null;
			// A student team's name IS its owner's username (set when the IMPORT_TEAMS op was
			// built), so the owner survives provisioning and can be recovered here. This keeps
			// ownerId non-null for provisioned teams, which later owner-only checks rely on.
			UUID ownerId = ownerIdForTeamName(teamName);
			return Optional.of(new StudentTeamView(projectId, teamName, ownerId, members,
					StudentTeamView.Status.PROVISIONED));
		}
		return Optional.empty();
	}

	private StudentTeamView inFlightView(ServerOperation op, UUID projectId) {
		List<ParsedTeamRow> rows = TeamImportPayload.decodeRows(op.getPayload());
		String teamName = rows.isEmpty() ? null : rows.get(0).teamName();
		List<StudentTeamView.MemberView> members = new ArrayList<>();
		for (ParsedTeamRow row : rows) {
			members.add(userRepository.findByAdmissionNumber(row.admissionNumber())
					.map(user -> new StudentTeamView.MemberView(
							user.getId(), user.getUsername(), fullName(user)))
					.orElseGet(() -> new StudentTeamView.MemberView(null, null, null)));
		}
		StudentTeamView.Status status = op.getStatus() == ServerOperationStatus.APPROVED
				? StudentTeamView.Status.APPROVED
				: StudentTeamView.Status.PENDING;
		return new StudentTeamView(projectId, teamName, op.getRequestedBy(), members, status);
	}

	/** The owner's id for a student team, resolved from the team name (= owner's username). */
	private UUID ownerIdForTeamName(String teamName) {
		if (teamName == null) {
			return null;
		}
		return userRepository.findByUsername(teamName)
				.map(User::getId)
				.orElse(null);
	}

	private StudentTeamView.MemberView memberView(UUID studentId) {
		return userRepository.findById(studentId)
				.map(user -> new StudentTeamView.MemberView(
						user.getId(), user.getUsername(), fullName(user)))
				.orElseGet(() -> new StudentTeamView.MemberView(studentId, null, null));
	}

	/**
	 * IMPORT_TEAMS operations in the given projects that still reserve their
	 * members: awaiting approval, or approved but without execution feedback yet.
	 * REJECTED, FAILED, and COMPLETED operations release their reservation.
	 */
	private List<ServerOperation> inFlightOpsInProjects(Set<UUID> projectIds) {
		List<ServerOperation> result = new ArrayList<>();
		for (ServerOperation op : serverOperationRepository.findByTypeAndStatusInOrderByCreatedAtDesc(
				ServerOperationType.IMPORT_TEAMS, IN_FLIGHT_STATUSES)) {
			UUID projectId = projectOf(op);
			if (projectId != null && projectIds.contains(projectId)) {
				result.add(op);
			}
		}
		return result;
	}

	private UUID projectOf(ServerOperation op) {
		return serverOperationProjectRepository.findByOperationId(op.getId())
				.map(ServerOperationProject::getProjectId)
				.orElse(null);
	}

	private Set<UUID> courseProjectIds(UUID courseId) {
		return projectRepository.findByCourseId(courseId).stream()
				.map(Project::getId)
				.collect(Collectors.toCollection(LinkedHashSet::new));
	}

	private static String fullName(User user) {
		// Null-safe: a missing name part must not render as the literal "null"
		// (e.g. "null Smith"); treat it as empty and trim the result.
		String first = user.getFirstName() == null ? "" : user.getFirstName();
		String last = user.getLastName() == null ? "" : user.getLastName();
		return (first + " " + last).trim();
	}
}
