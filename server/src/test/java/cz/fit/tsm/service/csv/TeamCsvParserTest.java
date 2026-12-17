package cz.fit.tsm.service.csv;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

/**
 * Tests for the team-assignment parser (F7). The CSV is the teacher's team
 * membership export: {@code team_name,admission_number}. Each team becomes one
 * Linux group; a student (keyed on admission_number) may be assigned to exactly
 * one team, so a duplicate admission_number anywhere in the file — across any
 * team — is rejected on the later occurrence. {@code team_name} is validated
 * non-blank only; its slug legality is a client-side concern.
 */
class TeamCsvParserTest {

    private static InputStream stream(String content) {
        return new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void parse_groupsRowsAndReportsMissingAndDuplicate() {
        String csv = "team_name,admission_number\nAlpha,A1\nAlpha,A2\nBeta,A3\nBeta,A1\n,A9\nGamma,\n";
        ParsedTeamCsv parsed = new TeamCsvParser().parse(stream(csv));
        // valid: (Alpha,A1),(Alpha,A2),(Beta,A3) — rows 1,2,3
        assertEquals(3, parsed.validRows().size());
        // row 4 = duplicate A1; row 5 = blank team; row 6 = blank admission
        assertTrue(parsed.errors().stream().anyMatch(e -> e.rowNumber()==4 && e.messageKey().equals("f7.teamImport.row.duplicateAssignment")));
        assertTrue(parsed.errors().stream().anyMatch(e -> e.rowNumber()==5 && e.messageKey().equals("f7.teamImport.row.missingField")));
        assertTrue(parsed.errors().stream().anyMatch(e -> e.rowNumber()==6 && e.messageKey().equals("f7.teamImport.row.missingField")));
    }

    @Test
    void parse_missingHeader_throwsFormatException() {
        assertThrows(CsvFormatException.class,
                () -> new TeamCsvParser().parse(stream("foo,bar\nAlpha,A1\n")));
    }
}
