package cz.fit.tsm.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import cz.fit.tsm.dto.IssuedCredential;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.CourseStatus;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationCourse;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.ProjectRepository;
import cz.fit.tsm.repository.ServerOperationCourseRepository;
import cz.fit.tsm.repository.ServerOperationProjectRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.UserRepository;
import cz.fit.tsm.service.csv.ParsedStudentCsv;
import cz.fit.tsm.service.csv.ParsedStudentRow;

/**
 * F15 audit hooks on {@link ServerOperationService}: a GENERATED row on
 * {@code approve()} and a CONFIRMED row on {@code reportExecutionFeedback} —
 * but only when the operation actually ends {@code COMPLETED} (never merely
 * because {@code success=true} was passed, since several import/delete paths
 * enter the success block and then {@code markFailed}).
 */
class AuditLoggingTest {

	private static final UUID OP_ID = UUID.randomUUID();
	private static final UUID COURSE_ID = UUID.randomUUID();
	private static final UUID ADMIN_ID = UUID.randomUUID();

	private ServerOperationRepository serverOperationRepository;
	private ServerOperationCourseRepository serverOperationCourseRepository;
	private ServerOperationProjectRepository serverOperationProjectRepository;
	private CourseRepository courseRepository;
	private UserRepository userRepository;
	private StudentImportService studentImportService;
	private TeamImportService teamImportService;
	private TeamProvisioningView teamProvisioningView;
	private StudentDeletionView studentDeletionView;
	private FolderProvisioningView folderProvisioningView;
	private SubmissionScanView submissionScanView;
	private EnrollmentRepository enrollmentRepository;
	private AuditService auditService;
	private StudentEmailService studentEmailService;
	private ServerOperationService service;

	@BeforeEach
	void setUp() {
		serverOperationRepository = Mockito.mock(ServerOperationRepository.class);
		serverOperationCourseRepository = Mockito.mock(ServerOperationCourseRepository.class);
		serverOperationProjectRepository = Mockito.mock(ServerOperationProjectRepository.class);
		courseRepository = Mockito.mock(CourseRepository.class);
		userRepository = Mockito.mock(UserRepository.class);
		studentImportService = Mockito.mock(StudentImportService.class);
		teamImportService = Mockito.mock(TeamImportService.class);
		teamProvisioningView = Mockito.mock(TeamProvisioningView.class);
		studentDeletionView = Mockito.mock(StudentDeletionView.class);
		folderProvisioningView = Mockito.mock(FolderProvisioningView.class);
		submissionScanView = Mockito.mock(SubmissionScanView.class);
		enrollmentRepository = Mockito.mock(EnrollmentRepository.class);
		auditService = Mockito.mock(AuditService.class);
		studentEmailService = Mockito.mock(StudentEmailService.class);
		service = new ServerOperationService(
				serverOperationRepository,
				serverOperationCourseRepository,
				serverOperationProjectRepository,
				courseRepository,
				userRepository,
				studentImportService,
				teamImportService,
				teamProvisioningView,
				studentDeletionView,
				folderProvisioningView,
				submissionScanView,
				enrollmentRepository,
				null,
				null,
				auditService,
				studentEmailService,
				Mockito.mock(CourseArchiveView.class),
				Mockito.mock(PasswordResetTokenService.class),
				Mockito.mock(SshRecoveryEmailService.class),
				Mockito.mock(StudentProvisioningService.class),
				Mockito.mock(StudentProvisioningView.class));
		when(serverOperationRepository.save(any(ServerOperation.class)))
				.thenAnswer(inv -> inv.getArgument(0));
	}

	private static void setIdViaReflection(Object target, UUID id) {
		try {
			java.lang.reflect.Field f = target.getClass().getDeclaredField("id");
			f.setAccessible(true);
			f.set(target, id);
		} catch (ReflectiveOperationException e) {
			throw new RuntimeException(e);
		}
	}

	private String shortId() {
		return OP_ID.toString().substring(0, 8);
	}

	@Test
	void approve_recordsGenerated() {
		ServerOperation op = new ServerOperation(
				ServerOperationType.CREATE_COURSE, Map.of(),
				ServerOperationStatus.PENDING, UUID.randomUUID());
		setIdViaReflection(op, OP_ID);
		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationCourseRepository.findByOperationId(OP_ID))
				.thenReturn(Optional.empty());

		service.approve(OP_ID, ADMIN_ID);

		verify(auditService).record(eq(ADMIN_ID),
				eq("GENERATED CREATE_COURSE (op " + shortId() + ")"));
	}

	@Test
	void feedback_completed_recordsConfirmedWithApprovingAdmin() {
		// An approved CREATE_COURSE completes directly on success=true. The
		// CONFIRMED actor must be the admin who APPROVED it (approvedBy), not
		// requestedBy — so drive the op through markApproved with a real id.
		ServerOperation op = new ServerOperation(
				ServerOperationType.CREATE_COURSE, Map.of(),
				ServerOperationStatus.PENDING, UUID.randomUUID());
		op.markApproved(ADMIN_ID);
		setIdViaReflection(op, OP_ID);

		Course course = new Course(UUID.randomUUID(), "C", "D", "2024", CourseStatus.APPROVED);
		setIdViaReflection(course, COURSE_ID);
		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationCourseRepository.findByOperationId(OP_ID))
				.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));
		when(courseRepository.save(any(Course.class))).thenAnswer(inv -> inv.getArgument(0));

		service.reportExecutionFeedback(OP_ID, true, "ok", List.of());

		// actor is the approving admin (non-null), not the requester
		verify(auditService).record(eq(ADMIN_ID),
				eq("CONFIRMED CREATE_COURSE (op " + shortId() + ")"));
	}

	@Test
	void feedback_successButFailed_recordsNothing() {
		// IMPORT_STUDENTS enters the success block but the executor throws -> markFailed.
		ParsedStudentCsv parsed = new ParsedStudentCsv(List.of(
				new ParsedStudentRow(1, "A", "B", "A001", "a@x.com", "a", "2024")), List.of());
		ServerOperation op = new ServerOperation(
				ServerOperationType.IMPORT_STUDENTS, StudentImportPayload.encode(parsed),
				ServerOperationStatus.APPROVED, UUID.randomUUID());
		setIdViaReflection(op, OP_ID);

		Course course = new Course(UUID.randomUUID(), "C", "D", "2024", CourseStatus.APPROVED);
		setIdViaReflection(course, COURSE_ID);
		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationRepository.lockStatusById(OP_ID)).thenReturn(Optional.of("APPROVED"));
		when(serverOperationCourseRepository.findByOperationId(OP_ID))
				.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));
		when(studentImportService.executeApproved(any(), any(), any()))
				.thenThrow(new RuntimeException("boom"));

		service.reportExecutionFeedback(OP_ID, true, "ok", List.of("a"));

		verify(auditService, never()).record(any(), startsWith("CONFIRMED"));
	}

	@Test
	void feedback_importCompleted_emailsSetPasswordLinks() {
		// F6: on a COMPLETED student import, each issued credential is emailed its link.
		ParsedStudentCsv parsed = new ParsedStudentCsv(List.of(
				new ParsedStudentRow(1, "A", "B", "A001", "a@x.com", "a", "2024")), List.of());
		ServerOperation op = new ServerOperation(
				ServerOperationType.IMPORT_STUDENTS, StudentImportPayload.encode(parsed),
				ServerOperationStatus.APPROVED, UUID.randomUUID());
		setIdViaReflection(op, OP_ID);

		Course course = new Course(UUID.randomUUID(), "C", "D", "2024", CourseStatus.APPROVED);
		setIdViaReflection(course, COURSE_ID);
		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationRepository.lockStatusById(OP_ID)).thenReturn(Optional.of("APPROVED"));
		when(serverOperationCourseRepository.findByOperationId(OP_ID))
				.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));

		List<IssuedCredential> creds = List.of(new IssuedCredential("a", "https://set/a"));
		when(studentImportService.executeApproved(any(), any(), any()))
				.thenReturn(new StudentImportService.ImportExecutionResult(
						new cz.fit.tsm.dto.StudentImportResultResponse(1, 0, 0, 0, 0,
								List.of(new cz.fit.tsm.dto.StudentImportRowOutcome(1,
										cz.fit.tsm.dto.ImportOutcome.CREATED, "ok", "a")), null),
						creds));

		service.reportExecutionFeedback(OP_ID, true, "ok", List.of("a"));

		verify(studentEmailService).sendCredentialEmailsAfterCommit(OP_ID, creds);
		verify(studentEmailService, never()).sendCredentialEmails(any(), any());
	}

	@Test
	void feedback_importFailed_emailsNobody() {
		// F6: if the executor throws (op markFailed), no emails go out.
		ParsedStudentCsv parsed = new ParsedStudentCsv(List.of(
				new ParsedStudentRow(1, "A", "B", "A001", "a@x.com", "a", "2024")), List.of());
		ServerOperation op = new ServerOperation(
				ServerOperationType.IMPORT_STUDENTS, StudentImportPayload.encode(parsed),
				ServerOperationStatus.APPROVED, UUID.randomUUID());
		setIdViaReflection(op, OP_ID);

		Course course = new Course(UUID.randomUUID(), "C", "D", "2024", CourseStatus.APPROVED);
		setIdViaReflection(course, COURSE_ID);
		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationRepository.lockStatusById(OP_ID)).thenReturn(Optional.of("APPROVED"));
		when(serverOperationCourseRepository.findByOperationId(OP_ID))
				.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));
		when(studentImportService.executeApproved(any(), any(), any()))
				.thenThrow(new RuntimeException("boom"));

		service.reportExecutionFeedback(OP_ID, true, "ok", List.of("a"));

		verify(studentEmailService, never()).sendCredentialEmails(any(), any());
	}

	@Test
	void feedback_failure_recordsNothing() {
		ServerOperation op = new ServerOperation(
				ServerOperationType.CREATE_COURSE, Map.of(),
				ServerOperationStatus.APPROVED, UUID.randomUUID());
		setIdViaReflection(op, OP_ID);
		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationCourseRepository.findByOperationId(OP_ID))
				.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));

		service.reportExecutionFeedback(OP_ID, false, "err", null);

		verify(auditService, never()).record(any(), startsWith("CONFIRMED"));
	}
}
