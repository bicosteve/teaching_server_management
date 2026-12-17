package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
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
	private EnrollmentQueryService service;

	@BeforeEach
	void setUp() {
		courseRepository = Mockito.mock(CourseRepository.class);
		enrollmentRepository = Mockito.mock(EnrollmentRepository.class);
		userRepository = Mockito.mock(UserRepository.class);
		service = new EnrollmentQueryService(courseRepository, enrollmentRepository, userRepository);

		when(courseRepository.findByIdAndTeacherId(eq(COURSE_ID), eq(TEACHER_ID)))
				.thenReturn(Optional.of(Mockito.mock(Course.class)));
	}

	private static User student(String username, String email) {
		return new User("First", "Last", email,
				"$2a$10$oldhasholdhasholdhasholdhasholdhasholdhasholdha",
				UserRole.STUDENT, username, UserStatus.ACTIVE);
	}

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
}
