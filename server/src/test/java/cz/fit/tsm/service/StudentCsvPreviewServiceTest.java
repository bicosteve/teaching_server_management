package cz.fit.tsm.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.util.List;

import org.junit.jupiter.api.Test;

import cz.fit.tsm.dto.StudentCsvPreviewRow;
import cz.fit.tsm.service.csv.ParsedStudentCsv;
import cz.fit.tsm.service.csv.ParsedStudentRow;
import cz.fit.tsm.service.csv.RowError;
import cz.fit.tsm.service.csv.StudentCsvParser;

/**
 * The dry-run preview must reuse the SAME {@link StudentCsvParser} the real
 * import uses, so a row flagged malformed in the preview is exactly a row the
 * import will reject. These tests pin that agreement structurally and the
 * row-ordered merge of valid + error rows.
 */
class StudentCsvPreviewServiceTest {

	private final StudentCsvParser parser = mock(StudentCsvParser.class);
	private final StudentCsvPreviewService service = new StudentCsvPreviewService(parser);

	private static ParsedStudentRow validRow(int n) {
		return new ParsedStudentRow(n, "First" + n, "Last" + n, "A" + n,
				"u" + n + "@x.com", "u" + n, "2024");
	}

	@Test
	void preview_mergesValidAndErrorRows_orderedByRowNumber() {
		when(parser.parse(any())).thenReturn(new ParsedStudentCsv(
				List.of(validRow(1), validRow(3)),
				List.of(new RowError(2, "f1.import.row.invalidEmail"),
						new RowError(4, "f1.import.row.missingField"))));

		List<StudentCsvPreviewRow> rows = service.preview(new ByteArrayInputStream(new byte[0]));

		assertThat(rows).extracting(StudentCsvPreviewRow::rowNumber)
				.containsExactly(1, 2, 3, 4);

		// row 1 (valid): cells populated, not malformed
		StudentCsvPreviewRow r1 = rows.get(0);
		assertThat(r1.malformed()).isFalse();
		assertThat(r1.messageKey()).isNull();
		assertThat(r1.firstName()).isEqualTo("First1");
		assertThat(r1.email()).isEqualTo("u1@x.com");
		assertThat(r1.login()).isEqualTo("u1");

		// row 2 (malformed): blank cells, carries the parser's i18n reason
		StudentCsvPreviewRow r2 = rows.get(1);
		assertThat(r2.malformed()).isTrue();
		assertThat(r2.messageKey()).isEqualTo("f1.import.row.invalidEmail");
		assertThat(r2.firstName()).isNull();
		assertThat(r2.email()).isNull();

		// row 3 valid, row 4 malformed
		assertThat(rows.get(2).malformed()).isFalse();
		assertThat(rows.get(3).malformed()).isTrue();
		assertThat(rows.get(3).messageKey()).isEqualTo("f1.import.row.missingField");
	}

	@Test
	void preview_agreesWithParser_malformedSetEqualsErrors() {
		ParsedStudentCsv parsed = new ParsedStudentCsv(
				List.of(validRow(1), validRow(5)),
				List.of(new RowError(2, "f1.import.row.invalidEmail"),
						new RowError(3, "f1.import.row.duplicateEmailInFile")));
		when(parser.parse(any())).thenReturn(parsed);

		List<StudentCsvPreviewRow> rows = service.preview(new ByteArrayInputStream(new byte[0]));

		// malformed preview rows == parser errors (same row numbers)
		assertThat(rows.stream().filter(StudentCsvPreviewRow::malformed)
				.map(StudentCsvPreviewRow::rowNumber).toList())
				.containsExactlyInAnyOrder(2, 3);
		// valid preview rows == parser validRows (same row numbers)
		assertThat(rows.stream().filter(r -> !r.malformed())
				.map(StudentCsvPreviewRow::rowNumber).toList())
				.containsExactlyInAnyOrder(1, 5);
	}

	@Test
	void preview_allValid_noMalformed() {
		when(parser.parse(any())).thenReturn(new ParsedStudentCsv(
				List.of(validRow(1), validRow(2)), List.of()));

		List<StudentCsvPreviewRow> rows = service.preview(new ByteArrayInputStream(new byte[0]));

		assertThat(rows).hasSize(2);
		assertThat(rows).noneMatch(StudentCsvPreviewRow::malformed);
	}

	@Test
	void preview_allErrors_allMalformed() {
		when(parser.parse(any())).thenReturn(new ParsedStudentCsv(
				List.of(),
				List.of(new RowError(1, "f1.import.row.missingField"),
						new RowError(2, "f1.import.row.invalidEmail"))));

		List<StudentCsvPreviewRow> rows = service.preview(new ByteArrayInputStream(new byte[0]));

		assertThat(rows).hasSize(2);
		assertThat(rows).allMatch(StudentCsvPreviewRow::malformed);
		assertThat(rows).extracting(StudentCsvPreviewRow::rowNumber).containsExactly(1, 2);
	}
}
