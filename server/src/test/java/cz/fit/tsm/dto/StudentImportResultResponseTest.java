package cz.fit.tsm.dto;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

/** Task 4 additive response contract: queue id does not disturb web counts/diff. */
class StudentImportResultResponseTest {

	@Test
	void provisioningOperationIdIsAdditiveAndPreservedWithDiff() {
		List<StudentImportRowOutcome> rows = List.of(
				new StudentImportRowOutcome(1, ImportOutcome.CREATED, "f1.import.row.created", "sam"));
		StudentImportDiff diff = new StudentImportDiff(List.of(), List.of(), List.of(), List.of());
		StudentImportResultResponse base = StudentImportResultResponse.from(rows);
		assertNull(base.provisioningOperationId());

		StudentImportResultResponse withDiff = base.withDiff(diff);
		assertNull(withDiff.provisioningOperationId());
		assertEquals(diff, withDiff.diff());
		assertEquals(base.rows(), withDiff.rows());

		UUID operationId = UUID.randomUUID();
		StudentImportResultResponse queued = withDiff.withProvisioningOperationId(operationId);
		assertEquals(operationId, queued.provisioningOperationId());
		assertEquals(withDiff.created(), queued.created());
		assertEquals(withDiff.updated(), queued.updated());
		assertEquals(withDiff.alreadyEnrolled(), queued.alreadyEnrolled());
		assertEquals(withDiff.pending(), queued.pending());
		assertEquals(withDiff.errors(), queued.errors());
		assertEquals(withDiff.rows(), queued.rows());
		assertEquals(diff, queued.diff());

		// Seven-argument compatibility constructor remains available for legacy callers.
		StudentImportResultResponse legacy = new StudentImportResultResponse(
				withDiff.created(), withDiff.updated(), withDiff.alreadyEnrolled(), withDiff.pending(),
				withDiff.errors(), rows, diff);
		assertNull(legacy.provisioningOperationId());
		assertEquals(diff, legacy.diff());
	}
}
