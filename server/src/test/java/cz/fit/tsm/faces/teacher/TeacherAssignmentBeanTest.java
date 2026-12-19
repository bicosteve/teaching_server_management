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
import cz.fit.tsm.repository.AssignmentRepository;
import cz.fit.tsm.service.AssignmentService;
import jakarta.faces.application.Application;
import jakarta.faces.context.FacesContext;

class TeacherAssignmentBeanTest {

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

    private AssignmentService assignmentService;

    private TeacherAssignmentBean newBean(HomeBean homeBean, TeacherCourseBean courseBean) {
        assignmentService = mock(AssignmentService.class);
        return new TeacherAssignmentBean(assignmentService, mock(AssignmentRepository.class), homeBean, courseBean);
    }

    private HomeBean homeWithRole(UserRole role) {
        HomeBean homeBean = mock(HomeBean.class);
        UserResponse user = new UserResponse(teacherId, "First", "Last", "u@test.com", "user",
                role, null, null);
        when(homeBean.getCurrentUser()).thenReturn(user);
        return homeBean;
    }

    private TeacherCourseBean selectedCourse() {
        TeacherCourseBean courseBean = mock(TeacherCourseBean.class);
        CourseResponse course = new CourseResponse(courseId, "X", "desc", "2026/2027", CourseStatus.APPROVED, false);
        when(courseBean.getSelectedCourse()).thenReturn(course);
        return courseBean;
    }

    @Test
    void createAssignment_missingDeadline_doesNotCallService() {
        TeacherAssignmentBean bean = newBean(homeWithRole(UserRole.TEACHER), selectedCourse());
        bean.setNewAssignmentName("Lab 1");
        bean.setNewAssignmentDescription("desc");
        bean.setNewAssignmentDeadline(null);

        bean.createAssignment();

        verify(assignmentService, never()).createAssignment(any(), any(), any(), any(), any());
    }

    @Test
    void createAssignment_missingName_doesNotCallService() {
        TeacherAssignmentBean bean = newBean(homeWithRole(UserRole.TEACHER), selectedCourse());
        bean.setNewAssignmentName("  ");
        bean.setNewAssignmentDeadline(LocalDateTime.of(2026, 12, 31, 23, 59));

        bean.createAssignment();

        verify(assignmentService, never()).createAssignment(any(), any(), any(), any(), any());
    }

    @Test
    void createAssignment_valid_delegatesAndClears() {
        TeacherAssignmentBean bean = newBean(homeWithRole(UserRole.TEACHER), selectedCourse());
        bean.setNewAssignmentName("Lab 1");
        bean.setNewAssignmentDescription("desc");
        bean.setNewAssignmentDeadline(LocalDateTime.of(2026, 12, 31, 23, 59));

        bean.createAssignment();

        verify(assignmentService).createAssignment(eq(courseId), eq(teacherId), eq("Lab 1"), eq("desc"),
                any(Instant.class));
        assertNull(bean.getNewAssignmentName());
        assertNull(bean.getNewAssignmentDeadline());
    }

    @Test
    void isReadOnly_trueForTa() {
        TeacherAssignmentBean bean = newBean(homeWithRole(UserRole.TA), selectedCourse());

        assertTrue(bean.isReadOnly());
    }
}
