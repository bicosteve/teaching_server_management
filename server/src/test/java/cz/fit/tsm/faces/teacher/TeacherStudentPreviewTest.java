package cz.fit.tsm.faces.teacher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.primefaces.event.FileUploadEvent;
import org.primefaces.model.file.UploadedFile;

import cz.fit.tsm.dto.StudentCsvPreviewRow;
import cz.fit.tsm.service.EnrollmentQueryService;
import cz.fit.tsm.service.StudentAccountDeletionService;
import cz.fit.tsm.service.StudentCsvPreviewService;
import cz.fit.tsm.service.StudentImportService;
import cz.fit.tsm.service.csv.CsvFormatException;

import jakarta.faces.application.Application;
import jakarta.faces.context.FacesContext;

/**
 * Dry-run preview on the teacher's import screen. The preview parses only and
 * commits NOTHING — it must never call {@code requestImport} (no operation, no
 * PENDING rows, no script). Bad-header and unreadable files surface a message,
 * not a stack trace. Every test runs inside a mocked FacesContext because the
 * handler's Messages.* calls resolve a resource bundle via FacesContext.
 */
class TeacherStudentPreviewTest {

	private final StudentImportService importService = mock(StudentImportService.class);
	private final StudentCsvPreviewService previewService = mock(StudentCsvPreviewService.class);

	private TeacherStudentBean newBean() {
		return new TeacherStudentBean(
				importService,
				mock(EnrollmentQueryService.class),
				mock(cz.fit.tsm.faces.common.HomeBean.class),
				mock(TeacherCourseBean.class),
				mock(StudentAccountDeletionService.class),
				previewService,
				mock(cz.fit.tsm.repository.EmailSendLogRepository.class),
				mock(cz.fit.tsm.service.StudentProvisioningService.class));
	}

	private static FileUploadEvent uploadEventWithBytes() {
		FileUploadEvent event = mock(FileUploadEvent.class);
		UploadedFile file = mock(UploadedFile.class);
		when(event.getFile()).thenReturn(file);
		try {
			when(file.getInputStream()).thenReturn(new ByteArrayInputStream(new byte[0]));
		}
		catch (IOException e) {
			throw new RuntimeException(e);
		}
		return event;
	}

	/** Runs the handler inside a mocked FacesContext so Messages.* does not NPE. */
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

	@Test
	void handlePreviewUpload_populatesPreview_commitsNothing() {
		TeacherStudentBean bean = newBean();
		List<StudentCsvPreviewRow> preview = List.of(
				new StudentCsvPreviewRow(1, "A", "B", "A1", "a@x.com", "a", "2024", false, null),
				new StudentCsvPreviewRow(2, null, null, null, null, null, null, true,
						"f1.import.row.invalidEmail"));
		when(previewService.preview(any(InputStream.class))).thenReturn(preview);

		runWithFaces(() -> bean.handlePreviewUpload(uploadEventWithBytes()));

		assertThat(bean.isHasPreview()).isTrue();
		assertThat(bean.getPreview()).hasSize(2);
		// the whole point: a dry-run commits nothing
		verify(importService, never()).requestImport(any(), any(), any());
	}

	@Test
	void handlePreviewUpload_badHeader_noPreview_noCommit() {
		TeacherStudentBean bean = newBean();
		when(previewService.preview(any(InputStream.class)))
				.thenThrow(new CsvFormatException("bad header"));

		runWithFaces(() -> bean.handlePreviewUpload(uploadEventWithBytes()));

		assertThat(bean.isHasPreview()).isFalse();
		verify(importService, never()).requestImport(any(), any(), any());
	}

	@Test
	void handlePreviewUpload_unreadable_noPreview_noCommit() {
		TeacherStudentBean bean = newBean();
		when(previewService.preview(any(InputStream.class)))
				.thenThrow(new UncheckedIOException(new IOException("boom")));

		runWithFaces(() -> bean.handlePreviewUpload(uploadEventWithBytes()));

		assertThat(bean.isHasPreview()).isFalse();
		verify(importService, never()).requestImport(any(), any(), any());
	}
}
