package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.CourseStatus;
import cz.fit.tsm.model.Enrollment;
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

/**
 * Tests for {@link CourseArchiveService#requestArchive}: enqueue a PENDING
 * ARCHIVE_COURSE op + course link when there are ACTIVE enrolled students to
 * lock; else a pure metadata flip (no op, archived_at stamped); 404 on non-owner.
 */
class CourseArchiveServiceTest {

	private static final UUID COURSE_ID = UUID.randomUUID();
	private static final UUID TEACHER_ID = UUID.randomUUID();
	private static final UUID OP_ID = UUID.randomUUID();

	private CourseRepository courseRepository;
	private UserRepository userRepository;
	private EnrollmentRepository enrollmentRepository;
	private ServerOperationRepository operationRepository;
	private ServerOperationCourseRepository operationCourseRepository;
	private CourseMutationGuard guard;
	private CourseArchiveService service;

	@BeforeEach
	void setUp() {
		courseRepository = Mockito.mock(CourseRepository.class);
		userRepository = Mockito.mock(UserRepository.class);
		enrollmentRepository = Mockito.mock(EnrollmentRepository.class);
		operationRepository = Mockito.mock(ServerOperationRepository.class);
		operationCourseRepository = Mockito.mock(ServerOperationCourseRepository.class);
		guard = Mockito.mock(CourseMutationGuard.class);
		service = new CourseArchiveService(courseRepository, userRepository, enrollmentRepository,
				operationRepository, operationCourseRepository, guard,
				Mockito.mock(PendingOperationGuard.class));
	}

	private Course ownedCourse() {
		Course c = new Course(TEACHER_ID, "PA1", null, "2026/2027", CourseStatus.SYNCED);
		setId(c, COURSE_ID);
		return c;
	}

	private User student(UUID id, String username, UserStatus status) {
		User u = new User("First", "Last", username + "@ex.cz", "hash", UserRole.STUDENT, username, status);
		setId(u, id);
		return u;
	}

	@Test
	void requestArchive_withActiveStudents_enqueuesPendingOp_linksCourse_returnsQueued() {
		Course course = ownedCourse();
		when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID)).thenReturn(Optional.of(course));
		UUID s1 = UUID.randomUUID();
		UUID s2 = UUID.randomUUID();
		when(enrollmentRepository.findByCourseId(COURSE_ID))
				.thenReturn(List.of(new Enrollment(COURSE_ID, s1), new Enrollment(COURSE_ID, s2)));
		when(userRepository.findAllById(any())).thenReturn(List.of(
				student(s1, "xnovak01", UserStatus.ACTIVE),
				student(s2, "xsvo02", UserStatus.ACTIVE)));
		when(operationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> {
			ServerOperation op = inv.getArgument(0);
			setId(op, OP_ID);
			return op;
		});

		CourseArchiveService.ArchiveRequestResult result = service.requestArchive(COURSE_ID, TEACHER_ID);

		assertEquals(CourseArchiveService.ArchiveRequestResult.QUEUED_OP, result);
		verify(operationRepository).save(argThat(op ->
				op.getType() == ServerOperationType.ARCHIVE_COURSE
				&& op.getStatus() == ServerOperationStatus.PENDING
				&& op.getRequestedBy().equals(TEACHER_ID)));
		verify(operationCourseRepository).save(argThat((ServerOperationCourse link) ->
				link.getOperationId().equals(OP_ID) && link.getCourseId().equals(COURSE_ID)));
		// archived_at NOT stamped yet — only after the client confirms the lock.
		verify(courseRepository, never()).save(any(Course.class));
	}

	@Test
	void requestArchive_withNoActiveStudents_flipsMetadata_noOp_returnsFlipped() {
		// Only a MARKED_FOR_REMOVAL student is enrolled -> 0 ACTIVE -> metadata flip.
		Course course = ownedCourse();
		when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID)).thenReturn(Optional.of(course));
		UUID s1 = UUID.randomUUID();
		when(enrollmentRepository.findByCourseId(COURSE_ID))
				.thenReturn(List.of(new Enrollment(COURSE_ID, s1)));
		when(userRepository.findAllById(any()))
				.thenReturn(List.of(student(s1, "xgone01", UserStatus.MARKED_FOR_REMOVAL)));

		CourseArchiveService.ArchiveRequestResult result = service.requestArchive(COURSE_ID, TEACHER_ID);

		assertEquals(CourseArchiveService.ArchiveRequestResult.FLIPPED, result);
		verify(operationRepository, never()).save(any());
		verify(operationCourseRepository, never()).save(any());
		verify(courseRepository).save(course);
		assertTrue(course.isArchived());
	}

	@Test
	void requestArchive_nonOwner_throws404() {
		when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID)).thenReturn(Optional.empty());

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> service.requestArchive(COURSE_ID, TEACHER_ID));
		assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode());
	}

	@Test
	void requestArchive_whenAlreadyArchivedOrInFlight_throws409() {
		// Review Focus #4: the guard rejects a double-archive / mutation-in-flight.
		Course course = ownedCourse();
		when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID)).thenReturn(Optional.of(course));
		Mockito.doThrow(new ResponseStatusException(HttpStatus.CONFLICT, "archive in flight"))
				.when(guard).assertCourseMutable(course);

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> service.requestArchive(COURSE_ID, TEACHER_ID));
		assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
		verify(operationRepository, never()).save(any());
	}

	@Test
	void requestUnarchive_archivedWithActiveStudents_enqueuesPendingUnarchiveOp() {
		Course course = ownedCourse();
		course.archive(Instant.now());
		when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID)).thenReturn(Optional.of(course));
		UUID s1 = UUID.randomUUID();
		when(enrollmentRepository.findByCourseId(COURSE_ID))
				.thenReturn(List.of(new Enrollment(COURSE_ID, s1)));
		when(userRepository.findAllById(any()))
				.thenReturn(List.of(student(s1, "xnovak01", UserStatus.ACTIVE)));
		when(operationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> {
			ServerOperation op = inv.getArgument(0);
			setId(op, OP_ID);
			return op;
		});

		CourseArchiveService.ArchiveRequestResult result = service.requestUnarchive(COURSE_ID, TEACHER_ID);

		assertEquals(CourseArchiveService.ArchiveRequestResult.QUEUED_OP, result);
		verify(operationRepository).save(argThat(op ->
				op.getType() == ServerOperationType.UNARCHIVE_COURSE
				&& op.getStatus() == ServerOperationStatus.PENDING));
		verify(operationCourseRepository).save(argThat((ServerOperationCourse link) ->
				link.getOperationId().equals(OP_ID) && link.getCourseId().equals(COURSE_ID)));
		// archived_at NOT cleared yet — only after the client confirms the unlock.
		verify(courseRepository, never()).save(any(Course.class));
		assertTrue(course.isArchived());
	}

	@Test
	void requestUnarchive_noActiveStudents_flipsMetadata_clearsArchivedAt() {
		Course course = ownedCourse();
		course.archive(Instant.now());
		when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID)).thenReturn(Optional.of(course));
		when(enrollmentRepository.findByCourseId(COURSE_ID)).thenReturn(List.of());

		CourseArchiveService.ArchiveRequestResult result = service.requestUnarchive(COURSE_ID, TEACHER_ID);

		assertEquals(CourseArchiveService.ArchiveRequestResult.FLIPPED, result);
		verify(operationRepository, never()).save(any());
		verify(courseRepository).save(course);
		assertFalse(course.isArchived());
	}

	@Test
	void requestUnarchive_alreadyActiveWithStudents_stillEnqueuesOp() {
		// archived_at is already null (a straggler-retry) but there ARE active students
		// whose accounts may be left locked -> must still enqueue an UNARCHIVE op, NOT
		// short-circuit to a no-op.
		Course course = ownedCourse(); // not archived
		when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID)).thenReturn(Optional.of(course));
		UUID s1 = UUID.randomUUID();
		when(enrollmentRepository.findByCourseId(COURSE_ID))
				.thenReturn(List.of(new Enrollment(COURSE_ID, s1)));
		when(userRepository.findAllById(any()))
				.thenReturn(List.of(student(s1, "xnovak01", UserStatus.ACTIVE)));
		when(operationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> {
			ServerOperation op = inv.getArgument(0);
			setId(op, OP_ID);
			return op;
		});

		CourseArchiveService.ArchiveRequestResult result = service.requestUnarchive(COURSE_ID, TEACHER_ID);

		assertEquals(CourseArchiveService.ArchiveRequestResult.QUEUED_OP, result);
		verify(operationRepository).save(argThat(op ->
				op.getType() == ServerOperationType.UNARCHIVE_COURSE));
	}

	@Test
	void requestUnarchive_nonOwner_throws404() {
		when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID)).thenReturn(Optional.empty());

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> service.requestUnarchive(COURSE_ID, TEACHER_ID));
		assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode());
	}

	@Test
	void requestUnarchive_inFlightArchiveOp_throws409_andEnqueuesNothing() {
		// §3.5b: an unarchive overlapping an in-flight archive/unarchive op is rejected.
		// requestUnarchive guards on the in-flight check (NOT isArchived), so this is the
		// only concurrency rejection on the unarchive path. A completed op would not throw.
		Course course = ownedCourse();
		when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID)).thenReturn(Optional.of(course));
		Mockito.doThrow(new ResponseStatusException(HttpStatus.CONFLICT,
				"An archive/unarchive operation is in progress for this course"))
				.when(guard).assertNoInFlightArchiveOp(course);

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> service.requestUnarchive(COURSE_ID, TEACHER_ID));

		assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
		verify(operationRepository, never()).save(any());
		verify(courseRepository, never()).save(any());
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
