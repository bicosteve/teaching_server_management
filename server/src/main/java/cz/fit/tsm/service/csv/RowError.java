package cz.fit.tsm.service.csv;

/**
 * A single rejected row in an import CSV. {@code messageKey} is an i18n key
 * (e.g. {@code f1.import.row.invalidEmail}) resolved for display in the UI.
 */
public record RowError(int rowNumber, String messageKey) {
}
