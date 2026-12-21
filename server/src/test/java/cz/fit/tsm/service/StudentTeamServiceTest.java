package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.CourseStatus;
import cz.fit.tsm.model.Enrollment;
import cz.fit.tsm.model.EnrollmentStatus;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationProject;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.dto.StudentTeamView;
import cz.fit.tsm.model.Project;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.ProjectRepository;
import cz.fit.tsm.repository.ServerOperationProjectRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.UserRepository;
import cz.fit.tsm.service.csv.ParsedTeamRow;

/**
 * Tests {@link StudentTeamService#registerTeam}: a student forms a team by
 * enqueuing a PENDING {@code IMPORT_TEAMS} operation (no new table), reusing the
 * existing admin-approval pipeline. The roster is validated (size, active
 * enrollment, not already teamed) and the owner is always included exactly once.
 */
class StudentTeamServiceTest {

	private static final UUID COURSE_ID = UUID.randomUUID();
	private static final UUID PROJECT_ID = UUID.randomUUID();
	private static final UUID SAVED_OP_ID = UUID.randomUUID();

	private CourseRepository courseRepository;
	private UserRepository userRepository;
	private EnrollmentRepository enrollmentRepository;
	private StudentTeamQuery studentTeamQuery;
	private ServerOperationRepository serverOperationRepository;
	private ServerOperationProjectRepository serverOperationProjectRepository;
	private ProjectRepository projectRepository;
	private ServerOperationService serverOperationService;
	private StudentTeamService service;

	private final StudentTeamPayloadFactory payloadFactory = new StudentTeamPayloadFactory();

	@BeforeEach
	void setUp() {
		courseRepository = Mockito.mock(CourseRepository.class);
		when(courseRepository.lockById(any())).thenReturn(Optional.of(new Course(
			UUID.randomUUID(), "C", null, "2026", CourseStatus.SYNCED)));
		userRepository = Mockito.mock(UserRepository.class);
		enrollmentRepository = Mockito.mock(EnrollmentRepository.class);
		studentTeamQuery = Mockito.mock(StudentTeamQuery.class);
		serverOperationRepository = Mockito.mock(ServerOperationRepository.class);
		serverOperationProjectRepository = Mockito.mock(ServerOperationProjectRepository.class);
		projectRepository = Mockito.mock(ProjectRepository.class);
		serverOperationService = Mockito.mock(ServerOperationService.class);
		service = new StudentTeamService(userRepository, enrollmentRepository, studentTeamQuery,
				payloadFactory, serverOperationRepository, serverOperationProjectRepository,
				projectRepository, serverOperationService, courseRepository);

		// Default: the owner has no existing team in the course, so the deadline-collision
		// check is a no-op. Individual tests override myTeam to exercise the collision rule.
		when(studentTeamQuery.myTeam(any(), any())).thenReturn(Optional.empty());
		// Default: any project lookup resolves to a project with some deadline, so the
		// collision check never NPEs on the pre-existing happy-path tests.
		when(projectRepository.findById(any())).thenReturn(
				Optional.of(project(PROJECT_ID, COURSE_ID, Instant.parse("2030-01-01T00:00:00Z"))));
	}

	private static Project project(UUID id, UUID courseId, Instant deadline) {
		Project p = new Project(courseId, "P-" + id, "ASSIGNMENT", deadline);
		setField(p, Project.class, "id", id);
		return p;
	}

	private static StudentTeamView teamView(UUID projectId, UUID ownerId) {
		return new StudentTeamView(projectId, "owner", ownerId, List.of(), StudentTeamView.Status.PENDING);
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

	private static User user(UUID id, String username, String admission) {
		User u = new User("First", "Last", username + "@fit.cz", "hash", UserRole.STUDENT, username,
				UserStatus.ACTIVE, admission, null);
		setField(u, User.class, "id", id);
		return u;
	}

	/** Stub save(ServerOperation) to echo its argument with a fixed id set (id is DB-generated). */
	private void stubOpSaveAssignsId() {
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(invocation -> {
			ServerOperation op = invocation.getArgument(0);
			setField(op, ServerOperation.class, "id", SAVED_OP_ID);
			return op;
		});
	}

	private void stubActiveRoster(UUID... studentIds) {
		List<Enrollment> enrollments = new ArrayList<>();
		for (UUID id : studentIds) {
			enrollments.add(new Enrollment(COURSE_ID, id));
		}
		when(enrollmentRepository.findByCourseIdAndStatus(eq(COURSE_ID), eq(EnrollmentStatus.ACTIVE)))
				.thenReturn(enrollments);
	}

	@Test
	void enqueuesPendingImportTeamsOpWithOwnerUsernameAsTeamName() {
		UUID owner = UUID.randomUUID();
		UUID m1 = UUID.randomUUID();
		when(userRepository.findById(eq(owner))).thenReturn(Optional.of(user(owner, "owner", "A0")));
		when(userRepository.findById(eq(m1))).thenReturn(Optional.of(user(m1, "mike", "A1")));
		stubActiveRoster(owner, m1);
		when(studentTeamQuery.teamedStudentIds(eq(COURSE_ID))).thenReturn(Set.of());
		stubOpSaveAssignsId();

		UUID returned = service.registerTeam(owner, COURSE_ID, PROJECT_ID, List.of(m1));

		assertEquals(SAVED_OP_ID, returned);

		ArgumentCaptor<ServerOperation> opCaptor = ArgumentCaptor.forClass(ServerOperation.class);
		verify(serverOperationRepository).save(opCaptor.capture());
		ServerOperation savedOp = opCaptor.getValue();
		assertEquals(ServerOperationType.IMPORT_TEAMS, savedOp.getType());
		assertEquals(ServerOperationStatus.PENDING, savedOp.getStatus());
		assertEquals(owner, savedOp.getRequestedBy());

		List<ParsedTeamRow> rows = TeamImportPayload.decodeRows(savedOp.getPayload());
		assertEquals(2, rows.size());
		for (ParsedTeamRow row : rows) {
			assertEquals("owner", row.teamName());
		}

		ArgumentCaptor<ServerOperationProject> linkCaptor =
				ArgumentCaptor.forClass(ServerOperationProject.class);
		verify(serverOperationProjectRepository).save(linkCaptor.capture());
		ServerOperationProject link = linkCaptor.getValue();
		assertEquals(SAVED_OP_ID, link.getOperationId());
		assertEquals(PROJECT_ID, link.getProjectId());
	}

	@Test
	void ownerIsAlwaysIncludedAsMember() {
		UUID owner = UUID.randomUUID();
		UUID m1 = UUID.randomUUID();
		when(userRepository.findById(eq(owner))).thenReturn(Optional.of(user(owner, "owner", "AOWNER")));
		when(userRepository.findById(eq(m1))).thenReturn(Optional.of(user(m1, "mike", "A1")));
		stubActiveRoster(owner, m1);
		when(studentTeamQuery.teamedStudentIds(eq(COURSE_ID))).thenReturn(Set.of());
		stubOpSaveAssignsId();

		service.registerTeam(owner, COURSE_ID, PROJECT_ID, List.of(m1));

		ArgumentCaptor<ServerOperation> opCaptor = ArgumentCaptor.forClass(ServerOperation.class);
		verify(serverOperationRepository).save(opCaptor.capture());
		List<ParsedTeamRow> rows = TeamImportPayload.decodeRows(opCaptor.getValue().getPayload());
		List<String> admissions = rows.stream().map(ParsedTeamRow::admissionNumber).toList();
		assertEquals(true, admissions.contains("AOWNER"));
	}

	@Test
	void deduplicatesOwnerAndRepeatedPicks() {
		UUID owner = UUID.randomUUID();
		UUID m1 = UUID.randomUUID();
		when(userRepository.findById(eq(owner))).thenReturn(Optional.of(user(owner, "owner", "A0")));
		when(userRepository.findById(eq(m1))).thenReturn(Optional.of(user(m1, "mike", "A1")));
		stubActiveRoster(owner, m1);
		when(studentTeamQuery.teamedStudentIds(eq(COURSE_ID))).thenReturn(Set.of());
		stubOpSaveAssignsId();

		// memberIds repeat the owner and m1: distinct set must collapse to {owner, m1}.
		service.registerTeam(owner, COURSE_ID, PROJECT_ID, List.of(owner, m1, m1));

		ArgumentCaptor<ServerOperation> opCaptor = ArgumentCaptor.forClass(ServerOperation.class);
		verify(serverOperationRepository).save(opCaptor.capture());
		List<ParsedTeamRow> rows = TeamImportPayload.decodeRows(opCaptor.getValue().getPayload());
		assertEquals(2, rows.size());
	}

	@Test
	void rejectsWhenDistinctSizeExceedsFive() {
		UUID owner = UUID.randomUUID();
		when(userRepository.findById(eq(owner))).thenReturn(Optional.of(user(owner, "owner", "A0")));
		List<UUID> members = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			members.add(UUID.randomUUID());
		}

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> service.registerTeam(owner, COURSE_ID, PROJECT_ID, members));
		assertEquals(true, ex.getReason().contains("studentTeam.tooMany"));
		verify(serverOperationRepository, never()).save(any());
	}

	@Test
	void allowsSoloTeam() {
		UUID owner = UUID.randomUUID();
		when(userRepository.findById(eq(owner))).thenReturn(Optional.of(user(owner, "owner", "A0")));
		stubActiveRoster(owner);
		when(studentTeamQuery.teamedStudentIds(eq(COURSE_ID))).thenReturn(Set.of());
		stubOpSaveAssignsId();

		service.registerTeam(owner, COURSE_ID, PROJECT_ID, List.of());

		ArgumentCaptor<ServerOperation> opCaptor = ArgumentCaptor.forClass(ServerOperation.class);
		verify(serverOperationRepository).save(opCaptor.capture());
		List<ParsedTeamRow> rows = TeamImportPayload.decodeRows(opCaptor.getValue().getPayload());
		assertEquals(1, rows.size());
		assertEquals("A0", rows.get(0).admissionNumber());
	}

	@Test
	void rejectsMemberAlreadyTeamed() {
		UUID owner = UUID.randomUUID();
		UUID m1 = UUID.randomUUID();
		when(userRepository.findById(eq(owner))).thenReturn(Optional.of(user(owner, "owner", "A0")));
		when(userRepository.findById(eq(m1))).thenReturn(Optional.of(user(m1, "mike", "A1")));
		stubActiveRoster(owner, m1);
		when(studentTeamQuery.teamedStudentIds(eq(COURSE_ID))).thenReturn(Set.of(m1));

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> service.registerTeam(owner, COURSE_ID, PROJECT_ID, List.of(m1)));
		assertEquals(true, ex.getReason().contains("studentTeam.alreadyTeamed"));
		verify(serverOperationRepository, never()).save(any());
	}

	@Test
	void rejectsOwnerAlreadyHasTeamInCourse() {
		UUID owner = UUID.randomUUID();
		when(userRepository.findById(eq(owner))).thenReturn(Optional.of(user(owner, "owner", "A0")));
		stubActiveRoster(owner);
		when(studentTeamQuery.teamedStudentIds(eq(COURSE_ID))).thenReturn(Set.of(owner));

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> service.registerTeam(owner, COURSE_ID, PROJECT_ID, List.of()));
		assertEquals(true, ex.getReason().contains("studentTeam.alreadyTeamed"));
		verify(serverOperationRepository, never()).save(any());
	}

	@Test
	void rejectsNonActiveMember() {
		UUID owner = UUID.randomUUID();
		UUID m1 = UUID.randomUUID();
		when(userRepository.findById(eq(owner))).thenReturn(Optional.of(user(owner, "owner", "A0")));
		when(userRepository.findById(eq(m1))).thenReturn(Optional.of(user(m1, "mike", "A1")));
		// Roster has only the owner active; m1 is not active.
		stubActiveRoster(owner);

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> service.registerTeam(owner, COURSE_ID, PROJECT_ID, List.of(m1)));
		assertEquals(true, ex.getReason().contains("studentTeam.notActive"));
		verify(serverOperationRepository, never()).save(any());
	}

	@Test
	void rejectsWhenOwnerNotActive() {
		UUID owner = UUID.randomUUID();
		when(userRepository.findById(eq(owner))).thenReturn(Optional.of(user(owner, "owner", "A0")));
		// Roster is empty: the owner is not active in the course.
		stubActiveRoster();

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> service.registerTeam(owner, COURSE_ID, PROJECT_ID, List.of()));
		assertEquals(true, ex.getReason().contains("studentTeam.ownerNotActive"));
		verify(serverOperationRepository, never()).save(any());
	}

	@Test
	void rejectsWhenOwnerNotFound() {
		UUID owner = UUID.randomUUID();
		when(userRepository.findById(eq(owner))).thenReturn(Optional.empty());

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> service.registerTeam(owner, COURSE_ID, PROJECT_ID, List.of()));
		assertEquals(true, ex.getReason().contains("studentTeam.ownerNotFound"));
		verify(serverOperationRepository, never()).save(any());
	}

	@Test
	void rejectsWhenMemberCannotBeResolvedToUser() {
		// A member who passes the active-enrollment and not-teamed checks but whose User row is
		// absent at admission-resolution time gets a distinct, accurate message key — not "notActive".
		UUID owner = UUID.randomUUID();
		UUID ghost = UUID.randomUUID();
		when(userRepository.findById(eq(owner))).thenReturn(Optional.of(user(owner, "owner", "A0")));
		when(userRepository.findById(eq(ghost))).thenReturn(Optional.empty());
		stubActiveRoster(owner, ghost);
		when(studentTeamQuery.teamedStudentIds(eq(COURSE_ID))).thenReturn(Set.of());

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> service.registerTeam(owner, COURSE_ID, PROJECT_ID, List.of(ghost)));
		assertEquals(true, ex.getReason().contains("studentTeam.memberNotFound"));
		verify(serverOperationRepository, never()).save(any());
	}

	@Test
	void rejectsAttachWhenSameCourseSameExactDeadline() {
		UUID owner = UUID.randomUUID();
		UUID projectA = UUID.randomUUID();
		UUID projectB = UUID.randomUUID();
		Instant deadline = Instant.parse("2030-06-01T12:00:00Z");

		when(userRepository.findById(eq(owner))).thenReturn(Optional.of(user(owner, "owner", "A0")));
		stubActiveRoster(owner);
		when(studentTeamQuery.teamedStudentIds(eq(COURSE_ID))).thenReturn(Set.of());
		// Owner already on projectA (deadline D) in this course.
		when(studentTeamQuery.myTeam(eq(owner), eq(COURSE_ID)))
				.thenReturn(Optional.of(teamView(projectA, owner)));
		when(projectRepository.findById(eq(projectA)))
				.thenReturn(Optional.of(project(projectA, COURSE_ID, deadline)));
		// Target projectB in the same course with the SAME exact deadline.
		when(projectRepository.findById(eq(projectB)))
				.thenReturn(Optional.of(project(projectB, COURSE_ID, deadline)));

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> service.registerTeam(owner, COURSE_ID, projectB, List.of()));
		assertEquals(true, ex.getReason().contains("studentTeam.deadlineCollision"));
		verify(serverOperationRepository, never()).save(any());
	}

	@Test
	void allowsAttachWhenSameCourseDifferentDeadline() {
		UUID owner = UUID.randomUUID();
		UUID projectA = UUID.randomUUID();
		UUID projectB = UUID.randomUUID();
		Instant deadlineD = Instant.parse("2030-06-01T12:00:00Z");
		Instant deadlineD2 = Instant.parse("2030-07-01T12:00:00Z");

		when(userRepository.findById(eq(owner))).thenReturn(Optional.of(user(owner, "owner", "A0")));
		stubActiveRoster(owner);
		when(studentTeamQuery.teamedStudentIds(eq(COURSE_ID))).thenReturn(Set.of());
		when(studentTeamQuery.myTeam(eq(owner), eq(COURSE_ID)))
				.thenReturn(Optional.of(teamView(projectA, owner)));
		when(projectRepository.findById(eq(projectA)))
				.thenReturn(Optional.of(project(projectA, COURSE_ID, deadlineD)));
		// Target projectB in the same course but with a DIFFERENT deadline.
		when(projectRepository.findById(eq(projectB)))
				.thenReturn(Optional.of(project(projectB, COURSE_ID, deadlineD2)));
		stubOpSaveAssignsId();

		UUID returned = service.registerTeam(owner, COURSE_ID, projectB, List.of());

		assertEquals(SAVED_OP_ID, returned);
		verify(serverOperationRepository).save(any(ServerOperation.class));
	}

	@Test
	void allowsAttachWhenDifferentCourseSameDeadline() {
		UUID owner = UUID.randomUUID();
		UUID otherCourse = UUID.randomUUID();
		UUID projectB = UUID.randomUUID();
		Instant deadline = Instant.parse("2030-06-01T12:00:00Z");

		when(userRepository.findById(eq(owner))).thenReturn(Optional.of(user(owner, "owner", "A0")));
		when(enrollmentRepository.findByCourseIdAndStatus(eq(otherCourse), eq(EnrollmentStatus.ACTIVE)))
				.thenReturn(List.of(new Enrollment(otherCourse, owner)));
		when(studentTeamQuery.teamedStudentIds(eq(otherCourse))).thenReturn(Set.of());
		// The owner's existing team is in COURSE_ID; registering in a different course means
		// myTeam(owner, otherCourse) is empty -> no collision, scoping proven.
		when(studentTeamQuery.myTeam(eq(owner), eq(otherCourse))).thenReturn(Optional.empty());
		when(projectRepository.findById(eq(projectB)))
				.thenReturn(Optional.of(project(projectB, otherCourse, deadline)));
		stubOpSaveAssignsId();

		UUID returned = service.registerTeam(owner, otherCourse, projectB, List.of());

		assertEquals(SAVED_OP_ID, returned);
		verify(serverOperationRepository).save(any(ServerOperation.class));
	}

	@Test
	void allowsReRegisterOnSameProjectEvenThoughDeadlinesEqual() {
		// Re-registering on the SAME project the team is already attached to is not a collision,
		// even though the target and existing deadlines are trivially equal (same project).
		UUID owner = UUID.randomUUID();
		Instant deadline = Instant.parse("2030-06-01T12:00:00Z");

		when(userRepository.findById(eq(owner))).thenReturn(Optional.of(user(owner, "owner", "A0")));
		stubActiveRoster(owner);
		when(studentTeamQuery.teamedStudentIds(eq(COURSE_ID))).thenReturn(Set.of());
		// Existing team is on the SAME project we're targeting.
		when(studentTeamQuery.myTeam(eq(owner), eq(COURSE_ID)))
				.thenReturn(Optional.of(teamView(PROJECT_ID, owner)));
		when(projectRepository.findById(eq(PROJECT_ID)))
				.thenReturn(Optional.of(project(PROJECT_ID, COURSE_ID, deadline)));
		stubOpSaveAssignsId();

		UUID returned = service.registerTeam(owner, COURSE_ID, PROJECT_ID, List.of());

		assertEquals(SAVED_OP_ID, returned);
		verify(serverOperationRepository).save(any(ServerOperation.class));
	}

	@Test
	void rejectsMissingProject() {
		when(projectRepository.findById(PROJECT_ID)).thenReturn(Optional.empty());
		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
			() -> service.registerTeam(UUID.randomUUID(), COURSE_ID, PROJECT_ID, List.of()));
		assertEquals("studentTeam.projectNotInCourse", ex.getReason());
		verify(serverOperationRepository, never()).save(any());
	}

	/** The form's "No project" choice submits null; it must be a validation error, not a 500. */
	@Test
	void rejectsNullProject() {
		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
			() -> service.registerTeam(UUID.randomUUID(), COURSE_ID, null, List.of()));
		assertEquals("studentTeam.projectNotInCourse", ex.getReason());
		verify(projectRepository, never()).findById(any());
		verify(serverOperationRepository, never()).save(any());
	}

	@Test
	void rejectsProjectFromAnotherCourse() {
		when(projectRepository.findById(PROJECT_ID)).thenReturn(Optional.of(
			project(PROJECT_ID, UUID.randomUUID(), Instant.now())));
		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
			() -> service.registerTeam(UUID.randomUUID(), COURSE_ID, PROJECT_ID, List.of()));
		assertEquals("studentTeam.projectNotInCourse", ex.getReason());
	}

	@Test
	void rejectsMissingCourse() {
		when(courseRepository.lockById(any())).thenReturn(Optional.empty());
		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
			() -> service.registerTeam(UUID.randomUUID(), COURSE_ID, PROJECT_ID, List.of()));
		assertEquals("studentTeam.ownerNotActive", ex.getReason());
	}

	@Test
	void requestLocksCourseBeforeReadingTeamState() {
		UUID owner = UUID.randomUUID();
		when(userRepository.findById(owner)).thenReturn(Optional.of(user(owner, "owner", "A0")));
		stubActiveRoster(owner);
		stubOpSaveAssignsId();
		service.registerTeam(owner, COURSE_ID, PROJECT_ID, List.of());
		var order = Mockito.inOrder(courseRepository, studentTeamQuery);
		order.verify(courseRepository).lockById(COURSE_ID);
		order.verify(studentTeamQuery).myTeam(owner, COURSE_ID);
		order.verify(studentTeamQuery).teamedStudentIds(COURSE_ID);
	}

	@Test
	void withdrawApprovedTeamIsRejected() {
		UUID owner = UUID.randomUUID();
		when(studentTeamQuery.myTeam(owner, COURSE_ID)).thenReturn(Optional.of(new StudentTeamView(
			PROJECT_ID, "owner", owner, List.of(), StudentTeamView.Status.APPROVED)));
		ResponseStatusException ex = assertThrows(ResponseStatusException.class, () -> service.withdraw(owner, COURSE_ID));
		assertEquals("studentTeam.withdrawApprovedUnsupported", ex.getReason());
		verify(serverOperationService, never()).delete(any(), any());
	}

	@Test
	void memberWithdrawingApprovedTeamGetsNoTeam() {
		UUID member = UUID.randomUUID();
		when(studentTeamQuery.myTeam(member, COURSE_ID)).thenReturn(Optional.of(new StudentTeamView(
			PROJECT_ID, "owner", UUID.randomUUID(), List.of(), StudentTeamView.Status.APPROVED)));
		ResponseStatusException ex = assertThrows(ResponseStatusException.class, () -> service.withdraw(member, COURSE_ID));
		assertEquals("studentTeam.noTeam", ex.getReason());
		verify(serverOperationService, never()).delete(any(), any());
	}

	/** Builds a PENDING IMPORT_TEAMS op requested by the given owner, with a fixed id. */
	private static ServerOperation importTeamsOp(UUID id, UUID owner) {
		ServerOperation op = new ServerOperation(ServerOperationType.IMPORT_TEAMS,
				new java.util.HashMap<>(), ServerOperationStatus.PENDING, owner);
		setField(op, ServerOperation.class, "id", id);
		return op;
	}

	@Test
	void editRosterEnqueuesFreshOp() {
		UUID owner = UUID.randomUUID();
		UUID m1 = UUID.randomUUID();
		when(userRepository.findById(eq(owner))).thenReturn(Optional.of(user(owner, "owner", "A0")));
		when(userRepository.findById(eq(m1))).thenReturn(Optional.of(user(m1, "mike", "A1")));
		stubActiveRoster(owner, m1);
		// The owner is already on a team (PENDING on PROJECT_ID with just themselves) and is in the
		// teamed set — editRoster must NOT be blocked by the owner being "already teamed".
		when(studentTeamQuery.myTeam(eq(owner), eq(COURSE_ID)))
				.thenReturn(Optional.of(teamView(PROJECT_ID, owner)));
		when(studentTeamQuery.teamedStudentIds(eq(COURSE_ID))).thenReturn(Set.of(owner));
		stubOpSaveAssignsId();

		UUID returned = service.editRoster(owner, COURSE_ID, PROJECT_ID, List.of(m1));

		assertEquals(SAVED_OP_ID, returned);
		verify(serverOperationRepository).save(any(ServerOperation.class));
	}

	@Test
	void editRosterStillRejectsAddingSomeoneElsesTeammate() {
		UUID owner = UUID.randomUUID();
		UUID m2 = UUID.randomUUID();
		when(userRepository.findById(eq(owner))).thenReturn(Optional.of(user(owner, "owner", "A0")));
		when(userRepository.findById(eq(m2))).thenReturn(Optional.of(user(m2, "max", "A2")));
		stubActiveRoster(owner, m2);
		// Owner's own team contains only the owner; m2 is on ANOTHER team.
		when(studentTeamQuery.myTeam(eq(owner), eq(COURSE_ID)))
				.thenReturn(Optional.of(teamView(PROJECT_ID, owner)));
		when(studentTeamQuery.teamedStudentIdsExcludingOwner(eq(COURSE_ID), eq(owner))).thenReturn(Set.of(m2));

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> service.editRoster(owner, COURSE_ID, PROJECT_ID, List.of(m2)));
		assertEquals(true, ex.getReason().contains("studentTeam.alreadyTeamed"));
		verify(serverOperationRepository, never()).save(any());
	}

	@Test
	void attachToProjectRunsDeadlineCheck() {
		UUID owner = UUID.randomUUID();
		UUID projectA = UUID.randomUUID();
		UUID projectB = UUID.randomUUID();
		Instant deadline = Instant.parse("2030-06-01T12:00:00Z");

		when(userRepository.findById(eq(owner))).thenReturn(Optional.of(user(owner, "owner", "A0")));
		stubActiveRoster(owner);
		when(studentTeamQuery.teamedStudentIds(eq(COURSE_ID))).thenReturn(Set.of(owner));
		// Owner's existing team on projectA (deadline D).
		when(studentTeamQuery.myTeam(eq(owner), eq(COURSE_ID)))
				.thenReturn(Optional.of(teamView(projectA, owner)));
		when(projectRepository.findById(eq(projectA)))
				.thenReturn(Optional.of(project(projectA, COURSE_ID, deadline)));
		// Target projectB in the same course with the SAME exact deadline.
		when(projectRepository.findById(eq(projectB)))
				.thenReturn(Optional.of(project(projectB, COURSE_ID, deadline)));

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> service.attachToProject(owner, COURSE_ID, projectB, List.of()));
		assertEquals(true, ex.getReason().contains("studentTeam.deadlineCollision"));
		verify(serverOperationRepository, never()).save(any());
	}

	@Test
	void withdrawCancelsPendingOp() {
		UUID owner = UUID.randomUUID();
		UUID opId = UUID.randomUUID();
		// Owner's team is PENDING on PROJECT_ID.
		when(studentTeamQuery.myTeam(eq(owner), eq(COURSE_ID)))
				.thenReturn(Optional.of(teamView(PROJECT_ID, owner)));
		// The owner has one PENDING IMPORT_TEAMS op, linked to PROJECT_ID (which is in COURSE_ID).
		ServerOperation op = importTeamsOp(opId, owner);
		when(serverOperationRepository.findByRequestedByAndStatusOrderByCreatedAtDesc(
				eq(owner), eq(ServerOperationStatus.PENDING))).thenReturn(List.of(op));
		when(serverOperationProjectRepository.findByOperationId(eq(opId)))
				.thenReturn(Optional.of(new ServerOperationProject(opId, PROJECT_ID)));
		when(serverOperationRepository.lockStatusById(opId)).thenReturn(Optional.of("PENDING"));
		doNothing().when(serverOperationService).delete(any(), any());

		service.withdraw(owner, COURSE_ID);

		verify(serverOperationService).delete(eq(opId), eq(owner));
	}

	/** An approval that commits while withdraw waits for the op row must not be deleted. */
	@Test
	void withdrawRechecksStatusUnderRowLock() {
		UUID owner = UUID.randomUUID();
		UUID opId = UUID.randomUUID();
		when(studentTeamQuery.myTeam(eq(owner), eq(COURSE_ID)))
			.thenReturn(Optional.of(teamView(PROJECT_ID, owner)));
		when(serverOperationRepository.findByRequestedByAndStatusOrderByCreatedAtDesc(
			eq(owner), eq(ServerOperationStatus.PENDING))).thenReturn(List.of(importTeamsOp(opId, owner)));
		when(serverOperationProjectRepository.findByOperationId(eq(opId)))
			.thenReturn(Optional.of(new ServerOperationProject(opId, PROJECT_ID)));
		when(serverOperationRepository.lockStatusById(opId)).thenReturn(Optional.of("APPROVED"));

		ResponseStatusException ex = assertThrows(ResponseStatusException.class, () -> service.withdraw(owner, COURSE_ID));
		assertEquals("studentTeam.withdrawApprovedUnsupported", ex.getReason());
		verify(serverOperationService, never()).delete(any(), any());
	}

	@Test
	void withdrawThrowsWhenNoTeam() {
		UUID owner = UUID.randomUUID();
		when(studentTeamQuery.myTeam(eq(owner), eq(COURSE_ID))).thenReturn(Optional.empty());

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> service.withdraw(owner, COURSE_ID));
		assertEquals(true, ex.getReason().contains("studentTeam.noTeam"));
		verify(serverOperationService, never()).delete(any(), any());
	}

	@Test
	void onlyOwnerCanWithdraw_nonOwnerGetsNoTeam() {
		UUID nonOwner = UUID.randomUUID();
		// myTeam is keyed on the student; a non-owner owns no team -> empty -> noTeam.
		when(studentTeamQuery.myTeam(eq(nonOwner), eq(COURSE_ID))).thenReturn(Optional.empty());

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> service.withdraw(nonOwner, COURSE_ID));
		assertEquals(true, ex.getReason().contains("studentTeam.noTeam"));
		verify(serverOperationService, never()).delete(any(), any());
	}

	@Test
	void withdrawOfProvisionedTeamIsUnsupported() {
		// Detaching a PROVISIONED team from its project is a client-driven re-import, out of scope
		// here: withdraw must reject with the documented key and must NOT cancel any op.
		UUID owner = UUID.randomUUID();
		StudentTeamView provisioned = new StudentTeamView(
				PROJECT_ID, "owner", owner, List.of(), StudentTeamView.Status.PROVISIONED);
		when(studentTeamQuery.myTeam(eq(owner), eq(COURSE_ID))).thenReturn(Optional.of(provisioned));

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> service.withdraw(owner, COURSE_ID));
		assertEquals(true, ex.getReason().contains("studentTeam.withdrawProvisionedUnsupported"));
		verify(serverOperationService, never()).delete(any(), any());
	}
}
