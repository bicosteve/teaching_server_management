package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import cz.fit.tsm.dto.IssuedCredential;
import cz.fit.tsm.dto.StudentImportResultResponse;
import cz.fit.tsm.dto.StudentImportRowOutcome;
import cz.fit.tsm.dto.ImportOutcome;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationCourse;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.ServerOperationCourseRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.UserRepository;

/**
 * Tests that approving an IMPORT_STUDENTS operation routes to the importer,
 * executes the import server-side, and marks the operation COMPLETED (PR #18 C1).
 */
class ServerOperationServiceImportTest {

	private static final UUID OP_ID = UUID.randomUUID();
	private static final UUID COURSE_ID = UUID.randomUUID();
	private static final UUID ADMIN_ID = UUID.randomUUID();

	private ServerOperationRepository operationRepository;
	private ServerOperationCourseRepository operationCourseRepository;
	private CourseRepository courseRepository;
	private UserRepository userRepository;
	private StudentImportService studentImportService;
	private ServerOperationService service;

	@BeforeEach
	void setUp() {
		operationRepository = Mockito.mock(ServerOperationRepository.class);
		operationCourseRepository = Mockito.mock(ServerOperationCourseRepository.class);
		courseRepository = Mockito.mock(CourseRepository.class);
		userRepository = Mockito.mock(UserRepository.class);
		studentImportService = Mockito.mock(StudentImportService.class);

		service = new ServerOperationService(operationRepository, operationCourseRepository,
				courseRepository, userRepository, studentImportService);

		when(operationRepository.save(any(ServerOperation.class))).thenAnswer(inv -> inv.getArgument(0));
	}

	private ServerOperation pendingImportOp() {
		return new ServerOperation(ServerOperationType.IMPORT_STUDENTS, java.util.Map.of(),
				ServerOperationStatus.PENDING, UUID.randomUUID());
	}

	@Test
	void approve_importStudents_executesAndMarksCompleted() {
		ServerOperation op = pendingImportOp();
		when(operationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(operationCourseRepository.findByOperationId(OP_ID))
				.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));

		StudentImportResultResponse response = StudentImportResultResponse.from(List.of(
				new StudentImportRowOutcome(1, ImportOutcome.CREATED, "f1.import.row.created", "ann")));
		when(studentImportService.executeApproved(eq(COURSE_ID), any()))
				.thenReturn(new StudentImportService.ImportExecutionResult(
						response, List.of(new IssuedCredential("ann", "http://localhost:8080/set-password?token=t"))));

		service.approve(OP_ID, ADMIN_ID);

		verify(studentImportService).executeApproved(eq(COURSE_ID), any());
		assertEquals(ServerOperationStatus.COMPLETED, op.getStatus());
	}

	@Test
	void approve_importStudents_executionThrows_marksFailed() {
		ServerOperation op = pendingImportOp();
		when(operationRepository.findById(OP_ID)).thenReturn(Optional.of(op));
		when(operationCourseRepository.findByOperationId(OP_ID))
				.thenReturn(Optional.of(new ServerOperationCourse(OP_ID, COURSE_ID)));
		when(studentImportService.executeApproved(eq(COURSE_ID), any()))
				.thenThrow(new RuntimeException("boom"));

		service.approve(OP_ID, ADMIN_ID);

		assertEquals(ServerOperationStatus.FAILED, op.getStatus());
	}

	/**
	 * Regression guard for the approval rollback bug (review H1): when the import
	 * fails mid-approval, {@code approve} must persist a FAILED operation instead
	 * of letting the failure mark the approval transaction rollback-only. That
	 * only holds if {@code StudentImportService.executeApproved} runs in its OWN
	 * transaction (REQUIRES_NEW), so its failure never poisons the caller's commit.
	 * A pure Mockito test can't exercise the real transaction manager, so we pin
	 * the propagation contract here; removing REQUIRES_NEW reintroduces the bug.
	 */
	@Test
	void executeApproved_isRequiresNew() throws NoSuchMethodException {
		org.springframework.transaction.annotation.Transactional tx =
				StudentImportService.class
						.getMethod("executeApproved", UUID.class, ServerOperation.class)
						.getAnnotation(org.springframework.transaction.annotation.Transactional.class);
		org.junit.jupiter.api.Assertions.assertNotNull(tx,
				"executeApproved must be @Transactional");
		assertEquals(org.springframework.transaction.annotation.Propagation.REQUIRES_NEW,
				tx.propagation(),
				"executeApproved must run in its own transaction so an import failure "
						+ "does not mark the approval transaction rollback-only (review H1)");
	}
}
