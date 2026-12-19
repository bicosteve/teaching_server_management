package cz.fit.tsm.faces.teacher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.ResourceBundle;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.dto.CourseResponse;
import cz.fit.tsm.dto.UserResponse;
import cz.fit.tsm.faces.common.HomeBean;
import cz.fit.tsm.model.CourseStatus;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.security.UserPrincipal;
import cz.fit.tsm.service.AssistantScopeService;
import cz.fit.tsm.service.CourseArchiveService;
import cz.fit.tsm.service.CourseArchiveService.ArchiveRequestResult;
import cz.fit.tsm.service.CourseService;
import cz.fit.tsm.service.FolderProvisioningService;
import cz.fit.tsm.service.SubmissionScanService;
import cz.fit.tsm.service.SubmissionStatusView;
import jakarta.faces.application.Application;
import jakarta.faces.context.FacesContext;

/**
 * F12 Task 8: teacher archive/unarchive bean actions and the archived-courses
 * listing. Mirrors the FacesContext bootstrapping in {@link TeacherCourseBeanTest}.
 */
class TeacherCourseArchiveBeanTest {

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
		java.lang.reflect.Method setCurrentInstance =
				FacesContext.class.getDeclaredMethod("setCurrentInstance", FacesContext.class);
		setCurrentInstance.setAccessible(true);
		setCurrentInstance.invoke(null, mockFacesContext);
	}

	@AfterEach
	void tearDownFacesContext() throws Exception {
		java.lang.reflect.Method setCurrentInstance =
				FacesContext.class.getDeclaredMethod("setCurrentInstance", FacesContext.class);
		setCurrentInstance.setAccessible(true);
		setCurrentInstance.invoke(null, (FacesContext) null);
	}

	private TeacherCourseBean newBean(CourseService courseService, HomeBean homeBean, TeacherNavBean nav,
			AssistantScopeService ass, CourseArchiveService archiveService) {
		return new TeacherCourseBean(courseService, homeBean, nav, ass,
				mock(FolderProvisioningService.class), mock(SubmissionScanService.class),
				mock(SubmissionStatusView.class), archiveService);
	}

	private void selectTeacherCourse(TeacherCourseBean bean, HomeBean homeBean, AssistantScopeService scope,
			CourseService courseService, UUID teacherId, UUID courseId) {
		UserPrincipal principal = mock(UserPrincipal.class);
		when(principal.getRole()).thenReturn(UserRole.TEACHER);
		when(principal.getId()).thenReturn(teacherId);
		when(homeBean.getCurrentPrincipal()).thenReturn(principal);
		UserResponse teacherUser = new UserResponse(
				teacherId, "Teacher", "User", "t@test.com", "teacher", UserRole.TEACHER, null, null);
		when(homeBean.getCurrentUser()).thenReturn(teacherUser);
		when(scope.canRead(principal, courseId)).thenReturn(true);
		CourseResponse managed = new CourseResponse(
				courseId, "PA1", "desc", "2026/2027", CourseStatus.SYNCED, false);
		when(courseService.getReadableCourse(principal, courseId)).thenReturn(managed);
		bean.selectCourse(courseId);
	}

	// --- archiveCourse() ---

	@Test
	void archiveCourse_delegatesToService() {
		UUID teacherId = UUID.randomUUID();
		UUID courseId = UUID.randomUUID();
		HomeBean homeBean = mock(HomeBean.class);
		AssistantScopeService scope = mock(AssistantScopeService.class);
		CourseService courseService = mock(CourseService.class);
		CourseArchiveService archiveService = mock(CourseArchiveService.class);
		when(archiveService.requestArchive(courseId, teacherId)).thenReturn(ArchiveRequestResult.QUEUED_OP);

		TeacherCourseBean bean = newBean(courseService, homeBean, mock(TeacherNavBean.class), scope, archiveService);
		selectTeacherCourse(bean, homeBean, scope, courseService, teacherId, courseId);

		bean.archiveCourse();

		verify(archiveService).requestArchive(courseId, teacherId);
	}

	@Test
	void archiveCourse_onConflict_doesNotThrow_andSkipsNav() {
		UUID teacherId = UUID.randomUUID();
		UUID courseId = UUID.randomUUID();
		HomeBean homeBean = mock(HomeBean.class);
		AssistantScopeService scope = mock(AssistantScopeService.class);
		CourseService courseService = mock(CourseService.class);
		CourseArchiveService archiveService = mock(CourseArchiveService.class);
		when(archiveService.requestArchive(courseId, teacherId))
				.thenThrow(new ResponseStatusException(HttpStatus.CONFLICT, "in flight"));
		TeacherNavBean nav = mock(TeacherNavBean.class);

		TeacherCourseBean bean = newBean(courseService, homeBean, nav, scope, archiveService);
		selectTeacherCourse(bean, homeBean, scope, courseService, teacherId, courseId);

		bean.archiveCourse();

		verify(archiveService).requestArchive(courseId, teacherId);
		verify(nav, never()).showCourses();
	}

	// --- unarchiveCourse() ---

	@Test
	void unarchiveCourse_delegatesToService_andReloads() {
		UUID teacherId = UUID.randomUUID();
		UUID courseId = UUID.randomUUID();
		HomeBean homeBean = mock(HomeBean.class);
		AssistantScopeService scope = mock(AssistantScopeService.class);
		CourseService courseService = mock(CourseService.class);
		CourseArchiveService archiveService = mock(CourseArchiveService.class);
		when(archiveService.requestUnarchive(courseId, teacherId)).thenReturn(ArchiveRequestResult.FLIPPED);
		UserResponse teacherUser = new UserResponse(
				teacherId, "Teacher", "User", "t@test.com", "teacher", UserRole.TEACHER, null, null);
		when(homeBean.getCurrentUser()).thenReturn(teacherUser);

		TeacherCourseBean bean = newBean(courseService, homeBean, mock(TeacherNavBean.class), scope, archiveService);

		bean.unarchiveCourse(courseId);

		verify(archiveService).requestUnarchive(courseId, teacherId);
	}

	// --- getArchivedCourses() ---

	@Test
	void getArchivedCourses_returnsFinderResult() {
		UUID teacherId = UUID.randomUUID();
		HomeBean homeBean = mock(HomeBean.class);
		AssistantScopeService scope = mock(AssistantScopeService.class);
		CourseService courseService = mock(CourseService.class);
		CourseArchiveService archiveService = mock(CourseArchiveService.class);
		UserResponse teacherUser = new UserResponse(
				teacherId, "Teacher", "User", "t@test.com", "teacher", UserRole.TEACHER, null, null);
		when(homeBean.getCurrentUser()).thenReturn(teacherUser);
		CourseResponse archived = new CourseResponse(
				UUID.randomUUID(), "OldCourse", "desc", "2024/2025", CourseStatus.SYNCED, true);
		when(courseService.listArchivedCourses(teacherId)).thenReturn(List.of(archived));

		TeacherCourseBean bean = newBean(courseService, homeBean, mock(TeacherNavBean.class), scope, archiveService);

		List<CourseResponse> result = bean.getArchivedCourses();

		assertEquals(1, result.size());
		assertEquals("OldCourse", result.get(0).name());
		verify(courseService).listArchivedCourses(eq(teacherId));
	}
}
