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
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.dto.UserResponse;
import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.Enrollment;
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
	private EnrollmentQueryService service;

	@BeforeEach
	void setUp() {
		courseRepository = Mockito.mock(CourseRepository.class);
		enrollmentRepository = Mockito.mock(EnrollmentRepository.class);
		userRepository = Mockito.mock(UserRepository.class);
		assistantScopeService = Mockito.mock(AssistantScopeService.class);
		service = new EnrollmentQueryService(courseRepository, enrollmentRepository, userRepository, assistantScopeService);

		when(courseRepository.findByIdAndTeacherId(eq(COURSE_ID), eq(TEACHER_ID)))
		.thenReturn(Optional.of(Mockito.mock(Course.class)));
	}

	private static User student(String username, String email) {
		return new User("First", "Last", email,
		"$2a$10$oldhasholdhasholdhasholdhasholdhasholdhasholdha",
		UserRole.STUDENT, username, UserStatus.ACTIVE);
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
		.thenReturn(List.of(student("zoe", "zoe@x.com"), student("alice", "alice@x.com")));

		List<UserResponse> roster = service.listEnrolled(COURSE_ID, TEACHER_ID);

		assertEquals(2, roster.size());
		assertEquals("alice", roster.get(0).username());
		assertEquals("zoe", roster.get(1).username());
	}

	@Test
	void listEnrolled_noEnrolments_returnsEmpty() {
		// Review Focus: a course with no enrolments yields an empty list, not an error.
		when(enrollmentRepository.findByCourseId(COURSE_ID)).thenReturn(List.of());

		List<UserResponse> roster = service.listEnrolled(COURSE_ID, TEACHER_ID);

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
		.thenReturn(List.of(student("zoe", "zoe@x.com"), student("alice", "alice@x.com")));

		List<UserResponse> roster = service.listEnrolledReadable(ta, COURSE_ID);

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

		List<UserResponse> roster = service.listEnrolledReadable(ta, COURSE_ID);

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
		.thenReturn(List.of(student("alice", "alice@x.com")));

		List<UserResponse> roster = service.listEnrolledReadable(teacher, COURSE_ID);

		assertEquals(1, roster.size());
		assertEquals("alice", roster.get(0).username());
		// Teacher path goes through the owner check (reuses listEnrolled)
		verify(courseRepository).findByIdAndTeacherId(COURSE_ID, TEACHER_ID);
	}

	@Test
	void listEnrolledReadable_nullPrincipal_empty() {
		List<UserResponse> roster = service.listEnrolledReadable(null, COURSE_ID);
		assertTrue(roster.isEmpty());
	}

	@Test
	void listEnrolledReadable_student_empty() {
		UserPrincipal student = principal(UserRole.STUDENT);
		List<UserResponse> roster = service.listEnrolledReadable(student, COURSE_ID);
		assertTrue(roster.isEmpty());
	}
}
