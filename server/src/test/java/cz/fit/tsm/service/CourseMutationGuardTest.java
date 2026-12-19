package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationCourse;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.repository.ServerOperationCourseRepository;
import cz.fit.tsm.repository.ServerOperationRepository;

/**
 * Tests for {@link CourseMutationGuard#assertCourseMutable}: a 409 when the
 * course is archived OR has an in-flight (PENDING/APPROVED) ARCHIVE/UNARCHIVE op
 * linked to it; no throw for a plain active course.
 */
class CourseMutationGuardTest {

	private static final UUID COURSE_ID = UUID.randomUUID();

	private ServerOperationCourseRepository operationCourseRepository;
	private ServerOperationRepository operationRepository;
	private CourseMutationGuard guard;

	@BeforeEach
	void setUp() {
		operationCourseRepository = Mockito.mock(ServerOperationCourseRepository.class);
		operationRepository = Mockito.mock(ServerOperationRepository.class);
		guard = new CourseMutationGuard(operationCourseRepository, operationRepository);
	}

	private Course course() {
		Course c = new Course(UUID.randomUUID(), "PA1", null, "2026/2027", CourseStatus.SYNCED);
		setId(c, COURSE_ID);
		return c;
	}

	private ServerOperation op(UUID id, ServerOperationType type, ServerOperationStatus status) {
		ServerOperation o = new ServerOperation(type, java.util.Map.of(), status, UUID.randomUUID());
		setId(o, id);
		return o;
	}

	@Test
	void archivedCourse_throws409() {
		Course c = course();
		c.archive(Instant.now());

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> guard.assertCourseMutable(c));
		assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
	}

	@Test
	void courseWithInFlightArchiveOp_throws409() {
		Course c = course();
		UUID opId = UUID.randomUUID();
		when(operationCourseRepository.findAllByCourseId(COURSE_ID))
				.thenReturn(List.of(new ServerOperationCourse(opId, COURSE_ID)));
		when(operationRepository.findById(opId))
				.thenReturn(Optional.of(op(opId, ServerOperationType.ARCHIVE_COURSE, ServerOperationStatus.PENDING)));

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> guard.assertCourseMutable(c));
		assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
	}

	@Test
	void courseWithCompletedArchiveOp_butNotArchived_doesNotThrow() {
		// A completed archive op is NOT in flight -> straggler-retry unarchive is allowed.
		Course c = course();
		UUID opId = UUID.randomUUID();
		when(operationCourseRepository.findAllByCourseId(COURSE_ID))
				.thenReturn(List.of(new ServerOperationCourse(opId, COURSE_ID)));
		when(operationRepository.findById(opId))
				.thenReturn(Optional.of(op(opId, ServerOperationType.ARCHIVE_COURSE, ServerOperationStatus.COMPLETED)));

		assertDoesNotThrow(() -> guard.assertCourseMutable(c));
	}

	@Test
	void plainActiveCourse_doesNotThrow() {
		Course c = course();
		when(operationCourseRepository.findAllByCourseId(COURSE_ID)).thenReturn(List.of());

		assertDoesNotThrow(() -> guard.assertCourseMutable(c));
	}

	@Test
	void assertNoInFlightArchiveOp_archivedCourseWithInFlightOp_throws409() {
		// The unarchive guard rejects an overlapping in-flight op, but — unlike
		// assertCourseMutable — must NOT throw merely because the course is
		// archived (unarchive acts on an archived course).
		Course c = course();
		c.archive(Instant.now());
		UUID opId = UUID.randomUUID();
		when(operationCourseRepository.findAllByCourseId(COURSE_ID))
				.thenReturn(List.of(new ServerOperationCourse(opId, COURSE_ID)));
		when(operationRepository.findById(opId))
				.thenReturn(Optional.of(op(opId, ServerOperationType.UNARCHIVE_COURSE, ServerOperationStatus.APPROVED)));

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> guard.assertNoInFlightArchiveOp(c));
		assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
	}

	@Test
	void assertNoInFlightArchiveOp_archivedCourseNoInFlightOp_doesNotThrow() {
		// Archived + only a COMPLETED op -> straggler-retry unarchive is allowed:
		// the archived flag alone must NOT block this path.
		Course c = course();
		c.archive(Instant.now());
		UUID opId = UUID.randomUUID();
		when(operationCourseRepository.findAllByCourseId(COURSE_ID))
				.thenReturn(List.of(new ServerOperationCourse(opId, COURSE_ID)));
		when(operationRepository.findById(opId))
				.thenReturn(Optional.of(op(opId, ServerOperationType.ARCHIVE_COURSE, ServerOperationStatus.COMPLETED)));

		assertDoesNotThrow(() -> guard.assertNoInFlightArchiveOp(c));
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
