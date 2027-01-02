package cz.fit.tsm.faces.teacher;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.util.HashMap;
import java.util.Map;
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
import cz.fit.tsm.service.AssistantScopeService;
import cz.fit.tsm.service.CourseArchiveService;
import cz.fit.tsm.service.CourseService;
import cz.fit.tsm.service.FolderProvisioningService;
import cz.fit.tsm.service.SubmissionScanService;
import cz.fit.tsm.service.SubmissionStatusView;
import cz.fit.tsm.security.UserPrincipal;
import jakarta.faces.application.Application;
import jakarta.faces.context.FacesContext;

class TeacherCourseBeanTest {

	private FacesContext mockFacesContext;
	private Application mockApplication;
	/** What JSF keeps for one HTTP request; clear() stands for the next request. */
	private final Map<Object, Object> requestAttributes = new HashMap<>();

	@BeforeEach
	void setUpFacesContext() throws Exception {
		mockFacesContext = mock(FacesContext.class);
		mockApplication = mock(Application.class);
		when(mockFacesContext.getAttributes()).thenReturn(requestAttributes);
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

	private TeacherCourseBean newBean(CourseService courseService, HomeBean homeBean, TeacherNavBean nav,
			AssistantScopeService ass) {
		return new TeacherCourseBean(courseService, homeBean, nav, ass,
				mock(FolderProvisioningService.class), mock(SubmissionScanService.class),
				mock(SubmissionStatusView.class), mock(CourseArchiveService.class));
	}

	private TeacherCourseBean newBean(CourseService courseService, HomeBean homeBean, TeacherNavBean nav,
			AssistantScopeService ass, FolderProvisioningService folderProvisioningService) {
		return new TeacherCourseBean(courseService, homeBean, nav, ass, folderProvisioningService,
				mock(SubmissionScanService.class), mock(SubmissionStatusView.class), mock(CourseArchiveService.class));
	}

	private TeacherCourseBean newBean(CourseService courseService, HomeBean homeBean, TeacherNavBean nav,
			AssistantScopeService ass, FolderProvisioningService folderProvisioningService,
			SubmissionScanService submissionScanService, SubmissionStatusView submissionStatusView) {
		return new TeacherCourseBean(courseService, homeBean, nav, ass, folderProvisioningService,
				submissionScanService, submissionStatusView, mock(CourseArchiveService.class));
	}

	// --- isReadOnly() ---

	@Test
	void isReadOnly_trueForTA() {
		HomeBean homeBean = mock(HomeBean.class);
		UserResponse taUser = new UserResponse(
				UUID.randomUUID(), "TA", "User", "ta@test.com", "ta",
				UserRole.TA, null, null);
		when(homeBean.getCurrentUser()).thenReturn(taUser);

		TeacherCourseBean bean = newBean(mock(CourseService.class), homeBean, mock(TeacherNavBean.class),
				mock(AssistantScopeService.class));

		assertTrue(bean.isReadOnly());
	}

	@Test
	void isReadOnly_falseForTeacher() {
		HomeBean homeBean = mock(HomeBean.class);
		UserResponse teacherUser = new UserResponse(
				UUID.randomUUID(), "Teacher", "User", "t@test.com", "teacher",
				UserRole.TEACHER, null, null);
		when(homeBean.getCurrentUser()).thenReturn(teacherUser);

		TeacherCourseBean bean = newBean(mock(CourseService.class), homeBean, mock(TeacherNavBean.class),
				mock(AssistantScopeService.class));

		assertFalse(bean.isReadOnly());
	}

	// --- selectCourse canRead gate ---

	@Test
	void selectCourse_taRefusesNonReadableCourse() {
		UUID taId = UUID.randomUUID();
		UUID courseY = UUID.randomUUID();

		HomeBean homeBean = mock(HomeBean.class);
		UserPrincipal taPrincipal = mock(UserPrincipal.class);
		when(taPrincipal.getRole()).thenReturn(UserRole.TA);
		when(taPrincipal.getId()).thenReturn(taId);
		when(homeBean.getCurrentPrincipal()).thenReturn(taPrincipal);

		UserResponse taUser = new UserResponse(
				taId, "TA", "User", "ta@test.com", "ta",
				UserRole.TA, null, null);
		when(homeBean.getCurrentUser()).thenReturn(taUser);

		AssistantScopeService scopeService = mock(AssistantScopeService.class);
		when(scopeService.canRead(taPrincipal, courseY)).thenReturn(false);

		CourseService courseService = mock(CourseService.class);

		TeacherCourseBean bean = newBean(courseService, homeBean, mock(TeacherNavBean.class), scopeService);

		boolean result = bean.selectCourse(courseY);

		assertFalse(result);
		assertNull(bean.getSelectedCourse());
	}

	@Test
	void selectCourse_taAllowsReadableCourse() {
		UUID taId = UUID.randomUUID();
		UUID courseX = UUID.randomUUID();

		HomeBean homeBean = mock(HomeBean.class);
		UserPrincipal taPrincipal = mock(UserPrincipal.class);
		when(taPrincipal.getRole()).thenReturn(UserRole.TA);
		when(taPrincipal.getId()).thenReturn(taId);
		when(homeBean.getCurrentPrincipal()).thenReturn(taPrincipal);

		UserResponse taUser = new UserResponse(
				taId, "TA", "User", "ta@test.com", "ta",
				UserRole.TA, null, null);
		when(homeBean.getCurrentUser()).thenReturn(taUser);

		AssistantScopeService scopeService = mock(AssistantScopeService.class);
		when(scopeService.canRead(taPrincipal, courseX)).thenReturn(true);

		CourseResponse mockResponse = new CourseResponse(
				courseX, "X", "desc", "2026/2027",
				CourseStatus.APPROVED, false);
		CourseService courseService = mock(CourseService.class);
		when(courseService.getReadableCourse(taPrincipal, courseX)).thenReturn(mockResponse);

		TeacherCourseBean bean = newBean(courseService, homeBean, mock(TeacherNavBean.class), scopeService);

		boolean result = bean.selectCourse(courseX);

		assertTrue(result);
		assertEquals(courseX, bean.getSelectedCourse().id());
	}

	// --- provisionFolders() ---

	@Test
	void provisionFolders_delegatesToService() {
		UUID teacherId = UUID.randomUUID();
		UUID courseId = UUID.randomUUID();

		HomeBean homeBean = mock(HomeBean.class);
		UserPrincipal principal = mock(UserPrincipal.class);
		when(principal.getRole()).thenReturn(UserRole.TEACHER);
		when(principal.getId()).thenReturn(teacherId);
		when(homeBean.getCurrentPrincipal()).thenReturn(principal);

		UserResponse teacherUser = new UserResponse(
				teacherId, "Teacher", "User", "t@test.com", "teacher",
				UserRole.TEACHER, null, null);
		when(homeBean.getCurrentUser()).thenReturn(teacherUser);

		AssistantScopeService scopeService = mock(AssistantScopeService.class);
		when(scopeService.canRead(principal, courseId)).thenReturn(true);

		CourseResponse managed = new CourseResponse(
				courseId, "PA1", "desc", "2026/2027", CourseStatus.SYNCED, false);
		CourseService courseService = mock(CourseService.class);
		when(courseService.getReadableCourse(principal, courseId)).thenReturn(managed);

		FolderProvisioningService folderProvisioningService = mock(FolderProvisioningService.class);

		TeacherCourseBean bean = newBean(courseService, homeBean, mock(TeacherNavBean.class),
				scopeService, folderProvisioningService);
		bean.selectCourse(courseId);

		bean.provisionFolders();

		verify(folderProvisioningService).requestProvisioning(courseId, teacherId);
	}

	// --- submission status memoization (M1) ---

	@Test
	void getSubmissionStatus_memoizesWithinSelection_rebuildsAfterScan() {
		UUID teacherId = UUID.randomUUID();
		UUID courseId = UUID.randomUUID();

		HomeBean homeBean = mock(HomeBean.class);
		UserPrincipal principal = mock(UserPrincipal.class);
		when(principal.getRole()).thenReturn(UserRole.TEACHER);
		when(principal.getId()).thenReturn(teacherId);
		when(homeBean.getCurrentPrincipal()).thenReturn(principal);

		UserResponse teacherUser = new UserResponse(
				teacherId, "Teacher", "User", "t@test.com", "teacher",
				UserRole.TEACHER, null, null);
		when(homeBean.getCurrentUser()).thenReturn(teacherUser);

		AssistantScopeService scopeService = mock(AssistantScopeService.class);
		when(scopeService.canRead(principal, courseId)).thenReturn(true);

		CourseResponse managed = new CourseResponse(
				courseId, "PA1", "desc", "2026/2027", CourseStatus.SYNCED, false);
		CourseService courseService = mock(CourseService.class);
		when(courseService.getReadableCourse(principal, courseId)).thenReturn(managed);

		SubmissionScanService scanService = mock(SubmissionScanService.class);
		SubmissionStatusView statusView = mock(SubmissionStatusView.class);
		when(statusView.build(courseId)).thenReturn(
				new SubmissionStatusView.CourseStatus(java.util.List.of(), java.util.List.of()));

		TeacherCourseBean bean = newBean(courseService, homeBean, mock(TeacherNavBean.class),
				scopeService, mock(FolderProvisioningService.class), scanService, statusView);
		bean.selectCourse(courseId);

		// Simulate a render reading the status several times.
		bean.getSubmissionStatus();
		bean.getSubmissionStatus();
		bean.getSubmissionStatus();
		verify(statusView, times(1)).build(courseId);

		// A scan invalidates the cache → next read rebuilds once.
		bean.scanSubmissions();
		bean.getSubmissionStatus();
		verify(statusView, times(2)).build(courseId);
	}

	@Test
	void getSubmissionStatus_showsResultsThatArriveAfterAnEarlierPageView() {
		UUID courseId = UUID.randomUUID();

		HomeBean homeBean = mock(HomeBean.class);
		UserPrincipal principal = mock(UserPrincipal.class);
		when(homeBean.getCurrentPrincipal()).thenReturn(principal);

		AssistantScopeService scopeService = mock(AssistantScopeService.class);
		when(scopeService.canRead(principal, courseId)).thenReturn(true);

		CourseService courseService = mock(CourseService.class);
		when(courseService.getReadableCourse(principal, courseId)).thenReturn(new CourseResponse(
				courseId, "PA1", "desc", "2026/2027", CourseStatus.SYNCED, false));

		SubmissionStatusView.CourseStatus beforeScan =
				new SubmissionStatusView.CourseStatus(java.util.List.of(), java.util.List.of());
		SubmissionStatusView.CourseStatus afterScan =
				new SubmissionStatusView.CourseStatus(java.util.List.of(), java.util.List.of());
		SubmissionStatusView statusView = mock(SubmissionStatusView.class);
		when(statusView.build(courseId)).thenReturn(beforeScan, afterScan);

		TeacherCourseBean bean = newBean(courseService, homeBean, mock(TeacherNavBean.class),
				scopeService, mock(FolderProvisioningService.class), mock(SubmissionScanService.class), statusView);
		bean.selectCourse(courseId);
		assertSame(beforeScan, bean.getSubmissionStatus());

		// The client uploads scan results outside this session; the teacher then reloads the page.
		requestAttributes.clear();

		assertSame(afterScan, bean.getSubmissionStatus());
	}
}
