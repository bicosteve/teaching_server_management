package cz.fit.tsm.service.csv;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

/**
 * Tests for the admissions-format parser (C4). The CSV is the admissions office
 * export: {@code first_name,last_name,admission_number,school_email,since_when}.
 * There is no login column — the login is DERIVED from the email local-part via
 * {@link StudentCsvParser#deriveLogin(String)} and sanitized to satisfy the
 * login policy. Identity (and in-file dedup) is keyed on admission_number.
 */
class StudentCsvParserTest {

	private final StudentCsvParser parser = new StudentCsvParser();

	private static InputStream in(String content) {
		return new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));
	}

	// ---- deriveLogin (unit) -------------------------------------------------

	@Test
	void deriveLogin_plainLocalPart() {
		assertEquals("xnovak", StudentCsvParser.deriveLogin("xnovak@school.edu"));
	}

	@Test
	void deriveLogin_stripsDots() {
		assertEquals("jsmith", StudentCsvParser.deriveLogin("j.smith@school.edu"));
	}

	@Test
	void deriveLogin_prefixesDigitStart() {
		assertEquals("s_2novak", StudentCsvParser.deriveLogin("2novak@school.edu"));
	}

	@Test
	void deriveLogin_foldsDiacritics() {
		assertEquals("novakova", StudentCsvParser.deriveLogin("nováková@school.edu"));
	}

	@Test
	void deriveLogin_stripsPlusTag() {
		assertEquals("atag", StudentCsvParser.deriveLogin("a+tag@school.edu"));
	}

	@Test
	void deriveLogin_truncatesToThirtyTwo() {
		String local = "a".repeat(40);
		String login = StudentCsvParser.deriveLogin(local + "@school.edu");
		assertEquals(32, login.length());
	}

	@Test
	void deriveLogin_emptyLocalPart_isNull() {
		assertNull(StudentCsvParser.deriveLogin("@school.edu"));
	}

	@Test
	void deriveLogin_onlyIllegalChars_isNull() {
		assertNull(StudentCsvParser.deriveLogin("...@school.edu"));
	}

	// ---- parse (admissions format) ------------------------------------------

	@Test
	void parsesGoodFile_derivesLoginAndSinceWhen() {
		String csv = """
				first_name,last_name,admission_number,school_email,since_when
				Sam,Student,A100, sam.student@example.com ,2024
				Pat,Pupil,A101,pat.pupil@example.com,2023
				""";

		ParsedStudentCsv result = parser.parse(in(csv));

		assertEquals(2, result.validRows().size());
		assertEquals(0, result.errors().size());
		ParsedStudentRow first = result.validRows().get(0);
		assertEquals("Sam", first.firstName());
		assertEquals("Student", first.lastName());
		assertEquals("A100", first.admissionNumber());
		assertEquals("sam.student@example.com", first.email());
		assertEquals("samstudent", first.login());
		assertEquals("2024", first.sinceWhen());
	}

	@Test
	void headerWithSpaces_accepted() {
		// Admissions may spell headers with spaces; canonical matching treats
		// "admission number" == "admission_number", "school email" == "school_email".
		String csv = """
				first name,last name,admission number,school email,since when
				Sam,Student,A100,sam.student@example.com,2024
				""";

		ParsedStudentCsv result = parser.parse(in(csv));

		assertEquals(1, result.validRows().size());
		assertEquals(0, result.errors().size());
		assertEquals("A100", result.validRows().get(0).admissionNumber());
	}

	@Test
	void headerCaseAndOrderInsensitive() {
		String csv = """
				SCHOOL_EMAIL,SINCE_WHEN,ADMISSION_NUMBER,LAST_NAME,FIRST_NAME
				sam.student@example.com,2024,A100,Student,Sam
				""";

		ParsedStudentCsv result = parser.parse(in(csv));

		assertEquals(1, result.validRows().size());
		ParsedStudentRow row = result.validRows().get(0);
		assertEquals("Sam", row.firstName());
		assertEquals("A100", row.admissionNumber());
		assertEquals("2024", row.sinceWhen());
	}

	@Test
	void extraColumnsIgnored() {
		String csv = """
				first_name,last_name,admission_number,school_email,since_when,programme
				Sam,Student,A100,sam.student@example.com,2024,CompSci
				""";

		ParsedStudentCsv result = parser.parse(in(csv));

		assertEquals(1, result.validRows().size());
		assertEquals(0, result.errors().size());
	}

	@Test
	void missingAdmissionNumberColumn_throws() {
		String csv = """
				first_name,last_name,school_email,since_when
				Sam,Student,sam.student@example.com,2024
				""";

		assertThrows(CsvFormatException.class, () -> parser.parse(in(csv)));
	}

	@Test
	void canonicalisesEmailToLowercase() {
		String csv = """
				first_name,last_name,admission_number,school_email,since_when
				Sam,Student,A100, Sam.Student@Example.COM ,2024
				""";

		ParsedStudentCsv result = parser.parse(in(csv));

		assertEquals(1, result.validRows().size());
		assertEquals("sam.student@example.com", result.validRows().get(0).email());
	}

	@Test
	void stripsUtf8Bom() {
		String csv = "\ufefffirst_name,last_name,admission_number,school_email,since_when\n"
				+ "Sam,Student,A100,sam.student@example.com,2024\n";

		ParsedStudentCsv result = parser.parse(in(csv));

		assertEquals(1, result.validRows().size());
		assertEquals(0, result.errors().size());
	}

	@Test
	void skipsFullyBlankRows() {
		String csv = """
				first_name,last_name,admission_number,school_email,since_when
				Sam,Student,A100,sam.student@example.com,2024
				,,,,\s
				Pat,Pupil,A101,pat.pupil@example.com,2023
				""";

		ParsedStudentCsv result = parser.parse(in(csv));

		assertEquals(2, result.validRows().size());
		assertEquals(0, result.errors().size());
	}

	@Test
	void rowBlankExceptAdmissionNumber_isError() {
		// NOT a fully-blank row: a required field is missing but admission_number
		// is present, so it must be reported, not silently skipped.
		String csv = """
				first_name,last_name,admission_number,school_email,since_when
				,,A100,,
				""";

		ParsedStudentCsv result = parser.parse(in(csv));

		assertEquals(0, result.validRows().size());
		assertEquals(1, result.errors().size());
		assertEquals("f1.import.row.missingField", result.errors().get(0).messageKey());
	}

	@Test
	void reportsMissingRequiredField() {
		String csv = """
				first_name,last_name,admission_number,school_email,since_when
				Sam,Student,A100,,2024
				""";

		ParsedStudentCsv result = parser.parse(in(csv));

		assertEquals(0, result.validRows().size());
		assertEquals(1, result.errors().size());
		assertEquals("f1.import.row.missingField", result.errors().get(0).messageKey());
	}

	@Test
	void reportsInvalidEmail() {
		String csv = """
				first_name,last_name,admission_number,school_email,since_when
				Sam,Student,A100,not-an-email,2024
				""";

		ParsedStudentCsv result = parser.parse(in(csv));

		assertEquals(0, result.validRows().size());
		assertEquals(1, result.errors().size());
		assertEquals("f1.import.row.invalidEmail", result.errors().get(0).messageKey());
	}

	@Test
	void reportsInvalidDerivedLogin() {
		// A valid email whose local-part sanitizes to empty yields no usable login.
		String csv = """
				first_name,last_name,admission_number,school_email,since_when
				Sam,Student,A100,...@example.com,2024
				""";

		ParsedStudentCsv result = parser.parse(in(csv));

		assertEquals(0, result.validRows().size());
		assertEquals(1, result.errors().size());
		assertEquals("f1.import.row.invalidDerivedLogin", result.errors().get(0).messageKey());
	}

	@Test
	void dedupesAdmissionNumberWithinFile() {
		String csv = """
				first_name,last_name,admission_number,school_email,since_when
				Sam,Student,A100,sam@example.com,2024
				Pat,Pupil,A100,pat@example.com,2023
				""";

		ParsedStudentCsv result = parser.parse(in(csv));

		assertEquals(1, result.validRows().size());
		assertEquals("sam@example.com", result.validRows().get(0).email());
		assertEquals(1, result.errors().size());
		assertEquals("f1.import.row.duplicateAdmissionNumberInFile", result.errors().get(0).messageKey());
	}

	@Test
	void dedupesEmailWithinFile() {
		// Email stays unique (decision §2a): a duplicate email within the file is
		// still an in-file error, even though identity is admission_number.
		String csv = """
				first_name,last_name,admission_number,school_email,since_when
				Sam,Student,A100,same@example.com,2024
				Pat,Pupil,A101,same@example.com,2023
				""";

		ParsedStudentCsv result = parser.parse(in(csv));

		assertEquals(1, result.validRows().size());
		assertEquals("A100", result.validRows().get(0).admissionNumber());
		assertEquals(1, result.errors().size());
		assertEquals("f1.import.row.duplicateEmailInFile", result.errors().get(0).messageKey());
	}

	@Test
	void isValidLoginEnforcesPolicy() {
		assertTrue(StudentCsvParser.isValidLogin("ab"));
		assertTrue(StudentCsvParser.isValidLogin("a_b-1"));
		assertFalse(StudentCsvParser.isValidLogin("A"));
		assertFalse(StudentCsvParser.isValidLogin("1x"));
		assertFalse(StudentCsvParser.isValidLogin("a b"));
		assertFalse(StudentCsvParser.isValidLogin(""));
	}
}
