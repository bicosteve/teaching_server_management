package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import cz.fit.tsm.service.csv.ParsedTeamRow;

class StudentTeamPayloadFactoryTest {

    private final StudentTeamPayloadFactory factory = new StudentTeamPayloadFactory();

    // Payload has one row per admission number, all with the given teamName, 1-based rowNumbers,
    // and decodes cleanly through TeamImportPayload.decodeRows.
    @Test
    void buildsOneRowPerMemberWithTeamName() {
        Map<String, Object> payload = factory.build("alice", List.of("A2026001", "A2026002"));
        List<ParsedTeamRow> rows = TeamImportPayload.decodeRows(payload);
        assertEquals(2, rows.size());
        assertEquals(1, rows.get(0).rowNumber());
        assertEquals("alice", rows.get(0).teamName());
        assertEquals("A2026001", rows.get(0).admissionNumber());
        assertEquals(2, rows.get(1).rowNumber());
        assertEquals("alice", rows.get(1).teamName());
        assertTrue(TeamImportPayload.decodeErrors(payload).isEmpty());
    }

    @Test
    void soloTeamProducesSingleRow() {
        Map<String, Object> payload = factory.build("bob", List.of("A2026009"));
        assertEquals(1, TeamImportPayload.decodeRows(payload).size());
    }
}
