package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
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

import cz.fit.tsm.model.Enrollment;
import cz.fit.tsm.model.EnrollmentStatus;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationProject;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.EnrollmentRepository;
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

	private UserRepository userRepository;
	private EnrollmentRepository enrollmentRepository;
	private StudentTeamQuery studentTeamQuery;
	private ServerOperationRepository serverOperationRepository;
	private ServerOperationProjectRepository serverOperationProjectRepository;
	private StudentTeamService service;

	private final StudentTeamPayloadFactory payloadFactory = new StudentTeamPayloadFactory();

	@BeforeEach
	void setUp() {
		userRepository = Mockito.mock(UserRepository.class);
		enrollmentRepository = Mockito.mock(EnrollmentRepository.class);
		studentTeamQuery = Mockito.mock(StudentTeamQuery.class);
		serverOperationRepository = Mockito.mock(ServerOperationRepository.class);
		serverOperationProjectRepository = Mockito.mock(ServerOperationProjectRepository.class);
		service = new StudentTeamService(userRepository, enrollmentRepository, studentTeamQuery,
				payloadFactory, serverOperationRepository, serverOperationProjectRepository);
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
}
