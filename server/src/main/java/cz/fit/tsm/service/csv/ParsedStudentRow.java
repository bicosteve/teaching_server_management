package cz.fit.tsm.service.csv;

/**
 * One validated student row parsed from an admissions import CSV. {@code rowNumber}
 * is the 1-based line number of the data row as it appeared in the file (the header
 * is not counted), used for the per-row error report.
 *
 * <p>Identity is keyed on {@code admissionNumber} (C4). {@code login} is DERIVED
 * from the email local-part by the parser, not read from a column. {@code sinceWhen}
 * is the admissions "year joined" value, stored for reporting.
 */
public record ParsedStudentRow(int rowNumber, String firstName, String lastName, String admissionNumber,
		String email, String login, String sinceWhen) {
}
