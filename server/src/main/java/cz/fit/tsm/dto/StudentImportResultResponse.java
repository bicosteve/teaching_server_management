package cz.fit.tsm.dto;

import java.util.List;
import java.util.UUID;

import cz.fit.tsm.dto.StudentImportDiff;

/**
 * Summary of a student CSV import: the counts by outcome and the per-row
 * outcomes. Deliberately carries no plaintext passwords — new students receive
 * a one-time set-password link instead (PR #18 C3).
 *
 * <p>Used both as an upload PREVIEW (valid rows counted as {@code pending},
 * awaiting admin approval) and as the EXECUTION result after approval (rows
 * counted as {@code created}/{@code updated}/etc.).
 */
public record StudentImportResultResponse(
    int created,
    int updated,
    int alreadyEnrolled,
    int pending,
    int errors,
    List<StudentImportRowOutcome> rows,
 StudentImportDiff diff,
 UUID provisioningOperationId) {

    /**
     * Seven-argument compatibility constructor (no OS provisioning queue yet).
     */
    public StudentImportResultResponse(int created, int updated, int alreadyEnrolled, int pending,
            int errors, List<StudentImportRowOutcome> rows, StudentImportDiff diff) {
        this(created, updated, alreadyEnrolled, pending, errors, rows, diff, null);
    }

    /**
     * Builds the response from the per-row outcomes, deriving the counts.
     * {@code updated} counts both UPDATED_ENROLLED and UPDATED_ALREADY_ENROLLED;
     * {@code pending} counts rows validated but not yet applied (upload preview).
     */
    public static StudentImportResultResponse from(List<StudentImportRowOutcome> rows) {
        int created = 0;
        int updated = 0;
        int alreadyEnrolled = 0;
        int pending = 0;
        int errors = 0;
        for (StudentImportRowOutcome row : rows) {
            switch (row.outcome()) {
                case CREATED -> created++;
                case UPDATED_ENROLLED, UPDATED_ALREADY_ENROLLED -> updated++;
                case ALREADY_ENROLLED -> alreadyEnrolled++;
                case PENDING -> pending++;
                case ERROR -> errors++;
            }
        }
        return new StudentImportResultResponse(created, updated, alreadyEnrolled, pending, errors, List.copyOf(rows), null, null);
    }

 /**
  * Returns a copy of this response with the given diff attached (used for preview responses).
  */
 public StudentImportResultResponse withDiff(StudentImportDiff diff) {
  return new StudentImportResultResponse(created, updated, alreadyEnrolled, pending, errors, rows, diff,
          provisioningOperationId);
 }

 /**
  * Returns a copy of this response carrying the queued Linux provisioning
  * operation id (null when no eligible row queued OS work).
  */
 public StudentImportResultResponse withProvisioningOperationId(UUID provisioningOperationId) {
  return new StudentImportResultResponse(created, updated, alreadyEnrolled, pending, errors, rows, diff,
          provisioningOperationId);
 }
}
