package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class LinuxGroupNamesTest {
    @Test
    void matchesSharedPythonVectors() throws Exception {
        try (var stream = getClass().getResourceAsStream("/linux-group-names.json")) {
            assertNotNull(stream);
            var vectors = new ObjectMapper().readTree(stream);
            for (var v : vectors) {
                org.junit.jupiter.api.function.Executable derive = () -> derive(v);
                if (v.get("want").isNull()) {
                    assertThrows(IllegalArgumentException.class, derive, v.toString());
                } else {
                    assertEquals(v.get("want").asText(), derive(v), v.toString());
                }
            }
        }
    }

    private String derive(com.fasterxml.jackson.databind.JsonNode v) {
        return v.get("kind").asText().equals("course")
            ? LinuxGroupNames.course(v.get("course").asText(), v.get("year").asText())
            : LinuxGroupNames.team(v.get("course").asText(), v.get("year").asText(), v.get("team").asText());
    }
}
