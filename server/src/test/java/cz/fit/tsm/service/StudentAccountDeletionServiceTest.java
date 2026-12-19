package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.model.Course;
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
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.UserRepository;

class StudentAccountDeletionServiceTest {

	private static final UUID COURSE_ID = UUID.randomUUID();
	private static final UUID TEACHER_ID = UUID.randomUUID();

	private CourseRepository courseRepository;
	private UserRepository userRepository;
	private EnrollmentRepository enrollmentRepository;
	private ServerOperationRepository operationRepository;
	private ServerOperationCourseRepository operationCourseRepository;
	private StudentAccountDeletionService service;

	@BeforeEach
	void setUp() {
		courseRepository = Mockito.mock(CourseRepository.class);
		userRepository = Mockito.mock(UserRepository.class);
		enrollmentRepository = Mockito.mock(EnrollmentRepository.class);
		operationRepository = Mockito.mock(ServerOperationRepository.class);
		operationCourseRepository = Mockito.mock(ServerOperationCourseRepository.class);

		service = new StudentAccountDeletionService(courseRepository, userRepository,
				enrollmentRepository, operationRepository, operationCourseRepository,
				Mockito.mock(CourseMutationGuard.class),
				Mockito.mock(PendingOperationGuard.class));
	}

	@Test
	void requestDeletion_twoMarkedEnrolledLogins_enqueuesPendingOp() {
		Course course = new Course(UUID.randomUUID(), "OS", null, "2026", null);
		when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID)).thenReturn(Optional.of(course));

		User u1 = markedStudent("alice");
		User u2 = markedStudent("bob");
		UUID u1Id = UUID.randomUUID();
		UUID u2Id = UUID.randomUUID();
		setId(u1, u1Id);
		setId(u2, u2Id);

		when(userRepository.findByUsername("alice")).thenReturn(Optional.of(u1));
		when(userRepository.findByUsername("bob")).thenReturn(Optional.of(u2));
		when(enrollmentRepository.existsByCourseIdAndStudentId(COURSE_ID, u1Id)).thenReturn(true);
		when(enrollmentRepository.existsByCourseIdAndStudentId(COURSE_ID, u2Id)).thenReturn(true);

		// Capture the saved op so we can assert its actual payload.
		ArgumentCaptor<ServerOperation> opCaptor = ArgumentCaptor.forClass(ServerOperation.class);
		when(operationRepository.save(opCaptor.capture())).thenAnswer(inv -> {
			ServerOperation captured = inv.getArgument(0);
			// Give it an ID so ServerOperationCourse can reference it.
			setId(captured, UUID.randomUUID());
			return captured;
		});

		ServerOperation result = service.requestDeletion(COURSE_ID, TEACHER_ID, List.of("alice", "bob"));

		assertNotNull(result);
		assertEquals(ServerOperationType.DELETE_STUDENTS, result.getType());
		assertEquals(ServerOperationStatus.PENDING, result.getStatus());
		assertEquals(List.of("alice", "bob"), result.getPayload().get("logins"));

		// Verify both saves happened.
		ServerOperation savedOp = opCaptor.getValue();
		assertNotNull(savedOp);
		assertEquals(ServerOperationType.DELETE_STUDENTS, savedOp.getType());
		assertEquals(ServerOperationStatus.PENDING, savedOp.getStatus());
		assertEquals(List.of("alice", "bob"), savedOp.getPayload().get("logins"));

		verify(operationCourseRepository).save(argThat(opc ->
				opc.getOperationId().equals(savedOp.getId()) && opc.getCourseId().equals(COURSE_ID)));
	}

	@Test
	void requestDeletion_nonMarkedLogin_rejects400_noOpSaved() {
		Course course = new Course(UUID.randomUUID(), "OS", null, "2026", null);
		when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID)).thenReturn(Optional.of(course));

		User active = new User("A", "A", "a@x.com", "x", UserRole.STUDENT, "active", UserStatus.ACTIVE);
		when(userRepository.findByUsername("active")).thenReturn(Optional.of(active));
		when(enrollmentRepository.existsByCourseIdAndStudentId(COURSE_ID, active.getId())).thenReturn(true);

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> service.requestDeletion(COURSE_ID, TEACHER_ID, List.of("active")));
		assertEquals(400, ex.getStatusCode().value());

		verify(operationRepository, never()).save(any(ServerOperation.class));
	}

	@Test
	void requestDeletion_notEnrolled_rejects400_noOpSaved() {
		Course course = new Course(UUID.randomUUID(), "OS", null, "2026", null);
		when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID)).thenReturn(Optional.of(course));

		User marked = markedStudent("nope");
		when(userRepository.findByUsername("nope")).thenReturn(Optional.of(marked));
		when(enrollmentRepository.existsByCourseIdAndStudentId(COURSE_ID, marked.getId())).thenReturn(false);

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> service.requestDeletion(COURSE_ID, TEACHER_ID, List.of("nope")));
		assertEquals(400, ex.getStatusCode().value());

		verify(operationRepository, never()).save(any(ServerOperation.class));
	}

	@Test
	void requestDeletion_nonOwnedCourse_rejects404_noOpSaved() {
		when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID)).thenReturn(Optional.empty());

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> service.requestDeletion(COURSE_ID, TEACHER_ID, List.of("alice")));
		assertEquals(404, ex.getStatusCode().value());

		verify(operationRepository, never()).save(any(ServerOperation.class));
	}

	@Test
	void requestDeletion_unknownLogin_rejects400_noOpSaved() {
		Course course = new Course(UUID.randomUUID(), "OS", null, "2026", null);
		when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID)).thenReturn(Optional.of(course));

		when(userRepository.findByUsername("ghost")).thenReturn(Optional.empty());

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> service.requestDeletion(COURSE_ID, TEACHER_ID, List.of("ghost")));
		assertEquals(400, ex.getStatusCode().value());

		verify(operationRepository, never()).save(any(ServerOperation.class));
	}

	@Test
	void requestDeletion_emptyLogins_rejects400_noOpSaved() {
		Course course = new Course(UUID.randomUUID(), "OS", null, "2026", null);
		when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID)).thenReturn(Optional.of(course));

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> service.requestDeletion(COURSE_ID, TEACHER_ID, List.of()));
		assertEquals(400, ex.getStatusCode().value());

		verify(operationRepository, never()).save(any(ServerOperation.class));
	}


	@Test
	void requestDeletion_nullLogins_rejects400_noOpSaved() {
		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
			() -> service.requestDeletion(COURSE_ID, TEACHER_ID, null));
		assertEquals(400, ex.getStatusCode().value());

		verify(operationRepository, never()).save(any(ServerOperation.class));
		verify(operationCourseRepository, never()).save(any());
	}

	@Test
	void requestDeletion_mixedBatch_rejectsAll_noOpSaved() {
		Course course = new Course(UUID.randomUUID(), "OS", null, "2026", null);
		when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID)).thenReturn(Optional.of(course));

		User marked = markedStudent("valid");
		when(userRepository.findByUsername("valid")).thenReturn(Optional.of(marked));
		when(enrollmentRepository.existsByCourseIdAndStudentId(COURSE_ID, marked.getId())).thenReturn(true);

		User active = new User("A", "A", "notmarked@x.com", "x", UserRole.STUDENT, "notmarked", UserStatus.ACTIVE);
		when(userRepository.findByUsername("notmarked")).thenReturn(Optional.of(active));
		when(enrollmentRepository.existsByCourseIdAndStudentId(COURSE_ID, active.getId())).thenReturn(true);

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
			() -> service.requestDeletion(COURSE_ID, TEACHER_ID, List.of("valid", "notmarked")));
		assertEquals(400, ex.getStatusCode().value());

		verify(operationRepository, never()).save(any(ServerOperation.class));
		verify(operationCourseRepository, never()).save(any());
	}

	private static User markedStudent(String login) {
		return new User("F", "L", login + "@x.com", "x", UserRole.STUDENT, login, UserStatus.MARKED_FOR_REMOVAL);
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
