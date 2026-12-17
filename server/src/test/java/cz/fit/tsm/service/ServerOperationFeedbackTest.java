package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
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
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationCourse;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.ServerOperationCourseRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.UserRepository;

/**
 * Tests for execution feedback on {@link ServerOperationService}.
 * Task 3: provisionedLogins parameter is threaded through but ignored for non-import ops.
 * Task 4: will extend with import-specific feedback tests.
 */
class ServerOperationFeedbackTest {

	private static final UUID OP_ID = UUID.randomUUID();
	private static final UUID COURSE_ID = UUID.randomUUID();
	private static final UUID ADMIN_ID = UUID.randomUUID();

	private ServerOperationRepository serverOperationRepository;
	private ServerOperationCourseRepository serverOperationCourseRepository;
	private CourseRepository courseRepository;
	private UserRepository userRepository;
	private StudentImportService studentImportService;
	private ServerOperationService service;

	@BeforeEach
	void setUp() {
		serverOperationRepository = Mockito.mock(ServerOperationRepository.class);
		serverOperationCourseRepository = Mockito.mock(ServerOperationCourseRepository.class);
		courseRepository = Mockito.mock(CourseRepository.class);
		userRepository = Mockito.mock(UserRepository.class);
		studentImportService = Mockito.mock(StudentImportService.class);

		service = new ServerOperationService(
				serverOperationRepository,
				serverOperationCourseRepository,
				courseRepository,
				userRepository,
				studentImportService);
	}

	private ServerOperation approvedCreateCourseOp() {
		ServerOperation op = new ServerOperation(
				ServerOperationType.CREATE_COURSE,
				Map.of(),
				ServerOperationStatus.APPROVED,
				UUID.randomUUID());
		setIdViaReflection(op, OP_ID);
		return op;
	}

	private static void setIdViaReflection(Object target, UUID id) {
		try {
			java.lang.reflect.Field f = target.getClass().getDeclaredField("id");
			f.setAccessible(true);
			f.set(target, id);
		} catch (ReflectiveOperationException e) {
			throw new RuntimeException(e);
		}
	}

	@Test
	void feedback_nonImport_ignoresProvisionedLogins() {
		// Given: an approved CREATE_COURSE operation with a linked course
		ServerOperation op = approvedCreateCourseOp();
		Course course = new Course(UUID.randomUUID(), "Test Course", "Desc", "2024", CourseStatus.APPROVED);
		setIdViaReflection(course, COURSE_ID);

		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationCourseRepository.findByOperationId(OP_ID))
				.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));
		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(courseRepository.save(any(Course.class))).thenAnswer(inv -> inv.getArgument(0));
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));

		// When: feedback with provisionedLogins (should be ignored for non-import)
		service.reportExecutionFeedback(OP_ID, true, "ok", List.of("ignored"));

		// Then: operation is COMPLETED and course is marked synced
		assertEquals(ServerOperationStatus.COMPLETED, op.getStatus());
		assertEquals("ok", op.getExecutionResult());
		assertEquals(CourseStatus.SYNCED, course.getStatus());
		verify(courseRepository).save(course);
	}
}
