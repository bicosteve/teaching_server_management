package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.model.Assignment;
import cz.fit.tsm.model.Course;
import cz.fit.tsm.repository.AssignmentRepository;
import cz.fit.tsm.repository.CourseRepository;

@ExtendWith(MockitoExtension.class)
class AssignmentServiceTest {

	@Mock
	private AssignmentRepository assignmentRepository;

	@Mock
	private CourseRepository courseRepository;

	private AssignmentService service;

	@BeforeEach
	void setUp() {
		service = new AssignmentService(assignmentRepository, courseRepository);
	}

	@Test
	void createAssignment_persistsWhenCourseOwned() {
		UUID courseId = UUID.randomUUID();
		UUID teacherId = UUID.randomUUID();
		Instant deadline = Instant.parse("2026-12-31T23:59:00Z");
		when(courseRepository.findByIdAndTeacherId(courseId, teacherId))
				.thenReturn(Optional.of(mock(Course.class)));
		when(assignmentRepository.save(any(Assignment.class)))
				.thenAnswer(inv -> inv.getArgument(0));

		Assignment a = service.createAssignment(courseId, teacherId, "Lab 1", "desc", deadline);

		assertEquals("Lab 1", a.getName());
		assertEquals("desc", a.getDescription());
		assertEquals(deadline, a.getDeadline());
		verify(assignmentRepository).save(any(Assignment.class));
	}

	@Test
	void createAssignment_404WhenCourseNotOwned() {
		UUID courseId = UUID.randomUUID();
		UUID teacherId = UUID.randomUUID();
		when(courseRepository.findByIdAndTeacherId(courseId, teacherId)).thenReturn(Optional.empty());

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> service.createAssignment(courseId, teacherId, "Lab 1", "desc", Instant.now()));

		assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode());
		verify(assignmentRepository, never()).save(any());
	}
}
