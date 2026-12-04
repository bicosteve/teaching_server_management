package cz.fit.tsm.dto;

import java.util.List;

/**
 * Summary of a student CSV import: the counts by outcome and the per-row
 * outcomes. Deliberately carries no plaintext passwords — those live only in
 * the session-held credentials file (Task 5).
 */
public record StudentImportResultResponse(
        int created,
        int updated,
        int alreadyEnrolled,
        int errors,
        List<StudentImportRowOutcome> rows) {

    /**
     * Builds the response from the per-row outcomes, deriving the counts.
     * {@code updated} counts both UPDATED_ENROLLED and UPDATED_ALREADY_ENROLLED.
     */
    public static StudentImportResultResponse from(List<StudentImportRowOutcome> rows) {
        int created = 0;
        int updated = 0;
        int alreadyEnrolled = 0;
        int errors = 0;
        for (StudentImportRowOutcome row : rows) {
            switch (row.outcome()) {
                case CREATED -> created++;
                case UPDATED_ENROLLED, UPDATED_ALREADY_ENROLLED -> updated++;
                case ALREADY_ENROLLED -> alreadyEnrolled++;
                case ERROR -> errors++;
            }
        }
        return new StudentImportResultResponse(created, updated, alreadyEnrolled, errors, List.copyOf(rows));
    }
}
