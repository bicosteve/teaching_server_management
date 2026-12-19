package cz.fit.tsm.faces.teacher;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ResourceBundle;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import cz.fit.tsm.dto.CourseResponse;
import cz.fit.tsm.dto.UserResponse;
import cz.fit.tsm.faces.common.HomeBean;
import cz.fit.tsm.model.CourseStatus;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.repository.FirewallRulesRepository;
import cz.fit.tsm.repository.ProjectRepository;
import cz.fit.tsm.repository.TeamRepository;
import cz.fit.tsm.service.FirewallRuleService;
import cz.fit.tsm.service.ProjectService;
import cz.fit.tsm.service.StudentTeamQuery;
import cz.fit.tsm.service.TeamImportService;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import jakarta.faces.application.Application;
import jakarta.faces.context.FacesContext;

class TeacherProjectBeanTest {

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
    }

    @AfterEach
    void tearDownFacesContext() throws Exception {
        java.lang.reflect.Method setCurrentInstance = FacesContext.class.getDeclaredMethod("setCurrentInstance", FacesContext.class);
        setCurrentInstance.setAccessible(true);
        setCurrentInstance.invoke(null, (FacesContext) null);
    }

    private final UUID courseId = UUID.randomUUID();
    private final UUID teacherId = UUID.randomUUID();

    private ProjectService projectService;
    private FirewallRuleService firewallRuleService;
    private TeamRepository teamRepository;
    private FirewallRulesRepository firewallRulesRepository;
    private TeacherProjectBean newBean(HomeBean homeBean, TeacherCourseBean courseBean) {
        projectService = mock(ProjectService.class);
        firewallRuleService = mock(FirewallRuleService.class);
        teamRepository = mock(TeamRepository.class);
        firewallRulesRepository = mock(FirewallRulesRepository.class);
        return new TeacherProjectBean(projectService, mock(TeamImportService.class),
                mock(ProjectRepository.class), homeBean, courseBean,
                firewallRuleService, teamRepository, firewallRulesRepository,
				mock(StudentTeamQuery.class));
    }

    private HomeBean teacherHome() {
        HomeBean homeBean = mock(HomeBean.class);
        UserResponse teacher = new UserResponse(teacherId, "Teacher", "User", "t@test.com", "teacher",
                UserRole.TEACHER, null, null);
        when(homeBean.getCurrentUser()).thenReturn(teacher);
        return homeBean;
    }

    private TeacherCourseBean selectedCourse() {
        TeacherCourseBean courseBean = mock(TeacherCourseBean.class);
        CourseResponse course = new CourseResponse(courseId, "X", "desc", "2026/2027", CourseStatus.APPROVED, false);
        when(courseBean.getSelectedCourse()).thenReturn(course);
        return courseBean;
    }

    @Test
    void createProject_missingDeadline_showsErrorAndDoesNotCallService() {
        TeacherProjectBean bean = newBean(teacherHome(), selectedCourse());
        bean.setNewProjectName("P1");
        bean.setNewProjectDeadline(null);

        bean.createProject();

        verify(projectService, never()).createTeamProject(any(), any(), any(), any());
    }

    @Test
    void createProject_withNameAndDeadline_delegatesAndClearsForm() {
        TeacherProjectBean bean = newBean(teacherHome(), selectedCourse());
        bean.setNewProjectName("P1");
        bean.setNewProjectDeadline(LocalDateTime.of(2026, 12, 31, 23, 59));

        bean.createProject();

        verify(projectService).createTeamProject(eq(courseId), eq(teacherId), eq("P1"), any(Instant.class));
        assertNull(bean.getNewProjectName());
        assertNull(bean.getNewProjectDeadline());
    }
    @Test
    void saveFirewallRules_delegatesToService() {
        TeacherProjectBean bean = newBean(teacherHome(), selectedCourse());
        UUID teamId = UUID.randomUUID();
        bean.editFirewallRules(new TeacherProjectBean.TeamRow(teamId, "Alpha", "set", "WRITTEN"));
        bean.setFirewallIptables("-A INPUT -j DROP");
        bean.setFirewallHostsAllow("sshd : ALL");

        bean.saveFirewallRules();

        verify(firewallRuleService).submit(eq(teamId), eq(teacherId), eq("-A INPUT -j DROP"), eq("sshd : ALL"));
    }

    @Test
    void saveFirewallRules_serviceRejects_surfacesErrorNoThrow() {
        TeacherProjectBean bean = newBean(teacherHome(), selectedCourse());
        UUID teamId = UUID.randomUUID();
        bean.editFirewallRules(new TeacherProjectBean.TeamRow(teamId, "Alpha", "none", "PENDING"));
        bean.setFirewallIptables("bad");
        doThrow(new ResponseStatusException(HttpStatus.BAD_REQUEST, "teacher.firewall.invalid.iptablesLine"))
                .when(firewallRuleService).submit(any(), any(), any(), any());

        // Must not throw — the error is surfaced via Messages.
        bean.saveFirewallRules();

        verify(firewallRuleService).submit(eq(teamId), eq(teacherId), eq("bad"), any());
    }
}
