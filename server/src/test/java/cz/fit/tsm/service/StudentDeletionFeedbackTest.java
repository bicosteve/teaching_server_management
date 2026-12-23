package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.Enrollment;
import cz.fit.tsm.model.EnrollmentStatus;
import cz.fit.tsm.model.CourseStatus;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationCourse;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.ProjectRepository;
import cz.fit.tsm.repository.ServerOperationCourseRepository;
import cz.fit.tsm.repository.ServerOperationProjectRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.UserRepository;

/**
 * Tests for DELETE_STUDENTS feedback in {@link ServerOperationService}.
 * On success, reported logins whose OS accounts were actually deleted are
 * flipped INACTIVE + their enrollment row for the linked course is dropped.
 * The integrity gate ensures only MARKED_FOR_REMOVAL + enrolled users are flipped.
 * The user row is NEVER hard-deleted (audit/history invariant).
 */
class StudentDeletionFeedbackTest {

	private static final UUID OP_ID = UUID.randomUUID();
	private static final UUID COURSE_ID = UUID.randomUUID();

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
			Mockito.mock(AuditService.class),
				Mockito.mock(StudentEmailService.class),
				Mockito.mock(CourseArchiveView.class),
				Mockito.mock(PasswordResetTokenService.class),
				Mockito.mock(SshRecoveryEmailService.class),
				Mockito.mock(StudentProvisioningService.class),
				Mockito.mock(StudentProvisioningView.class));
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

	private ServerOperation approvedDeleteOp() {
		ServerOperation op = new ServerOperation(
			ServerOperationType.DELETE_STUDENTS,
			Map.of("logins", List.of("l1", "l2", "l3")),
			ServerOperationStatus.APPROVED,
			UUID.randomUUID());
		setIdViaReflection(op, OP_ID);
		return op;
	}

	private Course linkedCourse() {
		Course course = new Course(UUID.randomUUID(), "Test Course", "Desc", "2024", CourseStatus.APPROVED);
		setIdViaReflection(course, COURSE_ID);
		return course;
	}

	private User markedUser(String login) {
		User u = new User("First", "Last", login + "@test.com", "hash", UserRole.STUDENT, login, UserStatus.MARKED_FOR_REMOVAL);
		setIdViaReflection(u, UUID.randomUUID());
		return u;
	}

	@Test
	void success_partialProvisioned_onlyReportedUsersFlipped() {
		// Given: approved DELETE_STUDENTS op for {l1, l2, l3}
		ServerOperation op = approvedDeleteOp();
		Course course = linkedCourse();

		User l1 = markedUser("l1");
		UUID l1Id = l1.getId();
		User l2 = markedUser("l2");
		UUID l2Id = l2.getId();
		User l3 = markedUser("l3");

		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationCourseRepository.findByOperationId(OP_ID))
			.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));

		when(userRepository.findByUsername("l1")).thenReturn(Optional.of(l1));
		when(userRepository.findByUsername("l2")).thenReturn(Optional.of(l2));
		when(enrollmentRepository.existsByCourseIdAndStudentId(COURSE_ID, l1Id)).thenReturn(true);
		when(enrollmentRepository.existsByCourseIdAndStudentId(COURSE_ID, l2Id)).thenReturn(true);
		Enrollment e1 = new Enrollment(COURSE_ID, l1Id);
		Enrollment e2 = new Enrollment(COURSE_ID, l2Id);
		when(enrollmentRepository.findByCourseIdAndStudentId(COURSE_ID, l1Id)).thenReturn(Optional.of(e1));
		when(enrollmentRepository.findByCourseIdAndStudentId(COURSE_ID, l2Id)).thenReturn(Optional.of(e2));
		// l1, l2 are ACTIVE in no other course (mock default false) -> accounts deactivated.

		// When: client reports only l1 and l2 actually deleted
		service.reportExecutionFeedback(OP_ID, true, "ok", List.of("l1", "l2"));

		// Then: l1 and l2 accounts INACTIVE; enrollments WITHDRAWN (rows KEPT, not deleted).
		assertEquals(UserStatus.INACTIVE, l1.getStatus());
		assertEquals(UserStatus.INACTIVE, l2.getStatus());
		verify(userRepository).save(l1);
		verify(userRepository).save(l2);
		assertEquals(EnrollmentStatus.WITHDRAWN, e1.getStatus());
		assertEquals(EnrollmentStatus.WITHDRAWN, e2.getStatus());
		verify(enrollmentRepository).save(e1);
		verify(enrollmentRepository).save(e2);
		verify(enrollmentRepository, never()).deleteByCourseIdAndStudentId(any(), any());

		// l3 NOT touched — no deactivate, no save, no enrollment delete
		assertEquals(UserStatus.MARKED_FOR_REMOVAL, l3.getStatus());
		verify(userRepository, never()).save(argThat(u -> u.getStatus() == UserStatus.MARKED_FOR_REMOVAL && u.getUsername().equals("l3")));

		// Op is COMPLETED
		assertEquals(ServerOperationStatus.COMPLETED, op.getStatus());

		// NEVER hard-delete the user row
		verify(userRepository, never()).delete(any());
		verify(userRepository, never()).deleteById(any());
	}

	@Test
	void integrityGate_activeUser_skipped() {
		// Given: a reported login whose user is ACTIVE (not MARKED_FOR_REMOVAL)
		ServerOperation op = approvedDeleteOp();
		Course course = linkedCourse();

		User activeUser = new User("First", "Last", "lx@test.com", "hash", UserRole.STUDENT, "lx", UserStatus.ACTIVE);
		setIdViaReflection(activeUser, UUID.randomUUID());

		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationCourseRepository.findByOperationId(OP_ID))
			.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));
		when(userRepository.findByUsername("lx")).thenReturn(Optional.of(activeUser));

		// When: client reports lx deleted
		service.reportExecutionFeedback(OP_ID, true, "ok", List.of("lx"));

		// Then: activeUser is NOT deactivated, no enrollment delete
		assertEquals(UserStatus.ACTIVE, activeUser.getStatus());
		verify(userRepository, never()).save(activeUser);
		verify(enrollmentRepository, never()).deleteByCourseIdAndStudentId(any(), any());
		assertEquals(ServerOperationStatus.COMPLETED, op.getStatus());
	}

	@Test
	void integrityGate_markedButNotEnrolled_skipped() {
		// Given: a reported login that is MARKED but NOT enrolled in this course
		ServerOperation op = approvedDeleteOp();
		Course course = linkedCourse();

		User markedNotEnrolled = markedUser("ly");
		UUID lyId = markedNotEnrolled.getId();

		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationCourseRepository.findByOperationId(OP_ID))
			.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));
		when(userRepository.findByUsername("ly")).thenReturn(Optional.of(markedNotEnrolled));
		when(enrollmentRepository.existsByCourseIdAndStudentId(COURSE_ID, lyId)).thenReturn(false);

		// When
		service.reportExecutionFeedback(OP_ID, true, "ok", List.of("ly"));

		// Then: no deactivate, no enrollment delete
		assertEquals(UserStatus.MARKED_FOR_REMOVAL, markedNotEnrolled.getStatus());
		verify(userRepository, never()).save(markedNotEnrolled);
		verify(enrollmentRepository, never()).deleteByCourseIdAndStudentId(any(), any());
		assertEquals(ServerOperationStatus.COMPLETED, op.getStatus());
	}

	@Test
	void success_nullProvisionedLogins_nobodyFlipped() {
		// Given: approved DELETE_STUDENTS op
		ServerOperation op = approvedDeleteOp();
		Course course = linkedCourse();

		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationCourseRepository.findByOperationId(OP_ID))
			.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));

		// When: null provisionedLogins (null-means-nobody)
		service.reportExecutionFeedback(OP_ID, true, "ok", null);

		// Then: no user lookups, no deactivates, no enrollment deletes
		verify(userRepository, never()).findByUsername(any());
		verify(enrollmentRepository, never()).deleteByCourseIdAndStudentId(any(), any());
		assertEquals(ServerOperationStatus.COMPLETED, op.getStatus());
	}

	@Test
	void success_loginNotInDb_skipped() {
		// Given: a reported login that doesn't exist in the DB
		ServerOperation op = approvedDeleteOp();
		Course course = linkedCourse();

		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationCourseRepository.findByOperationId(OP_ID))
			.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));
		when(userRepository.findByUsername("ghost")).thenReturn(Optional.empty());

		// When
		service.reportExecutionFeedback(OP_ID, true, "ok", List.of("ghost"));

		// Then: no crash, no deactivates, no enrollment deletes
		verify(userRepository, never()).save(any());
		verify(enrollmentRepository, never()).deleteByCourseIdAndStudentId(any(), any());
		assertEquals(ServerOperationStatus.COMPLETED, op.getStatus());
	}

	@Test
	void failure_noUserChanges_opFailed() {
		// Given: approved DELETE_STUDENTS op
		ServerOperation op = approvedDeleteOp();

		User l1 = markedUser("l1");
		UUID l1Id = l1.getId();

		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationCourseRepository.findByOperationId(OP_ID))
			.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(linkedCourse()));
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));
		when(userRepository.findByUsername("l1")).thenReturn(Optional.of(l1));
		when(enrollmentRepository.existsByCourseIdAndStudentId(COURSE_ID, l1Id)).thenReturn(true);

		// When: failure feedback
		service.reportExecutionFeedback(OP_ID, false, "userdel failed", List.of("l1"));

		// Then: op FAILED, no user/enrollment changes
		assertEquals(ServerOperationStatus.FAILED, op.getStatus());
		verify(userRepository, never()).save(any());
		verify(enrollmentRepository, never()).deleteByCourseIdAndStudentId(any(), any());
		// User still MARKED_FOR_REMOVAL
		assertEquals(UserStatus.MARKED_FOR_REMOVAL, l1.getStatus());
		// NEVER hard-delete
		verify(userRepository, never()).delete(any());
		verify(userRepository, never()).deleteById(any());
	}

	@Test
	void success_emptyProvisioned_markCompleted() {
		// Given: approved DELETE_STUDENTS op
		ServerOperation op = approvedDeleteOp();
		Course course = linkedCourse();

		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationCourseRepository.findByOperationId(OP_ID))
			.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));

		// When: empty provisionedLogins
		service.reportExecutionFeedback(OP_ID, true, "ok", List.of());

	// Then: markCompleted (not markFailed)
		assertEquals(ServerOperationStatus.COMPLETED, op.getStatus());
	}

	private static final UUID OTHER_COURSE_ID = UUID.randomUUID();

	@Test
	void integrityGate_markedUserEnrolledInDifferentCourse_skipped() {
		// Given: a MARKED user enrolled in a DIFFERENT course than the op's linked course.
		// The enrollment check is course-scoped — this user must NOT be deactivated.
		ServerOperation op = approvedDeleteOp();
		Course course = linkedCourse();

		User otherCourseUser = markedUser("lz");
		UUID lzId = otherCourseUser.getId();

		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationCourseRepository.findByOperationId(OP_ID))
			.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));
		when(userRepository.findByUsername("lz")).thenReturn(Optional.of(otherCourseUser));
		// Enrolled in OTHER_COURSE_ID, NOT in COURSE_ID
		when(enrollmentRepository.existsByCourseIdAndStudentId(COURSE_ID, lzId)).thenReturn(false);

		// When: client reports lz deleted
		service.reportExecutionFeedback(OP_ID, true, "ok", List.of("lz"));

		// Then: NOT deactivated, no enrollment delete, no user row delete
		assertEquals(UserStatus.MARKED_FOR_REMOVAL, otherCourseUser.getStatus());
		verify(userRepository, never()).save(otherCourseUser);
		verify(enrollmentRepository, never()).deleteByCourseIdAndStudentId(any(), eq(lzId));
		verify(userRepository, never()).delete(any());
		verify(userRepository, never()).deleteById(any());
		assertEquals(ServerOperationStatus.COMPLETED, op.getStatus());
	}

	@Test
	void partialMutationOnException_commitsProcessedDeactivatesMarksFailed() {
		// Given: [l1, l2, l3] — l1 processes, l2 throws mid-loop, l3 never reached.
		// l1's deactivation + enrollment drop must COMMIT (op FAILED, no rollback).
		ServerOperation op = approvedDeleteOp();
		Course course = linkedCourse();

		User l1 = markedUser("l1");
		UUID l1Id = l1.getId();

		when(serverOperationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(serverOperationCourseRepository.findByOperationId(OP_ID))
			.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));
		when(serverOperationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));

		when(userRepository.findByUsername("l1")).thenReturn(Optional.of(l1));
		when(enrollmentRepository.existsByCourseIdAndStudentId(COURSE_ID, l1Id)).thenReturn(true);
		Enrollment e1 = new Enrollment(COURSE_ID, l1Id);
		when(enrollmentRepository.findByCourseIdAndStudentId(COURSE_ID, l1Id)).thenReturn(Optional.of(e1));
		when(userRepository.findByUsername("l2")).thenThrow(new RuntimeException("boom"));

		// When: client reports all three
		service.reportExecutionFeedback(OP_ID, true, "ok", List.of("l1", "l2", "l3"));

		// Then: l1 deactivated + enrollment WITHDRAWN (committed despite failure; row kept)
		assertEquals(UserStatus.INACTIVE, l1.getStatus());
		verify(userRepository).save(l1);
		assertEquals(EnrollmentStatus.WITHDRAWN, e1.getStatus());
		verify(enrollmentRepository).save(e1);
		verify(enrollmentRepository, never()).deleteByCourseIdAndStudentId(any(), any());

		// l2 never saved (it threw), l3 never reached
		verify(userRepository, never()).findByUsername("l3");

		// Op is FAILED (not COMPLETED)
		assertEquals(ServerOperationStatus.FAILED, op.getStatus());

		// NEVER hard-delete even on failure
		verify(userRepository, never()).delete(any());
		verify(userRepository, never()).deleteById(any());
	}
}
