package cz.fit.tsm.service.csv;

import java.util.List;

/**
 * Result of parsing a team import CSV (F7): the rows that passed validation and
 * the per-row errors for those that did not. Good rows are returned even when
 * some rows failed, so a partial import can proceed.
 */
public record ParsedTeamCsv(List<ParsedTeamRow> validRows, List<RowError> errors) {
}
