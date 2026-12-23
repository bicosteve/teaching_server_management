package cz.fit.tsm.faces.teacher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.primefaces.event.FileUploadEvent;
import org.primefaces.model.file.UploadedFile;

import cz.fit.tsm.dto.CourseResponse;
import cz.fit.tsm.dto.ImportOutcome;
import cz.fit.tsm.dto.StudentCsvPreviewRow;
import cz.fit.tsm.dto.StudentImportResultResponse;
import cz.fit.tsm.dto.StudentImportRowOutcome;
import cz.fit.tsm.dto.UserResponse;
import cz.fit.tsm.faces.common.HomeBean;
import cz.fit.tsm.model.CourseStatus;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.service.EnrollmentQueryService;
import cz.fit.tsm.service.StudentAccountDeletionService;
import cz.fit.tsm.service.StudentCsvPreviewService;
import cz.fit.tsm.service.StudentImportService;

import jakarta.faces.application.Application;
import jakarta.faces.application.FacesMessage;
import jakarta.faces.context.FacesContext;

/**
 * Item 4: the merged preview-then-register flow. Choosing a CSV previews it
 * (and stashes the bytes); {@code register()} commits the SAME stashed file via
 * requestImport; {@code cancelPreview()} discards it without committing.
 */
class TeacherStudentImportFlowTest {

	private static final String CSV = "firstname,lastname,admissionnumber,schoolemail,sincewhen\n"
			+ "A,B,A1,a@x.com,2024\n";

	private final StudentImportService importService = mock(StudentImportService.class);
	private final StudentCsvPreviewService previewService = mock(StudentCsvPreviewService.class);
	private final HomeBean homeBean = mock(HomeBean.class);
	private final TeacherCourseBean courseBean = mock(TeacherCourseBean.class);

	private TeacherStudentBean newBean() {
		return new TeacherStudentBean(
				importService,
				mock(EnrollmentQueryService.class),
				homeBean,
				courseBean,
				mock(StudentAccountDeletionService.class),
				previewService,
				mock(cz.fit.tsm.repository.EmailSendLogRepository.class),
				mock(cz.fit.tsm.service.StudentProvisioningService.class));
	}

	private static FileUploadEvent uploadEvent(String content) {
		FileUploadEvent event = mock(FileUploadEvent.class);
		UploadedFile file = mock(UploadedFile.class);
		when(event.getFile()).thenReturn(file);
		try {
			when(file.getInputStream())
					.thenReturn(new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)));
		}
		catch (IOException e) {
			throw new RuntimeException(e);
		}
		return event;
	}

	private void runWithFaces(Runnable body) {
		FacesContext ctx = mock(FacesContext.class);
		Application app = mock(Application.class);
		java.util.ResourceBundle bundle = mock(java.util.ResourceBundle.class);
		when(ctx.getApplication()).thenReturn(app);
		when(app.getResourceBundle(ctx, "msg")).thenReturn(bundle);
		when(bundle.getString(anyString())).thenReturn("x");
		try (MockedStatic<FacesContext> mocked = Mockito.mockStatic(FacesContext.class)) {
			mocked.when(FacesContext::getCurrentInstance).thenReturn(ctx);
			body.run();
		}
	}

	private List<FacesMessage> runWithFacesMessages(Runnable body) {
		FacesContext ctx = mock(FacesContext.class);
		Application app = mock(Application.class);
		java.util.ResourceBundle bundle = mock(java.util.ResourceBundle.class);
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

	private List<FacesMessage> registerWithResult(StudentImportResultResponse response) {
		UUID courseId = UUID.randomUUID();
		selectCourseAndUser(courseId);
		when(previewService.preview(any(InputStream.class))).thenReturn(
				List.of(new StudentCsvPreviewRow(1, "A", "B", "A1", "a@x.com", "a", "2024", false, null)));
		when(importService.enrollNow(any(), any(), any())).thenReturn(
				new StudentImportService.ImportExecutionResult(response, List.of()));

		TeacherStudentBean bean = newBean();
		runWithFaces(() -> bean.handlePreviewUpload(uploadEvent(CSV)));
		return runWithFacesMessages(bean::register);
	}

	private void selectCourseAndUser(UUID courseId) {
		when(courseBean.getSelectedCourse())
				.thenReturn(new CourseResponse(courseId, "OS", null, "2026", CourseStatus.PENDING, false));
		when(homeBean.getCurrentUser())
				.thenReturn(new UserResponse(UUID.randomUUID(), "T", "T", "t@x.com", "t",
						UserRole.TEACHER, UserStatus.ACTIVE, null));
	}

	@Test
	void preview_thenRegister_commitsTheSameFile() {
		UUID courseId = UUID.randomUUID();
		selectCourseAndUser(courseId);
		when(previewService.preview(any(InputStream.class))).thenReturn(
				List.of(new StudentCsvPreviewRow(1, "A", "B", "A1", "a@x.com", "a", "2024", false, null)));

		when(importService.enrollNow(eq(courseId), any(UUID.class), any(InputStream.class)))
				.thenReturn(new StudentImportService.ImportExecutionResult(
						cz.fit.tsm.dto.StudentImportResultResponse.from(List.of()), List.of()));

		TeacherStudentBean bean = newBean();
		runWithFaces(() -> bean.handlePreviewUpload(uploadEvent(CSV)));

		// preview is shown and nothing committed yet
		assertThat(bean.isHasPreview()).isTrue();
		verify(importService, never()).enrollNow(any(), any(), any());

		// register enrols the stashed bytes into THIS course IMMEDIATELY
		runWithFaces(bean::register);
		verify(importService).enrollNow(eq(courseId), any(UUID.class), any(InputStream.class));
		// preview cleared after a successful register
		assertThat(bean.isHasPreview()).isFalse();
	}

	@Test
	void register_enrollsImmediately_notQueuedForApproval() {
		UUID courseId = UUID.randomUUID();
		selectCourseAndUser(courseId);
		when(previewService.preview(any(InputStream.class))).thenReturn(
				List.of(new StudentCsvPreviewRow(1, "A", "B", "A1", "a@x.com", "a", "2024", false, null)));
		when(importService.enrollNow(any(), any(), any()))
				.thenReturn(new StudentImportService.ImportExecutionResult(
						cz.fit.tsm.dto.StudentImportResultResponse.from(List.of()), List.of()));

		TeacherStudentBean bean = newBean();
		runWithFaces(() -> bean.handlePreviewUpload(uploadEvent(CSV)));
		runWithFaces(bean::register);

		// Immediate enroll — enrollNow was called, requestImport (the old
		// admin-approval path) was NOT.
		verify(importService).enrollNow(eq(courseId), any(UUID.class), any(InputStream.class));
		verify(importService, never()).requestImport(any(), any(), any());
		assertThat(bean.isHasPreview()).isFalse();
	}

	@Test
	void preview_thenCancel_commitsNothing_andClearsPreview() {
		UUID courseId = UUID.randomUUID();
		selectCourseAndUser(courseId);
		when(previewService.preview(any(InputStream.class))).thenReturn(
				List.of(new StudentCsvPreviewRow(1, "A", "B", "A1", "a@x.com", "a", "2024", false, null)));

		TeacherStudentBean bean = newBean();
		runWithFaces(() -> bean.handlePreviewUpload(uploadEvent(CSV)));
		assertThat(bean.isHasPreview()).isTrue();

		runWithFaces(bean::cancelPreview);

		assertThat(bean.isHasPreview()).isFalse();
		verify(importService, never()).enrollNow(any(), any(), any());
	}

	@Test
	void register_withNoPreview_commitsNothing() {
		TeacherStudentBean bean = newBean();
		runWithFaces(bean::register);
		verify(importService, never()).enrollNow(any(), any(), any());
	}

	@Test
	void register_queuedProvisioningCopySaysWebRegistrationIsIndependent() {
		StudentImportResultResponse response = StudentImportResultResponse.from(List.of(
				new StudentImportRowOutcome(1, ImportOutcome.CREATED, "f1.import.row.created", "a")))
				.withProvisioningOperationId(UUID.randomUUID());

		List<String> summaries = registerWithResult(response).stream()
				.map(FacesMessage::getSummary)
				.toList();

		assertThat(summaries).contains("f1.import.enrolledProvisioningQueued");
	}

	@Test
	void register_noEligibleProvisioningCopySaysNothingWasQueued() {
		StudentImportResultResponse response = StudentImportResultResponse.from(List.of(
				new StudentImportRowOutcome(1, ImportOutcome.CREATED, "f1.import.row.created", "a")));

		List<String> summaries = registerWithResult(response).stream()
				.map(FacesMessage::getSummary)
				.toList();

		assertThat(summaries).contains("f1.import.enrolledWithoutProvisioning");
	}
}
