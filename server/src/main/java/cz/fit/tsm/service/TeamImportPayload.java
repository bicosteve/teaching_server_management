package cz.fit.tsm.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import cz.fit.tsm.service.csv.ParsedTeamCsv;
import cz.fit.tsm.service.csv.ParsedTeamRow;
import cz.fit.tsm.service.csv.RowError;

/**
 * Codec between a parsed+validated team import CSV and the JSON-safe {@code Map}
 * stored in a PENDING {@code IMPORT_TEAMS} operation's {@code jsonb} payload
 * (F7). The upload validates and enqueues; the Linux groups are created only
 * when an admin approves, so the validated rows and parse errors must survive a
 * database round-trip.
 *
 * <p>Rows and errors are encoded positionally as {@code List<List<Object>>} to
 * keep the payload compact and to use only types a {@code jsonb} map round-trips
 * cleanly (String, Number, List, Map). Decoding is tolerant of numbers arriving
 * as {@code Integer} or {@code Long}.
 *
 * <p>Unlike the student codec, there is no provisioning projection here: the
 * teams provisioning block is resolved live from the database by the serializer
 * (so group logins reflect the current DB state), not from the stored payload.
 */
public final class TeamImportPayload {

    private static final String ROWS = "rows";
    private static final String ERRORS = "errors";

    private TeamImportPayload() {
    }

    public static Map<String, Object> encode(ParsedTeamCsv parsed) {
        List<Object> rows = new ArrayList<>();
        for (ParsedTeamRow row : parsed.validRows()) {
            // Positional, team_name and admission_number included so an approved
            // import keeps its group label and identity key across the jsonb
            // round-trip. Arrays.asList (not List.of) so a null field never NPEs
            // the encode; the decode side is already null-tolerant (stringAt).
            rows.add(Arrays.asList(row.rowNumber(), row.teamName(), row.admissionNumber()));
        }
        List<Object> errors = new ArrayList<>();
        for (RowError error : parsed.errors()) {
            errors.add(List.of(error.rowNumber(), error.messageKey()));
        }
        return Map.of(ROWS, rows, ERRORS, errors);
    }

    public static List<ParsedTeamRow> decodeRows(Map<String, Object> payload) {
        List<ParsedTeamRow> result = new ArrayList<>();
        for (List<Object> row : rawList(payload, ROWS)) {
            result.add(new ParsedTeamRow(
                    intAt(row, 0),
                    stringAt(row, 1),
                    stringAt(row, 2)));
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
}
