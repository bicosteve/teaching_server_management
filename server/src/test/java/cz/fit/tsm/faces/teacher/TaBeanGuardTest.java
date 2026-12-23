package cz.fit.tsm.faces.teacher;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.ResourceBundle;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.web.servlet.MockMvc;

import cz.fit.tsm.controller.teacher.TeacherCredentialsDownloadController;
import cz.fit.tsm.dto.CourseResponse;
import cz.fit.tsm.dto.CreateCourseRequest;
import cz.fit.tsm.dto.UserResponse;
import cz.fit.tsm.faces.common.HomeBean;
import cz.fit.tsm.model.CourseStatus;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.security.CustomUserDetailsService;
import cz.fit.tsm.security.JwtAuthenticationFilter;
import cz.fit.tsm.security.SecurityConfig;
import cz.fit.tsm.security.UserPrincipal;
import cz.fit.tsm.service.CourseService;
import cz.fit.tsm.service.JwtService;
import cz.fit.tsm.service.AssistantScopeService;
import cz.fit.tsm.service.EnrollmentQueryService;
import cz.fit.tsm.service.StudentAccountDeletionService;
import cz.fit.tsm.service.StudentCsvPreviewService;
import cz.fit.tsm.service.StudentImportService;
import cz.fit.tsm.service.StudentProvisioningService;
import cz.fit.tsm.repository.EmailSendLogRepository;
import cz.fit.tsm.service.FolderProvisioningService;
import cz.fit.tsm.service.SubmissionScanService;
import cz.fit.tsm.service.SubmissionStatusView;
import jakarta.faces.application.Application;
import jakarta.faces.context.FacesContext;

/**
 * Verifies the browser-chain security guards added in Task 4:
 * <ul>
 * <li>{@code @PreAuthorize("hasRole('TEACHER')")} on privileged bean actions</li>
 * <li>{@code @PreAuthorize("hasRole('TEACHER')")} on the credentials download endpoint</li>
 * </ul>
 */
class TaBeanGuardTest {

    // — credentials download guard (browser chain + @PreAuthorize) —

    @Nested
    @WebMvcTest(TeacherCredentialsDownloadController.class)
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
    class CredentialsGuardTest {

        @Autowired
        private MockMvc mockMvc;

        @MockitoBean
        private TeacherStudentBean teacherStudentBean;

        @MockitoBean
        private JwtService jwtService;

        @MockitoBean
        private CustomUserDetailsService customUserDetailsService;

        @Test
        void taCredentialsDownload_denied() throws Exception {
            mockMvc.perform(get("/teacher/import-credentials")
                    .with(user(principal(UserRole.TA))))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(redirectedUrl("/forbidden"));
        }

        @Test
        void teacherCredentialsDownload_2xx() throws Exception {
            when(teacherStudentBean.isHasCredentials()).thenReturn(true);
            when(teacherStudentBean.buildCredentialsCsv()).thenReturn("login,url\n".getBytes());

            mockMvc.perform(get("/teacher/import-credentials")
                    .with(user(principal(UserRole.TEACHER))))
                    .andExpect(status().isOk());
        }

        private static UserPrincipal principal(UserRole role) {
            User user = new User("Test", "User", "test.user@example.com", "{noop}x", role, "testuser",
                    UserStatus.ACTIVE);
            return new UserPrincipal(user);
        }
    }

    // — Bean-action guard: @PreAuthorize on privileged methods —

    @Nested
    @SpringJUnitConfig(BeanGuardConfig.class)
    class BeanActionGuardTest {

        @Autowired
        private TeacherCourseBean teacherCourseBean;

        @Autowired
        private CourseService courseService;

        @Autowired
        private HomeBean homeBean;

        @Autowired
        private TeacherStudentBean teacherStudentBean;

        @Autowired
        private StudentProvisioningService studentProvisioningService;

        private FacesContext mockFacesContext;
        private Application mockApplication;

        @BeforeEach
        void setUpFacesContext() throws Exception {
            mockFacesContext = mock(FacesContext.class);
            mockApplication = mock(Application.class);
            when(mockFacesContext.getApplication()).thenReturn(mockApplication);
            ResourceBundle bundle = mock(ResourceBundle.class);
            when(bundle.getString(any())).thenAnswer(inv -> inv.getArgument(0));
            when(mockApplication.getResourceBundle(any(FacesContext.class), any())).thenReturn(bundle);
            java.lang.reflect.Method setCurrentInstance = FacesContext.class.getDeclaredMethod("setCurrentInstance", FacesContext.class);
            setCurrentInstance.setAccessible(true);
            setCurrentInstance.invoke(null, mockFacesContext);
            reset(courseService, studentProvisioningService);
        }

        // — saveManagedCourse —

        @Test
        @WithMockUser(roles = "TA")
        void taSaveCourse_denied() throws Exception {
            seedCurrentUser();
            seedSelectedCourse();

            try {
                teacherCourseBean.saveManagedCourse();
                throw new AssertionError("Expected AccessDeniedException for TA");
            }
            catch (AccessDeniedException e) {
                // expected — TA is not allowed to mutate
            }
        }

        @Test
        @WithMockUser(roles = "TEACHER")
        void teacherSaveCourse_allowed() throws Exception {
            seedCurrentUser();
            seedSelectedCourse();
            CourseResponse updated = new CourseResponse(UUID.randomUUID(), "Updated", "desc", "2025/2026", null, false);
            when(courseService.updateCourse(any(UUID.class), any(UUID.class), any(CreateCourseRequest.class)))
                    .thenReturn(updated);

            // Verify the bean's preconditions are met before calling
            if (teacherCourseBean.getSelectedCourse() == null) {
                throw new AssertionError("selectedCourse is null after seeding");
            }

            teacherCourseBean.saveManagedCourse();

            verify(courseService).updateCourse(any(UUID.class), any(UUID.class), any(CreateCourseRequest.class));
        }


        @Test
        @WithMockUser(roles = "TA")
        void taRequestProvisioning_denied() throws Exception {
            seedCurrentUser();
            seedSelectedCourse();

            try {
                teacherStudentBean.requestProvisioning();
                throw new AssertionError("Expected AccessDeniedException for TA");
            }
            catch (AccessDeniedException e) {
                // expected — TA is not allowed to mutate
            }
            verifyNoInteractions(studentProvisioningService);
        }

        @Test
        @WithMockUser(roles = "STUDENT")
        void studentRequestProvisioning_denied() throws Exception {
            seedCurrentUser();
            seedSelectedCourse();

            try {
                teacherStudentBean.requestProvisioning();
                throw new AssertionError("Expected AccessDeniedException for STUDENT");
            }
            catch (AccessDeniedException e) {
                // expected — only teachers may request provisioning recovery
            }
            verifyNoInteractions(studentProvisioningService);
        }

        @Test
        @WithMockUser(roles = "TEACHER")
        void teacherRequestProvisioning_allowed() throws Exception {
            seedCurrentUser();
            seedSelectedCourse();

            teacherStudentBean.requestProvisioning();

            verify(studentProvisioningService).requestRecovery(TEST_COURSE_ID, TEST_USER_ID);
        }

        // — helpers —

        private static final UUID TEST_USER_ID = UUID.randomUUID();
        private static final UUID TEST_COURSE_ID = UUID.randomUUID();

        private void seedCurrentUser() {
            UserResponse user = new UserResponse(TEST_USER_ID, "Test", "User", "test@test.com", "testuser",
                    UserRole.TEACHER, UserStatus.ACTIVE, Instant.now());
            when(homeBean.getCurrentUser()).thenReturn(user);
        }

        private void seedSelectedCourse() throws Exception {
            CourseResponse course = new CourseResponse(TEST_COURSE_ID, "Test", "desc", "2025/2026", CourseStatus.APPROVED, false);
            java.lang.reflect.Field field = TeacherCourseBean.class.getDeclaredField("selectedCourse");
            field.setAccessible(true);
            // Unwrap the Spring AOP proxy to set the field on the target
            Object target = unwrapProxy(teacherCourseBean);
            field.set(target, course);
        }

        private Object unwrapProxy(Object bean) throws Exception {
            if (bean instanceof org.springframework.aop.framework.Advised advised) {
                return advised.getTargetSource().getTarget();
            }
            return bean;
        }
    }
}

// @TestConfiguration (not @Configuration): a top-level @Configuration in the test
// tree is picked up by the full @SpringBootTest component scan, where its mock
// HomeBean collides with the real one. @SpringJUnitConfig above still loads it.
@TestConfiguration
@EnableMethodSecurity
class BeanGuardConfig {

    @Bean
    CourseService courseService() {
        return mock(CourseService.class);
    }

    @Bean
    HomeBean homeBean() {
        return mock(HomeBean.class);
    }

    @Bean
    TeacherNavBean nav() {
        return mock(TeacherNavBean.class);
    }


 @Bean
 AssistantScopeService assistantScopeService() {
 return mock(AssistantScopeService.class);
 }

    @Bean
    FolderProvisioningService folderProvisioningService() {
        return mock(FolderProvisioningService.class);
    }

        @Bean
        SubmissionScanService submissionScanService() {
            return mock(SubmissionScanService.class);
        }

        @Bean
        SubmissionStatusView submissionStatusView() {
            return mock(SubmissionStatusView.class);
        }

    @Bean
    TeacherCourseBean teacherCourseBean(CourseService cs, HomeBean hb, TeacherNavBean n, AssistantScopeService ass,
            FolderProvisioningService fps, SubmissionScanService sss, SubmissionStatusView ssv) {
        return new TeacherCourseBean(cs, hb, n, ass, fps, sss, ssv, org.mockito.Mockito.mock(cz.fit.tsm.service.CourseArchiveService.class));
    }

    @Bean
    StudentProvisioningService studentProvisioningService() {
        return mock(StudentProvisioningService.class);
    }

    @Bean
    TeacherStudentBean teacherStudentBean(HomeBean hb, TeacherCourseBean cb,
            StudentProvisioningService sps) {
        return new TeacherStudentBean(mock(StudentImportService.class),
                mock(EnrollmentQueryService.class), hb, cb,
                mock(StudentAccountDeletionService.class), mock(StudentCsvPreviewService.class),
                mock(EmailSendLogRepository.class), sps);
    }
}
