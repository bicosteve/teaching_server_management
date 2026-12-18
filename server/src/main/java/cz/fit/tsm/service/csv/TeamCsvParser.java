package cz.fit.tsm.service.csv;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PushbackReader;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.springframework.stereotype.Component;

/**
 * Parses and validates a team-assignment import CSV (F7).
 *
 * <p>Contract: UTF-8, comma-delimited, with the header
 * {@code team_name,admission_number} (case-insensitive, order-independent, and
 * tolerant of spaces vs. underscores — {@code "admission number"} matches
 * {@code admission_number}, matched by {@link #canonicalKey}). Extra columns are
 * ignored. Each team becomes one Linux group; the student is keyed on
 * {@code admission_number}.
 *
 * <p>Fully-blank rows are skipped. Each data row is validated; good rows are
 * returned in {@link ParsedTeamCsv#validRows()} and bad rows in
 * {@link ParsedTeamCsv#errors()} with an i18n message key. A row blank in either
 * field is reported as {@code f7.teamImport.row.missingField}. A student may be
 * assigned to exactly one team, so {@code admission_number} is de-duplicated
 * across the WHOLE file (across any team): the first occurrence wins and later
 * duplicates are reported as {@code f7.teamImport.row.duplicateAssignment}.
 * {@code team_name} is validated non-blank only — its slug legality is a
 * client-side concern (the group name is derived there). A missing required
 * header column is a whole-file failure ({@link CsvFormatException}).
 */
@Component
public class TeamCsvParser {

    private static final char BOM = '\ufeff';

    /**
     * Canonical names of the team-import columns. The header is matched by
     * {@link #canonicalKey} (lowercase, spaces and underscores removed), so
     * {@code "Team Name"}, {@code team_name}, and {@code "teamname"} all map to
     * the same required column. Extra columns in the file are ignored.
     */
    private static final String H_TEAM_NAME = "teamname";
    private static final String H_ADMISSION_NUMBER = "admissionnumber";

    private static final List<String> REQUIRED_HEADERS = List.of(
            H_TEAM_NAME, H_ADMISSION_NUMBER);

    public ParsedTeamCsv parse(InputStream in) {
        List<ParsedTeamRow> validRows = new ArrayList<>();
        List<RowError> errors = new ArrayList<>();
        Set<String> seenAdmissionNumbers = new HashSet<>();

        CSVFormat format = CSVFormat.DEFAULT.builder()
                .setHeader()
                .setSkipHeaderRecord(true)
                .setIgnoreEmptyLines(true)
                .setTrim(true)
                .build();

        try (Reader reader = stripBom(new InputStreamReader(in, StandardCharsets.UTF_8));
             CSVParser parser = CSVParser.parse(reader, format)) {

            HeaderMap header = requireHeader(parser);

            int rowNumber = 0;
            for (CSVRecord record : parser) {
                rowNumber++;
                String teamName = header.value(record, H_TEAM_NAME);
                String admissionNumber = header.value(record, H_ADMISSION_NUMBER);

                if (isBlank(teamName) && isBlank(admissionNumber)) {
                    // Fully blank row: skip silently, do not count as an error.
                    continue;
                }

                if (isBlank(teamName) || isBlank(admissionNumber)) {
                    errors.add(new RowError(rowNumber, "f7.teamImport.row.missingField"));
                    continue;
                }

                // A student may be assigned to exactly one team, so dedup the
                // file on admission_number across any team: first occurrence
                // wins, later occurrences are reported as duplicate assignments.
                if (!seenAdmissionNumbers.add(admissionNumber)) {
                    errors.add(new RowError(rowNumber, "f7.teamImport.row.duplicateAssignment"));
                    continue;
                }

                validRows.add(new ParsedTeamRow(rowNumber, teamName, admissionNumber));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read import CSV", e);
        }

        return new ParsedTeamCsv(validRows, errors);
    }

    /**
     * Resolves and validates the header row, mapping each required canonical
     * column to the raw header name present in the file so later lookups are
     * tolerant of case, spacing, and column order.
     *
     * @throws CsvFormatException if any required column is missing.
     */
    private static HeaderMap requireHeader(CSVParser parser) {
        java.util.Map<String, String> canonicalToRaw = new java.util.HashMap<>();
        for (String raw : parser.getHeaderNames()) {
            canonicalToRaw.putIfAbsent(canonicalKey(raw), raw);
        }
        List<String> missing = new ArrayList<>();
        for (String required : REQUIRED_HEADERS) {
            if (!canonicalToRaw.containsKey(required)) {
                missing.add(required);
            }
        }
        if (!missing.isEmpty()) {
            throw new CsvFormatException(
                    "CSV header must contain team_name, admission_number; missing: " + missing
                            + "; found: " + parser.getHeaderNames());
        }
        return new HeaderMap(canonicalToRaw);
    }

    /**
     * Canonicalises a header name for matching: lowercased, with spaces and
     * underscores removed, so {@code "Team Name"}, {@code team_name}, and
     * {@code "teamname"} all collapse to the same key.
     */
    private static String canonicalKey(String header) {
        if (header == null) {
            return "";
        }
        return header.toLowerCase(Locale.ROOT).replaceAll("[\\s_]+", "");
    }

    private static boolean isBlank(String s) {
        return s == null || s.isEmpty();
    }

    /** Wraps the reader so a single leading BOM character is consumed if present. */
    private static Reader stripBom(Reader reader) throws IOException {
        PushbackReader pushback = new PushbackReader(new BufferedReader(reader), 1);
        int first = pushback.read();
        if (first != -1 && first != BOM) {
            pushback.unread(first);
        }
        return pushback;
    }

    /** Maps a required canonical column to the raw header name present in the file. */
    private record HeaderMap(java.util.Map<String, String> canonicalToRaw) {

        String value(CSVRecord record, String canonical) {
            String raw = canonicalToRaw.get(canonical);
            if (raw == null || !record.isMapped(raw)) {
                return null;
            }
            String v = record.get(raw);
            return v == null ? null : v.trim();
        }
    }
}
