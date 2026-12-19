package cz.fit.tsm.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import cz.fit.tsm.dto.StudentEnrollmentView;
import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.Enrollment;
import cz.fit.tsm.model.EnrollmentStatus;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.UserRepository;

/**
 * Tests the student-side read of {@link EnrollmentQueryService}: a logged-in
 * student lists every course they are enrolled in with its per-course status.
 * Unlike the teacher roster, WITHDRAWN rows are INCLUDED so a dropped student
 * can see they were removed.
 */
class EnrollmentQueryServiceStudentTest {

	private static final UUID STUDENT_ID = UUID.randomUUID();

	private CourseRepository courseRepository;
	private EnrollmentRepository enrollmentRepository;
	private EnrollmentQueryService service;

	@BeforeEach
	void setUp() {
		courseRepository = mock(CourseRepository.class);
		enrollmentRepository = mock(EnrollmentRepository.class);
		service = new EnrollmentQueryService(courseRepository, enrollmentRepository,
				mock(UserRepository.class), mock(AssistantScopeService.class),
				mock(StudentTeamQuery.class));
	}

	private static Course course(UUID id, String name) {
		Course c = new Course(UUID.randomUUID(), name, null, "2026", null);
		// id is DB-generated; set it reflectively for the test.
		try {
			var f = Course.class.getDeclaredField("id");
			f.setAccessible(true);
			f.set(c, id);
		}
		catch (ReflectiveOperationException e) {
			throw new RuntimeException(e);
		}
		return c;
	}

	private static Enrollment enrollment(UUID courseId, EnrollmentStatus status) {
		Enrollment e = new Enrollment(courseId, STUDENT_ID);
		if (status == EnrollmentStatus.WITHDRAWN) {
			e.withdraw(Instant.now());
		}
		return e;
	}

	@Test
	void listMyEnrollments_returnsAllCoursesIncludingWithdrawn_orderedByCourseName() {
		UUID alphaId = UUID.randomUUID();
		UUID betaId = UUID.randomUUID();
		when(enrollmentRepository.findByStudentId(STUDENT_ID)).thenReturn(List.of(
				enrollment(betaId, EnrollmentStatus.ACTIVE),
				enrollment(alphaId, EnrollmentStatus.WITHDRAWN)));
		when(courseRepository.findAllById(any())).thenReturn(List.of(
				course(alphaId, "Alpha"), course(betaId, "Beta")));

		List<StudentEnrollmentView> views = service.listMyEnrollments(STUDENT_ID);

		assertThat(views).extracting(StudentEnrollmentView::courseName)
				.containsExactly("Alpha", "Beta");
		assertThat(views).extracting(StudentEnrollmentView::status)
				.containsExactly(EnrollmentStatus.WITHDRAWN, EnrollmentStatus.ACTIVE);
	}

	@Test
	void listMyEnrollments_noEnrollments_returnsEmpty() {
		when(enrollmentRepository.findByStudentId(STUDENT_ID)).thenReturn(List.of());
		assertThat(service.listMyEnrollments(STUDENT_ID)).isEmpty();
	}
}
