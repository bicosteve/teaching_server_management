package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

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
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.ProjectRepository;
import cz.fit.tsm.repository.ServerOperationProjectRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.TeamMembershipRepository;
import cz.fit.tsm.repository.TeamRepository;
import cz.fit.tsm.repository.UserRepository;
import cz.fit.tsm.service.csv.ParsedTeamRow;

/**
 * Tests the derived student-team state (no new table): a team is either a PENDING
 * {@code IMPORT_TEAMS} operation (members encoded in its jsonb payload) or a
 * provisioned {@code teams}/{@code team_members} pair created by the approval
 * pipeline. {@link StudentTeamQuery} unifies both views.
 */
class StudentTeamQueryTest {

	private static final UUID COURSE_ID = UUID.randomUUID();
	private static final UUID PROJECT_ID = UUID.randomUUID();
	private static final UUID OTHER_PROJECT_ID = UUID.randomUUID();
	private static final List<ServerOperationStatus> IN_FLIGHT = List.of(ServerOperationStatus.PENDING, ServerOperationStatus.APPROVED);

	private ServerOperationRepository serverOperationRepository;
	private ServerOperationProjectRepository serverOperationProjectRepository;
	private ProjectRepository projectRepository;
	private TeamRepository teamRepository;
	private TeamMembershipRepository teamMembershipRepository;
	private UserRepository userRepository;
	private StudentTeamQuery query;

	private final StudentTeamPayloadFactory payloadFactory = new StudentTeamPayloadFactory();

	@BeforeEach
	void setUp() {
		serverOperationRepository = Mockito.mock(ServerOperationRepository.class);
		serverOperationProjectRepository = Mockito.mock(ServerOperationProjectRepository.class);
		projectRepository = Mockito.mock(ProjectRepository.class);
		teamRepository = Mockito.mock(TeamRepository.class);
		teamMembershipRepository = Mockito.mock(TeamMembershipRepository.class);
		userRepository = Mockito.mock(UserRepository.class);
		query = new StudentTeamQuery(serverOperationRepository, serverOperationProjectRepository, projectRepository,
				teamRepository, teamMembershipRepository, userRepository);
	}

	private static void setField(Object target, Class<?> declaring, String name, Object value) {
		try {
			Field f = declaring.getDeclaredField(name);
			f.setAccessible(true);
			f.set(target, value);
		}
		catch (ReflectiveOperationException e) {
			throw new RuntimeException(e);
		}
	}

	private static Project project(UUID id, UUID courseId) {
		Project p = new Project(courseId, "proj", "TEAM", java.time.Instant.now());
		setField(p, Project.class, "id", id);
		return p;
	}

	private static Team team(UUID id, UUID projectId, String name) {
		Team t = new Team(projectId, name, "/path");
		setField(t, Team.class, "id", id);
		return t;
	}

	private static User user(UUID id, String username, String admission, String first, String last) {
		User u = new User(first, last, username + "@fit.cz", "hash", UserRole.STUDENT, username, UserStatus.ACTIVE,
				admission, null);
		setField(u, User.class, "id", id);
		return u;
	}

	private ServerOperation pendingOp(UUID owner, Map<String, Object> payload) {
		ServerOperation op = new ServerOperation(ServerOperationType.IMPORT_TEAMS, payload,
				ServerOperationStatus.PENDING, owner);
		setField(op, ServerOperation.class, "id", UUID.randomUUID());
		return op;
	}

	@Test
	void teamedIncludesApprovedPayloadMembers() {
		UUID owner = UUID.randomUUID();
		User member = user(UUID.randomUUID(), "alice", "A1", "Alice", "A");
		ServerOperation op = pendingOp(owner, payloadFactory.build("owner", List.of("A1")));
		op.markApproved(UUID.randomUUID());
		stubInFlight(op);
		when(userRepository.findByAdmissionNumber("A1")).thenReturn(Optional.of(member));
		assertEquals(Set.of(member.getId()), query.teamedStudentIds(COURSE_ID));
	}

	@Test
	void myTeamShowsApprovedTeamWithApprovedStatus() {
		UUID owner = UUID.randomUUID();
		ServerOperation op = pendingOp(owner, payloadFactory.build("owner", List.of("A1")));
		op.markApproved(UUID.randomUUID());
		stubInFlight(op);
		assertEquals("APPROVED", query.myTeam(owner, COURSE_ID).orElseThrow().status().name());
	}

	@Test
	void excludingOwnerOmitsOwnersProvisionedTeamAndOwnInFlightOps() {
		User owner = user(UUID.randomUUID(), "owner", "A0", "Own", "Er");
		User pendingMember = user(UUID.randomUUID(), "alice", "A1", "Alice", "A");
		UUID provisionedMember = UUID.randomUUID();
		ServerOperation op = pendingOp(owner.getId(), payloadFactory.build("owner", List.of("A1")));
		op.markApproved(UUID.randomUUID());
		stubInFlight(op);
		when(userRepository.findById(owner.getId())).thenReturn(Optional.of(owner));
		when(userRepository.findByAdmissionNumber("A1")).thenReturn(Optional.of(pendingMember));
		stubMemberships(PROJECT_ID, "owner", owner.getId(), provisionedMember);
		assertEquals(Set.of(pendingMember.getId(), owner.getId(), provisionedMember), query.teamedStudentIds(COURSE_ID));
		assertEquals(Set.of(), query.teamedStudentIdsExcludingOwner(COURSE_ID, owner.getId()));
	}

	@Test
	void excludingOwnerStillCountsMembersReservedByOthers() {
		User owner = user(UUID.randomUUID(), "owner", "A0", "Own", "Er");
		User member = user(UUID.randomUUID(), "alice", "A1", "Alice", "A");
		ServerOperation own = pendingOp(owner.getId(), payloadFactory.build("owner", List.of("A1")));
		ServerOperation other = pendingOp(UUID.randomUUID(), payloadFactory.build("other", List.of("A1")));
		stubInFlight(own, other);
		when(userRepository.findById(owner.getId())).thenReturn(Optional.of(owner));
		when(userRepository.findByAdmissionNumber("A1")).thenReturn(Optional.of(member));
		assertEquals(Set.of(member.getId()), query.teamedStudentIdsExcludingOwner(COURSE_ID, owner.getId()));
		stubMembership(PROJECT_ID, member.getId(), "other");
		assertEquals(Set.of(member.getId()), query.teamedStudentIdsExcludingOwner(COURSE_ID, owner.getId()));
	}

	/** A team named after the owner exempts nobody unless the owner is actually on it. */
	@Test
	void excludingOwnerIgnoresSameNamedTeamWithoutOwner() {
		User owner = user(UUID.randomUUID(), "owner", "A0", "Own", "Er");
		UUID member = UUID.randomUUID();
		when(projectRepository.findByCourseId(COURSE_ID)).thenReturn(List.of(project(PROJECT_ID, COURSE_ID)));
		when(userRepository.findById(owner.getId())).thenReturn(Optional.of(owner));
		stubMemberships(PROJECT_ID, "owner", member);
		assertEquals(Set.of(member), query.teamedStudentIdsExcludingOwner(COURSE_ID, owner.getId()));
	}

	private void stubMemberships(UUID projectId, String teamName, UUID... studentIds) {
		UUID teamId = UUID.randomUUID();
		when(teamRepository.findByProjectId(projectId)).thenReturn(List.of(team(teamId, projectId, teamName)));
		List<TeamMembership> memberships = new java.util.ArrayList<>();
		for (UUID studentId : studentIds) {
			memberships.add(new TeamMembership(teamId, studentId, projectId));
		}
		when(teamMembershipRepository.findByProjectId(projectId)).thenReturn(memberships);
	}

	private void stubInFlight(ServerOperation... ops) {
		when(projectRepository.findByCourseId(COURSE_ID)).thenReturn(List.of(project(PROJECT_ID, COURSE_ID)));
		when(serverOperationRepository.findByTypeAndStatusInOrderByCreatedAtDesc(ServerOperationType.IMPORT_TEAMS, IN_FLIGHT))
			.thenReturn(List.of(ops));
		for (ServerOperation op : ops) {
			when(serverOperationProjectRepository.findByOperationId(op.getId()))
				.thenReturn(Optional.of(new ServerOperationProject(op.getId(), PROJECT_ID)));
		}
	}

	@Test
	void teamedIncludesProvisionedMembers() {
		UUID s1 = UUID.randomUUID();
		UUID teamId = UUID.randomUUID();
		when(projectRepository.findByCourseId(eq(COURSE_ID)))
				.thenReturn(List.of(project(PROJECT_ID, COURSE_ID)));
		when(teamMembershipRepository.findByProjectId(eq(PROJECT_ID)))
				.thenReturn(List.of(new TeamMembership(teamId, s1, PROJECT_ID)));
		when(serverOperationRepository.findByTypeAndStatusInOrderByCreatedAtDesc(
				ServerOperationType.IMPORT_TEAMS, IN_FLIGHT)).thenReturn(List.of());

		Set<UUID> teamed = query.teamedStudentIds(COURSE_ID);

		assertTrue(teamed.contains(s1));
	}

	@Test
	void teamedIncludesPendingPayloadMembers() {
		UUID owner = UUID.randomUUID();
		UUID sPending = UUID.randomUUID();
		User pendingUser = user(sPending, "alice", "A1", "Alice", "A");
		Map<String, Object> payload = payloadFactory.build("owner", List.of("A1"));
		ServerOperation op = pendingOp(owner, payload);

		when(projectRepository.findByCourseId(eq(COURSE_ID)))
				.thenReturn(List.of(project(PROJECT_ID, COURSE_ID)));
		when(teamMembershipRepository.findByProjectId(eq(PROJECT_ID))).thenReturn(List.of());
		when(serverOperationRepository.findByTypeAndStatusInOrderByCreatedAtDesc(
				ServerOperationType.IMPORT_TEAMS, IN_FLIGHT)).thenReturn(List.of(op));
		when(serverOperationProjectRepository.findByOperationId(eq(op.getId())))
				.thenReturn(Optional.of(new ServerOperationProject(op.getId(), PROJECT_ID)));
		when(userRepository.findByAdmissionNumber(eq("A1"))).thenReturn(Optional.of(pendingUser));

		Set<UUID> teamed = query.teamedStudentIds(COURSE_ID);

		assertTrue(teamed.contains(sPending));
	}

	@Test
	void teamedIgnoresPendingOpsOfOtherCourses() {
		UUID owner = UUID.randomUUID();
		UUID sPending = UUID.randomUUID();
		User pendingUser = user(sPending, "bob", "A2", "Bob", "B");
		Map<String, Object> payload = payloadFactory.build("owner", List.of("A2"));
		ServerOperation op = pendingOp(owner, payload);

		when(projectRepository.findByCourseId(eq(COURSE_ID)))
				.thenReturn(List.of(project(PROJECT_ID, COURSE_ID)));
		when(teamMembershipRepository.findByProjectId(eq(PROJECT_ID))).thenReturn(List.of());
		when(serverOperationRepository.findByTypeAndStatusInOrderByCreatedAtDesc(
				ServerOperationType.IMPORT_TEAMS, IN_FLIGHT)).thenReturn(List.of(op));
		when(serverOperationProjectRepository.findByOperationId(eq(op.getId())))
				.thenReturn(Optional.of(new ServerOperationProject(op.getId(), OTHER_PROJECT_ID)));

		Set<UUID> teamed = query.teamedStudentIds(COURSE_ID);

		assertFalse(teamed.contains(sPending));
	}

	@Test
	void provisionedStudentIdsExcludesPendingMembers() {
		UUID s1 = UUID.randomUUID();
		UUID teamId = UUID.randomUUID();
		UUID owner = UUID.randomUUID();
		UUID sPending = UUID.randomUUID();
		User pendingUser = user(sPending, "carol", "A3", "Carol", "C");
		Map<String, Object> payload = payloadFactory.build("owner", List.of("A3"));
		ServerOperation op = pendingOp(owner, payload);

		when(projectRepository.findByCourseId(eq(COURSE_ID)))
				.thenReturn(List.of(project(PROJECT_ID, COURSE_ID)));
		when(teamMembershipRepository.findByProjectId(eq(PROJECT_ID)))
				.thenReturn(List.of(new TeamMembership(teamId, s1, PROJECT_ID)));
		when(serverOperationRepository.findByTypeAndStatusInOrderByCreatedAtDesc(
				ServerOperationType.IMPORT_TEAMS, IN_FLIGHT)).thenReturn(List.of(op));
		when(serverOperationProjectRepository.findByOperationId(eq(op.getId())))
				.thenReturn(Optional.of(new ServerOperationProject(op.getId(), PROJECT_ID)));
		when(userRepository.findByAdmissionNumber(eq("A3"))).thenReturn(Optional.of(pendingUser));

		Set<UUID> provisioned = query.provisionedStudentIds(COURSE_ID);

		assertTrue(provisioned.contains(s1));
		assertFalse(provisioned.contains(sPending));
	}

	@Test
	void myTeamReturnsPendingTeamForOwner() {
		UUID owner = UUID.randomUUID();
		UUID member = UUID.randomUUID();
		User ownerUser = user(owner, "owner", "A10", "Own", "Er");
		User memberUser = user(member, "mike", "A11", "Mike", "M");
		Map<String, Object> payload = payloadFactory.build("owner", List.of("A10", "A11"));
		ServerOperation op = pendingOp(owner, payload);

		when(projectRepository.findByCourseId(eq(COURSE_ID)))
				.thenReturn(List.of(project(PROJECT_ID, COURSE_ID)));
		when(teamRepository.findByProjectId(eq(PROJECT_ID))).thenReturn(List.of());
		when(teamMembershipRepository.findByProjectId(eq(PROJECT_ID))).thenReturn(List.of());
		when(serverOperationRepository.findByTypeAndStatusInOrderByCreatedAtDesc(
				ServerOperationType.IMPORT_TEAMS, IN_FLIGHT)).thenReturn(List.of(op));
		when(serverOperationProjectRepository.findByOperationId(eq(op.getId())))
				.thenReturn(Optional.of(new ServerOperationProject(op.getId(), PROJECT_ID)));
		when(userRepository.findByAdmissionNumber(eq("A10"))).thenReturn(Optional.of(ownerUser));
		when(userRepository.findByAdmissionNumber(eq("A11"))).thenReturn(Optional.of(memberUser));

		Optional<StudentTeamView> view = query.myTeam(owner, COURSE_ID);

		assertTrue(view.isPresent());
		assertEquals(StudentTeamView.Status.PENDING, view.get().status());
		assertEquals(2, view.get().members().size());
	}

	@Test
	void myTeamReturnsProvisionedTeamForMember() {
		UUID s1 = UUID.randomUUID();
		UUID teamId = UUID.randomUUID();
		User s1User = user(s1, "dave", "A20", "Dave", "D");

		when(projectRepository.findByCourseId(eq(COURSE_ID)))
				.thenReturn(List.of(project(PROJECT_ID, COURSE_ID)));
		when(teamRepository.findByProjectId(eq(PROJECT_ID)))
				.thenReturn(List.of(team(teamId, PROJECT_ID, "squad")));
		when(teamMembershipRepository.findByProjectId(eq(PROJECT_ID)))
				.thenReturn(List.of(new TeamMembership(teamId, s1, PROJECT_ID)));
		when(userRepository.findById(eq(s1))).thenReturn(Optional.of(s1User));

		Optional<StudentTeamView> view = query.myTeam(s1, COURSE_ID);

		assertTrue(view.isPresent());
		assertEquals(StudentTeamView.Status.PROVISIONED, view.get().status());
		assertEquals("squad", view.get().teamName());
		assertEquals(1, view.get().members().size());
		assertEquals("Dave D", view.get().members().get(0).fullName());
	}

	@Test
	void teamedExcludesFinishedOps() {
		// A REJECTED/COMPLETED op must not reserve a member. The query only asks for PENDING/APPROVED ops,
		// so a finished op is simply never returned by the finder — assert that a member who is
		// ONLY on such an op is not counted. (Guards against a future widening of the finder.)
		UUID owner = UUID.randomUUID();
		UUID sRejected = UUID.randomUUID();
		when(projectRepository.findByCourseId(eq(COURSE_ID)))
				.thenReturn(List.of(project(PROJECT_ID, COURSE_ID)));
		when(teamMembershipRepository.findByProjectId(eq(PROJECT_ID))).thenReturn(List.of());
		// The in-flight finder returns nothing (the only op in existence is REJECTED).
		when(serverOperationRepository.findByTypeAndStatusInOrderByCreatedAtDesc(
				ServerOperationType.IMPORT_TEAMS, IN_FLIGHT)).thenReturn(List.of());

		Set<UUID> teamed = query.teamedStudentIds(COURSE_ID);

		assertFalse(teamed.contains(sRejected));
		assertTrue(teamed.isEmpty());
	}

	@Test
	void teamedSkipsUnknownAdmissionNumbersGracefully() {
		// A payload admission number that resolves to no user must be skipped — no NPE, no phantom id.
		UUID owner = UUID.randomUUID();
		Map<String, Object> payload = payloadFactory.build("owner", List.of("A_UNKNOWN"));
		ServerOperation op = pendingOp(owner, payload);

		when(projectRepository.findByCourseId(eq(COURSE_ID)))
				.thenReturn(List.of(project(PROJECT_ID, COURSE_ID)));
		when(teamMembershipRepository.findByProjectId(eq(PROJECT_ID))).thenReturn(List.of());
		when(serverOperationRepository.findByTypeAndStatusInOrderByCreatedAtDesc(
				ServerOperationType.IMPORT_TEAMS, IN_FLIGHT)).thenReturn(List.of(op));
		when(serverOperationProjectRepository.findByOperationId(eq(op.getId())))
				.thenReturn(Optional.of(new ServerOperationProject(op.getId(), PROJECT_ID)));
		when(userRepository.findByAdmissionNumber(eq("A_UNKNOWN"))).thenReturn(Optional.empty());

		Set<UUID> teamed = query.teamedStudentIds(COURSE_ID);

		assertTrue(teamed.isEmpty());
	}

	@Test
	void myTeamProvisionedResolvesOwnerFromTeamName() {
		// A student team's name IS its owner's username, so a provisioned team's ownerId must be
		// recovered (non-null) from the team name — later owner-only checks depend on it.
		UUID ownerId = UUID.randomUUID();
		UUID teamId = UUID.randomUUID();
		User ownerUser = user(ownerId, "erin", "A30", "Erin", "E");

		when(projectRepository.findByCourseId(eq(COURSE_ID)))
				.thenReturn(List.of(project(PROJECT_ID, COURSE_ID)));
		when(teamRepository.findByProjectId(eq(PROJECT_ID)))
				.thenReturn(List.of(team(teamId, PROJECT_ID, "erin")));
		when(teamMembershipRepository.findByProjectId(eq(PROJECT_ID)))
				.thenReturn(List.of(new TeamMembership(teamId, ownerId, PROJECT_ID)));
		when(userRepository.findById(eq(ownerId))).thenReturn(Optional.of(ownerUser));
		when(userRepository.findByUsername(eq("erin"))).thenReturn(Optional.of(ownerUser));

		Optional<StudentTeamView> view = query.myTeam(ownerId, COURSE_ID);

		assertTrue(view.isPresent());
		assertEquals(StudentTeamView.Status.PROVISIONED, view.get().status());
		assertEquals(ownerId, view.get().ownerId());
	}

	@Test
	void myTeamEmptyWhenNone() {
		UUID s = UUID.randomUUID();
		when(projectRepository.findByCourseId(eq(COURSE_ID)))
				.thenReturn(List.of(project(PROJECT_ID, COURSE_ID)));
		when(teamRepository.findByProjectId(eq(PROJECT_ID))).thenReturn(List.of());
		when(teamMembershipRepository.findByProjectId(eq(PROJECT_ID))).thenReturn(List.of());
		when(serverOperationRepository.findByTypeAndStatusInOrderByCreatedAtDesc(
				ServerOperationType.IMPORT_TEAMS, IN_FLIGHT)).thenReturn(List.of());

		assertTrue(query.myTeam(s, COURSE_ID).isEmpty());
	}

	@Test
	void teamsForProjectGroupsMembersByTeamWithNames() {
		UUID t1 = UUID.randomUUID();
		UUID t2 = UUID.randomUUID();
		UUID s1 = UUID.randomUUID();
		UUID s2 = UUID.randomUUID();
		UUID s3 = UUID.randomUUID();
		User u1 = user(s1, "bob", "A1", "Bob", "B");
		User u2 = user(s2, "alice", "A2", "Alice", "A");
		User u3 = user(s3, "carol", "A3", "Carol", "C");

		when(teamRepository.findByProjectId(eq(PROJECT_ID)))
				.thenReturn(List.of(team(t1, PROJECT_ID, "Team One"), team(t2, PROJECT_ID, "Team Two")));
		when(teamMembershipRepository.findByProjectId(eq(PROJECT_ID))).thenReturn(List.of(
				new TeamMembership(t1, s1, PROJECT_ID),
				new TeamMembership(t1, s2, PROJECT_ID),
				new TeamMembership(t2, s3, PROJECT_ID)));
		when(userRepository.findAllById(org.mockito.ArgumentMatchers.anyIterable()))
				.thenReturn(List.of(u1, u2, u3));

		List<ProjectTeamView> views = query.teamsForProject(PROJECT_ID);

		assertEquals(2, views.size());
		// Sorted by team name: "Team One" then "Team Two".
		ProjectTeamView first = views.get(0);
		assertEquals("Team One", first.teamName());
		assertEquals(2, first.members().size());
		// Members sorted by username: "alice" before "bob".
		assertEquals("alice", first.members().get(0).username());
		assertEquals("Alice A", first.members().get(0).fullName());
		assertEquals("bob", first.members().get(1).username());
		assertEquals("Bob B", first.members().get(1).fullName());

		ProjectTeamView second = views.get(1);
		assertEquals("Team Two", second.teamName());
		assertEquals(1, second.members().size());
		assertEquals("carol", second.members().get(0).username());
		assertEquals(s3, second.members().get(0).studentId());
	}

	@Test
	void teamsForProjectReturnsEmptyWhenNoTeams() {
		when(teamRepository.findByProjectId(eq(PROJECT_ID))).thenReturn(List.of());

		assertTrue(query.teamsForProject(PROJECT_ID).isEmpty());
	}

	@Test
	void teamsForProjectIncludesTeamWithNoMembers() {
		// A team with no membership rows still appears, with an empty member list.
		UUID t1 = UUID.randomUUID();
		when(teamRepository.findByProjectId(eq(PROJECT_ID)))
				.thenReturn(List.of(team(t1, PROJECT_ID, "Lonely Team")));
		when(teamMembershipRepository.findByProjectId(eq(PROJECT_ID))).thenReturn(List.of());

		List<ProjectTeamView> views = query.teamsForProject(PROJECT_ID);

		assertEquals(1, views.size());
		assertEquals("Lonely Team", views.get(0).teamName());
		assertTrue(views.get(0).members().isEmpty());
	}

	@Test
	void teamsForProjectEmitsRawMemberWhenUserUnresolvable() {
		// A membership whose studentId no longer resolves to a User is still emitted,
		// carrying the raw id with null username/fullName rather than being dropped.
		UUID t1 = UUID.randomUUID();
		UUID ghost = UUID.randomUUID();
		when(teamRepository.findByProjectId(eq(PROJECT_ID)))
				.thenReturn(List.of(team(t1, PROJECT_ID, "Team One")));
		when(teamMembershipRepository.findByProjectId(eq(PROJECT_ID)))
				.thenReturn(List.of(new TeamMembership(t1, ghost, PROJECT_ID)));
		// No user resolves for the ghost id.
		when(userRepository.findAllById(org.mockito.ArgumentMatchers.anyIterable()))
				.thenReturn(List.of());

		List<ProjectTeamView> views = query.teamsForProject(PROJECT_ID);

		assertEquals(1, views.size());
		assertEquals(1, views.get(0).members().size());
		ProjectTeamView.Member m = views.get(0).members().get(0);
		assertEquals(ghost, m.studentId());
		assertEquals(null, m.username());
		assertEquals(null, m.fullName());
	}

	@Test
	void importAllowsMovesBetweenNamedTeamsOnTargetProject() {
		User student = conflictStudent();
		stubMembership(PROJECT_ID, student.getId(), "Old");
		assertFalse(query.hasProvisionedTeamConflict(COURSE_ID, PROJECT_ID, List.of(
				new ParsedTeamRow(1, "New", "A1"), new ParsedTeamRow(2, "Old", "UNKNOWN"))));
	}

	@Test
	void importRejectsMembershipInOmittedTargetTeam() {
		User student = conflictStudent();
		stubMembership(PROJECT_ID, student.getId(), "Omitted");
		assertTrue(query.hasProvisionedTeamConflict(COURSE_ID, PROJECT_ID,
				List.of(new ParsedTeamRow(1, "New", "A1"))));
	}

	@Test
	void importAllowsSameDestinationNameOnOtherProject() {
		User student = conflictStudent();
		stubMembership(OTHER_PROJECT_ID, student.getId(), "Alpha");
		assertFalse(query.hasProvisionedTeamConflict(COURSE_ID, PROJECT_ID,
				List.of(new ParsedTeamRow(1, "Alpha", "A1"))));
	}

	@Test
	void importRejectsDifferentNameOnOtherProjectEvenIfNamedElsewhereInPayload() {
		User student = conflictStudent();
		stubMembership(OTHER_PROJECT_ID, student.getId(), "Beta");
		assertTrue(query.hasProvisionedTeamConflict(COURSE_ID, PROJECT_ID, List.of(
				new ParsedTeamRow(1, "Alpha", "A1"), new ParsedTeamRow(2, "Beta", "UNKNOWN"))));
	}

	@Test
	void exemptMembershipDoesNotMaskConflictingMembershipForSameStudent() {
		User student = conflictStudent();
		stubMembership(PROJECT_ID, student.getId(), "Alpha");
		stubMembership(OTHER_PROJECT_ID, student.getId(), "Beta");
		assertTrue(query.hasProvisionedTeamConflict(COURSE_ID, PROJECT_ID,
				List.of(new ParsedTeamRow(1, "Alpha", "A1"))));
	}

	@Test
	void unknownAdmissionCannotConflictAndDoesNotScanTeams() {
		assertFalse(query.hasProvisionedTeamConflict(COURSE_ID, PROJECT_ID,
				List.of(new ParsedTeamRow(1, "Alpha", "UNKNOWN"))));
		Mockito.verifyNoInteractions(projectRepository, teamRepository, teamMembershipRepository);
	}

	@Test
	void importScansOnlyProjectsReturnedForItsCourse() {
		conflictStudent();
		UUID outsideProject = UUID.randomUUID();
		when(teamMembershipRepository.findByProjectId(outsideProject))
				.thenReturn(List.of(new TeamMembership(UUID.randomUUID(), UUID.randomUUID(), outsideProject)));
		assertFalse(query.hasProvisionedTeamConflict(COURSE_ID, PROJECT_ID,
				List.of(new ParsedTeamRow(1, "Alpha", "A1"))));
		Mockito.verify(projectRepository).findByCourseId(COURSE_ID);
		Mockito.verify(teamMembershipRepository, Mockito.never()).findByProjectId(outsideProject);
		Mockito.verify(teamRepository, Mockito.never()).findByProjectId(outsideProject);
	}

	@Test
	void multipleDestinationsCannotHideDifferentTeamOnOtherProject() {
		User student = conflictStudent();
		stubMembership(OTHER_PROJECT_ID, student.getId(), "Alpha");
		assertTrue(query.hasProvisionedTeamConflict(COURSE_ID, PROJECT_ID, List.of(
				new ParsedTeamRow(1, "Alpha", "A1"), new ParsedTeamRow(2, "Beta", "A1"))));
	}

	@Test
	void unresolvedExistingTeamFailsClosed() {
		User student = conflictStudent();
		when(teamMembershipRepository.findByProjectId(PROJECT_ID)).thenReturn(List.of(
				new TeamMembership(UUID.randomUUID(), student.getId(), PROJECT_ID)));
		assertTrue(query.hasProvisionedTeamConflict(COURSE_ID, PROJECT_ID,
				List.of(new ParsedTeamRow(1, "Alpha", "A1"))));
	}

	private User conflictStudent() {
		User student = user(UUID.randomUUID(), "ann", "A1", "Ann", "A");
		when(userRepository.findByAdmissionNumber("A1")).thenReturn(Optional.of(student));
		when(projectRepository.findByCourseId(COURSE_ID)).thenReturn(List.of(
				project(PROJECT_ID, COURSE_ID), project(OTHER_PROJECT_ID, COURSE_ID)));
		return student;
	}

	private void stubMembership(UUID projectId, UUID studentId, String teamName) {
		UUID teamId = UUID.randomUUID();
		when(teamRepository.findByProjectId(projectId)).thenReturn(List.of(team(teamId, projectId, teamName)));
		when(teamMembershipRepository.findByProjectId(projectId))
				.thenReturn(List.of(new TeamMembership(teamId, studentId, projectId)));
	}
}
