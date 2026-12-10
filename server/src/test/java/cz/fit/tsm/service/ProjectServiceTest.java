package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.dto.CreateProjectRequest;
import cz.fit.tsm.dto.ProjectResponse;
import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.CourseStatus;
import cz.fit.tsm.model.Project;
import cz.fit.tsm.model.ProjectStatus;
import cz.fit.tsm.model.ProjectType;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.ProjectRepository;

class ProjectServiceTest {

	private final UUID teacherId = UUID.randomUUID();
	private final UUID courseId = UUID.randomUUID();

	private ProjectRepository projectRepository;
	private CourseRepository courseRepository;
	private ProjectService service;

	@BeforeEach
	void setUp() {
		projectRepository = mock(ProjectRepository.class);
		courseRepository = mock(CourseRepository.class);
		service = new ProjectService(projectRepository, courseRepository);

		Course course = new Course(teacherId, "Operating Systems", null, "2026/2027", CourseStatus.SYNCED);
		when(courseRepository.findByIdAndTeacherId(courseId, teacherId)).thenReturn(Optional.of(course));
		// save() just hands back whatever it was given
		when(projectRepository.save(any(Project.class))).thenAnswer(inv -> inv.getArgument(0));
	}

	@Test
	void createTrimsNameAndStartsAsPending() {
		CreateProjectRequest request = new CreateProjectRequest("  Shell project  ", "  ", ProjectType.TEAM, null);

		ProjectResponse created = service.createProject(courseId, teacherId, request);

		assertEquals("Shell project", created.name());
		assertNull(created.description());
		assertEquals(ProjectType.TEAM, created.type());
		assertEquals(ProjectStatus.PENDING, created.status());
	}

	@Test
	void createRejectsCourseOfAnotherTeacher() {
		UUID otherTeacher = UUID.randomUUID();
		when(courseRepository.findByIdAndTeacherId(courseId, otherTeacher)).thenReturn(Optional.empty());

		ResponseStatusException ex = assertThrows(ResponseStatusException.class, () -> service.createProject(
				courseId, otherTeacher, new CreateProjectRequest("P1", null, ProjectType.INDIVIDUAL, null)));

		assertEquals(HttpStatus.NOT_FOUND.value(), ex.getStatusCode().value());
		verify(projectRepository, never()).save(any(Project.class));
	}

	@Test
	void createRejectsDuplicateNameInSameCourse() {
		when(projectRepository.existsByCourseIdAndNameIgnoreCase(courseId, "P1")).thenReturn(true);

		ResponseStatusException ex = assertThrows(ResponseStatusException.class, () -> service.createProject(
				courseId, teacherId, new CreateProjectRequest("P1", null, ProjectType.INDIVIDUAL, null)));

		assertEquals(HttpStatus.CONFLICT.value(), ex.getStatusCode().value());
	}

	@Test
	void createRejectsDeadlineInThePast() {
		Instant yesterday = Instant.now().minus(1, ChronoUnit.DAYS);

		ResponseStatusException ex = assertThrows(ResponseStatusException.class, () -> service.createProject(
				courseId, teacherId, new CreateProjectRequest("P1", null, ProjectType.INDIVIDUAL, yesterday)));

		assertEquals(HttpStatus.BAD_REQUEST.value(), ex.getStatusCode().value());
	}

	@Test
	void createRejectsBlankName() {
		ResponseStatusException ex = assertThrows(ResponseStatusException.class, () -> service.createProject(
				courseId, teacherId, new CreateProjectRequest("   ", null, ProjectType.INDIVIDUAL, null)));

		assertEquals(HttpStatus.BAD_REQUEST.value(), ex.getStatusCode().value());
	}

	@Test
	void updateKeepsAnOldDeadlineThatDidNotChange() {
		Instant passed = Instant.now().minus(10, ChronoUnit.DAYS);
		Project existing = new Project(courseId, "P1", null, ProjectType.INDIVIDUAL, passed, ProjectStatus.SYNCED);
		UUID projectId = UUID.randomUUID();
		when(projectRepository.findByIdAndCourseId(projectId, courseId)).thenReturn(Optional.of(existing));

		ProjectResponse updated = service.updateProject(courseId, projectId, teacherId,
				new CreateProjectRequest("P1 renamed", "new text", ProjectType.INDIVIDUAL, passed));

		assertEquals("P1 renamed", updated.name());
		assertEquals(passed, updated.deadline());
	}

	@Test
	void updateMovesRejectedProjectBackToPending() {
		Project existing = new Project(courseId, "P1", null, ProjectType.TEAM, null, ProjectStatus.REJECTED);
		UUID projectId = UUID.randomUUID();
		when(projectRepository.findByIdAndCourseId(projectId, courseId)).thenReturn(Optional.of(existing));

		ProjectResponse updated = service.updateProject(courseId, projectId, teacherId,
				new CreateProjectRequest("P1", null, ProjectType.TEAM, null));

		assertEquals(ProjectStatus.PENDING, updated.status());
	}

	@Test
	void removeRefusesProjectsThatAreAlreadyOnTheServer() {
		Project synced = new Project(courseId, "P1", null, ProjectType.TEAM, null, ProjectStatus.SYNCED);
		UUID projectId = UUID.randomUUID();
		when(projectRepository.findByIdAndCourseId(projectId, courseId)).thenReturn(Optional.of(synced));

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> service.removeProject(courseId, projectId, teacherId));

		assertEquals(HttpStatus.CONFLICT.value(), ex.getStatusCode().value());
		verify(projectRepository, never()).delete(any(Project.class));
	}

	@Test
	void removeDeletesPendingProject() {
		Project pending = new Project(courseId, "P1", null, ProjectType.TEAM, null, ProjectStatus.PENDING);
		UUID projectId = UUID.randomUUID();
		when(projectRepository.findByIdAndCourseId(projectId, courseId)).thenReturn(Optional.of(pending));

		service.removeProject(courseId, projectId, teacherId);

		verify(projectRepository).delete(pending);
	}
}
