package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.CourseStatus;
import cz.fit.tsm.model.Enrollment;
import cz.fit.tsm.model.EnrollmentStatus;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.UserRepository;

/**
 * Tests for {@link CourseArchiveView#build}: the PII-free provisioning block for
 * an ARCHIVE_COURSE/UNARCHIVE_COURSE op carries ONLY the usernames of currently
 * ACTIVE enrolled students — the accounts to lock/unlock. MARKED_FOR_REMOVAL /
 * INACTIVE students are excluded.
 */
class CourseArchiveViewTest {

	private static final UUID COURSE_ID = UUID.randomUUID();

	private CourseRepository courseRepository;
	private EnrollmentRepository enrollmentRepository;
	private UserRepository userRepository;
	private CourseArchiveView view;

	@BeforeEach
	void setUp() {
		courseRepository = Mockito.mock(CourseRepository.class);
		enrollmentRepository = Mockito.mock(EnrollmentRepository.class);
		userRepository = Mockito.mock(UserRepository.class);
		view = new CourseArchiveView(courseRepository, enrollmentRepository, userRepository);
	}

	private User student(UUID id, String username, UserStatus status) {
		User u = new User("First", "Last", username + "@ex.cz", "hash", UserRole.STUDENT, username, status);
		setId(u, id);
		return u;
	}

	@Test
	void build_includesOnlyActiveEnrolledLogins() {
		Course course = new Course(UUID.randomUUID(), "PA1", null, "2026/2027", CourseStatus.SYNCED);
		setId(course, COURSE_ID);
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));

		UUID a = UUID.randomUUID();
		UUID b = UUID.randomUUID();
		UUID gone = UUID.randomUUID();
		when(enrollmentRepository.findByCourseId(COURSE_ID)).thenReturn(List.of(
				new Enrollment(COURSE_ID, a),
				new Enrollment(COURSE_ID, b),
				new Enrollment(COURSE_ID, gone)));
		when(userRepository.findAllById(any())).thenReturn(List.of(
				student(a, "xnovak01", UserStatus.ACTIVE),
				student(b, "xsvo02", UserStatus.ACTIVE),
				student(gone, "xgone03", UserStatus.MARKED_FOR_REMOVAL)));

		Map<String, Object> block = view.build(COURSE_ID);

		@SuppressWarnings("unchecked")
		List<String> logins = (List<String>) block.get("logins");
		assertEquals(2, logins.size());
		assertTrue(logins.contains("xnovak01"));
		assertTrue(logins.contains("xsvo02"));
		assertFalse(logins.contains("xgone03"));
		// PII invariant: only logins, nothing else.
		assertEquals(1, block.size());
	}

	@Test
	void build_excludesStudentActiveInAnotherCourse() {
		// F17: archiving THIS course must NOT lock a student who is still ACTIVE in
		// another course — their account is needed there. Such a student is excluded
		// from the lock set even though ACTIVE and enrolled here.
		Course course = new Course(UUID.randomUUID(), "PA1", null, "2026/2027", CourseStatus.SYNCED);
		setId(course, COURSE_ID);
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));

		UUID soleHere = UUID.randomUUID();
		UUID alsoElsewhere = UUID.randomUUID();
		when(enrollmentRepository.findByCourseId(COURSE_ID)).thenReturn(List.of(
				new Enrollment(COURSE_ID, soleHere),
				new Enrollment(COURSE_ID, alsoElsewhere)));
		when(userRepository.findAllById(any())).thenReturn(List.of(
				student(soleHere, "xsole01", UserStatus.ACTIVE),
				student(alsoElsewhere, "xboth02", UserStatus.ACTIVE)));

		// alsoElsewhere is ACTIVE in another course -> excluded from lock set.
		when(enrollmentRepository.existsByStudentIdAndStatusAndCourseIdNot(
				alsoElsewhere, EnrollmentStatus.ACTIVE, COURSE_ID)).thenReturn(true);
		when(enrollmentRepository.existsByStudentIdAndStatusAndCourseIdNot(
				soleHere, EnrollmentStatus.ACTIVE, COURSE_ID)).thenReturn(false);

		Map<String, Object> block = view.build(COURSE_ID);

		@SuppressWarnings("unchecked")
		List<String> logins = (List<String>) block.get("logins");
		assertEquals(1, logins.size());
		assertTrue(logins.contains("xsole01"));
		assertFalse(logins.contains("xboth02"));
	}

	@Test
	void build_missingCourse_returnsNull() {
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.empty());
		assertNull(view.build(COURSE_ID));
	}

	private static void setId(Object target, UUID id) {
		try {
			java.lang.reflect.Field f = target.getClass().getDeclaredField("id");
			f.setAccessible(true);
			f.set(target, id);
		}
		catch (ReflectiveOperationException e) {
			throw new RuntimeException(e);
		}
	}
}
