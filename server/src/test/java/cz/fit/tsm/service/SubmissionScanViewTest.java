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
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.AssignmentRepository;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.ProjectRepository;
import cz.fit.tsm.repository.TeamRepository;
import cz.fit.tsm.repository.UserRepository;

/**
 * Resolves the SCAN_SUBMISSIONS scan block LIVE from the DB. Mirrors
 * {@link FolderProvisioningView} but carries each assignment/project/team's
 * stable UUID so ingest resolves the exact DB row despite one-way slugging.
 * Login/slug only — the N-series PII invariant.
 */
class SubmissionScanViewTest {

	private static final UUID COURSE_ID = UUID.randomUUID();
	private static final UUID ASSIGNMENT_ID = UUID.randomUUID();
	private static final UUID PROJECT_ID = UUID.randomUUID();
	private static final UUID TEAM_ID = UUID.randomUUID();
	private static final UUID ANN_ID = UUID.randomUUID();
	private static final UUID BOB_ID = UUID.randomUUID();
	private static final UUID CAT_ID = UUID.randomUUID();

	private CourseRepository courseRepository;
	private AssignmentRepository assignmentRepository;
	private ProjectRepository projectRepository;
	private TeamRepository teamRepository;
	private EnrollmentRepository enrollmentRepository;
	private UserRepository userRepository;
	private SubmissionScanView view;

	@BeforeEach
	void setUp() {
		courseRepository = Mockito.mock(CourseRepository.class);
		assignmentRepository = Mockito.mock(AssignmentRepository.class);
		projectRepository = Mockito.mock(ProjectRepository.class);
		teamRepository = Mockito.mock(TeamRepository.class);
		enrollmentRepository = Mockito.mock(EnrollmentRepository.class);
		userRepository = Mockito.mock(UserRepository.class);

		Course course = new Course(UUID.randomUUID(), "PA1", null, "2026/2027", null);
		setId(course, COURSE_ID);
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));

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

		// ann + bob enrolled; cat is not enrolled.
		when(enrollmentRepository.findByCourseId(COURSE_ID))
				.thenReturn(List.of(enrollment(COURSE_ID, ANN_ID), enrollment(COURSE_ID, BOB_ID)));

		Assignment lab = new Assignment(COURSE_ID, "Lab 1", null, java.time.Instant.now());
		setId(lab, ASSIGNMENT_ID);
		when(assignmentRepository.findByCourseId(COURSE_ID)).thenReturn(List.of(lab));

		Project project = new Project(COURSE_ID, "Proj A", "TEAM", java.time.Instant.now());
		setId(project, PROJECT_ID);
		when(projectRepository.findByCourseId(COURSE_ID)).thenReturn(List.of(project));
		Team team = new Team(PROJECT_ID, "Alpha Team", "path");
		setId(team, TEAM_ID);
		when(teamRepository.findByProjectId(PROJECT_ID)).thenReturn(List.of(team));

		view = new SubmissionScanView(courseRepository, assignmentRepository,
				projectRepository, teamRepository, enrollmentRepository, userRepository);
	}

	@Test
	@SuppressWarnings("unchecked")
	void build_carriesStableIds() {
		Map<String, Object> block = view.build(COURSE_ID);

		List<Map<String, Object>> assignments = (List<Map<String, Object>>) block.get("assignments");
		assertEquals(ASSIGNMENT_ID.toString(), assignments.get(0).get("id"));

		List<Map<String, Object>> projects = (List<Map<String, Object>>) block.get("projects");
		assertEquals(PROJECT_ID.toString(), projects.get(0).get("id"));
		List<Map<String, Object>> teams = (List<Map<String, Object>>) projects.get(0).get("teams");
		assertEquals(TEAM_ID.toString(), teams.get(0).get("id"));
	}

	@Test
	@SuppressWarnings("unchecked")
	void build_assignmentLogins_enrolledOnly() {
		Map<String, Object> block = view.build(COURSE_ID);
		List<Map<String, Object>> assignments = (List<Map<String, Object>>) block.get("assignments");
		List<String> logins = (List<String>) assignments.get(0).get("logins");
		assertTrue(logins.contains("ann"));
		assertTrue(logins.contains("bob"));
		assertFalse(logins.contains("cat"), logins.toString());
	}

	@Test
	void build_isPiiFree() {
		Map<String, Object> block = view.build(COURSE_ID);
		String flat = block.toString();
		assertFalse(flat.contains("@"), flat);
		assertFalse(flat.toLowerCase().contains("admission"), flat);
	}

	@Test
	void build_missingCourse_returnsNull() {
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
