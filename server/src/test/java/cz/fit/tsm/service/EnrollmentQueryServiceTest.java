package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.dto.RosterEntry;
import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.Enrollment;
import cz.fit.tsm.model.EnrollmentStatus;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.UserRepository;
import cz.fit.tsm.security.UserPrincipal;

/**
* Tests the read-only roster query backing Manage Students (PR #18 C2): it
* returns the course's currently enrolled students, ordered by username, after
* verifying the caller owns the course.
*/
class EnrollmentQueryServiceTest {

	private static final UUID COURSE_ID = UUID.randomUUID();
	private static final UUID TEACHER_ID = UUID.randomUUID();

	private CourseRepository courseRepository;
	private EnrollmentRepository enrollmentRepository;
	private UserRepository userRepository;
	private AssistantScopeService assistantScopeService;
	private StudentTeamQuery studentTeamQuery;
	private EnrollmentQueryService service;

	@BeforeEach
	void setUp() {
		courseRepository = Mockito.mock(CourseRepository.class);
		enrollmentRepository = Mockito.mock(EnrollmentRepository.class);
		userRepository = Mockito.mock(UserRepository.class);
		assistantScopeService = Mockito.mock(AssistantScopeService.class);
		studentTeamQuery = Mockito.mock(StudentTeamQuery.class);
		service = new EnrollmentQueryService(courseRepository, enrollmentRepository, userRepository,
				assistantScopeService, studentTeamQuery);

		when(courseRepository.findByIdAndTeacherId(eq(COURSE_ID), eq(TEACHER_ID)))
		.thenReturn(Optional.of(Mockito.mock(Course.class)));
	}

	private static void setId(User u, UUID id) {
		try {
			java.lang.reflect.Field f = User.class.getDeclaredField("id");
			f.setAccessible(true);
			f.set(u, id);
		}
		catch (ReflectiveOperationException e) {
			throw new RuntimeException(e);
		}
	}

	private static User student(UUID id, String username, String email) {
		User u = new User("First", "Last", email,
		"$2a$10$oldhasholdhasholdhasholdhasholdhasholdhasholdha",
		UserRole.STUDENT, username, UserStatus.ACTIVE);
		setId(u, id);
		return u;
	}

	private static UserPrincipal principal(UserRole role) {
		User user = new User("Test", "User", "test@example.com", "{noop}x", role, "testuser",
				UserStatus.ACTIVE);
		return new UserPrincipal(user);
	}

	// --- existing tests on listEnrolled(UUID, UUID) ---

	@Test
	void listEnrolled_returnsEnrolledUsersOrdered() {
		UUID s1 = UUID.randomUUID();
		UUID s2 = UUID.randomUUID();
		when(enrollmentRepository.findByCourseId(COURSE_ID))
		.thenReturn(List.of(new Enrollment(COURSE_ID, s1), new Enrollment(COURSE_ID, s2)));
		// Return users out of username order to prove the service sorts them.
		when(userRepository.findAllById(any()))
		.thenReturn(List.of(student(s1, "zoe", "zoe@x.com"), student(s2, "alice", "alice@x.com")));

		List<RosterEntry> roster = service.listEnrolled(COURSE_ID, TEACHER_ID);

		assertEquals(2, roster.size());
		assertEquals("alice", roster.get(0).username());
		assertEquals("zoe", roster.get(1).username());
		// Default (ACTIVE) enrollments surface ACTIVE in the roster tag.
		assertEquals(EnrollmentStatus.ACTIVE, roster.get(0).enrollmentStatus());
	}

	@Test
	void listEnrolled_surfacesEnrollmentStatus_andOmitsWithdrawn() {
		// F17: the roster shows the per-COURSE enrollment status. A WITHDRAWN
		// enrollment (student left THIS course) is omitted; ACTIVE and COMPLETED
		// rows are shown with their enrollment status for the tag.
		UUID active = UUID.randomUUID();
		UUID completed = UUID.randomUUID();
		UUID withdrawn = UUID.randomUUID();

		Enrollment eActive = new Enrollment(COURSE_ID, active);
		Enrollment eCompleted = new Enrollment(COURSE_ID, completed);
		eCompleted.complete(java.time.Instant.now());
		Enrollment eWithdrawn = new Enrollment(COURSE_ID, withdrawn);
		eWithdrawn.withdraw(java.time.Instant.now());
		when(enrollmentRepository.findByCourseId(COURSE_ID))
				.thenReturn(List.of(eActive, eCompleted, eWithdrawn));
		when(userRepository.findAllById(any())).thenReturn(List.of(
				student(active, "aaa", "aaa@x.com"),
				student(completed, "bbb", "bbb@x.com"),
				student(withdrawn, "ccc", "ccc@x.com")));

		List<RosterEntry> roster = service.listEnrolled(COURSE_ID, TEACHER_ID);

		// WITHDRAWN "ccc" is omitted; ACTIVE + COMPLETED are shown with their status.
		assertEquals(2, roster.size());
		assertEquals("aaa", roster.get(0).username());
		assertEquals(EnrollmentStatus.ACTIVE, roster.get(0).enrollmentStatus());
		assertEquals("bbb", roster.get(1).username());
		assertEquals(EnrollmentStatus.COMPLETED, roster.get(1).enrollmentStatus());
		assertTrue(roster.stream().noneMatch(r -> "ccc".equals(r.username())));
	}

	@Test
	void listEnrolled_noEnrolments_returnsEmpty() {
		// Review Focus: a course with no enrolments yields an empty list, not an error.
		when(enrollmentRepository.findByCourseId(COURSE_ID)).thenReturn(List.of());

		List<RosterEntry> roster = service.listEnrolled(COURSE_ID, TEACHER_ID);

		assertTrue(roster.isEmpty());
	}

	@Test
	void listEnrolled_notOwner_throwsNotFound() {
		when(courseRepository.findByIdAndTeacherId(eq(COURSE_ID), eq(TEACHER_ID)))
		.thenReturn(Optional.empty());

		assertThrows(ResponseStatusException.class,
		() -> service.listEnrolled(COURSE_ID, TEACHER_ID));
	}

	// --- new tests for listEnrolledReadable ---

	@Test
	void listEnrolledReadable_ta_assigned_returnsRoster() {
		UUID s1 = UUID.randomUUID();
		UUID s2 = UUID.randomUUID();
		UserPrincipal ta = principal(UserRole.TA);

		when(assistantScopeService.canRead(ta, COURSE_ID)).thenReturn(true);
		when(enrollmentRepository.findByCourseId(COURSE_ID))
		.thenReturn(List.of(new Enrollment(COURSE_ID, s1), new Enrollment(COURSE_ID, s2)));
		when(userRepository.findAllById(any()))
		.thenReturn(List.of(student(s1, "zoe", "zoe@x.com"), student(s2, "alice", "alice@x.com")));

		List<RosterEntry> roster = service.listEnrolledReadable(ta, COURSE_ID);

		assertEquals(2, roster.size());
		assertEquals("alice", roster.get(0).username());
		assertEquals("zoe", roster.get(1).username());
		// TA path must NOT call the owner check
		verify(courseRepository, never()).findByIdAndTeacherId(any(), any());
	}

	@Test
	void listEnrolledReadable_ta_notAssigned_empty() {
		UserPrincipal ta = principal(UserRole.TA);
		when(assistantScopeService.canRead(ta, COURSE_ID)).thenReturn(false);

		List<RosterEntry> roster = service.listEnrolledReadable(ta, COURSE_ID);

		assertTrue(roster.isEmpty());
		// findByCourseId must NOT be called when canRead returns false
		verify(enrollmentRepository, never()).findByCourseId(any());
	}

	@Test
	void listEnrolledReadable_teacher_usesOwnerCheck() {
		UUID s1 = UUID.randomUUID();
		// Teacher principal must have getId() == TEACHER_ID for the mocked owner check
		UserPrincipal teacher = Mockito.mock(UserPrincipal.class);
		when(teacher.getRole()).thenReturn(UserRole.TEACHER);
		when(teacher.getId()).thenReturn(TEACHER_ID);

		when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID))
		.thenReturn(Optional.of(Mockito.mock(Course.class)));
		when(enrollmentRepository.findByCourseId(COURSE_ID))
		.thenReturn(List.of(new Enrollment(COURSE_ID, s1)));
		when(userRepository.findAllById(any()))
		.thenReturn(List.of(student(s1, "alice", "alice@x.com")));

		List<RosterEntry> roster = service.listEnrolledReadable(teacher, COURSE_ID);

		assertEquals(1, roster.size());
		assertEquals("alice", roster.get(0).username());
		// Teacher path goes through the owner check (reuses listEnrolled)
		verify(courseRepository).findByIdAndTeacherId(COURSE_ID, TEACHER_ID);
	}

	@Test
	void listEnrolledReadable_nullPrincipal_empty() {
		List<RosterEntry> roster = service.listEnrolledReadable(null, COURSE_ID);
		assertTrue(roster.isEmpty());
	}

	@Test
	void listEnrolledReadable_student_empty() {
		UserPrincipal student = principal(UserRole.STUDENT);
		List<RosterEntry> roster = service.listEnrolledReadable(student, COURSE_ID);
		assertTrue(roster.isEmpty());
	}

	// --- new tests for listTeammateCandidates(UUID studentId, UUID courseId) ---

	@Test
	void listsActiveCourseMatesExcludingSelfAndTeamed() {
		UUID self = UUID.randomUUID();
		UUID a = UUID.randomUUID();
		UUID b = UUID.randomUUID();
		UUID c = UUID.randomUUID();
		// course has ACTIVE {self, a, b, c}; requester = self is ACTIVE.
		when(enrollmentRepository.findByCourseIdAndStatus(COURSE_ID, EnrollmentStatus.ACTIVE))
				.thenReturn(List.of(new Enrollment(COURSE_ID, self), new Enrollment(COURSE_ID, a),
						new Enrollment(COURSE_ID, b), new Enrollment(COURSE_ID, c)));
		// Return users out of username order to prove the service sorts them.
		when(userRepository.findAllById(any())).thenReturn(List.of(
				student(self, "self", "self@x.com"),
				student(c, "charlie", "charlie@x.com"),
				student(b, "bob", "bob@x.com"),
				student(a, "alice", "alice@x.com")));
		// c is already on another team.
		when(studentTeamQuery.teamedStudentIds(COURSE_ID)).thenReturn(Set.of(c));

		List<RosterEntry> candidates = service.listTeammateCandidates(self, COURSE_ID);

		// self excluded (requester), c excluded (teamed); remaining sorted by username.
		assertEquals(2, candidates.size());
		assertEquals("alice", candidates.get(0).username());
		assertEquals(a, candidates.get(0).id());
		assertEquals("bob", candidates.get(1).username());
		assertEquals(b, candidates.get(1).id());
		// Candidates surface ACTIVE as their enrollment status.
		assertEquals(EnrollmentStatus.ACTIVE, candidates.get(0).enrollmentStatus());
	}

	@Test
	void returnsEmptyWhenRequesterNotActiveInCourse() {
		UUID self = UUID.randomUUID();
		UUID a = UUID.randomUUID();
		// Requester is NOT among the ACTIVE enrollees.
		when(enrollmentRepository.findByCourseIdAndStatus(COURSE_ID, EnrollmentStatus.ACTIVE))
				.thenReturn(List.of(new Enrollment(COURSE_ID, a)));

		List<RosterEntry> candidates = service.listTeammateCandidates(self, COURSE_ID);

		assertTrue(candidates.isEmpty());
		// Unauthorized requester: the team query need not be consulted.
		verify(studentTeamQuery, never()).teamedStudentIds(any());
	}

	@Test
	void excludesNonActiveEnrollees() {
		UUID self = UUID.randomUUID();
		UUID a = UUID.randomUUID();
		// A COMPLETED / WITHDRAWN enrollee is not ACTIVE, so the repo query for
		// ACTIVE never returns them; only self and a are ACTIVE candidates.
		when(enrollmentRepository.findByCourseIdAndStatus(COURSE_ID, EnrollmentStatus.ACTIVE))
				.thenReturn(List.of(new Enrollment(COURSE_ID, self), new Enrollment(COURSE_ID, a)));
		when(userRepository.findAllById(any())).thenReturn(List.of(
				student(self, "self", "self@x.com"),
				student(a, "alice", "alice@x.com")));
		when(studentTeamQuery.teamedStudentIds(COURSE_ID)).thenReturn(Set.of());

		List<RosterEntry> candidates = service.listTeammateCandidates(self, COURSE_ID);

		// Only the ACTIVE non-self, non-teamed mate remains.
		assertEquals(1, candidates.size());
		assertEquals("alice", candidates.get(0).username());
	}

	@Test
	void returnsEmptyWhenCourseHasNoActiveMates() {
		UUID self = UUID.randomUUID();
		// Only the requester is ACTIVE in the course.
		when(enrollmentRepository.findByCourseIdAndStatus(COURSE_ID, EnrollmentStatus.ACTIVE))
				.thenReturn(List.of(new Enrollment(COURSE_ID, self)));
		when(userRepository.findAllById(any())).thenReturn(List.of(
				student(self, "self", "self@x.com")));
		when(studentTeamQuery.teamedStudentIds(COURSE_ID)).thenReturn(Set.of());

		List<RosterEntry> candidates = service.listTeammateCandidates(self, COURSE_ID);

		// After excluding self, nothing is left.
		assertTrue(candidates.isEmpty());
	}
}
