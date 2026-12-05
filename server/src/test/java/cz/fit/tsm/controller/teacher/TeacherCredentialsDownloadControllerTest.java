package cz.fit.tsm.controller.teacher;

import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import cz.fit.tsm.faces.teacher.TeacherStudentBean;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.security.CustomUserDetailsService;
import cz.fit.tsm.security.JwtAuthenticationFilter;
import cz.fit.tsm.security.SecurityConfig;
import cz.fit.tsm.security.UserPrincipal;
import cz.fit.tsm.service.JwtService;

/**
 * Verifies the dedicated GET endpoint that streams the session-held
 * credentials CSV. Replaces the unreliable JSF {@code p:fileDownload} inside
 * the AJAX-updated Manage Students fragment (Ruling 2).
 */
@WebMvcTest(TeacherCredentialsDownloadController.class)
// Import the real security rules so the browser chain's /teacher/** -> TEACHER
// authorization is genuinely exercised, not Spring Boot's default chain.
@Import({ SecurityConfig.class, JwtAuthenticationFilter.class })
@TestPropertySource(properties = {
		// Inert values for the placeholders the main application.properties reads
		// from .env; this slice test loads a Spring context but needs no .env, DB,
		// or real JWT. Scoped to this test so the full-context @SpringBootTest keeps
		// using the real configuration.
		"spring.profiles.active=test",
		"spring.datasource.url=jdbc:postgresql://localhost:5432/test",
		"spring.datasource.username=test",
		"spring.datasource.password=test",
		"app.jwt.secret=test-secret-at-least-32-characters-long-xx",
		"app.jwt.expiration-ms=3600000",
		"app.jwt.refresh-expiration-ms=86400000",
		"logging.level.cz.fit.tsm=INFO" })
class TeacherCredentialsDownloadControllerTest {

	@Autowired
	private MockMvc mockMvc;

	@MockitoBean
	private TeacherStudentBean teacherStudentBean;

	// Required only so the application SecurityConfig's JWT filter (api chain)
	// can be instantiated in the slice context; not exercised by these tests,
	// which authenticate via @WithMockUser.
	@MockitoBean
	private JwtService jwtService;

	@MockitoBean
	private CustomUserDetailsService customUserDetailsService;

	@Test
	void streamsCredentialsCsvAsAttachmentWhenPresent() throws Exception {
		// The CSV carries set-password links, never plaintext passwords (PR #18 C3).
		byte[] csv = ("login,set_password_url\naanderson,"
				+ "http://localhost:8080/set-password?token=abc123\n").getBytes(StandardCharsets.UTF_8);
		when(teacherStudentBean.isHasCredentials()).thenReturn(true);
		when(teacherStudentBean.buildCredentialsCsv()).thenReturn(csv);

		mockMvc.perform(get("/teacher/import-credentials").with(user(principal(UserRole.TEACHER))))
				.andExpect(status().isOk())
				.andExpect(content().contentTypeCompatibleWith("text/csv"))
				.andExpect(header().string("Content-Disposition",
						"attachment; filename=\"credentials.csv\""))
				.andExpect(content().bytes(csv));
	}

	@Test
	void returnsNotFoundWhenNoCredentialsHeld() throws Exception {
		when(teacherStudentBean.isHasCredentials()).thenReturn(false);

		mockMvc.perform(get("/teacher/import-credentials").with(user(principal(UserRole.TEACHER))))
				.andExpect(status().isNotFound());
	}

	@Test
	void redirectsToLoginWhenUnauthenticated() throws Exception {
		// The browser chain's authentication entry point redirects anonymous
		// requests to /login, so credentials are never streamed without a session.
		mockMvc.perform(get("/teacher/import-credentials"))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/login"));
	}

	/** Builds a real {@link UserPrincipal} with the given role for the request. */
	private static UserPrincipal principal(UserRole role) {
		User user = new User("Test", "User", "test.user@example.com", "{noop}x", role, "testuser",
				UserStatus.ACTIVE);
		return new UserPrincipal(user);
	}
}
