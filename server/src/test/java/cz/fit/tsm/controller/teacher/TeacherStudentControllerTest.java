package cz.fit.tsm.controller.teacher;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.databind.ObjectMapper;

import cz.fit.tsm.dto.ImportOutcome;
import cz.fit.tsm.dto.StudentImportResultResponse;
import cz.fit.tsm.dto.StudentImportRowOutcome;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.security.CustomUserDetailsService;
import cz.fit.tsm.security.JwtAuthenticationFilter;
import cz.fit.tsm.security.SecurityConfig;
import cz.fit.tsm.security.UserPrincipal;
import cz.fit.tsm.service.JwtService;
import cz.fit.tsm.service.StudentAccountDeletionService;
import cz.fit.tsm.service.StudentImportService;
import cz.fit.tsm.service.StudentProvisioningPayload;
import cz.fit.tsm.service.StudentProvisioningService;

/**
* Verifies the REST parallel surface for student CSV import. The endpoint
* enrols every valid row immediately (via enrollNow) and returns the import
	 * result (counts + per-row outcomes), never any credential. Credentials are a
	 * browser/session concern only, delivered as set-password links.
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

private final ObjectMapper objectMapper = new ObjectMapper();

@MockitoBean
private StudentImportService studentImportService;

@MockitoBean
private StudentAccountDeletionService studentAccountDeletionService;

@MockitoBean
private StudentProvisioningService studentProvisioningService;

// Required so the application SecurityConfig's api JWT filter can be
// constructed in the slice context; auth is supplied via @WithMockUser.
@MockitoBean
private JwtService jwtService;

@MockitoBean
private CustomUserDetailsService customUserDetailsService;

@Test
void importReturnsResultForOwner() throws Exception {
UUID courseId = UUID.randomUUID();
UUID provisioningOperationId = UUID.randomUUID();
StudentImportResultResponse response = StudentImportResultResponse.from(List.of(
		new StudentImportRowOutcome(1, ImportOutcome.CREATED, "f1.import.row.created", "aanderson"),
		new StudentImportRowOutcome(2, ImportOutcome.ERROR, "f1.import.row.invalidEmail", null)))
		.withProvisioningOperationId(provisioningOperationId);
when(studentImportService.enrollNow(eq(courseId), any(), any(InputStream.class)))
		.thenReturn(new StudentImportService.ImportExecutionResult(response, List.of()));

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
		.andExpect(jsonPath("$.created").value(1))
		.andExpect(jsonPath("$.errors").value(1))
		.andExpect(jsonPath("$.rows[0].login").value("aanderson"))
		.andExpect(jsonPath("$.provisioningOperationId").value(provisioningOperationId.toString()))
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

@Test
void delete_returnsAcceptedForOwner() throws Exception {
UUID courseId = UUID.randomUUID();
UUID opId = UUID.randomUUID();
ServerOperation op = new ServerOperation(
		ServerOperationType.DELETE_STUDENTS,
		java.util.Map.of("logins", List.of("a", "b")),
		ServerOperationStatus.PENDING, UUID.randomUUID());
setOpId(op, opId);
when(studentAccountDeletionService.requestDeletion(eq(courseId), any(), eq(List.of("a", "b"))))
		.thenReturn(op);

mockMvc.perform(post("/api/teacher/courses/{courseId}/students/delete", courseId)
		.contentType(MediaType.APPLICATION_JSON)
		.content(objectMapper.writeValueAsString(new cz.fit.tsm.dto.DeleteStudentsRequest(List.of("a", "b"))))
		.with(user(principal(UserRole.TEACHER))))
		.andExpect(status().isOk())
		.andExpect(jsonPath("$.operationId").value(opId.toString()))
		.andExpect(jsonPath("$.status").value("PENDING"))
		.andExpect(jsonPath("$.targetCount").value(2));
}

@Test
void delete_requiresTeacherRole() throws Exception {
UUID courseId = UUID.randomUUID();

// A STUDENT principal: the 403 comes from the /api/teacher/** ->
// hasRole("TEACHER") authorization rule.
mockMvc.perform(post("/api/teacher/courses/{courseId}/students/delete", courseId)
		.contentType(MediaType.APPLICATION_JSON)
		.content(objectMapper.writeValueAsString(new cz.fit.tsm.dto.DeleteStudentsRequest(List.of("a"))))
		.with(user(principal(UserRole.STUDENT))))
		.andExpect(status().isForbidden());
}

@Test
void provision_returnsOperationIdPendingAndTargetCountWithoutCredentials() throws Exception {
UUID courseId = UUID.randomUUID();
UUID opId = UUID.randomUUID();
UserPrincipal teacher = principal(UserRole.TEACHER);
ServerOperation op = new ServerOperation(
		ServerOperationType.PROVISION_STUDENTS,
		StudentProvisioningPayload.encode(null, List.of(
				new StudentProvisioningPayload.Target(UUID.randomUUID(), "alice"),
				new StudentProvisioningPayload.Target(UUID.randomUUID(), "bob"))),
		ServerOperationStatus.PENDING, teacher.getId());
setOpId(op, opId);
when(studentProvisioningService.requestRecovery(eq(courseId), eq(teacher.getId())))
		.thenReturn(op);

mockMvc.perform(post("/api/teacher/courses/{courseId}/students/provision", courseId)
		.with(user(teacher)))
		.andExpect(status().isOk())
		.andExpect(jsonPath("$.operationId").value(opId.toString()))
		.andExpect(jsonPath("$.status").value("PENDING"))
		.andExpect(jsonPath("$.targetCount").value(2))
		.andExpect(jsonPath("$.credentials").doesNotExist())
		.andExpect(jsonPath("$.setPasswordUrl").doesNotExist());
verify(studentProvisioningService).requestRecovery(courseId, teacher.getId());
}

@Test
void provision_requiresTeacherRoleIncludingUnauthenticated() throws Exception {
UUID courseId = UUID.randomUUID();

for (UserRole role : List.of(UserRole.STUDENT, UserRole.TA)) {
	mockMvc.perform(post("/api/teacher/courses/{courseId}/students/provision", courseId)
			.with(user(principal(role))))
			.andExpect(status().isForbidden());
}
mockMvc.perform(post("/api/teacher/courses/{courseId}/students/provision", courseId))
		.andExpect(status().isUnauthorized());
verifyNoInteractions(studentProvisioningService);
}

@Test
void provision_wrongTeacherIsNotFound() throws Exception {
UUID courseId = UUID.randomUUID();
UserPrincipal teacher = principal(UserRole.TEACHER);
when(studentProvisioningService.requestRecovery(eq(courseId), eq(teacher.getId())))
		.thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "Course not found"));

mockMvc.perform(post("/api/teacher/courses/{courseId}/students/provision", courseId)
		.with(user(teacher)))
		.andExpect(status().isNotFound());
verify(studentProvisioningService).requestRecovery(courseId, teacher.getId());
}

@Test
void provision_serviceValidationConflictIsPreserved() throws Exception {
UUID courseId = UUID.randomUUID();
UserPrincipal teacher = principal(UserRole.TEACHER);
when(studentProvisioningService.requestRecovery(eq(courseId), eq(teacher.getId())))
		.thenThrow(new ResponseStatusException(HttpStatus.CONFLICT, "No active students to provision"));

mockMvc.perform(post("/api/teacher/courses/{courseId}/students/provision", courseId)
		.with(user(teacher)))
		.andExpect(status().isConflict());
}

/** Builds a real {@link UserPrincipal} with the given role for the request. */
private static UserPrincipal principal(UserRole role) {
User user = new User("Test", "User", "test.user@example.com", "{noop}x", role, "testuser",
		UserStatus.ACTIVE);
setId(user, "id", UUID.randomUUID());
return new UserPrincipal(user);
}

private static void setOpId(ServerOperation op, UUID id) {
setId(op, "id", id);
}

private static void setId(Object target, String fieldName, UUID id) {
try {
	java.lang.reflect.Field f = target.getClass().getDeclaredField(fieldName);
	f.setAccessible(true);
	f.set(target, id);
}
catch (ReflectiveOperationException e) {
	throw new RuntimeException(e);
}
}
}
