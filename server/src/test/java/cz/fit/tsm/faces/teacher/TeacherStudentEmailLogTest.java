package cz.fit.tsm.faces.teacher;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import cz.fit.tsm.dto.CourseResponse;
import cz.fit.tsm.dto.EmailSendLogView;
import cz.fit.tsm.dto.UserResponse;
import cz.fit.tsm.faces.common.HomeBean;
import cz.fit.tsm.model.CourseStatus;
import cz.fit.tsm.model.EmailSendLog;
import cz.fit.tsm.repository.EmailSendLogRepository;
import cz.fit.tsm.service.EnrollmentQueryService;
import cz.fit.tsm.service.StudentAccountDeletionService;
import cz.fit.tsm.service.StudentCsvPreviewService;
import cz.fit.tsm.service.StudentImportService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/**
 * F6 read-back: the teacher's send-status window reads per-recipient SENT/FAILED rows
 * for the latest completed import batch, resolved from the DB so it survives a reload.
 */
class TeacherStudentEmailLogTest {

	private final UUID courseId = UUID.randomUUID();
	private final UUID teacherId = UUID.randomUUID();
	private final UUID opId = UUID.randomUUID();

	private final StudentImportService importService = Mockito.mock(StudentImportService.class);
	private final HomeBean homeBean = Mockito.mock(HomeBean.class);
	private final TeacherCourseBean courseBean = Mockito.mock(TeacherCourseBean.class);
	private final EmailSendLogRepository logRepository = Mockito.mock(EmailSendLogRepository.class);

	private TeacherStudentBean bean() {
		when(homeBean.getCurrentUser()).thenReturn(
				new UserResponse(teacherId, "T", "T", "t@x.com", "teach", null, null, null));
		when(courseBean.getSelectedCourse()).thenReturn(
				new CourseResponse(courseId, "C", "D", "2024", CourseStatus.APPROVED, false));
		return new TeacherStudentBean(
				importService,
				Mockito.mock(EnrollmentQueryService.class),
				homeBean,
				courseBean,
				Mockito.mock(StudentAccountDeletionService.class),
				Mockito.mock(StudentCsvPreviewService.class),
				logRepository,
				Mockito.mock(cz.fit.tsm.service.StudentProvisioningService.class));
	}

	@Test
	void emailLog_resolvesBatchAndMapsRows() {
		when(importService.latestCredentialImportOperationId(courseId, teacherId))
				.thenReturn(Optional.of(opId));
		when(logRepository.findByOperationIdOrderBySentAtAsc(opId)).thenReturn(List.of(
				new EmailSendLog(opId, "ann", "ann@x.com", "SENT", null),
				new EmailSendLog(opId, "bob", null, "FAILED", "noEmail")));

		TeacherStudentBean bean = bean();

		assertTrue(bean.isHasEmailLog());
		List<EmailSendLogView> log = bean.getEmailLog();
		assertEquals(2, log.size());
		assertEquals("ann@x.com", log.get(0).email());
		assertEquals("SENT", log.get(0).status());
		assertEquals("FAILED", log.get(1).status());
		assertEquals("noEmail", log.get(1).error());
	}

	@Test
	void emailLog_emptyWhenNoCompletedBatch() {
		when(importService.latestCredentialImportOperationId(courseId, teacherId))
				.thenReturn(Optional.empty());

		TeacherStudentBean bean = bean();

		assertFalse(bean.isHasEmailLog());
		assertTrue(bean.getEmailLog().isEmpty());
	}
}
