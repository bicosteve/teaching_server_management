package cz.fit.tsm.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

/**
 * Builds an {@code IMPORT_TEAMS} operation payload from a student-picked roster,
 * identical in shape to what the teacher-CSV team import produces (see
 * {@link TeamImportPayload#encode}), so a student-initiated registration can flow
 * through the existing approval pipeline unchanged.
 *
 * <p>The team name is the owner's username and one payload row is emitted per
 * member. Rows are encoded positionally as {@code [rowNumber, teamName,
 * admissionNumber]} with {@link Arrays#asList} (null-tolerant, matching the
 * encode side), and {@code "errors"} is always empty: a student-picked roster is
 * validated before it reaches here.
 */
@Component
public class StudentTeamPayloadFactory {

    private static final String ROWS = "rows";
    private static final String ERRORS = "errors";

    public Map<String, Object> build(String teamName, List<String> memberAdmissionNumbers) {
        List<Object> rows = new ArrayList<>();
        int rowNumber = 1;
        for (String admissionNumber : memberAdmissionNumbers) {
            rows.add(Arrays.asList(rowNumber, teamName, admissionNumber));
            rowNumber++;
        }
        return Map.of(ROWS, rows, ERRORS, new ArrayList<>());
    }
}
