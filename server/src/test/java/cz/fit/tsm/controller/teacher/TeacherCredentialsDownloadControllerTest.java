package cz.fit.tsm.controller.teacher;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import cz.fit.tsm.faces.teacher.TeacherStudentBean;
import cz.fit.tsm.security.CustomUserDetailsService;
import cz.fit.tsm.service.JwtService;

/**
 * Verifies the dedicated GET endpoint that streams the session-held
 * credentials CSV. Replaces the unreliable JSF {@code p:fileDownload} inside
 * the AJAX-updated Manage Students fragment (Ruling 2).
 */
@WebMvcTest(TeacherCredentialsDownloadController.class)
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
	@WithMockUser(roles = "TEACHER")
	void streamsCredentialsCsvAsAttachmentWhenPresent() throws Exception {
		byte[] csv = "login,password\naanderson,Abc123xyz789\n".getBytes(StandardCharsets.UTF_8);
		when(teacherStudentBean.isHasCredentials()).thenReturn(true);
		when(teacherStudentBean.buildCredentialsCsv()).thenReturn(csv);

		mockMvc.perform(get("/teacher/import-credentials"))
				.andExpect(status().isOk())
				.andExpect(content().contentTypeCompatibleWith("text/csv"))
				.andExpect(header().string("Content-Disposition",
						"attachment; filename=\"credentials.csv\""))
				.andExpect(content().bytes(csv));
	}

	@Test
	@WithMockUser(roles = "TEACHER")
	void returnsNotFoundWhenNoCredentialsHeld() throws Exception {
		when(teacherStudentBean.isHasCredentials()).thenReturn(false);

		mockMvc.perform(get("/teacher/import-credentials"))
				.andExpect(status().isNotFound());
	}
}
