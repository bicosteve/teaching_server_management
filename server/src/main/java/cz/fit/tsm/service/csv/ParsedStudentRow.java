package cz.fit.tsm.service.csv;

/**
 * One validated student row parsed from an import CSV. {@code rowNumber} is the
 * 1-based line number of the data row as it appeared in the file (the header is
 * not counted), used for the per-row error report.
 */
public record ParsedStudentRow(int rowNumber, String firstName, String lastName, String email, String login) {
}
