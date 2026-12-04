package cz.fit.tsm.service.csv;

import java.util.List;

/**
 * Result of parsing an import CSV: the rows that passed validation and the
 * per-row errors for those that did not. Good rows are returned even when some
 * rows failed, so a partial import can proceed.
 */
public record ParsedStudentCsv(List<ParsedStudentRow> validRows, List<RowError> errors) {
}
