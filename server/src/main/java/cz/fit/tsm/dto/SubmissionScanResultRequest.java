package cz.fit.tsm.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Structured scan result POSTed by the client to the dedicated scan-result
 * endpoint (Q8). Keyed on <em>stable ids</em> (+ student login within an
 * assignment) so ingest resolves the exact DB row despite one-way slugging.
 * Separate from {@link OperationExecutionFeedbackRequest} (that DTO is untouched).
 */
public record SubmissionScanResultRequest(@NotNull @Valid List<Entry> results) {

	/**
	 * One scanned folder.
	 *
	 * @param track         {@code "assignment"} or {@code "project"}
	 * @param assignmentId  set on the assignment track
	 * @param studentLogin  set on the assignment track (resolved to a student id at ingest)
	 * @param projectId     set on the project track
	 * @param teamId        set on the project track
	 * @param submitted     true when the folder exists and is non-empty
	 * @param submittedAt   newest content mtime (null when not submitted)
	 * @param storagePath   the scanned folder path (null when not submitted)
	 */
	public record Entry(
			String track,
			UUID assignmentId,
			String studentLogin,
			UUID projectId,
			UUID teamId,
			boolean submitted,
			Instant submittedAt,
			String storagePath) {
	}
}
