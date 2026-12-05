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
import java.util.regex.Pattern;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.springframework.stereotype.Component;

/**
 * Parses and validates a student import CSV.
 *
 * <p>Contract: UTF-8, comma-delimited, with a required header row
 * {@code first_name,last_name,email,login} (case-insensitive, order-independent).
 * Blank/whitespace-only rows are skipped. Each data row is validated; good rows
 * are returned in {@link ParsedStudentCsv#validRows()} and bad rows in
 * {@link ParsedStudentCsv#errors()} with an i18n message key. Login and email
 * are de-duplicated within the file (first occurrence wins; later duplicates are
 * reported as errors). A missing or unrecognised header is a whole-file failure
 * ({@link CsvFormatException}).
 */
@Component
public class StudentCsvParser {

    private static final char BOM = '\ufeff';

    private static final String H_FIRST_NAME = "first_name";
    private static final String H_LAST_NAME = "last_name";
    private static final String H_EMAIL = "email";
    private static final String H_LOGIN = "login";

    /**
     * Login policy: lowercase letter or underscore start, then lowercase
     * alphanumerics / underscore / hyphen, max 32 chars. Mirrors the Linux
     * group-name constraints used by the client so logins can safely feed
     * {@code useradd} later (N3 — injection safety).
     */
    private static final Pattern LOGIN_PATTERN = Pattern.compile("^[a-z_][a-z0-9_-]{0,31}$");

    /** Conservative email syntax check: a local part, '@', a dotted domain. */
    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    public ParsedStudentCsv parse(InputStream in) {
        List<ParsedStudentRow> validRows = new ArrayList<>();
        List<RowError> errors = new ArrayList<>();
        Set<String> seenLogins = new HashSet<>();
        Set<String> seenEmails = new HashSet<>();

        CSVFormat format = CSVFormat.DEFAULT.builder()
                .setHeader()
                .setSkipHeaderRecord(true)
                .setIgnoreEmptyLines(true)
                .setTrim(true)
                .setIgnoreHeaderCase(true)
                .build();

        try (Reader reader = stripBom(new InputStreamReader(in, StandardCharsets.UTF_8));
                CSVParser parser = CSVParser.parse(reader, format)) {

            requireHeader(parser);

            int rowNumber = 0;
            for (CSVRecord record : parser) {
                rowNumber++;
                String firstName = get(record, H_FIRST_NAME);
                String lastName = get(record, H_LAST_NAME);
                String email = get(record, H_EMAIL);
                String login = get(record, H_LOGIN);

                if (isBlank(firstName) && isBlank(lastName) && isBlank(email) && isBlank(login)) {
                    // Blank/whitespace-only row: skip silently, do not count as an error.
                    continue;
                }

                if (isBlank(firstName) || isBlank(lastName) || isBlank(email) || isBlank(login)) {
                    errors.add(new RowError(rowNumber, "f1.import.row.missingField"));
                    continue;
                }

                // Canonicalise the email to lowercase: it is the import's stable identity
                // key, so the in-file dedup, the DB lookup (findByEmail), the stored value,
                // and the existing case-insensitive login lookup (AuthService) must all
                // agree. Without this, "Sam@x.com" and "sam@x.com" are treated as different
                // people and an imported student cannot log in by email.
                email = email.toLowerCase(Locale.ROOT);

                if (!isValidEmail(email)) {
                    errors.add(new RowError(rowNumber, "f1.import.row.invalidEmail"));
                    continue;
                }
                if (!isValidLogin(login)) {
                    errors.add(new RowError(rowNumber, "f1.import.row.invalidLogin"));
                    continue;
                }
                if (!seenLogins.add(login.toLowerCase(Locale.ROOT))) {
                    errors.add(new RowError(rowNumber, "f1.import.row.duplicateLoginInFile"));
                    continue;
                }
                if (!seenEmails.add(email)) {
                    errors.add(new RowError(rowNumber, "f1.import.row.duplicateEmailInFile"));
                    continue;
                }

                validRows.add(new ParsedStudentRow(rowNumber, firstName, lastName, email, login));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read import CSV", e);
        }

        return new ParsedStudentCsv(validRows, errors);
    }

    public static boolean isValidLogin(String login) {
        return login != null && LOGIN_PATTERN.matcher(login).matches();
    }

    public static boolean isValidEmail(String email) {
        return email != null && EMAIL_PATTERN.matcher(email).matches();
    }

    private static void requireHeader(CSVParser parser) {
        List<String> headers = parser.getHeaderNames().stream()
                .map(h -> h.toLowerCase(Locale.ROOT))
                .toList();
        if (!headers.contains(H_FIRST_NAME) || !headers.contains(H_LAST_NAME)
                || !headers.contains(H_EMAIL) || !headers.contains(H_LOGIN)) {
            throw new CsvFormatException(
                    "CSV header must contain first_name, last_name, email, login; found: " + headers);
        }
    }

    private static String get(CSVRecord record, String header) {
        if (!record.isMapped(header)) {
            return null;
        }
        String value = record.get(header);
        return value == null ? null : value.trim();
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
}
