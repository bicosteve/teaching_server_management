package cz.fit.tsm.service.csv;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

class StudentCsvParserTest {

    private final StudentCsvParser parser = new StudentCsvParser();

    private static InputStream in(String content) {
        return new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void parsesGoodFile() {
        String csv = """
                first_name,last_name,email,login
                Sam,Student, sam.student@example.com ,sstudent
                Pat,Pupil,pat.pupil@example.com,ppupil
                """;

        ParsedStudentCsv result = parser.parse(in(csv));

        assertEquals(2, result.validRows().size());
        assertEquals(0, result.errors().size());
        ParsedStudentRow first = result.validRows().get(0);
        assertEquals("Sam", first.firstName());
        assertEquals("Student", first.lastName());
        assertEquals("sam.student@example.com", first.email());
        assertEquals("sstudent", first.login());
    }

    @Test
    void canonicalisesEmailToLowercase() {
        // Email is the import's stable identity key and must be stored lowercase so
        // it matches the existing case-insensitive login lookup (AuthService) and so
        // re-imports with different casing stay idempotent.
        String csv = """
                first_name,last_name,email,login
                Sam,Student,  Sam.Student@Example.COM ,sstudent
                """;

        ParsedStudentCsv result = parser.parse(in(csv));

        assertEquals(1, result.validRows().size());
        assertEquals("sam.student@example.com", result.validRows().get(0).email());
    }

    @Test
    void treatsEmailsDifferingOnlyByCaseAsDuplicatesAndReportsTheLater() {
        // Two rows whose emails differ only in case are the same person: the first
        // wins, the second is reported (not imported).
        String csv = """
                first_name,last_name,email,login
                Sam,Student,sam@example.com,sstudent
                Samuel,Student,SAM@EXAMPLE.COM,sstudent2
                """;

        ParsedStudentCsv result = parser.parse(in(csv));

        assertEquals(1, result.validRows().size());
        assertEquals("sam@example.com", result.validRows().get(0).email());
        assertEquals(1, result.errors().size());
        assertEquals("f1.import.row.duplicateEmailInFile", result.errors().get(0).messageKey());
    }

    @Test
    void stripsUtf8Bom() {
        String csv = "\ufefffirst_name,last_name,email,login\n"
                + "Sam,Student,sam.student@example.com,sstudent\n";

        ParsedStudentCsv result = parser.parse(in(csv));

        assertEquals(1, result.validRows().size());
        assertEquals(0, result.errors().size());
        assertEquals("sstudent", result.validRows().get(0).login());
    }

    @Test
    void skipsBlankAndWhitespaceRows() {
        String csv = """
                first_name,last_name,email,login
                Sam,Student,sam.student@example.com,sstudent

                 ,,,\s
                Pat,Pupil,pat.pupil@example.com,ppupil
                """;

        ParsedStudentCsv result = parser.parse(in(csv));

        assertEquals(2, result.validRows().size());
        assertEquals(0, result.errors().size());
    }

    @Test
    void reportsMissingRequiredField() {
        String csv = """
                first_name,last_name,email,login
                Sam,Student,sam.student@example.com,
                """;

        ParsedStudentCsv result = parser.parse(in(csv));

        assertEquals(0, result.validRows().size());
        assertEquals(1, result.errors().size());
        assertEquals("f1.import.row.missingField", result.errors().get(0).messageKey());
    }

    @Test
    void reportsInvalidEmail() {
        String csv = """
                first_name,last_name,email,login
                Sam,Student,not-an-email,sstudent
                """;

        ParsedStudentCsv result = parser.parse(in(csv));

        assertEquals(0, result.validRows().size());
        assertEquals(1, result.errors().size());
        assertEquals("f1.import.row.invalidEmail", result.errors().get(0).messageKey());
    }

    @Test
    void reportsInvalidLogin() {
        String csv = """
                first_name,last_name,email,login
                Sam,Student,sam.student@example.com,Bad Login!
                """;

        ParsedStudentCsv result = parser.parse(in(csv));

        assertEquals(0, result.validRows().size());
        assertEquals(1, result.errors().size());
        assertEquals("f1.import.row.invalidLogin", result.errors().get(0).messageKey());
    }

    @Test
    void dedupesLoginWithinFile() {
        String csv = """
                first_name,last_name,email,login
                Sam,Student,sam.student@example.com,dupe
                Pat,Pupil,pat.pupil@example.com,dupe
                """;

        ParsedStudentCsv result = parser.parse(in(csv));

        assertEquals(1, result.validRows().size());
        assertEquals("sam.student@example.com", result.validRows().get(0).email());
        assertEquals(1, result.errors().size());
        assertEquals("f1.import.row.duplicateLoginInFile", result.errors().get(0).messageKey());
    }

    @Test
    void dedupesEmailWithinFile() {
        String csv = """
                first_name,last_name,email,login
                Sam,Student,same@example.com,sstudent
                Pat,Pupil,same@example.com,ppupil
                """;

        ParsedStudentCsv result = parser.parse(in(csv));

        assertEquals(1, result.validRows().size());
        assertEquals("sstudent", result.validRows().get(0).login());
        assertEquals(1, result.errors().size());
        assertEquals("f1.import.row.duplicateEmailInFile", result.errors().get(0).messageKey());
    }

    @Test
    void missingHeaderThrows() {
        String csv = """
                Sam,Student,sam.student@example.com,sstudent
                Pat,Pupil,pat.pupil@example.com,ppupil
                """;

        assertThrows(CsvFormatException.class, () -> parser.parse(in(csv)));
    }

    @Test
    void headerCaseAndOrderInsensitive() {
        String csv = """
                LOGIN,Email,Last_Name,First_Name
                sstudent,sam.student@example.com,Student,Sam
                """;

        ParsedStudentCsv result = parser.parse(in(csv));

        assertEquals(1, result.validRows().size());
        assertEquals(0, result.errors().size());
        ParsedStudentRow row = result.validRows().get(0);
        assertEquals("Sam", row.firstName());
        assertEquals("Student", row.lastName());
        assertEquals("sam.student@example.com", row.email());
        assertEquals("sstudent", row.login());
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
