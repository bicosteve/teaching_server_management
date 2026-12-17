package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import cz.fit.tsm.service.csv.ParsedTeamCsv;
import cz.fit.tsm.service.csv.ParsedTeamRow;
import cz.fit.tsm.service.csv.RowError;

class TeamImportPayloadTest {

    @Test
    void encodeThenDecode_roundTripsRowsAndErrors() {
        ParsedTeamCsv parsed = new ParsedTeamCsv(
                List.of(new ParsedTeamRow(1, "Alpha", "A1"), new ParsedTeamRow(2, "Alpha", "A2")),
                List.of(new RowError(3, "f7.teamImport.row.duplicateAssignment")));
        Map<String, Object> payload = TeamImportPayload.encode(parsed);
        assertEquals(2, TeamImportPayload.decodeRows(payload).size());
        assertEquals("Alpha", TeamImportPayload.decodeRows(payload).get(0).teamName());
        assertEquals(3, TeamImportPayload.decodeErrors(payload).get(0).rowNumber());
    }
}
