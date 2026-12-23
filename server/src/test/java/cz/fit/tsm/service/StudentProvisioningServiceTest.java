package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.CourseStatus;
import cz.fit.tsm.model.Enrollment;
import cz.fit.tsm.model.EnrollmentStatus;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationCourse;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.ServerOperationCourseRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.UserRepository;
import jakarta.persistence.EntityManager;

class StudentProvisioningServiceTest {

	private static final ObjectMapper JSON = new ObjectMapper();
	private static final UUID COURSE_ID = UUID.randomUUID();
	private static final UUID TEACHER_ID = UUID.randomUUID();
	private static final UUID ADMIN_ID = UUID.randomUUID();
	private static final UUID REGISTRATION_ID = UUID.randomUUID();
	private static final UUID OP_ID = UUID.randomUUID();
	private static final UUID ALICE_ID = UUID.randomUUID();
	private static final UUID BOB_ID = UUID.randomUUID();

	private ServerOperationRepository operationRepository;
	private ServerOperationCourseRepository operationCourseRepository;
	private CourseRepository courseRepository;
	private UserRepository userRepository;
	private EnrollmentRepository enrollmentRepository;
	private StudentProvisioningView view;
	private CourseMutationGuard courseMutationGuard;
	private EntityManager entityManager;
	private StudentProvisioningService service;
	private Course course;

	@BeforeEach
	void setUp() {
		operationRepository = mock(ServerOperationRepository.class);
		operationCourseRepository = mock(ServerOperationCourseRepository.class);
		courseRepository = mock(CourseRepository.class);
		userRepository = mock(UserRepository.class);
		enrollmentRepository = mock(EnrollmentRepository.class);
		view = mock(StudentProvisioningView.class);
		courseMutationGuard = mock(CourseMutationGuard.class);
		entityManager = mock(EntityManager.class);
		service = new StudentProvisioningService(operationRepository, operationCourseRepository, courseRepository,
				userRepository, enrollmentRepository, view, courseMutationGuard, entityManager);
		course = new Course(TEACHER_ID, "Course", "desc", "2025-2026", CourseStatus.SYNCED);
		setId(course, "id", COURSE_ID);
	}

	private static void setId(Object target, String field, UUID id) {
		try {
			java.lang.reflect.Field f = target.getClass().getDeclaredField(field);
			f.setAccessible(true);
			f.set(target, id);
		} catch (ReflectiveOperationException e) {
			throw new RuntimeException(e);
		}
	}

	private User student(UUID id, String login, UserStatus status) {
		User user = new User("First", "Last", login + "@example.com", "hash", UserRole.STUDENT, login, status);
		setId(user, "id", id);
		return user;
	}

	private static ServerOperation op(ServerOperationType type, Map<String, Object> payload) {
		ServerOperation op = new ServerOperation(type, payload, ServerOperationStatus.APPROVED, TEACHER_ID);
		op.markApproved(ADMIN_ID);
		setId(op, "id", OP_ID);
		return op;
	}

	private StudentProvisioningView.Snapshot snapshot(List<StudentProvisioningPayload.Target> eligible,
			List<String> confirmedRequested) {
		return new StudentProvisioningView.Snapshot(COURSE_ID, "Course", "2025-2026",
				List.of(new StudentProvisioningPayload.Target(ALICE_ID, "alice"),
						new StudentProvisioningPayload.Target(BOB_ID, "bob")),
				eligible, Map.of(), null);
	}

	// ── enqueueRegistered ───────────────────────────────────────────────

	@Test
	void enqueueRegisteredCreatesPendingOperationAndCourseLink() {
		when(userRepository.findByUsername("alice")).thenReturn(Optional.of(student(ALICE_ID, "alice", UserStatus.ACTIVE)));
		when(userRepository.findByUsername("bob")).thenReturn(Optional.of(student(BOB_ID, "bob", UserStatus.ACTIVE)));
		when(operationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> {
			ServerOperation saved = inv.getArgument(0);
			setId(saved, "id", OP_ID);
			return saved;
		});

		Optional<ServerOperation> saved = service.enqueueRegistered(COURSE_ID, TEACHER_ID, REGISTRATION_ID,
				List.of("alice", "bob"));

		assertTrue(saved.isPresent());
		ServerOperation op = saved.get();
		assertEquals(ServerOperationType.PROVISION_STUDENTS, op.getType());
		assertEquals(ServerOperationStatus.PENDING, op.getStatus());
		assertEquals(TEACHER_ID, op.getRequestedBy());
		assertEquals(List.of(new StudentProvisioningPayload.Target(ALICE_ID, "alice"),
				new StudentProvisioningPayload.Target(BOB_ID, "bob")),
				StudentProvisioningPayload.decode(op.getPayload()));
		assertEquals(REGISTRATION_ID, StudentProvisioningPayload.sourceRegistrationId(op.getPayload()));
		verify(operationCourseRepository).save(any(ServerOperationCourse.class));
		verifyNoInteractions(courseRepository);
	}

	@Test
	void enqueueRegisteredWithNoSuccessfulLoginsIsNoOp() {
		assertEquals(Optional.empty(), service.enqueueRegistered(COURSE_ID, TEACHER_ID, REGISTRATION_ID, List.of()));
		assertEquals(Optional.empty(),
				service.enqueueRegistered(COURSE_ID, TEACHER_ID, REGISTRATION_ID, null));
		verifyNoInteractions(operationRepository, operationCourseRepository, userRepository);
	}

	@Test
	void enqueueRegisteredFailsClosedOnMissingOrDuplicateIdentities() {
		when(userRepository.findByUsername("ghost")).thenReturn(Optional.empty());
		assertThrows(IllegalStateException.class,
				() -> service.enqueueRegistered(COURSE_ID, TEACHER_ID, REGISTRATION_ID, List.of("ghost")));
		verify(operationRepository, never()).save(any());

		when(userRepository.findByUsername("alice"))
				.thenReturn(Optional.of(student(ALICE_ID, "alice", UserStatus.ACTIVE)));
		assertThrows(IllegalStateException.class,
				() -> service.enqueueRegistered(COURSE_ID, TEACHER_ID, REGISTRATION_ID, List.of("alice", "alice")));
		assertThrows(IllegalStateException.class,
				() -> service.enqueueRegistered(COURSE_ID, TEACHER_ID, REGISTRATION_ID, List.of("Bad Login")));
		verify(operationRepository, never()).save(any());
	}

	// ── requestRecovery ─────────────────────────────────────────────────

	private void stubRecoveryCourse() {
		when(courseRepository.lockById(COURSE_ID)).thenReturn(Optional.of(course));
		when(operationRepository.existsOfTypeWithStatusInForCourse(eq(ServerOperationType.PROVISION_STUDENTS),
				eq(COURSE_ID), anyCollection())).thenReturn(false);
	}

	@Test
	void recoverySnapshotsActiveStudentRosterWithNoSourceRegistration() {
		stubRecoveryCourse();
		Enrollment enrollment = new Enrollment(COURSE_ID, ALICE_ID);
		when(enrollmentRepository.findByCourseIdAndStatus(COURSE_ID, EnrollmentStatus.ACTIVE))
				.thenReturn(List.of(enrollment));
		when(userRepository.findById(ALICE_ID))
				.thenReturn(Optional.of(student(ALICE_ID, "alice", UserStatus.ACTIVE)));
		when(operationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> {
			ServerOperation saved = inv.getArgument(0);
			setId(saved, "id", OP_ID);
			return saved;
		});

		ServerOperation op = service.requestRecovery(COURSE_ID, TEACHER_ID);

		assertEquals(ServerOperationType.PROVISION_STUDENTS, op.getType());
		assertEquals(ServerOperationStatus.PENDING, op.getStatus());
		assertEquals(TEACHER_ID, op.getRequestedBy());
		assertEquals(List.of(new StudentProvisioningPayload.Target(ALICE_ID, "alice")),
				StudentProvisioningPayload.decode(op.getPayload()));
		assertNull(StudentProvisioningPayload.sourceRegistrationId(op.getPayload()));
		verify(courseMutationGuard).assertCourseMutable(course);
		verify(operationCourseRepository).save(any(ServerOperationCourse.class));
		verify(courseRepository, never()).save(any());
		verify(userRepository, never()).save(any());
		verify(enrollmentRepository, never()).save(any());
	}

	@Test
	void recoveryRejectsWrongOwnerArchivedOrInFlightDuplicate() {
		when(courseRepository.lockById(COURSE_ID)).thenReturn(Optional.of(course));
		ResponseStatusException wrongOwner = assertThrows(ResponseStatusException.class,
				() -> service.requestRecovery(COURSE_ID, UUID.randomUUID()));
		assertEquals(HttpStatus.NOT_FOUND, wrongOwner.getStatusCode());
		verify(operationRepository, never()).save(any());

		org.mockito.Mockito.doThrow(new ResponseStatusException(HttpStatus.CONFLICT, "archived"))
				.when(courseMutationGuard).assertCourseMutable(course);
		ResponseStatusException archived = assertThrows(ResponseStatusException.class,
				() -> service.requestRecovery(COURSE_ID, TEACHER_ID));
		assertEquals(HttpStatus.CONFLICT, archived.getStatusCode());

		org.mockito.Mockito.reset(courseMutationGuard);
		when(operationRepository.existsOfTypeWithStatusInForCourse(eq(ServerOperationType.PROVISION_STUDENTS),
				eq(COURSE_ID), anyCollection())).thenReturn(true);
		ResponseStatusException duplicate = assertThrows(ResponseStatusException.class,
				() -> service.requestRecovery(COURSE_ID, TEACHER_ID));
		assertEquals(HttpStatus.CONFLICT, duplicate.getStatusCode());
		verify(operationRepository, never()).save(any());
	}

	@Test
	void recoveryRejectsEmptyOrNonEligibleRoster() {
		stubRecoveryCourse();
		when(enrollmentRepository.findByCourseIdAndStatus(COURSE_ID, EnrollmentStatus.ACTIVE)).thenReturn(List.of());
		ResponseStatusException empty = assertThrows(ResponseStatusException.class,
				() -> service.requestRecovery(COURSE_ID, TEACHER_ID));
		assertEquals(HttpStatus.CONFLICT, empty.getStatusCode());

		Enrollment enrollment = new Enrollment(COURSE_ID, ALICE_ID);
		when(enrollmentRepository.findByCourseIdAndStatus(COURSE_ID, EnrollmentStatus.ACTIVE))
				.thenReturn(List.of(enrollment));
		when(userRepository.findById(ALICE_ID))
				.thenReturn(Optional.of(student(ALICE_ID, "alice", UserStatus.INACTIVE)));
		assertThrows(ResponseStatusException.class, () -> service.requestRecovery(COURSE_ID, TEACHER_ID));
		verify(operationRepository, never()).save(any());
	}

	// ── applyFeedback ───────────────────────────────────────────────────

	private ServerOperation stubApplyFeedback(String statusValue, StudentProvisioningView.Snapshot resolved) {
		Map<String, Object> payload = StudentProvisioningPayload.encode(REGISTRATION_ID,
				List.of(new StudentProvisioningPayload.Target(ALICE_ID, "alice"),
						new StudentProvisioningPayload.Target(BOB_ID, "bob")));
		ServerOperation op = op(ServerOperationType.PROVISION_STUDENTS, payload);
		when(operationCourseRepository.findByOperationId(OP_ID))
				.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(courseRepository.lockById(COURSE_ID)).thenReturn(Optional.of(course));
		when(operationRepository.lockStatusById(OP_ID)).thenReturn(Optional.of(statusValue));
		when(operationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(view.resolve(eq(COURSE_ID), any())).thenReturn(resolved);
		return op;
	}

	@Test
	void feedbackLocksCourseThenOperationAndCompletesOnlyWhenEligibleSetConfirmed() throws Exception {
		ServerOperation op = stubApplyFeedback("APPROVED",
				snapshot(List.of(new StudentProvisioningPayload.Target(ALICE_ID, "alice"),
						new StudentProvisioningPayload.Target(BOB_ID, "bob")), List.of()));

		service.applyFeedback(OP_ID, true, "Provisioned 2/2", List.of("alice", "bob"));

		InOrder order = inOrder(courseRepository, operationRepository);
		order.verify(courseRepository).lockById(COURSE_ID);
		order.verify(operationRepository).lockStatusById(OP_ID);
		verify(entityManager).refresh(course);
		verify(entityManager).refresh(op);
		assertEquals(ServerOperationStatus.COMPLETED, op.getStatus());
		JsonNode json = JSON.readTree(op.getExecutionResult());
		assertEquals("student_provisioning", json.get("kind").asText());
		assertTrue(json.get("completed").asBoolean());
		verify(operationRepository).save(op);
		verify(courseRepository, never()).save(any());
		verify(userRepository, never()).save(any());
		verify(enrollmentRepository, never()).save(any());
	}

	@Test
	void feedbackExplicitFailureMarksFailedAndWritesStructuredPartialResult() throws Exception {
		ServerOperation op = stubApplyFeedback("APPROVED",
				snapshot(List.of(new StudentProvisioningPayload.Target(ALICE_ID, "alice"),
						new StudentProvisioningPayload.Target(BOB_ID, "bob")), List.of()));

		service.applyFeedback(OP_ID, false, "usermod failed", List.of("alice"));

		assertEquals(ServerOperationStatus.FAILED, op.getStatus());
		JsonNode json = JSON.readTree(op.getExecutionResult());
		assertFalse(json.get("completed").asBoolean());
		assertEquals("[\"alice\"]", json.get("confirmed").toString());
		assertEquals("[\"bob\"]", json.get("unconfirmed").toString());
		verify(courseRepository, never()).save(any());
		verify(userRepository, never()).save(any());
		verify(enrollmentRepository, never()).save(any());
	}

	@Test
	void feedbackOnBlockedCourseMarksFailed() throws Exception {
		ServerOperation op = stubApplyFeedback("APPROVED",
				new StudentProvisioningView.Snapshot(COURSE_ID, "Course", "2025-2026", List.of(), List.of(), Map.of(),
						"course_archived"));

		service.applyFeedback(OP_ID, true, "ok", List.of());

		assertEquals(ServerOperationStatus.FAILED, op.getStatus());
		assertEquals("course_archived", JSON.readTree(op.getExecutionResult()).get("reason").asText());
	}

	@Test
	void repeatedOrConcurrentFeedbackForTerminalOperationIsRejectedWithoutWrites() {
		stubApplyFeedback("COMPLETED",
				snapshot(List.of(new StudentProvisioningPayload.Target(ALICE_ID, "alice")), List.of()));

		ResponseStatusException conflict = assertThrows(ResponseStatusException.class,
				() -> service.applyFeedback(OP_ID, true, "ok", List.of("alice")));

		assertEquals(HttpStatus.CONFLICT, conflict.getStatusCode());
		verify(operationRepository, never()).save(any());
	}

	@Test
	void missingCourseLinkFailsOperationWithInvalidConfiguration() throws Exception {
		Map<String, Object> payload = Map.of("version", 1, "targets", List.of());
		ServerOperation op = op(ServerOperationType.PROVISION_STUDENTS, payload);
		when(operationCourseRepository.findByOperationId(OP_ID)).thenReturn(Optional.empty());
		when(operationRepository.lockStatusById(OP_ID)).thenReturn(Optional.of("APPROVED"));
		when(operationRepository.findById(OP_ID)).thenReturn(Optional.of(op));

		service.applyFeedback(OP_ID, true, "ok", List.of());

		assertEquals(ServerOperationStatus.FAILED, op.getStatus());
		assertEquals("invalid_target_configuration",
				JSON.readTree(op.getExecutionResult()).get("reason").asText());
		verify(courseRepository, never()).lockById(any());
		verify(operationRepository).save(op);
	}
}
