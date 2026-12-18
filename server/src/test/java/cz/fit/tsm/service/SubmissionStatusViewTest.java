package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import cz.fit.tsm.model.Assignment;
import cz.fit.tsm.model.Enrollment;
import cz.fit.tsm.model.Project;
import cz.fit.tsm.model.Submission;
import cz.fit.tsm.model.Team;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.AssignmentRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.ProjectRepository;
import cz.fit.tsm.repository.SubmissionRepository;
import cz.fit.tsm.repository.TeamRepository;
import cz.fit.tsm.repository.UserRepository;

/**
 * Tests for {@link SubmissionStatusView#build}: a per-course status table driven
 * by the <em>current live roster</em> (enrolled students / current teams),
 * left-joined against {@code submissions}. A departed student with a stale
 * submission row is excluded; a newly-enrolled student with no folder shows as
 * not-submitted. On-time is {@code submittedAt <= deadline} (boundary inclusive).
 */
class SubmissionStatusViewTest {

	private static final UUID COURSE_ID = UUID.randomUUID();
	private static final UUID ASSIGNMENT_ID = UUID.randomUUID();
	private static final UUID PROJECT_ID = UUID.randomUUID();
	private static final UUID TEAM_ID = UUID.randomUUID();
	private static final UUID ANN_ID = UUID.randomUUID();
	private static final UUID BOB_ID = UUID.randomUUID();
	private static final UUID GHOST_ID = UUID.randomUUID();
	private static final Instant DEADLINE = Instant.parse("2026-12-20T23:59:00Z");

	private AssignmentRepository assignmentRepository;
	private ProjectRepository projectRepository;
	private TeamRepository teamRepository;
	private EnrollmentRepository enrollmentRepository;
	private UserRepository userRepository;
	private SubmissionRepository submissionRepository;
	private SubmissionStatusView view;

	@BeforeEach
	void setUp() {
		assignmentRepository = Mockito.mock(AssignmentRepository.class);
		projectRepository = Mockito.mock(ProjectRepository.class);
		teamRepository = Mockito.mock(TeamRepository.class);
		enrollmentRepository = Mockito.mock(EnrollmentRepository.class);
		userRepository = Mockito.mock(UserRepository.class);
		submissionRepository = Mockito.mock(SubmissionRepository.class);

		User ann = user("ann", ANN_ID);
		User bob = user("bob", BOB_ID);
		when(userRepository.findAllById(Mockito.anyIterable())).thenAnswer(inv -> {
			List<User> out = new java.util.ArrayList<>();
			for (UUID id : (Iterable<UUID>) inv.getArgument(0)) {
				if (ANN_ID.equals(id)) {
					out.add(ann);
				}
				else if (BOB_ID.equals(id)) {
					out.add(bob);
				}
			}
			return out;
		});

		// Live roster: ann + bob enrolled (GHOST is NOT).
		when(enrollmentRepository.findByCourseId(COURSE_ID))
				.thenReturn(List.of(enrollment(COURSE_ID, ANN_ID), enrollment(COURSE_ID, BOB_ID)));

		Assignment lab = new Assignment(COURSE_ID, "Lab 1", null, DEADLINE);
		setId(lab, ASSIGNMENT_ID);
		when(assignmentRepository.findByCourseId(COURSE_ID)).thenReturn(List.of(lab));

		Project project = new Project(COURSE_ID, "Proj A", "TEAM", DEADLINE);
		setId(project, PROJECT_ID);
		when(projectRepository.findByCourseId(COURSE_ID)).thenReturn(List.of(project));
		Team team = new Team(PROJECT_ID, "Alpha Team", "path");
		setId(team, TEAM_ID);
		when(teamRepository.findByProjectId(PROJECT_ID)).thenReturn(List.of(team));

		view = new SubmissionStatusView(assignmentRepository, projectRepository, teamRepository,
				enrollmentRepository, userRepository, submissionRepository);
	}

	@Test
	void build_liveRoster_departedStudentExcluded() {
		// ann submitted on-time; a GHOST row exists for a student no longer enrolled.
		when(submissionRepository.findByAssignmentIdIn(List.of(ASSIGNMENT_ID))).thenReturn(List.of(
				Submission.forAssignment(ASSIGNMENT_ID, ANN_ID, "/p", onTime()),
				Submission.forAssignment(ASSIGNMENT_ID, GHOST_ID, "/p", onTime())));
		when(submissionRepository.findByProjectIdIn(List.of(PROJECT_ID))).thenReturn(List.of());

		SubmissionStatusView.CourseStatus status = view.build(COURSE_ID);

		List<String> logins = status.assignments().get(0).rows().stream()
				.map(SubmissionStatusView.StudentRow::login)
				.toList();
		assertEquals(List.of("ann", "bob"), logins);
		assertFalse(logins.stream().anyMatch(l -> l == null), "ghost student must not appear");
	}

	@Test
	void build_newlyEnrolledNoFolder_showsNotSubmitted() {
		when(submissionRepository.findByAssignmentIdIn(List.of(ASSIGNMENT_ID))).thenReturn(List.of());
		when(submissionRepository.findByProjectIdIn(List.of(PROJECT_ID))).thenReturn(List.of());

		SubmissionStatusView.CourseStatus status = view.build(COURSE_ID);

		SubmissionStatusView.StudentRow bob = row(status, "bob");
		assertFalse(bob.submitted());
		assertFalse(bob.onTime());
	}

	@Test
	void build_onTimeBoundary_equalDeadlineIsOnTime() {
		when(submissionRepository.findByAssignmentIdIn(List.of(ASSIGNMENT_ID))).thenReturn(List.of(
				Submission.forAssignment(ASSIGNMENT_ID, ANN_ID, "/p", DEADLINE)));
		when(submissionRepository.findByProjectIdIn(List.of(PROJECT_ID))).thenReturn(List.of());

		SubmissionStatusView.StudentRow ann = row(view.build(COURSE_ID), "ann");
		assertTrue(ann.submitted());
		assertTrue(ann.onTime(), "submittedAt == deadline must count as on-time");
	}

	@Test
	void build_lateAfterDeadline() {
		when(submissionRepository.findByAssignmentIdIn(List.of(ASSIGNMENT_ID))).thenReturn(List.of(
				Submission.forAssignment(ASSIGNMENT_ID, ANN_ID, "/p", DEADLINE.plusSeconds(1))));
		when(submissionRepository.findByProjectIdIn(List.of(PROJECT_ID))).thenReturn(List.of());

		SubmissionStatusView.StudentRow ann = row(view.build(COURSE_ID), "ann");
		assertTrue(ann.submitted());
		assertFalse(ann.onTime());
	}

	@Test
	void build_teamSubmittedCountsForTeam() {
		when(submissionRepository.findByAssignmentIdIn(List.of(ASSIGNMENT_ID))).thenReturn(List.of());
		when(submissionRepository.findByProjectIdIn(List.of(PROJECT_ID))).thenReturn(List.of(
				Submission.forTeam(PROJECT_ID, TEAM_ID, "/p", onTime())));

		SubmissionStatusView.CourseStatus status = view.build(COURSE_ID);
		SubmissionStatusView.TeamRow alpha = status.projects().get(0).rows().get(0);
		assertEquals("Alpha Team", alpha.teamName());
		assertTrue(alpha.submitted());
		assertTrue(alpha.onTime());
	}

	private static Instant onTime() {
		return DEADLINE.minusSeconds(3600);
	}

	private static SubmissionStatusView.StudentRow row(SubmissionStatusView.CourseStatus status,
			String login) {
		return status.assignments().get(0).rows().stream()
				.filter(r -> login.equals(r.login()))
				.findFirst()
				.orElseThrow();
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
