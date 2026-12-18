package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import cz.fit.tsm.model.Assignment;
import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.Enrollment;
import cz.fit.tsm.model.Project;
import cz.fit.tsm.model.Team;
import cz.fit.tsm.model.TeamMembership;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.AssignmentRepository;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.ProjectRepository;
import cz.fit.tsm.repository.TeamMembershipRepository;
import cz.fit.tsm.repository.TeamRepository;
import cz.fit.tsm.repository.UserRepository;

/**
 * Resolves the PROVISION_FOLDERS provisioning block LIVE from the DB: an
 * assignment carries the enrolled students' logins; a team carries its
 * members' logins. Login only — the N-series PII invariant.
 */
class FolderProvisioningViewTest {

	private static final UUID COURSE_ID = UUID.randomUUID();
	private static final UUID PROJECT_ID = UUID.randomUUID();
	private static final UUID TEAM_ID = UUID.randomUUID();
	private static final UUID ANN_ID = UUID.randomUUID();
	private static final UUID BOB_ID = UUID.randomUUID();
	private static final UUID CAT_ID = UUID.randomUUID();

	private CourseRepository courseRepository;
	private AssignmentRepository assignmentRepository;
	private ProjectRepository projectRepository;
	private TeamRepository teamRepository;
	private TeamMembershipRepository teamMembershipRepository;
	private EnrollmentRepository enrollmentRepository;
	private UserRepository userRepository;
	private FolderProvisioningView view;

	@BeforeEach
	void setUp() {
		courseRepository = Mockito.mock(CourseRepository.class);
		assignmentRepository = Mockito.mock(AssignmentRepository.class);
		projectRepository = Mockito.mock(ProjectRepository.class);
		teamRepository = Mockito.mock(TeamRepository.class);
		teamMembershipRepository = Mockito.mock(TeamMembershipRepository.class);
		enrollmentRepository = Mockito.mock(EnrollmentRepository.class);
		userRepository = Mockito.mock(UserRepository.class);

		Course course = new Course(UUID.randomUUID(), "PA1", null, "2026/2027", null);
		setId(course, COURSE_ID);
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));

		// ann + bob enrolled; cat a team member but NOT enrolled.
		User ann = user("ann", ANN_ID);
		User bob = user("bob", BOB_ID);
		User cat = user("cat", CAT_ID);
		Map<UUID, User> byId = Map.of(ANN_ID, ann, BOB_ID, bob, CAT_ID, cat);
		when(userRepository.findAllById(Mockito.anyIterable())).thenAnswer(inv -> {
			List<User> out = new java.util.ArrayList<>();
			for (UUID id : (Iterable<UUID>) inv.getArgument(0)) {
				User u = byId.get(id);
				if (u != null) {
					out.add(u);
				}
			}
			return out;
		});

		// Enrollment: ann + bob only.
		when(enrollmentRepository.findByCourseId(COURSE_ID))
				.thenReturn(List.of(enrollment(COURSE_ID, ANN_ID), enrollment(COURSE_ID, BOB_ID)));

		// One assignment.
		Assignment lab = new Assignment(COURSE_ID, "Lab 1", null, java.time.Instant.now());
		when(assignmentRepository.findByCourseId(COURSE_ID)).thenReturn(List.of(lab));

		// One project -> one team (members ann, bob, cat).
		Project project = new Project(COURSE_ID, "Proj A", "TEAM", java.time.Instant.now());
		setId(project, PROJECT_ID);
		when(projectRepository.findByCourseId(COURSE_ID)).thenReturn(List.of(project));
		Team team = new Team(PROJECT_ID, "Alpha Team", "path");
		setId(team, TEAM_ID);
		when(teamRepository.findByProjectId(PROJECT_ID)).thenReturn(List.of(team));
		when(teamMembershipRepository.findByProjectId(PROJECT_ID)).thenReturn(List.of(
				membership(PROJECT_ID, TEAM_ID, ANN_ID),
				membership(PROJECT_ID, TEAM_ID, BOB_ID),
				membership(PROJECT_ID, TEAM_ID, CAT_ID)));

		view = new FolderProvisioningView(courseRepository, assignmentRepository,
				projectRepository, teamRepository, teamMembershipRepository,
				enrollmentRepository, userRepository);
	}

	@Test
	@SuppressWarnings("unchecked")
	void build_returnsLoginOnlyEnrolledBlock() {
		Map<String, Object> block = view.build(COURSE_ID);

		assertEquals("PA1", block.get("course_name"));
		assertEquals("2026/2027", block.get("academic_year"));

		List<Map<String, Object>> assignments = (List<Map<String, Object>>) block.get("assignments");
		assertEquals(1, assignments.size());
		assertEquals("Lab 1", assignments.get(0).get("name"));
		List<String> logins = (List<String>) assignments.get(0).get("logins");
		assertTrue(logins.contains("ann"));
		assertTrue(logins.contains("bob"));

		List<Map<String, Object>> projects = (List<Map<String, Object>>) block.get("projects");
		assertEquals(1, projects.size());
		List<Map<String, Object>> teams = (List<Map<String, Object>>) projects.get(0).get("teams");
		assertEquals("Alpha Team", teams.get(0).get("team_name"));

		// No PII anywhere in the serialized block.
		String flat = block.toString();
		assertFalse(flat.contains("@example.com"), flat);
		assertFalse(flat.toLowerCase().contains("admission"), flat);
	}

	@Test
	@SuppressWarnings("unchecked")
	void build_excludesUnenrolledFromAssignmentLogins() {
		Map<String, Object> block = view.build(COURSE_ID);
		List<Map<String, Object>> assignments = (List<Map<String, Object>>) block.get("assignments");
		List<String> logins = (List<String>) assignments.get(0).get("logins");
		// cat is a team member but not enrolled -> not an assignment login.
		assertFalse(logins.contains("cat"), logins.toString());
	}

	@Test
	void build_missingCourseReturnsNull() {
		assertNull(view.build(UUID.randomUUID()));
	}

	private static User user(String username, UUID id) {
		User u = new User("F", "L", username + "@example.com", "x", UserRole.STUDENT,
				username, UserStatus.ACTIVE, "ADM-" + username, "2026");
		setId(u, id);
		return u;
	}

	private static Enrollment enrollment(UUID courseId, UUID studentId) {
		return new Enrollment(courseId, studentId);
	}

	private static TeamMembership membership(UUID projectId, UUID teamId, UUID studentId) {
		return new TeamMembership(teamId, studentId, projectId);
	}

	private static void setId(Object target, UUID id) {
		try {
			Field f = target.getClass().getDeclaredField("id");
			f.setAccessible(true);
			f.set(target, id);
		}
		catch (ReflectiveOperationException e) {
			throw new RuntimeException(e);
		}
	}
}
