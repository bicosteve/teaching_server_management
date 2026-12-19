package cz.fit.tsm.service.csv;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PushbackReader;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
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

import cz.fit.tsm.validation.StudentLogin;

/**
 * Parses and validates a student import CSV.
 *
 * <p>Contract: UTF-8, comma-delimited, with the admissions-office export header
 * {@code first_name,last_name,admission_number,school_email,since_when}
 * (case-insensitive, order-independent, and tolerant of spaces vs. underscores —
 * {@code "admission number"} matches {@code admission_number}). Extra columns are
 * ignored. There is NO login column: the login is DERIVED from the email
 * local-part (see {@link #deriveLogin}). Identity is keyed on
 * {@code admission_number}.
 *
 * <p>Fully-blank rows are skipped. Each data row is validated; good rows are
 * returned in {@link ParsedStudentCsv#validRows()} and bad rows in
 * {@link ParsedStudentCsv#errors()} with an i18n message key. {@code admission_number}
 * and {@code email} are de-duplicated within the file (first occurrence wins; later
 * duplicates are reported as errors). A missing required header column is a
 * whole-file failure ({@link CsvFormatException}).
 */
@Component
public class StudentCsvParser {

	private static final char BOM = '\ufeff';

	/**
	 * Canonical names of the admissions-office export columns. The header is
	 * matched by {@link #canonicalKey} (lowercase, spaces and underscores
	 * removed), so {@code "Admission Number"}, {@code admission_number}, and
	 * {@code "admission number"} all map to the same required column. Extra
	 * columns in the file are ignored.
	 */
	private static final String H_FIRST_NAME = "firstname";
	private static final String H_LAST_NAME = "lastname";
	private static final String H_ADMISSION_NUMBER = "admissionnumber";
	private static final String H_SCHOOL_EMAIL = "schoolemail";
	private static final String H_SINCE_WHEN = "sincewhen";

	private static final List<String> REQUIRED_HEADERS = List.of(
			H_FIRST_NAME, H_LAST_NAME, H_ADMISSION_NUMBER, H_SCHOOL_EMAIL, H_SINCE_WHEN);

	/** Maximum login length (mirrors the login policy and useradd limits). */
	private static final int MAX_LOGIN_LENGTH = 32;

	/** Combining marks left after NFD decomposition, stripped when folding diacritics. */
	private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{M}+");

	/** Characters not allowed in a login; everything else is dropped during sanitisation. */
	private static final Pattern ILLEGAL_LOGIN_CHARS = Pattern.compile("[^a-z0-9_-]+");

	/**
	 * Login policy: lowercase letter or underscore start, then lowercase
	 * alphanumerics / underscore / hyphen, max 32 chars. Mirrors the Linux
	 * group-name constraints used by the client so logins can safely feed
	 * {@code useradd} later (N3 — injection safety).
	 */
	// Login validation lives in the shared cz.fit.tsm.validation.StudentLogin so the
	// F18 SSH-recovery endpoint reuses the exact same grammar (DRY, N3). See isValidLogin.

	/** Conservative email syntax check: a local part, '@', a dotted domain. */
	private static final Pattern EMAIL_PATTERN =
			Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

	public ParsedStudentCsv parse(InputStream in) {
		List<ParsedStudentRow> validRows = new ArrayList<>();
		List<RowError> errors = new ArrayList<>();
		Set<String> seenAdmissionNumbers = new HashSet<>();
		Set<String> seenEmails = new HashSet<>();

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
				String firstName = header.value(record, H_FIRST_NAME);
				String lastName = header.value(record, H_LAST_NAME);
				String admissionNumber = header.value(record, H_ADMISSION_NUMBER);
				String email = header.value(record, H_SCHOOL_EMAIL);
				String sinceWhen = header.value(record, H_SINCE_WHEN);

				if (isBlank(firstName) && isBlank(lastName) && isBlank(admissionNumber)
						&& isBlank(email) && isBlank(sinceWhen)) {
					// Fully blank row: skip silently, do not count as an error.
					continue;
				}

				if (isBlank(firstName) || isBlank(lastName) || isBlank(admissionNumber)
						|| isBlank(email) || isBlank(sinceWhen)) {
					errors.add(new RowError(rowNumber, "f1.import.row.missingField"));
					continue;
				}

				// Canonicalise the email to lowercase: it is still a UNIQUE column, so
				// the in-file dedup, the DB collision guard, the stored value, and the
				// case-insensitive login-by-email path (AuthService) must all agree.
				email = email.toLowerCase(Locale.ROOT);

				if (!isValidEmail(email)) {
					errors.add(new RowError(rowNumber, "f1.import.row.invalidEmail"));
					continue;
				}

				// Login is DERIVED from the email local-part (there is no login column).
				// Sanitise then validate: diacritics are folded, illegal characters
				// dropped, a leading digit is prefixed. A local part that sanitises to
				// nothing usable is reported, not silently invented.
				String login = deriveLogin(email);
				if (login == null || !isValidLogin(login)) {
					errors.add(new RowError(rowNumber, "f1.import.row.invalidDerivedLogin"));
					continue;
				}

				// Identity is keyed on admission_number: dedup the file on it first.
				if (!seenAdmissionNumbers.add(admissionNumber)) {
					errors.add(new RowError(rowNumber, "f1.import.row.duplicateAdmissionNumberInFile"));
					continue;
				}
				// Email stays UNIQUE, so a duplicate email within the file is also an error.
				if (!seenEmails.add(email)) {
					errors.add(new RowError(rowNumber, "f1.import.row.duplicateEmailInFile"));
					continue;
				}

				validRows.add(new ParsedStudentRow(
						rowNumber, firstName, lastName, admissionNumber, email, login, sinceWhen));
			}
		} catch (IOException e) {
			throw new UncheckedIOException("Failed to read import CSV", e);
		}

		return new ParsedStudentCsv(validRows, errors);
	}

	/**
	 * Derives a policy-valid login from an email address by sanitising its
	 * local part. Steps: take the part before {@code '@'}, lowercase it, fold
	 * diacritics (NFD + strip combining marks), drop everything outside
	 * {@code [a-z0-9_-]}, prefix {@code s_} if the result is empty or starts
	 * with a digit, then truncate to {@value #MAX_LOGIN_LENGTH} characters.
	 *
	 * @return the derived login, or {@code null} if no usable login could be
	 *         produced (empty local part, or only illegal characters).
	 */
	public static String deriveLogin(String email) {
		if (email == null) {
			return null;
		}
		int at = email.indexOf('@');
		String local = at >= 0 ? email.substring(0, at) : email;
		local = local.trim().toLowerCase(Locale.ROOT);
		local = Normalizer.normalize(local, Normalizer.Form.NFD);
		local = COMBINING_MARKS.matcher(local).replaceAll("");
		local = ILLEGAL_LOGIN_CHARS.matcher(local).replaceAll("");
		if (local.isEmpty()) {
			return null;
		}
		if (Character.isDigit(local.charAt(0))) {
			local = "s_" + local;
		}
		if (local.length() > MAX_LOGIN_LENGTH) {
			local = local.substring(0, MAX_LOGIN_LENGTH);
		}
		return local;
	}

	public static boolean isValidLogin(String login) {
		return StudentLogin.matches(login);
	}

	public static boolean isValidEmail(String email) {
		return email != null && EMAIL_PATTERN.matcher(email).matches();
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
					"CSV header must contain first_name, last_name, admission_number, "
							+ "school_email, since_when; missing: " + missing
							+ "; found: " + parser.getHeaderNames());
		}
		return new HeaderMap(canonicalToRaw);
	}

	/**
	 * Canonicalises a header name for matching: lowercased, with spaces and
	 * underscores removed, so {@code "Admission Number"}, {@code admission_number},
	 * and {@code "admissionnumber"} all collapse to the same key.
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
