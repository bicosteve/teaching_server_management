package cz.fit.tsm.service.csv;

/**
 * Thrown when an import CSV cannot be parsed at all — the header row is missing
 * or unrecognised. This is a whole-file failure, distinct from per-row
 * validation errors which are collected into {@link ParsedStudentCsv#errors()}.
 */
public class CsvFormatException extends RuntimeException {

    public CsvFormatException(String message) {
        super(message);
    }

    public CsvFormatException(String message, Throwable cause) {
        super(message, cause);
    }
}
