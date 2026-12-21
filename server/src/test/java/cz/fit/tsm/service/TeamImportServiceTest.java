package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.dto.StudentImportResultResponse;
import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.Project;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationProject;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.ProjectRepository;
import cz.fit.tsm.repository.ServerOperationProjectRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.TeamMembershipRepository;
import cz.fit.tsm.repository.TeamRepository;
import cz.fit.tsm.repository.UserRepository;
import cz.fit.tsm.service.csv.TeamCsvParser;

/**
 * Tests the upload (enqueue) side of {@link TeamImportService}: a team CSV
 * creates a PENDING IMPORT_TEAMS operation linked to the project and NO
 * Team/TeamMembership rows — the Linux groups are created only on client
 * feedback-success after an admin approves (F7).
 */
class TeamImportServiceTest {

	private static final UUID COURSE_ID = UUID.randomUUID();
	private static final UUID PROJECT_ID = UUID.randomUUID();
	private static final UUID TEACHER_ID = UUID.randomUUID();

	private ProjectRepository projectRepository;
	private CourseRepository courseRepository;
	private ServerOperationRepository operationRepository;
	private ServerOperationProjectRepository operationProjectRepository;
	private TeamRepository teamRepository;
	private TeamMembershipRepository teamMembershipRepository;
	private UserRepository userRepository;
	private StudentTeamQuery studentTeamQuery;
	private TeamImportService service;

	@BeforeEach
	void setUp() {
		studentTeamQuery = Mockito.mock(StudentTeamQuery.class);
		projectRepository = Mockito.mock(ProjectRepository.class);
		courseRepository = Mockito.mock(CourseRepository.class);
		operationRepository = Mockito.mock(ServerOperationRepository.class);
		operationProjectRepository = Mockito.mock(ServerOperationProjectRepository.class);
		teamRepository = Mockito.mock(TeamRepository.class);
		teamMembershipRepository = Mockito.mock(TeamMembershipRepository.class);
		userRepository = Mockito.mock(UserRepository.class);

		when(projectRepository.findById(PROJECT_ID))
				.thenReturn(Optional.of(new Project(COURSE_ID, "Semestral project", "TEAM", java.time.Instant.now())));
		when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID))
				.thenReturn(Optional.of(new Course(TEACHER_ID, "OS", null, "2026", null)));
		when(operationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));

		service = new TeamImportService(projectRepository, courseRepository, new TeamCsvParser(),
				operationRepository, operationProjectRepository, userRepository,
				teamRepository, teamMembershipRepository, studentTeamQuery);
	}

	private static InputStream csv(String content) {
		return new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));
	}

	@Test
	void requestImport_enqueuesPendingOperation_createsNoTeams() {
		String file = """
				team_name,admission_number
				Alpha,A100
				Alpha,A101
				,A102
				""";

		StudentImportResultResponse preview = service.requestImport(PROJECT_ID, TEACHER_ID, csv(file));

		// A PENDING IMPORT_TEAMS op is saved and linked to the project.
		ArgumentCaptor<ServerOperation> op = ArgumentCaptor.forClass(ServerOperation.class);
		verify(operationRepository).save(op.capture());
		assertEquals(ServerOperationType.IMPORT_TEAMS, op.getValue().getType());
		assertEquals(ServerOperationStatus.PENDING, op.getValue().getStatus());
		verify(operationRepository).save(argThat(saved -> saved.getType() == ServerOperationType.IMPORT_TEAMS
				&& saved.getStatus() == ServerOperationStatus.PENDING));
		verify(operationProjectRepository).save(any(ServerOperationProject.class));

		// No Team/TeamMembership rows are created at upload time.
		verifyNoInteractions(teamRepository, teamMembershipRepository, studentTeamQuery);

		// Preview shows the two valid rows as pending and the missing-field row as an error.
		assertEquals(0, preview.created());
		assertEquals(2, preview.pending());
		assertEquals(1, preview.errors());
	}

	@Test
	void requestImport_projectMissingThrows404() {
		when(projectRepository.findById(PROJECT_ID)).thenReturn(Optional.empty());

		String file = """
				team_name,admission_number
				Alpha,A100
				""";

		ResponseStatusException ex = assertThrows404(() -> service.requestImport(PROJECT_ID, TEACHER_ID, csv(file)));
		assertEquals(404, ex.getStatusCode().value());
		verifyNoInteractions(teamRepository, teamMembershipRepository, studentTeamQuery);
	}

	@Test
	void requestImport_notCourseOwnerThrows404() {
		when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID)).thenReturn(Optional.empty());

		String file = """
				team_name,admission_number
				Alpha,A100
				""";

		ResponseStatusException ex = assertThrows404(() -> service.requestImport(PROJECT_ID, TEACHER_ID, csv(file)));
		assertEquals(404, ex.getStatusCode().value());
		verifyNoInteractions(teamRepository, teamMembershipRepository, studentTeamQuery);
	}

	private static ResponseStatusException assertThrows404(Runnable runnable) {
		try {
			runnable.run();
		}
		catch (ResponseStatusException ex) {
			return ex;
		}
		throw new AssertionError("Expected ResponseStatusException");
	}
}
