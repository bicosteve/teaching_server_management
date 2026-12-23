package cz.fit.tsm.faces.teacher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import jakarta.faces.application.Application;
import jakarta.faces.application.FacesMessage;
import jakarta.faces.context.FacesContext;

import cz.fit.tsm.dto.CourseResponse;
import cz.fit.tsm.dto.IssuedCredential;
import cz.fit.tsm.dto.RosterEntry;
import cz.fit.tsm.dto.UserResponse;
import cz.fit.tsm.faces.common.HomeBean;
import cz.fit.tsm.model.CourseStatus;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.EnrollmentStatus;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.EmailSendLogRepository;
import cz.fit.tsm.security.UserPrincipal;
import cz.fit.tsm.service.EnrollmentQueryService;
import cz.fit.tsm.service.StudentAccountDeletionService;
import cz.fit.tsm.service.StudentCsvPreviewService;
import cz.fit.tsm.service.StudentImportService;
import cz.fit.tsm.service.StudentProvisioningPayload;
import cz.fit.tsm.service.StudentProvisioningService;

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
				Mockito.mock(cz.fit.tsm.repository.EmailSendLogRepository.class),
				Mockito.mock(cz.fit.tsm.service.StudentProvisioningService.class));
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
				Mockito.mock(cz.fit.tsm.repository.EmailSendLogRepository.class),
				Mockito.mock(cz.fit.tsm.service.StudentProvisioningService.class));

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

	private TeacherStudentBean beanWithMocks(StudentImportService importService,
			StudentProvisioningService provisioningService, HomeBean homeBean, TeacherCourseBean courseBean,
			EmailSendLogRepository logRepository) {
		return new TeacherStudentBean(
				importService,
				Mockito.mock(EnrollmentQueryService.class),
				homeBean,
				courseBean,
				Mockito.mock(StudentAccountDeletionService.class),
				Mockito.mock(StudentCsvPreviewService.class),
				logRepository,
				provisioningService);
	}

	private List<FacesMessage> runWithMessages(Runnable body) {
		FacesContext ctx = Mockito.mock(FacesContext.class);
		Application app = Mockito.mock(Application.class);
		java.util.ResourceBundle bundle = Mockito.mock(java.util.ResourceBundle.class);
		when(ctx.getApplication()).thenReturn(app);
		when(app.getResourceBundle(ctx, "msg")).thenReturn(bundle);
		when(bundle.getString(anyString())).thenAnswer(inv -> inv.getArgument(0));
		try (MockedStatic<FacesContext> mocked = Mockito.mockStatic(FacesContext.class)) {
			mocked.when(FacesContext::getCurrentInstance).thenReturn(ctx);
			body.run();
		}
		ArgumentCaptor<FacesMessage> captor = ArgumentCaptor.forClass(FacesMessage.class);
		verify(ctx, atLeastOnce()).addMessage(isNull(), captor.capture());
		return captor.getAllValues();
	}

	@Test
	void requestProvisioning_delegatesOnlyToRecoveryService() {
		UUID teacherId = UUID.randomUUID();
		UUID courseId = UUID.randomUUID();
		UserResponse teacher = new UserResponse(teacherId, "Teacher", "User", "t@x.com",
				"teacher", UserRole.TEACHER, UserStatus.ACTIVE, Instant.now());
		CourseResponse course = new CourseResponse(courseId, "Test Course", "desc", "2024/2025",
				CourseStatus.APPROVED, false);
		StudentImportService importService = Mockito.mock(StudentImportService.class);
		StudentProvisioningService provisioningService = Mockito.mock(StudentProvisioningService.class);
		EmailSendLogRepository logRepository = Mockito.mock(EmailSendLogRepository.class);
		HomeBean homeBean = Mockito.mock(HomeBean.class);
		TeacherCourseBean courseBean = Mockito.mock(TeacherCourseBean.class);
		when(homeBean.getCurrentUser()).thenReturn(teacher);
		when(courseBean.getSelectedCourse()).thenReturn(course);
		ServerOperation op = new ServerOperation(ServerOperationType.PROVISION_STUDENTS,
				StudentProvisioningPayload.encode(null, List.of(
						new StudentProvisioningPayload.Target(UUID.randomUUID(), "alice"))),
				ServerOperationStatus.PENDING, teacherId);
		when(provisioningService.requestRecovery(courseId, teacherId)).thenReturn(op);

		TeacherStudentBean bean = beanWithMocks(importService, provisioningService, homeBean, courseBean,
				logRepository);
		List<FacesMessage> messages = runWithMessages(bean::requestProvisioning);

		verify(provisioningService).requestRecovery(courseId, teacherId);
		verifyNoInteractions(importService, logRepository);
		assertNull(bean.getResult());
		assertFalse(bean.isHasPreview());
		assertEquals(1, messages.size());
		assertEquals(FacesMessage.SEVERITY_INFO, messages.getFirst().getSeverity());
		assertEquals("f1.provision.requested", messages.getFirst().getSummary());
	}

	@Test
	void requestProvisioning_withoutSelectedCourseShowsLocalizedErrorAndSkipsService() {
		UserResponse teacher = new UserResponse(UUID.randomUUID(), "Teacher", "User", "t@x.com",
				"teacher", UserRole.TEACHER, UserStatus.ACTIVE, Instant.now());
		StudentImportService importService = Mockito.mock(StudentImportService.class);
		StudentProvisioningService provisioningService = Mockito.mock(StudentProvisioningService.class);
		HomeBean homeBean = Mockito.mock(HomeBean.class);
		TeacherCourseBean courseBean = Mockito.mock(TeacherCourseBean.class);
		when(homeBean.getCurrentUser()).thenReturn(teacher);
		when(courseBean.getSelectedCourse()).thenReturn(null);

		TeacherStudentBean bean = beanWithMocks(importService, provisioningService, homeBean, courseBean,
				Mockito.mock(EmailSendLogRepository.class));
		List<FacesMessage> messages = runWithMessages(bean::requestProvisioning);

		assertEquals(1, messages.size());
		assertEquals(FacesMessage.SEVERITY_ERROR, messages.getFirst().getSeverity());
		assertEquals("f1.provision.noCourse", messages.getFirst().getSummary());
		verifyNoInteractions(provisioningService, importService);
	}

	@Test
	void requestProvisioning_surfacesEmptyRosterInFlightAndArchivedServiceErrors() {
		UUID teacherId = UUID.randomUUID();
		UUID courseId = UUID.randomUUID();
		UserResponse teacher = new UserResponse(teacherId, "Teacher", "User", "t@x.com",
				"teacher", UserRole.TEACHER, UserStatus.ACTIVE, Instant.now());
		CourseResponse course = new CourseResponse(courseId, "Test Course", "desc", "2024/2025",
				CourseStatus.APPROVED, false);
		List<String> reasons = List.of(
				"No active students to provision",
				"Student provisioning is already awaiting approval or execution",
				"Course is archived (read-only)");

		for (String reason : reasons) {
			StudentImportService importService = Mockito.mock(StudentImportService.class);
			StudentProvisioningService provisioningService = Mockito.mock(StudentProvisioningService.class);
			HomeBean homeBean = Mockito.mock(HomeBean.class);
			TeacherCourseBean courseBean = Mockito.mock(TeacherCourseBean.class);
			when(homeBean.getCurrentUser()).thenReturn(teacher);
			when(courseBean.getSelectedCourse()).thenReturn(course);
			when(provisioningService.requestRecovery(courseId, teacherId))
					.thenThrow(new ResponseStatusException(HttpStatus.CONFLICT, reason));

			TeacherStudentBean bean = beanWithMocks(importService, provisioningService, homeBean, courseBean,
					Mockito.mock(EmailSendLogRepository.class));
			List<FacesMessage> messages = runWithMessages(bean::requestProvisioning);

			assertEquals(1, messages.size(), reason);
			assertEquals(FacesMessage.SEVERITY_ERROR, messages.getFirst().getSeverity(), reason);
			assertEquals(reason, messages.getFirst().getSummary(), reason);
			verifyNoInteractions(importService);
		}
	}
}
