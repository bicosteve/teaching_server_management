package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.dto.SubmissionScanResultRequest;
import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.CourseStatus;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationCourse;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.model.Submission;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.ServerOperationCourseRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.SubmissionRepository;
import cz.fit.tsm.repository.UserRepository;

/**
 * Tests for {@link SubmissionScanService}: an ownership-checked trigger that
 * enqueues a PENDING SCAN_SUBMISSIONS op linked to its course, and an id-keyed,
 * idempotent ingest that upserts {@code submissions} rows and clears stale rows.
 */
class SubmissionScanServiceTest {

	private static final UUID COURSE_ID = UUID.randomUUID();
	private static final UUID TEACHER_ID = UUID.randomUUID();
	private static final UUID OP_ID = UUID.randomUUID();
	private static final UUID ASSIGNMENT_ID = UUID.randomUUID();
	private static final UUID STUDENT_ID = UUID.randomUUID();
	private static final UUID PROJECT_ID = UUID.randomUUID();
	private static final UUID TEAM_ID = UUID.randomUUID();
	private static final Instant SUBMITTED_AT = Instant.parse("2026-12-20T10:00:00Z");

	private CourseRepository courseRepository;
	private ServerOperationRepository operationRepository;
	private ServerOperationCourseRepository operationCourseRepository;
	private SubmissionRepository submissionRepository;
	private UserRepository userRepository;
	private SubmissionScanService service;

	@BeforeEach
	void setUp() {
		courseRepository = Mockito.mock(CourseRepository.class);
		operationRepository = Mockito.mock(ServerOperationRepository.class);
		operationCourseRepository = Mockito.mock(ServerOperationCourseRepository.class);
		submissionRepository = Mockito.mock(SubmissionRepository.class);
		userRepository = Mockito.mock(UserRepository.class);
		service = new SubmissionScanService(courseRepository, operationRepository,
				operationCourseRepository, submissionRepository, userRepository,
				Mockito.mock(PendingOperationGuard.class));
	}

	// --- trigger ---

	@Test
	void requestScan_enqueuesPendingOp_andCourseLink() {
		Course course = new Course(TEACHER_ID, "PA1", null, "2026/2027", CourseStatus.SYNCED);
		when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID))
				.thenReturn(Optional.of(course));
		when(operationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> {
			ServerOperation op = inv.getArgument(0);
			setId(op, OP_ID);
			return op;
		});

		UUID result = service.requestScan(COURSE_ID, TEACHER_ID);

		assertEquals(OP_ID, result);
		verify(operationRepository).save(argThat(op ->
				op.getType() == ServerOperationType.SCAN_SUBMISSIONS
						&& op.getStatus() == ServerOperationStatus.PENDING
						&& op.getRequestedBy().equals(TEACHER_ID)));
		verify(operationCourseRepository).save(argThat((ServerOperationCourse link) ->
				link.getOperationId().equals(OP_ID) && link.getCourseId().equals(COURSE_ID)));
	}

	@Test
	void requestScan_notOwner_throws404() {
		when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID))
				.thenReturn(Optional.empty());

		ResponseStatusException ex = assertThrows(ResponseStatusException.class,
				() -> service.requestScan(COURSE_ID, TEACHER_ID));
		assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode());
	}

	// --- ingest ---

	@Test
	void ingest_assignmentSubmitted_upsertsRow() {
		when(userRepository.findByUsername("ann")).thenReturn(Optional.of(student("ann", STUDENT_ID)));
		when(submissionRepository.findByAssignmentIdAndStudentId(ASSIGNMENT_ID, STUDENT_ID))
				.thenReturn(Optional.empty());

		service.ingest(OP_ID, request(assignmentEntry("ann", true)));

		verify(submissionRepository).save(argThat((Submission s) ->
				ASSIGNMENT_ID.equals(s.getAssignmentId())
						&& STUDENT_ID.equals(s.getStudentId())
						&& SUBMITTED_AT.equals(s.getSubmittedAt())));
	}

	@Test
	void ingest_twice_isIdempotent() {
		when(userRepository.findByUsername("ann")).thenReturn(Optional.of(student("ann", STUDENT_ID)));
		Submission existing = Submission.forAssignment(ASSIGNMENT_ID, STUDENT_ID, "/old",
				Instant.parse("2026-12-19T09:00:00Z"));
		when(submissionRepository.findByAssignmentIdAndStudentId(ASSIGNMENT_ID, STUDENT_ID))
				.thenReturn(Optional.of(existing));

		service.ingest(OP_ID, request(assignmentEntry("ann", true)));

		// Updates the existing row in place; no second row is created.
		verify(submissionRepository).save(argThat((Submission s) ->
				s == existing && SUBMITTED_AT.equals(s.getSubmittedAt())));
	}

	@Test
	void ingest_resolvesByStableId_notSlug() {
		// Two results key on distinct assignment UUIDs (slugs could collide, ids cannot).
		UUID otherAssignment = UUID.randomUUID();
		UUID otherStudent = UUID.randomUUID();
		when(userRepository.findByUsername("ann")).thenReturn(Optional.of(student("ann", STUDENT_ID)));
		when(userRepository.findByUsername("bob")).thenReturn(Optional.of(student("bob", otherStudent)));
		when(submissionRepository.findByAssignmentIdAndStudentId(any(), any()))
				.thenReturn(Optional.empty());

		service.ingest(OP_ID, request(
				assignmentEntry(ASSIGNMENT_ID, "ann", true),
				assignmentEntry(otherAssignment, "bob", true)));

		verify(submissionRepository).save(argThat((Submission s) ->
				ASSIGNMENT_ID.equals(s.getAssignmentId()) && STUDENT_ID.equals(s.getStudentId())));
		verify(submissionRepository).save(argThat((Submission s) ->
				otherAssignment.equals(s.getAssignmentId()) && otherStudent.equals(s.getStudentId())));
	}

	@Test
	void ingest_submittedFalse_clearsStaleRow() {
		when(userRepository.findByUsername("ann")).thenReturn(Optional.of(student("ann", STUDENT_ID)));
		Submission stale = Submission.forAssignment(ASSIGNMENT_ID, STUDENT_ID, "/old", SUBMITTED_AT);
		when(submissionRepository.findByAssignmentIdAndStudentId(ASSIGNMENT_ID, STUDENT_ID))
				.thenReturn(Optional.of(stale));

		service.ingest(OP_ID, request(assignmentEntry("ann", false)));

		verify(submissionRepository).delete(stale);
		verify(submissionRepository, never()).save(any());
	}

	@Test
	void ingest_teamSubmitted_upsertsByProjectAndTeam() {
		when(submissionRepository.findByProjectIdAndTeamId(PROJECT_ID, TEAM_ID))
				.thenReturn(Optional.empty());

		service.ingest(OP_ID, request(teamEntry(true)));

		verify(submissionRepository).save(argThat((Submission s) ->
				PROJECT_ID.equals(s.getProjectId()) && TEAM_ID.equals(s.getTeamId())));
	}

	// --- helpers ---

	private static SubmissionScanResultRequest request(SubmissionScanResultRequest.Entry... entries) {
		return new SubmissionScanResultRequest(List.of(entries));
	}

	private static SubmissionScanResultRequest.Entry assignmentEntry(String login, boolean submitted) {
		return assignmentEntry(ASSIGNMENT_ID, login, submitted);
	}

	private static SubmissionScanResultRequest.Entry assignmentEntry(UUID assignmentId, String login,
			boolean submitted) {
		return new SubmissionScanResultRequest.Entry("assignment", assignmentId, login, null, null,
				submitted, submitted ? SUBMITTED_AT : null, submitted ? "/path" : null);
	}

	private static SubmissionScanResultRequest.Entry teamEntry(boolean submitted) {
		return new SubmissionScanResultRequest.Entry("project", null, null, PROJECT_ID, TEAM_ID,
				submitted, submitted ? SUBMITTED_AT : null, submitted ? "/path" : null);
	}

	private static User student(String username, UUID id) {
		User u = new User("F", "L", username + "@example.com", "x", UserRole.STUDENT,
				username, UserStatus.ACTIVE, "ADM-" + username, "2026");
		setId(u, id);
		return u;
	}

	private static void setId(Object target, UUID id) {
		try {
			java.lang.reflect.Field f = target.getClass().getDeclaredField("id");
			f.setAccessible(true);
			f.set(target, id);
		}
		catch (ReflectiveOperationException e) {
			throw new RuntimeException(e);
		}
	}
}
