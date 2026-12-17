package cz.fit.tsm.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import cz.fit.tsm.service.csv.ParsedStudentCsv;
import cz.fit.tsm.service.csv.ParsedStudentRow;
import cz.fit.tsm.service.csv.RowError;

/**
 * Codec between a parsed+validated import CSV and the JSON-safe {@code Map} stored
 * in a PENDING {@code IMPORT_STUDENTS} operation's {@code jsonb} payload (PR #18
 * C1). The upload validates and enqueues; the users are created only when an
 * admin approves, so the validated rows and parse errors must survive a database
 * round-trip.
 *
 * <p>Rows and errors are encoded positionally as {@code List<List<Object>>} to
 * keep the payload compact and to use only types a {@code jsonb} map round-trips
 * cleanly (String, Number, List, Map). Decoding is tolerant of numbers arriving
 * as {@code Integer} or {@code Long}.
 */
public final class StudentImportPayload {

	private static final String ROWS = "rows";
	private static final String ERRORS = "errors";

	private StudentImportPayload() {
	}

	public static Map<String, Object> encode(ParsedStudentCsv parsed) {
		List<Object> rows = new ArrayList<>();
		for (ParsedStudentRow row : parsed.validRows()) {
			// Positional, admission_number and since_when included so an approved
			// import keeps its identity key and year across the jsonb round-trip.
			// Arrays.asList (not List.of) so a null field never NPEs the encode; the
			// decode side is already null-tolerant (stringAt).
			rows.add(Arrays.asList(row.rowNumber(), row.firstName(), row.lastName(), row.admissionNumber(),
					row.email(), row.login(), row.sinceWhen()));
		}
		List<Object> errors = new ArrayList<>();
		for (RowError error : parsed.errors()) {
			errors.add(List.of(error.rowNumber(), error.messageKey()));
		}
		return Map.of(ROWS, rows, ERRORS, errors);
	}

	public static List<ParsedStudentRow> decodeRows(Map<String, Object> payload) {
		List<ParsedStudentRow> result = new ArrayList<>();
		for (List<Object> row : rawList(payload, ROWS)) {
			result.add(new ParsedStudentRow(
					intAt(row, 0),
					stringAt(row, 1),
					stringAt(row, 2),
					stringAt(row, 3),
					stringAt(row, 4),
					stringAt(row, 5),
					stringAt(row, 6)));
		}
		return result;
	}

	public static List<RowError> decodeErrors(Map<String, Object> payload) {
		List<RowError> result = new ArrayList<>();
		for (List<Object> error : rawList(payload, ERRORS)) {
			result.add(new RowError(intAt(error, 0), stringAt(error, 1)));
		}
		return result;
	}

	@SuppressWarnings("unchecked")
	private static List<List<Object>> rawList(Map<String, Object> payload, String key) {
		Object raw = payload.get(key);
		if (raw == null) {
			return List.of();
		}
		return (List<List<Object>>) raw;
	}

	private static int intAt(List<Object> items, int index) {
		return ((Number) items.get(index)).intValue();
	}

	private static String stringAt(List<Object> items, int index) {
		Object value = items.get(index);
		return value == null ? null : value.toString();
	}

	/**
	 * Build a compact list of provisioning-ready student entries (login,
	 * first_name, last_name only) from a previously-encoded import payload.
	 * Privacy: admission_number and email are deliberately excluded.
	 */
	public static List<Map<String, Object>> provisioningStudents(Map<String, Object> payload) {
		List<Map<String, Object>> result = new ArrayList<>();
		for (ParsedStudentRow row : decodeRows(payload)) {
			Map<String, Object> entry = new LinkedHashMap<>();
			entry.put("login", row.login());
			entry.put("first_name", row.firstName());
			entry.put("last_name", row.lastName());
			result.add(entry);
		}
		return result;
	}
}
