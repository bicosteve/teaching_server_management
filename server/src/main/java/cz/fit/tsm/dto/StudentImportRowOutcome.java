package cz.fit.tsm.dto;

/**
 * Per-row result of a student CSV import, for the UI's outcome table.
 * {@code messageKey} is an i18n key describing the outcome or error;
 * {@code login} is the row's login (null for rows that failed before a login
 * was established).
 */
public record StudentImportRowOutcome(int rowNumber, ImportOutcome outcome, String messageKey, String login) {
}
