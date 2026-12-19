package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.Enrollment;
import cz.fit.tsm.model.EnrollmentStatus;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationCourse;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.ServerOperationCourseRepository;
import cz.fit.tsm.repository.UserRepository;

/**
 * Verifies that StudentDeletionView resolves the live set of deletable logins
 * (still MARKED_FOR_REMOVAL + enrolled) and emits ONLY the "logins" key —
 * the PII invariant (no admission_number, email, or name).
 */
class StudentDeletionViewTest {

	private static final UUID COURSE_ID = UUID.randomUUID();
	private static final UUID OP_ID = UUID.randomUUID();

	private UserRepository userRepository;
	private CourseRepository courseRepository;
	private EnrollmentRepository enrollmentRepository;
	private ServerOperationCourseRepository operationCourseRepository;
	private StudentDeletionView view;

	@BeforeEach
	void setUp() {
		userRepository = Mockito.mock(UserRepository.class);
		courseRepository = Mockito.mock(CourseRepository.class);
		enrollmentRepository = Mockito.mock(EnrollmentRepository.class);
		operationCourseRepository = Mockito.mock(ServerOperationCourseRepository.class);

		view = new StudentDeletionView(userRepository, courseRepository,
				enrollmentRepository, operationCourseRepository);
	}

	@Test
	@SuppressWarnings("unchecked")
	void build_returnsOnlyStillMarkedEnrolledLogins_andNoPii() {
		// Op targets: alice (still valid), bob (no longer marked), carol (not enrolled).
		UUID aliceId = UUID.randomUUID();
		UUID bobId = UUID.randomUUID();
		UUID carolId = UUID.randomUUID();

		User alice = new User("A", "A", "alice@x.com", "x", UserRole.STUDENT, "alice", UserStatus.MARKED_FOR_REMOVAL);
		setId(alice, aliceId);
		User bob = new User("B", "B", "bob@x.com", "x", UserRole.STUDENT, "bob", UserStatus.ACTIVE);
		setId(bob, bobId);
		User carol = new User("C", "C", "carol@x.com", "x", UserRole.STUDENT, "carol", UserStatus.MARKED_FOR_REMOVAL);
		setId(carol, carolId);

		when(userRepository.findByUsername("alice")).thenReturn(Optional.of(alice));
		when(userRepository.findByUsername("bob")).thenReturn(Optional.of(bob));
		when(userRepository.findByUsername("carol")).thenReturn(Optional.of(carol));

		when(enrollmentRepository.existsByCourseIdAndStudentId(COURSE_ID, aliceId)).thenReturn(true);
		when(enrollmentRepository.existsByCourseIdAndStudentId(COURSE_ID, bobId)).thenReturn(true);
		when(enrollmentRepository.existsByCourseIdAndStudentId(COURSE_ID, carolId)).thenReturn(false);

		// Op + linked course
		ServerOperation op = new ServerOperation(
				ServerOperationType.DELETE_STUDENTS,
				Map.of("logins", List.of("alice", "bob", "carol")),
				ServerOperationStatus.PENDING, UUID.randomUUID());
		setId(op, OP_ID);
		Course course = new Course(UUID.randomUUID(), "OS", null, "2026", null);
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));
		when(operationCourseRepository.findByOperationId(OP_ID))
				.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));

		Map<String, Object> block = view.build(op);

		assertNotNull(block);
		// Only the valid login (alice) should be present.
		List<String> logins = (List<String>) block.get("logins");
		assertNotNull(logins);
		assertEquals(List.of("alice"), logins);

		// PII invariant: the block has EXACTLY one key — "logins".
		assertEquals(Set.of("logins"), block.keySet());
		assertFalse(block.containsKey("admission_number"));
		assertFalse(block.containsKey("email"));
		assertFalse(block.containsKey("name"));
	}

	@Test
	@SuppressWarnings("unchecked")
	void build_returnsEmptyWhenNoneValid() {
		ServerOperation op = new ServerOperation(
				ServerOperationType.DELETE_STUDENTS,
				Map.of("logins", List.of("ghost")),
				ServerOperationStatus.PENDING, UUID.randomUUID());
		setId(op, OP_ID);

		when(userRepository.findByUsername("ghost")).thenReturn(Optional.empty());
		Course course = new Course(UUID.randomUUID(), "OS", null, "2026", null);
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));
		when(operationCourseRepository.findByOperationId(OP_ID))
				.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));

		Map<String, Object> block = view.build(op);

		assertNotNull(block);
		List<String> logins = (List<String>) block.get("logins");
		assertNotNull(logins);
		assertEquals(List.of(), logins);
		assertEquals(Set.of("logins"), block.keySet());
	}

	@Test
	@SuppressWarnings("unchecked")
	void build_dropsLoginStillActiveInAnotherCourse() {
		// dave is MARKED_FOR_REMOVAL + enrolled here (would normally be deleted),
		// but is still ACTIVE in ANOTHER course -> his OS account is still needed,
		// so he must NOT appear in the delete payload. eve is ACTIVE nowhere else
		// -> she stays.
		UUID daveId = UUID.randomUUID();
		UUID eveId = UUID.randomUUID();
		User dave = new User("D", "D", "dave@x.com", "x", UserRole.STUDENT, "dave", UserStatus.MARKED_FOR_REMOVAL);
		setId(dave, daveId);
		User eve = new User("E", "E", "eve@x.com", "x", UserRole.STUDENT, "eve", UserStatus.MARKED_FOR_REMOVAL);
		setId(eve, eveId);

		when(userRepository.findByUsername("dave")).thenReturn(Optional.of(dave));
		when(userRepository.findByUsername("eve")).thenReturn(Optional.of(eve));
		when(enrollmentRepository.existsByCourseIdAndStudentId(COURSE_ID, daveId)).thenReturn(true);
		when(enrollmentRepository.existsByCourseIdAndStudentId(COURSE_ID, eveId)).thenReturn(true);
		// dave is ACTIVE in another course; eve is not.
		when(enrollmentRepository.existsByStudentIdAndStatusAndCourseIdNot(daveId, EnrollmentStatus.ACTIVE, COURSE_ID))
				.thenReturn(true);
		when(enrollmentRepository.existsByStudentIdAndStatusAndCourseIdNot(eveId, EnrollmentStatus.ACTIVE, COURSE_ID))
				.thenReturn(false);

		ServerOperation op = new ServerOperation(
				ServerOperationType.DELETE_STUDENTS,
				Map.of("logins", List.of("dave", "eve")),
				ServerOperationStatus.PENDING, UUID.randomUUID());
		setId(op, OP_ID);
		Course course = new Course(UUID.randomUUID(), "OS", null, "2026", null);
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));
		when(operationCourseRepository.findByOperationId(OP_ID))
				.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));

		Map<String, Object> block = view.build(op);

		List<String> logins = (List<String>) block.get("logins");
		// dave dropped (ACTIVE elsewhere), eve kept.
		assertEquals(List.of("eve"), logins);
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
