package cz.fit.tsm.controller.agent;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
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
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.dto.ServerOperationResponse;
import cz.fit.tsm.dto.SshRecoveryView;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.security.CustomUserDetailsService;
import cz.fit.tsm.security.JwtAuthenticationFilter;
import cz.fit.tsm.security.SecurityConfig;
import cz.fit.tsm.security.UserPrincipal;
import cz.fit.tsm.service.JwtService;
import cz.fit.tsm.service.ServerOperationService;
import cz.fit.tsm.service.SshRecoveryService;

/**
 * F18 Task 9: the three AGENT-only endpoints the root cron drives — report a
 * lockout, list pending recoveries, post unlock feedback. Report delegates to
 * {@link SshRecoveryService}; suppression is a benign 200; an invalid login is a
 * 400 (propagated). List returns PII-free {@code {id, login}}. Feedback delegates
 * to {@link ServerOperationService#reportExecutionFeedback}.
 */
@WebMvcTest(AgentSshRecoveryController.class)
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
class AgentSshRecoveryControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private SshRecoveryService sshRecoveryService;

    @MockitoBean
    private ServerOperationService serverOperationService;

    @MockitoBean
    private JwtService jwtService;

    @MockitoBean
    private CustomUserDetailsService customUserDetailsService;

    private static UserPrincipal agent() {
        User user = new User("System", "(SSH recovery)", "svc@tsm.local", "{noop}x",
                UserRole.AGENT, "svc-ssh-recovery", UserStatus.ACTIVE);
        return new UserPrincipal(user);
    }

    @Test
    void reportLockoutCreatedReturns200AndDelegates() throws Exception {
        when(sshRecoveryService.reportLockout("xnovak01"))
                .thenReturn(SshRecoveryService.ReportResult.CREATED);

        mockMvc.perform(post("/api/agent/ssh-lockouts")
                        .with(user(agent()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"xnovak01\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CREATED"));

        verify(sshRecoveryService).reportLockout("xnovak01");
    }

    @Test
    void reportLockoutSuppressedIsBenign200() throws Exception {
        when(sshRecoveryService.reportLockout("xnovak01"))
                .thenReturn(SshRecoveryService.ReportResult.SUPPRESSED_COOLDOWN);

        mockMvc.perform(post("/api/agent/ssh-lockouts")
                        .with(user(agent()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"xnovak01\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUPPRESSED_COOLDOWN"));
    }

    @Test
    void reportLockoutInvalidLoginPropagates400() throws Exception {
        when(sshRecoveryService.reportLockout(any()))
                .thenThrow(new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid login"));

        mockMvc.perform(post("/api/agent/ssh-lockouts")
                        .with(user(agent()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"login\":\"a;rm\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void listRecoveriesReturnsPiiFreeIdAndLogin() throws Exception {
        UUID opId = UUID.randomUUID();
        when(sshRecoveryService.listPendingRecoveries())
                .thenReturn(List.of(new SshRecoveryView(opId, "xnovak01")));

        mockMvc.perform(get("/api/agent/recoveries").with(user(agent())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(opId.toString()))
                .andExpect(jsonPath("$[0].login").value("xnovak01"));
    }

    @Test
    void feedbackDelegatesToReportExecutionFeedback() throws Exception {
        UUID opId = UUID.randomUUID();
        when(serverOperationService.reportExecutionFeedback(eq(opId), eq(true), eq("unlocked"), any()))
                .thenReturn(null);

        mockMvc.perform(post("/api/agent/recoveries/" + opId + "/feedback")
                        .with(user(agent()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"success\":true,\"executionResult\":\"unlocked\"}"))
                .andExpect(status().isOk());

        verify(serverOperationService).reportExecutionFeedback(eq(opId), eq(true), eq("unlocked"), any());
    }
}
