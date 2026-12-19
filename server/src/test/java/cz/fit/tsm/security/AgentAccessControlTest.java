package cz.fit.tsm.security;

import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import cz.fit.tsm.controller.admin.AdminServerOperationController;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.service.JwtService;
import cz.fit.tsm.service.ServerOperationService;
import cz.fit.tsm.service.SubmissionScanService;

/**
 * F18 Task 8: the {@code AGENT} service-account role can reach only
 * {@code /api/agent/**}; it is specifically denied the broad {@code /api/admin/**}
 * surface. This is the whole point of the narrow role: if the cron's token leaks,
 * it cannot drive the entire admin API — only the three SSH-recovery endpoints.
 *
 * <p>Mirrors {@code TaAccessControlTest}: {@code @WebMvcTest} + the real
 * {@link SecurityConfig} + {@link JwtAuthenticationFilter}, with a real
 * {@link UserPrincipal} supplied per request.
 */
@WebMvcTest(AdminServerOperationController.class)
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
class AgentAccessControlTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ServerOperationService serverOperationService;

    @MockitoBean
    private SubmissionScanService submissionScanService;

    @MockitoBean
    private JwtService jwtService;

    @MockitoBean
    private CustomUserDetailsService customUserDetailsService;

    private static UserPrincipal principal(UserRole role) {
        User user = new User("Test", "User", "test.user@example.com", "{noop}x", role, "testuser",
                UserStatus.ACTIVE);
        return new UserPrincipal(user);
    }

    @Test
    void agentIsForbiddenOnTheBroadAdminApi() throws Exception {
        when(serverOperationService.listAll()).thenReturn(List.of());
        mockMvc.perform(get("/api/admin/operations")
                        .with(user(principal(UserRole.AGENT))))
                .andExpect(status().isForbidden());
    }

    @Test
    void adminStillReachesTheAdminApi() throws Exception {
        when(serverOperationService.listAll()).thenReturn(List.of());
        mockMvc.perform(get("/api/admin/operations")
                        .with(user(principal(UserRole.ADMIN))))
                .andExpect(status().isOk());
    }

    @Test
    void anonymousIsUnauthorizedOnTheAgentApi() throws Exception {
        mockMvc.perform(post("/api/agent/ssh-lockouts"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void agentIsAuthorizedOnTheAgentApi() throws Exception {
        // No agent controller is registered in this slice, so an authorized AGENT
        // request falls through to 404 (not 403): it PASSED authorization, which is
        // what this asserts. A 403 here would mean the matcher wrongly denied AGENT.
        mockMvc.perform(post("/api/agent/ssh-lockouts")
                        .with(user(principal(UserRole.AGENT))))
                .andExpect(status().isNotFound());
    }

    @Test
    void adminIsForbiddenOnTheAgentApi() throws Exception {
        // Agent endpoints are AGENT-only; admins do not use them.
        mockMvc.perform(post("/api/agent/ssh-lockouts")
                        .with(user(principal(UserRole.ADMIN))))
                .andExpect(status().isForbidden());
    }
}
