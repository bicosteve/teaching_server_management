package cz.fit.tsm.controller.teacher;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.never;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import cz.fit.tsm.dto.ImportOutcome;
import cz.fit.tsm.dto.StudentImportResultResponse;
import cz.fit.tsm.dto.StudentImportRowOutcome;
import cz.fit.tsm.model.Project;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.security.CustomUserDetailsService;
import cz.fit.tsm.security.JwtAuthenticationFilter;
import cz.fit.tsm.security.SecurityConfig;
import cz.fit.tsm.security.UserPrincipal;
import cz.fit.tsm.service.JwtService;
import cz.fit.tsm.service.ProjectService;
import cz.fit.tsm.service.TeamImportService;

/**
 * Verifies the REST parallel surface for team CSV import (F7). The endpoint
 * enqueues an approval request and returns the import <em>preview</em> (counts +
 * per-row outcomes), mirroring {@link TeacherStudentControllerTest}.
 */
@WebMvcTest(TeacherProjectController.class)
// Import the real security rules so authorization (/api/teacher/** -> TEACHER)
// and CSRF-disabled api chain are exercised, not Spring Boot's default chain.
@Import({ SecurityConfig.class, JwtAuthenticationFilter.class })
@TestPropertySource(properties = {
		"spring.profiles.active=test",
		"spring.datasource.url=jdbc:postgresql://localhost:5432/test",
		"spring.datasource.username=test",
		"spring.datasource.password=test",
		"app.jwt.secret=test-secret-at-least-32-characters-long-xx",
		"app.jwt.expiration-ms=3600000",
		"app.jwt.refresh-expiration-ms=86400000",
		"logging.level.cz.fit.tsm=INFO" })
class TeacherProjectControllerTest {

	@Autowired
	private MockMvc mockMvc;

	@MockitoBean
	private TeamImportService teamImportService;

	@MockitoBean
	private ProjectService projectService;

	// Required so the application SecurityConfig's api JWT filter can be
	// constructed in the slice context; auth is supplied via @WithMockUser.
	@MockitoBean
	private JwtService jwtService;

	@MockitoBean
	private CustomUserDetailsService customUserDetailsService;

	@Test
	void importTeams_delegatesToService_returnsResult() throws Exception {
		UUID projectId = UUID.randomUUID();
		StudentImportResultResponse response = StudentImportResultResponse.from(List.of(
				new StudentImportRowOutcome(1, ImportOutcome.PENDING, "f7.teamImport.row.pending", "A100"),
				new StudentImportRowOutcome(2, ImportOutcome.ERROR, "f7.teamImport.row.missingField", null)));
		when(teamImportService.requestImport(eq(projectId), any(), any(InputStream.class)))
				.thenReturn(response);

		MockMultipartFile file = new MockMultipartFile("file", "teams.csv", "text/csv",
				("team_name,admission_number\n"
						+ "Alpha,A100\n")
						.getBytes(StandardCharsets.UTF_8));

		// A real UserPrincipal so @AuthenticationPrincipal binds (role from the
		// user). The imported SecurityConfig api chain disables CSRF (as in
		// production, verified live), so no CSRF token is required.
		mockMvc.perform(multipart("/api/teacher/projects/{projectId}/teams/import", projectId).file(file)
				.with(user(principal(UserRole.TEACHER))))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.pending").value(1))
				.andExpect(jsonPath("$.errors").value(1))
				.andExpect(jsonPath("$.rows[0].login").value("A100"));

		verify(teamImportService).requestImport(eq(projectId), any(), any(InputStream.class));
	}

	@Test
	void importTeams_requiresTeacherRole() throws Exception {
		UUID projectId = UUID.randomUUID();
		MockMultipartFile file = new MockMultipartFile("file", "teams.csv", "text/csv",
				"team_name,admission_number\n"
						.getBytes(StandardCharsets.UTF_8));

		// A STUDENT principal: the 403 comes from the /api/teacher/** ->
		// hasRole("TEACHER") authorization rule.
		mockMvc.perform(multipart("/api/teacher/projects/{projectId}/teams/import", projectId).file(file)
				.with(user(principal(UserRole.STUDENT))))
				.andExpect(status().isForbidden());
	}

	@Test
	void createProject_withDeadline_delegatesAndReturns() throws Exception {
		UUID courseId = UUID.randomUUID();
		Instant deadline = Instant.parse("2026-12-31T23:59:00Z");
		Project project = new Project(courseId, "P1", "TEAM", deadline);
		when(projectService.createTeamProject(eq(courseId), any(), eq("P1"), any(Instant.class)))
				.thenReturn(project);

		mockMvc.perform(post("/api/teacher/courses/{courseId}/projects", courseId)
				.with(user(principal(UserRole.TEACHER)))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"P1\",\"deadline\":\"2026-12-31T23:59:00Z\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.name").value("P1"));

		verify(projectService).createTeamProject(eq(courseId), any(), eq("P1"), any(Instant.class));
	}

	@Test
	void createProject_missingDeadline_returns400() throws Exception {
		UUID courseId = UUID.randomUUID();

		mockMvc.perform(post("/api/teacher/courses/{courseId}/projects", courseId)
				.with(user(principal(UserRole.TEACHER)))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"P1\"}"))
				.andExpect(status().isBadRequest());

		verify(projectService, never()).createTeamProject(any(), any(), any(), any());
	}

	/** Builds a real {@link UserPrincipal} with the given role for the request. */
	private static UserPrincipal principal(UserRole role) {
		User user = new User("Test", "User", "test.user@example.com", "{noop}x", role, "testuser",
				UserStatus.ACTIVE);
		return new UserPrincipal(user);
	}
}
