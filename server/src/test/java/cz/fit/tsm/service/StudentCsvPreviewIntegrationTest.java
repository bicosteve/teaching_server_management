package cz.fit.tsm.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;

import cz.fit.tsm.dto.StudentCsvPreviewRow;
import cz.fit.tsm.service.csv.ParsedStudentCsv;
import cz.fit.tsm.service.csv.StudentCsvParser;

/**
 * End-to-end integrity test for the dry-run preview: feeds a real CSV through
 * the REAL {@link StudentCsvParser} wired into a REAL {@link StudentCsvPreviewService}
 * (no mocks) and proves the preview's flagged rows are exactly the parser's
 * rejected rows, and its valid rows are exactly the parser's valid rows. This
 * makes "preview == real import" airtight at runtime, not just by construction.
 */
class StudentCsvPreviewIntegrationTest {

	private final StudentCsvParser parser = new StudentCsvParser();
	private final StudentCsvPreviewService service = new StudentCsvPreviewService(parser);

	// row 1 valid; row 2 invalid email; row 3 missing a required field (no admission number)
	private static final String CSV = String.join("\n",
			"first_name,last_name,admission_number,school_email,since_when",
			"Ann,Novak,A001,ann@school.edu,2024",
			"Bob,Smith,A002,not-an-email,2024",
			"Cara,Jones,,cara@school.edu,2024") + "\n";

	private ByteArrayInputStream csv() {
		return new ByteArrayInputStream(CSV.getBytes(StandardCharsets.UTF_8));
	}

	@Test
	void preview_flaggedRows_exactlyMatchParserErrors_andValidRowsMatch() {
		// what the real import would see:
		ParsedStudentCsv parsed = parser.parse(csv());

		// what the preview shows:
		List<StudentCsvPreviewRow> rows = service.preview(csv());

		// malformed preview rows == parser errors (same row numbers + same reasons)
		assertThat(rows.stream().filter(StudentCsvPreviewRow::malformed)
				.map(r -> r.rowNumber() + ":" + r.messageKey()).toList())
				.containsExactlyInAnyOrderElementsOf(
						parsed.errors().stream().map(e -> e.rowNumber() + ":" + e.messageKey()).toList());

		// valid preview rows == parser validRows (same row numbers)
		assertThat(rows.stream().filter(r -> !r.malformed())
				.map(StudentCsvPreviewRow::rowNumber).toList())
				.containsExactlyInAnyOrderElementsOf(
						parsed.validRows().stream().map(v -> v.rowNumber()).toList());

		// and concretely for this file: row 1 valid, rows 2 & 3 flagged
		assertThat(rows).extracting(StudentCsvPreviewRow::rowNumber).containsExactly(1, 2, 3);
		assertThat(rows.get(0).malformed()).isFalse();
		assertThat(rows.get(0).login()).isEqualTo("ann"); // parser-derived login, shown verbatim
		assertThat(rows.get(1).malformed()).isTrue();
		assertThat(rows.get(1).messageKey()).isEqualTo("f1.import.row.invalidEmail");
		assertThat(rows.get(2).malformed()).isTrue();
		assertThat(rows.get(2).messageKey()).isEqualTo("f1.import.row.missingField");
	}
}
