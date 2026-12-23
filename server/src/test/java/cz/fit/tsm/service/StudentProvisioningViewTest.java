package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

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
import cz.fit.tsm.service.StudentProvisioningPayload.Target;
import cz.fit.tsm.service.StudentProvisioningView.Snapshot;

class StudentProvisioningViewTest {

	private static final UUID COURSE_ID = UUID.randomUUID();
	private CourseRepository courseRepository;
	private UserRepository userRepository;
	private EnrollmentRepository enrollmentRepository;
	private CourseMutationGuard courseMutationGuard;
	private StudentProvisioningView view;
	private Course course;

	@BeforeEach
	void setUp() {
		courseRepository = mock(CourseRepository.class);
		userRepository = mock(UserRepository.class);
		enrollmentRepository = mock(EnrollmentRepository.class);
		courseMutationGuard = mock(CourseMutationGuard.class);
		view = new StudentProvisioningView(courseRepository, userRepository, enrollmentRepository, courseMutationGuard);
		course = new Course(UUID.randomUUID(), "Intro to Python", "desc", "2025-2026", CourseStatus.SYNCED);
		setId(course, COURSE_ID);
	}

	private static void setId(Object target, UUID id) {
		try {
			java.lang.reflect.Field f = target.getClass().getDeclaredField("id");
			f.setAccessible(true);
			f.set(target, id);
		} catch (ReflectiveOperationException e) {
			throw new RuntimeException(e);
		}
	}

	private User user(UUID id, String login, UserRole role, UserStatus status) {
		User u = new User("First", "Last", login + "@example.com", "hash", role, login, status);
		setId(u, id);
		return u;
	}

	private void enrolled(UUID studentId, EnrollmentStatus status) {
		Enrollment e = new Enrollment(COURSE_ID, studentId);
		if (status == EnrollmentStatus.WITHDRAWN) {
			e.withdraw(java.time.Instant.now());
		}
		when(enrollmentRepository.findByCourseIdAndStudentId(COURSE_ID, studentId)).thenReturn(Optional.of(e));
	}

	private Map<String, Object> payload(Target... targets) {
		return StudentProvisioningPayload.encode(null, List.of(targets));
	}

	@Test
	void resolvesOnlyActiveRecognizedStudentsActivelyEnrolledInThisCourse() {
		UUID eligibleId = UUID.randomUUID();
		UUID withdrawnId = UUID.randomUUID();
		UUID inactiveId = UUID.randomUUID();
		UUID renamedId = UUID.randomUUID();
		UUID otherCourseId = UUID.randomUUID();
		UUID taId = UUID.randomUUID();
		UUID missingId = UUID.randomUUID();

		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));

		when(userRepository.findById(eligibleId)).thenReturn(Optional.of(
				user(eligibleId, "eligible", UserRole.STUDENT, UserStatus.ACTIVE)));
		enrolled(eligibleId, EnrollmentStatus.ACTIVE);

		when(userRepository.findById(withdrawnId)).thenReturn(Optional.of(
				user(withdrawnId, "withdrawn", UserRole.STUDENT, UserStatus.ACTIVE)));
		enrolled(withdrawnId, EnrollmentStatus.WITHDRAWN);

		when(userRepository.findById(inactiveId)).thenReturn(Optional.of(
				user(inactiveId, "inactive", UserRole.STUDENT, UserStatus.INACTIVE)));
		enrolled(inactiveId, EnrollmentStatus.ACTIVE);

		when(userRepository.findById(renamedId)).thenReturn(Optional.of(
				user(renamedId, "new_name", UserRole.STUDENT, UserStatus.ACTIVE)));
		enrolled(renamedId, EnrollmentStatus.ACTIVE);

		when(userRepository.findById(otherCourseId)).thenReturn(Optional.of(
				user(otherCourseId, "other", UserRole.STUDENT, UserStatus.ACTIVE)));
		// no enrollment in THIS course

		when(userRepository.findById(taId)).thenReturn(Optional.of(
				user(taId, "assistant", UserRole.TA, UserStatus.ACTIVE)));
		enrolled(taId, EnrollmentStatus.ACTIVE);

		when(userRepository.findById(missingId)).thenReturn(Optional.empty());

		Map<String, Object> payload = payload(
				new Target(eligibleId, "eligible"),
				new Target(withdrawnId, "withdrawn"),
				new Target(inactiveId, "inactive"),
				new Target(renamedId, "old_name"),
				new Target(otherCourseId, "other"),
				new Target(taId, "assistant"),
				new Target(missingId, "missing"));

		Snapshot snapshot = view.resolve(COURSE_ID, payload);

		assertNull(snapshot.blockedReason());
		assertEquals("Intro to Python", snapshot.courseName());
		assertEquals("2025-2026", snapshot.academicYear());
		assertEquals(7, snapshot.requested().size());
		assertEquals(List.of(new Target(eligibleId, "eligible")), snapshot.eligible());
		assertEquals(6, snapshot.excludedReasons().size());
		assertTrue(snapshot.excludedReasons().containsKey("withdrawn"));
		assertTrue(snapshot.excludedReasons().containsKey("inactive"));
		assertTrue(snapshot.excludedReasons().containsKey("old_name"));
		assertTrue(snapshot.excludedReasons().containsKey("other"));
		assertTrue(snapshot.excludedReasons().containsKey("assistant"));
		assertTrue(snapshot.excludedReasons().containsKey("missing"));
	}

	@Test
	void buildEmitsPiiFreeProvisioningBlockWithEligibleLogins() {
		UUID eligibleId = UUID.randomUUID();
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));
		when(userRepository.findById(eligibleId)).thenReturn(Optional.of(
				user(eligibleId, "eligible", UserRole.STUDENT, UserStatus.ACTIVE)));
		enrolled(eligibleId, EnrollmentStatus.ACTIVE);

		Map<String, Object> block = view.build(COURSE_ID, payload(new Target(eligibleId, "eligible")));

		assertEquals("Intro to Python", block.get("name"));
		assertEquals("2025-2026", block.get("academic_year"));
		assertEquals(false, block.get("no_work"));
		assertFalse(block.containsKey("blocked_reason"));
		@SuppressWarnings("unchecked")
		List<Map<String, Object>> students = (List<Map<String, Object>>) block.get("students");
		assertEquals(List.of(Map.of("login", "eligible")), students);
		assertFalse(block.toString().contains("@example.com"));
		assertFalse(block.toString().contains("hash"));
	}

	@Test
	void validAllExcludedConfigurationIsExplicitNoWork() {
		UUID withdrawnId = UUID.randomUUID();
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));
		when(userRepository.findById(withdrawnId)).thenReturn(Optional.of(
				user(withdrawnId, "withdrawn", UserRole.STUDENT, UserStatus.ACTIVE)));
		enrolled(withdrawnId, EnrollmentStatus.WITHDRAWN);

		Map<String, Object> block = view.build(COURSE_ID, payload(new Target(withdrawnId, "withdrawn")));

		assertEquals(true, block.get("no_work"));
		assertEquals(List.of(), block.get("students"));
		assertFalse(block.containsKey("blocked_reason"));
	}

	@Test
	void malformedPayloadIsBlockedNeverAccidentalNoWork() {
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));

		Map<String, Object> block = view.build(COURSE_ID, Map.of("version", 99, "targets", List.of()));

		assertEquals("invalid_target_configuration", block.get("blocked_reason"));
		assertEquals(false, block.get("no_work"));
		assertEquals(List.of(), block.get("students"));
	}

	@Test
	void archivedCourseAndInFlightArchiveBlockEligibility() {
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));
		course.archive(java.time.Instant.now());
		Snapshot archived = view.resolve(COURSE_ID, Map.of());
		assertEquals("course_archived", archived.blockedReason());

		Course active = new Course(UUID.randomUUID(), "Intro to Python", "desc", "2025-2026", CourseStatus.SYNCED);
		setId(active, COURSE_ID);
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(active));
		when(courseMutationGuard.hasInFlightArchiveOp(COURSE_ID)).thenReturn(true);
		Snapshot inFlight = view.resolve(COURSE_ID, payload(new Target(UUID.randomUUID(), "student_a")));
		assertEquals("course_archive_in_flight", inFlight.blockedReason());
	}

	@Test
	void missingCourseIsBlocked() {
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.empty());
		Map<String, Object> block = view.build(COURSE_ID, Map.of());
		assertEquals("course_not_found", block.get("blocked_reason"));
		assertEquals(false, block.get("no_work"));
	}
}
