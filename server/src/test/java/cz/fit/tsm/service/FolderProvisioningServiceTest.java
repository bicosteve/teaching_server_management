package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.CourseStatus;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationCourse;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.ServerOperationCourseRepository;
import cz.fit.tsm.repository.ServerOperationRepository;

/**
 * Tests for {@link FolderProvisioningService#requestProvisioning}: an
 * ownership-checked PENDING PROVISION_FOLDERS op linked to its course, 404 when
 * the course is missing or not owned by the caller.
 */
class FolderProvisioningServiceTest {

	private static final UUID COURSE_ID = UUID.randomUUID();
	private static final UUID TEACHER_ID = UUID.randomUUID();
	private static final UUID OP_ID = UUID.randomUUID();

	private CourseRepository courseRepository;
	private ServerOperationRepository operationRepository;
	private ServerOperationCourseRepository operationCourseRepository;
	private CourseMutationGuard guard;
	private PendingOperationGuard pendingGuard;
	private FolderProvisioningService service;

	@BeforeEach
	void setUp() {
		courseRepository = Mockito.mock(CourseRepository.class);
		operationRepository = Mockito.mock(ServerOperationRepository.class);
		operationCourseRepository = Mockito.mock(ServerOperationCourseRepository.class);
		guard = Mockito.mock(CourseMutationGuard.class);
		pendingGuard = Mockito.mock(PendingOperationGuard.class);
		service = new FolderProvisioningService(courseRepository, operationRepository,
				operationCourseRepository, guard, pendingGuard);
	}

	@Test
	void requestProvisioning_enqueuesPendingOp_linksCourse() {
		Course course = new Course(TEACHER_ID, "PA1", null, "2026/2027", CourseStatus.SYNCED);
		when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID))
				.thenReturn(Optional.of(course));
		when(operationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> {
			ServerOperation op = inv.getArgument(0);
			setId(op, OP_ID);
			return op;
		});

		UUID result = service.requestProvisioning(COURSE_ID, TEACHER_ID);

		assertEquals(OP_ID, result);
		verify(operationRepository).save(argThat(op ->
				op.getType() == ServerOperationType.PROVISION_FOLDERS
						&& op.getStatus() == ServerOperationStatus.PENDING
						&& op.getRequestedBy().equals(TEACHER_ID)));
		verify(operationCourseRepository).save(argThat((ServerOperationCourse link) ->
				link.getOperationId().equals(OP_ID) && link.getCourseId().equals(COURSE_ID)));
	}

	@Test
	void requestProvisioning_duplicatePending_throws422_andSavesNothing() {
		// Item 2: a PENDING PROVISION_FOLDERS for the same course by the same
		// teacher already exists -> reject the new request with 422.
		Course course = new Course(TEACHER_ID, "PA1", null, "2026/2027", CourseStatus.SYNCED);
		when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID))
				.thenReturn(Optional.of(course));
		Mockito.doThrow(new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "already pending"))
				.when(pendingGuard).assertNoDuplicatePending(
						ServerOperationType.PROVISION_FOLDERS, COURSE_ID, TEACHER_ID);

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> service.requestProvisioning(COURSE_ID, TEACHER_ID));

		assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, ex.getStatusCode());
		verify(operationRepository, Mockito.never()).save(any());
		verify(operationCourseRepository, Mockito.never()).save(any());
	}

	@Test
	void requestProvisioning_courseMissing_throws404() {
		when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID))
				.thenReturn(Optional.empty());

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> service.requestProvisioning(COURSE_ID, TEACHER_ID));
		assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode());
	}

	@Test
	void requestProvisioning_onArchivedCourse_throws409() {
		// Review Focus #4 / §6.9: read-only guard rejects a mutation on an archived course.
		Course course = new Course(TEACHER_ID, "PA1", null, "2026/2027", CourseStatus.SYNCED);
		when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID))
				.thenReturn(Optional.of(course));
		Mockito.doThrow(new ResponseStatusException(HttpStatus.CONFLICT, "archived"))
				.when(guard).assertCourseMutable(course);

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> service.requestProvisioning(COURSE_ID, TEACHER_ID));
		assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
		verify(operationRepository, Mockito.never()).save(any());
	}

	@Test
	void requestProvisioning_notOwner_throws404() {
		// findByIdAndTeacherId with a non-owner teacherId returns empty.
		UUID otherTeacher = UUID.randomUUID();
		when(courseRepository.findByIdAndTeacherId(COURSE_ID, otherTeacher))
				.thenReturn(Optional.empty());

		assertThrows(ResponseStatusException.class,
				() -> service.requestProvisioning(COURSE_ID, otherTeacher));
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
