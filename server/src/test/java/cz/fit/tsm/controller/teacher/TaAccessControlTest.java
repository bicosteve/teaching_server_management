package cz.fit.tsm.controller.teacher;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import cz.fit.tsm.dto.CourseResponse;
import cz.fit.tsm.dto.CreateCourseRequest;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.security.CustomUserDetailsService;
import cz.fit.tsm.security.JwtAuthenticationFilter;
import cz.fit.tsm.security.SecurityConfig;
import cz.fit.tsm.security.UserPrincipal;
import cz.fit.tsm.service.AssistantScopeService;
import cz.fit.tsm.service.CourseService;
import cz.fit.tsm.service.JwtService;

@WebMvcTest(TeacherCourseController.class)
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
class TaAccessControlTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private CourseService courseService;

    @MockitoBean
    private JwtService jwtService;

    @MockitoBean
    private CustomUserDetailsService customUserDetailsService;

    @MockitoBean
    private AssistantScopeService assistantScopeService;

    @Test
    void teacherCanPost_2xx() throws Exception {
        CourseResponse dto = new CourseResponse(UUID.randomUUID(), "Test Course", "desc", "2025/2026", null, false);
        when(courseService.requestCourse(any(UUID.class), any(CreateCourseRequest.class))).thenReturn(dto);

        mockMvc.perform(post("/api/teacher/courses")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Test Course\",\"academicYear\":\"2025/2026\"}")
                .with(user(principal(UserRole.TEACHER))))
                .andExpect(status().isCreated());
    }

    @Test
    void studentPost_403() throws Exception {
        mockMvc.perform(post("/api/teacher/courses")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Test\",\"academicYear\":\"2025/2026\"}")
                .with(user(principal(UserRole.STUDENT))))
                .andExpect(status().isForbidden());
    }

    @Test
    void taGet_200_returnsAssignedCourses() throws Exception {
        UUID courseId = UUID.randomUUID();
        CourseResponse assignedCourse = new CourseResponse(courseId, "TA Course", "desc", "2025/2026", null, false);
        when(courseService.listReadableCourses(any(UserPrincipal.class))).thenReturn(List.of(assignedCourse));

        mockMvc.perform(get("/api/teacher/courses")
                .with(user(principal(UserRole.TA))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray())
                .andExpect(jsonPath("$", org.hamcrest.Matchers.hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(courseId.toString()));
    }

    @Test
    void taPost_403() throws Exception {
        mockMvc.perform(post("/api/teacher/courses")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Test\",\"academicYear\":\"2025/2026\"}")
                .with(user(principal(UserRole.TA))))
                .andExpect(status().isForbidden());
    }

    /** Builds a real {@link UserPrincipal} with the given role for the request. */
    private static UserPrincipal principal(UserRole role) {
        User user = new User("Test", "User", "test.user@example.com", "{noop}x", role, "testuser",
                UserStatus.ACTIVE);
        return new UserPrincipal(user);
    }
}
