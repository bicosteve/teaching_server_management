package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import cz.fit.tsm.dto.CourseResponse;
import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.CourseAssistant;
import cz.fit.tsm.model.CourseStatus;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.repository.CourseAssistantRepository;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.ServerOperationCourseRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.security.UserPrincipal;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class CourseServiceTest {

	@Mock
	private CourseRepository courseRepository;

	@Mock
	private CourseAssistantRepository courseAssistantRepository;

	private AssistantScopeService assistantScopeService;
	private CourseService courseService;

	@BeforeEach
	void setUp() {
		assistantScopeService = new AssistantScopeService(courseRepository, courseAssistantRepository);
		courseService = new CourseService(
				courseRepository,
				mock(ServerOperationRepository.class),
				mock(ServerOperationCourseRepository.class),
				mock(ServerOperationService.class),
				assistantScopeService,
				Mockito.mock(CourseMutationGuard.class));
	}

	// --- TEACHER: unchanged owner query ---

	@Test
	void listReadableCourses_teacher_usesOwnerQuery() {
		UUID teacherId = UUID.randomUUID();
		UUID courseA = UUID.randomUUID();
		UUID courseB = UUID.randomUUID();

		UserPrincipal teacher = mock(UserPrincipal.class);
		when(teacher.getRole()).thenReturn(UserRole.TEACHER);
		when(teacher.getId()).thenReturn(teacherId);

		Course cA = mock(Course.class);
		when(cA.getId()).thenReturn(courseA);
		when(cA.getName()).thenReturn("A");
		when(cA.getAcademicYear()).thenReturn("2026/2027");
		when(cA.getDescription()).thenReturn("desc A");
		when(cA.getStatus()).thenReturn(CourseStatus.APPROVED);

		Course cB = mock(Course.class);
		when(cB.getId()).thenReturn(courseB);
		when(cB.getName()).thenReturn("B");
		when(cB.getAcademicYear()).thenReturn("2026/2027");
		when(cB.getDescription()).thenReturn("desc B");
		when(cB.getStatus()).thenReturn(CourseStatus.APPROVED);

		when(courseRepository.findByTeacherIdAndArchivedAtIsNullOrderByNameAsc(teacherId))
				.thenReturn(List.of(cA, cB));

		List<CourseResponse> result = courseService.listReadableCourses(teacher);

		assertEquals(2, result.size());
		assertEquals(courseA, result.get(0).id());
		assertEquals(courseB, result.get(1).id());
		verify(courseRepository, never()).findByIdInAndArchivedAtIsNullOrderByNameAsc(any());
	}

	// --- TA: reads assigned courses via scope service ---

	@Test
	void listReadableCourses_ta_returnsOnlyAssignedCourses() {
		UUID taId = UUID.randomUUID();
		UUID courseX = UUID.randomUUID();

		UserPrincipal ta = mock(UserPrincipal.class);
		when(ta.getRole()).thenReturn(UserRole.TA);
		when(ta.getId()).thenReturn(taId);

		CourseAssistant caX = new CourseAssistant(courseX, taId);
		when(courseAssistantRepository.findAllByAssistantId(taId)).thenReturn(List.of(caX));

		Course cX = mock(Course.class);
		when(cX.getId()).thenReturn(courseX);
		when(cX.getName()).thenReturn("X");
		when(cX.getAcademicYear()).thenReturn("2026/2027");
		when(cX.getDescription()).thenReturn("desc X");
		when(cX.getStatus()).thenReturn(CourseStatus.APPROVED);

		when(courseRepository.findByIdInAndArchivedAtIsNullOrderByNameAsc(List.of(courseX)))
				.thenReturn(List.of(cX));

		List<CourseResponse> result = courseService.listReadableCourses(ta);

		assertEquals(1, result.size());
		assertEquals(courseX, result.get(0).id());
	}

	// --- TA: empty assigned set -> returns empty without hitting repo ---

	@Test
	void listReadableCourses_taEmpty_returnsEmptyWithoutRepoCall() {
		UUID taId = UUID.randomUUID();

		UserPrincipal ta = mock(UserPrincipal.class);
		when(ta.getRole()).thenReturn(UserRole.TA);
		when(ta.getId()).thenReturn(taId);

		when(courseAssistantRepository.findAllByAssistantId(taId)).thenReturn(List.of());

		List<CourseResponse> result = courseService.listReadableCourses(ta);

		assertTrue(result.isEmpty());
		verify(courseRepository, never()).findByIdInAndArchivedAtIsNullOrderByNameAsc(any());
	}

	// --- STUDENT/ADMIN/null -> empty ---

	@Test
	void listReadableCourses_student_returnsEmpty() {
		UserPrincipal student = mock(UserPrincipal.class);
		when(student.getRole()).thenReturn(UserRole.STUDENT);

		List<CourseResponse> result = courseService.listReadableCourses(student);

		assertTrue(result.isEmpty());
	}

	@Test
	void listReadableCourses_admin_returnsEmpty() {
		UserPrincipal admin = mock(UserPrincipal.class);
		when(admin.getRole()).thenReturn(UserRole.ADMIN);

		List<CourseResponse> result = courseService.listReadableCourses(admin);

		assertTrue(result.isEmpty());
	}

	@Test
	void listReadableCourses_nullPrincipal_returnsEmpty() {
		List<CourseResponse> result = courseService.listReadableCourses(null);
		assertTrue(result.isEmpty());
	}

	// --- getReadableCourse ---

	@Test
	void getReadableCourse_ta_assigned_returnsCourse() {
		UUID taId = UUID.randomUUID();
		UUID courseX = UUID.randomUUID();

		UserPrincipal ta = mock(UserPrincipal.class);
		when(ta.getRole()).thenReturn(UserRole.TA);
		when(ta.getId()).thenReturn(taId);

		when(courseAssistantRepository.existsByCourseIdAndAssistantId(courseX, taId)).thenReturn(true);

		Course cX = mock(Course.class);
		when(cX.getId()).thenReturn(courseX);
		when(cX.getName()).thenReturn("X");
		when(cX.getAcademicYear()).thenReturn("2026/2027");
		when(cX.getDescription()).thenReturn("desc X");
		when(cX.getStatus()).thenReturn(CourseStatus.APPROVED);

		when(courseRepository.findById(courseX)).thenReturn(Optional.of(cX));

		CourseResponse result = courseService.getReadableCourse(ta, courseX);

		assertEquals(courseX, result.id());
		assertEquals("X", result.name());
	}

	@Test
	void getReadableCourse_ta_notAssigned_throws404() {
		UUID taId = UUID.randomUUID();
		UUID courseY = UUID.randomUUID();

		UserPrincipal ta = mock(UserPrincipal.class);
		when(ta.getRole()).thenReturn(UserRole.TA);
		when(ta.getId()).thenReturn(taId);

		when(courseAssistantRepository.existsByCourseIdAndAssistantId(courseY, taId)).thenReturn(false);

		assertThrows(ResponseStatusException.class, () -> courseService.getReadableCourse(ta, courseY));
		verify(courseRepository, never()).findById(any());
	}

	@Test
	void getReadableCourse_teacher_usesOwnerQuery() {
		UUID teacherId = UUID.randomUUID();
		UUID courseX = UUID.randomUUID();

		UserPrincipal teacher = mock(UserPrincipal.class);
		when(teacher.getRole()).thenReturn(UserRole.TEACHER);
		when(teacher.getId()).thenReturn(teacherId);

		Course cX = mock(Course.class);
		when(cX.getId()).thenReturn(courseX);
		when(cX.getName()).thenReturn("X");
		when(cX.getAcademicYear()).thenReturn("2026/2027");
		when(cX.getDescription()).thenReturn("desc X");
		when(cX.getStatus()).thenReturn(CourseStatus.APPROVED);

		when(courseRepository.findByIdAndTeacherId(courseX, teacherId)).thenReturn(Optional.of(cX));

		CourseResponse result = courseService.getReadableCourse(teacher, courseX);

		assertEquals(courseX, result.id());
		verify(courseRepository, never()).findById(any());
	}

	@Test
	void getReadableCourse_teacher_notOwned_throws404() {
		UUID teacherId = UUID.randomUUID();
		UUID courseY = UUID.randomUUID();

		UserPrincipal teacher = mock(UserPrincipal.class);
		when(teacher.getRole()).thenReturn(UserRole.TEACHER);
		when(teacher.getId()).thenReturn(teacherId);

		when(courseRepository.findByIdAndTeacherId(courseY, teacherId)).thenReturn(Optional.empty());

		ResponseStatusException ex = assertThrows(ResponseStatusException.class, () -> courseService.getReadableCourse(teacher, courseY));
		assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode());
	}

	@Test
	void getReadableCourse_nullPrincipal_throws404() {
		assertThrows(ResponseStatusException.class, () -> courseService.getReadableCourse(null, UUID.randomUUID()));
	}

	@Test
	void getReadableCourse_student_throws404() {
		UserPrincipal student = mock(UserPrincipal.class);
		when(student.getRole()).thenReturn(UserRole.STUDENT);

		assertThrows(ResponseStatusException.class, () -> courseService.getReadableCourse(student, UUID.randomUUID()));
	}
}
