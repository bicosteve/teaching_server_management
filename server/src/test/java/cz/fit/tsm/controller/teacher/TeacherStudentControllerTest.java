package cz.fit.tsm.controller.teacher;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import cz.fit.tsm.dto.ImportOutcome;
import cz.fit.tsm.dto.StudentImportResultResponse;
import cz.fit.tsm.dto.StudentImportRowOutcome;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.security.CustomUserDetailsService;
import cz.fit.tsm.security.JwtAuthenticationFilter;
import cz.fit.tsm.security.SecurityConfig;
import cz.fit.tsm.security.UserPrincipal;
import cz.fit.tsm.service.JwtService;
import cz.fit.tsm.service.StudentImportService;

/**
 * Verifies the REST parallel surface for student CSV import. The endpoint
 * enqueues an approval request and returns the import <em>preview</em> (counts +
 * per-row outcomes) and never any credential — those are a browser/session
 * concern only, delivered as set-password links after approval.
 */
@WebMvcTest(TeacherStudentController.class)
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
class TeacherStudentControllerTest {

	@Autowired
	private MockMvc mockMvc;

	@MockitoBean
	private StudentImportService studentImportService;

	// Required so the application SecurityConfig's api JWT filter can be
	// constructed in the slice context; auth is supplied via @WithMockUser.
	@MockitoBean
	private JwtService jwtService;

	@MockitoBean
	private CustomUserDetailsService customUserDetailsService;

	@Test
	void importReturnsResultForOwner() throws Exception {
		UUID courseId = UUID.randomUUID();
		StudentImportResultResponse response = StudentImportResultResponse.from(List.of(
				new StudentImportRowOutcome(1, ImportOutcome.PENDING, "f1.import.row.pending", "aanderson"),
				new StudentImportRowOutcome(2, ImportOutcome.ERROR, "f1.import.row.invalidEmail", null)));
		when(studentImportService.requestImport(eq(courseId), any(), any(InputStream.class)))
				.thenReturn(response);

		MockMultipartFile file = new MockMultipartFile("file", "students.csv", "text/csv",
				("first_name,last_name,admission_number,school_email,since_when\n"
						+ "Alice,Anderson,A100,alice@example.com,2024\n")
						.getBytes(StandardCharsets.UTF_8));

		// A real UserPrincipal so @AuthenticationPrincipal binds (role from the
		// user). The imported SecurityConfig api chain disables CSRF (as in
		// production, verified live), so no CSRF token is required.
		mockMvc.perform(multipart("/api/teacher/courses/{courseId}/students/import", courseId).file(file)
				.with(user(principal(UserRole.TEACHER))))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.pending").value(1))
				.andExpect(jsonPath("$.errors").value(1))
				.andExpect(jsonPath("$.rows[0].login").value("aanderson"))
				// credentials must never appear in the REST response
				.andExpect(jsonPath("$.credentials").doesNotExist())
				.andExpect(jsonPath("$.rows[0].password").doesNotExist());
	}

	@Test
	void importRequiresTeacherRole() throws Exception {
		UUID courseId = UUID.randomUUID();
		MockMultipartFile file = new MockMultipartFile("file", "students.csv", "text/csv",
				"first_name,last_name,admission_number,school_email,since_when\n"
						.getBytes(StandardCharsets.UTF_8));

		// A STUDENT principal: the 403 comes from the /api/teacher/** ->
		// hasRole("TEACHER") authorization rule.
		mockMvc.perform(multipart("/api/teacher/courses/{courseId}/students/import", courseId).file(file)
				.with(user(principal(UserRole.STUDENT))))
				.andExpect(status().isForbidden());
	}

	/** Builds a real {@link UserPrincipal} with the given role for the request. */
	private static UserPrincipal principal(UserRole role) {
		User user = new User("Test", "User", "test.user@example.com", "{noop}x", role, "testuser",
				UserStatus.ACTIVE);
		return new UserPrincipal(user);
	}
}
