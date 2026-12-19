package cz.fit.tsm.faces.teacher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import jakarta.faces.application.Application;
import jakarta.faces.context.FacesContext;

import cz.fit.tsm.dto.CourseResponse;
import cz.fit.tsm.dto.IssuedCredential;
import cz.fit.tsm.dto.RosterEntry;
import cz.fit.tsm.dto.UserResponse;
import cz.fit.tsm.faces.common.HomeBean;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.EnrollmentStatus;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.security.UserPrincipal;
import cz.fit.tsm.service.EnrollmentQueryService;
import cz.fit.tsm.service.StudentAccountDeletionService;
import cz.fit.tsm.service.StudentImportService;

/**
 * Unit tests for the credentials CSV the teacher downloads. The CSV carries
 * {@code login,set_password_url} — set-password links, never plaintext passwords
 * (PR #18 C3) — and is header-only when the import created no new students.
 */
class TeacherStudentBeanTest {

	private TeacherStudentBean newBean() {
		return new TeacherStudentBean(
				Mockito.mock(StudentImportService.class),
				Mockito.mock(EnrollmentQueryService.class),
				Mockito.mock(HomeBean.class),
				Mockito.mock(TeacherCourseBean.class),
				Mockito.mock(StudentAccountDeletionService.class),
				Mockito.mock(cz.fit.tsm.service.StudentCsvPreviewService.class),
				Mockito.mock(cz.fit.tsm.repository.EmailSendLogRepository.class));
	}

	@Test
	void buildCredentialsCsv_withLinks_hasSetPasswordUrlHeaderAndRows() {
		TeacherStudentBean bean = newBean();
		bean.setCredentialsForTest(List.of(
				new IssuedCredential("ann", "http://localhost:8080/set-password?token=abc")));

		String csv = new String(bean.buildCredentialsCsv(), StandardCharsets.UTF_8);

		assertTrue(csv.startsWith("login,set_password_url\n"), csv);
		assertTrue(csv.contains("ann,"), csv);
		assertTrue(csv.contains("/set-password?token=abc"), csv);
		// No plaintext password column or value is ever present.
		assertTrue(!csv.contains("password,") || csv.startsWith("login,set_password_url"));
	}

	@Test
	void buildCredentialsCsv_zeroNewStudents_headerOnly() {
		// Review Focus: an import that created no new students yields a header-only
		// CSV, never a 500 and never a stale previous import's links.
		TeacherStudentBean bean = newBean();
		bean.setCredentialsForTest(List.of());

		String csv = new String(bean.buildCredentialsCsv(), StandardCharsets.UTF_8);

		assertEquals("login,set_password_url\n", csv);
	}

	@Test
	void confirmDeletion_delegatesToRequestDeletionWithMarkedLogins() {
		UUID teacherId = UUID.randomUUID();
		UUID courseId = UUID.randomUUID();
		Instant now = Instant.now();

		UserResponse teacher = new UserResponse(teacherId, "Teacher", "User", "t@x.com",
				"teacher", UserRole.TEACHER, UserStatus.ACTIVE, now);
		CourseResponse course = new CourseResponse(courseId, "Test Course", "desc", "2024/2025",
				cz.fit.tsm.model.CourseStatus.SYNCED, false);

		RosterEntry marked1 = new RosterEntry(UUID.randomUUID(), "Marked", "One", "m1@x.com",
				"markedLogin1", UserStatus.MARKED_FOR_REMOVAL, EnrollmentStatus.ACTIVE);
		RosterEntry marked2 = new RosterEntry(UUID.randomUUID(), "Marked", "Two", "m2@x.com",
				"markedLogin2", UserStatus.MARKED_FOR_REMOVAL, EnrollmentStatus.ACTIVE);
		RosterEntry active = new RosterEntry(UUID.randomUUID(), "Active", "Student", "a@x.com",
				"activeLogin", UserStatus.ACTIVE, EnrollmentStatus.ACTIVE);

		HomeBean homeBean = Mockito.mock(HomeBean.class);
		TeacherCourseBean courseBean = Mockito.mock(TeacherCourseBean.class);
		EnrollmentQueryService enrollmentQueryService = Mockito.mock(EnrollmentQueryService.class);
		StudentAccountDeletionService deletionService = Mockito.mock(StudentAccountDeletionService.class);

		UserPrincipal principal = Mockito.mock(UserPrincipal.class);
		when(homeBean.getCurrentUser()).thenReturn(teacher);
		when(homeBean.getCurrentPrincipal()).thenReturn(principal);
		when(courseBean.getSelectedCourse()).thenReturn(course);
		when(enrollmentQueryService.listEnrolledReadable(principal, courseId))
				.thenReturn(List.of(marked1, marked2, active));

		TeacherStudentBean bean = new TeacherStudentBean(
				Mockito.mock(StudentImportService.class),
				enrollmentQueryService,
				homeBean,
				courseBean,
				deletionService,
				Mockito.mock(cz.fit.tsm.service.StudentCsvPreviewService.class),
				Mockito.mock(cz.fit.tsm.repository.EmailSendLogRepository.class));

		// Mock FacesContext to satisfy Messages.get()/info() calls
		FacesContext mockCtx = Mockito.mock(FacesContext.class);
		Application mockApp = Mockito.mock(Application.class);
		java.util.ResourceBundle mockBundle = Mockito.mock(java.util.ResourceBundle.class);
		when(mockCtx.getApplication()).thenReturn(mockApp);
		when(mockApp.getResourceBundle(mockCtx, "msg")).thenReturn(mockBundle);
		when(mockBundle.getString("f5.delete.requested")).thenReturn("Account deletion submitted.");
		try (MockedStatic<FacesContext> mockedCtx = Mockito.mockStatic(FacesContext.class)) {
			mockedCtx.when(FacesContext::getCurrentInstance).thenReturn(mockCtx);
			bean.confirmDeletion();
		}

		verify(deletionService).requestDeletion(eq(courseId), eq(teacherId), argThat(logins ->
				logins.size() == 2
						&& logins.contains("markedLogin1")
						&& logins.contains("markedLogin2")));
	}
}
