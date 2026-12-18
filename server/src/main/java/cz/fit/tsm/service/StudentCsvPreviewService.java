package cz.fit.tsm.service;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.springframework.stereotype.Service;

import cz.fit.tsm.dto.StudentCsvPreviewRow;
import cz.fit.tsm.service.csv.ParsedStudentCsv;
import cz.fit.tsm.service.csv.ParsedStudentRow;
import cz.fit.tsm.service.csv.RowError;
import cz.fit.tsm.service.csv.StudentCsvParser;

/**
 * Builds a dry-run preview of a student import CSV: parses the file with the
 * SAME {@link StudentCsvParser} the real import uses, then merges the valid and
 * rejected rows into one {@code rowNumber}-ordered list so malformed rows sit
 * inline among the good ones. Commits nothing — this is a pure read.
 *
 * <p>Because it reuses the import's parser, a row flagged malformed here is
 * exactly a row the import will reject; a row shown valid is exactly a row the
 * import will queue. The preview can never diverge from what the import does.
 */
@Service
public class StudentCsvPreviewService {

	private final StudentCsvParser parser;

	public StudentCsvPreviewService(StudentCsvParser parser) {
		this.parser = parser;
	}

	/**
	 * Parse the CSV and return its rows for display, ordered by row number, with
	 * malformed rows flagged. Parser failures (missing header → CsvFormatException;
	 * unreadable stream → UncheckedIOException) propagate to the caller.
	 */
	public List<StudentCsvPreviewRow> preview(InputStream csv) {
		ParsedStudentCsv parsed = parser.parse(csv);

		List<StudentCsvPreviewRow> rows = new ArrayList<>(
				parsed.validRows().size() + parsed.errors().size());

		for (ParsedStudentRow r : parsed.validRows()) {
			rows.add(new StudentCsvPreviewRow(r.rowNumber(), r.firstName(), r.lastName(),
					r.admissionNumber(), r.email(), r.login(), r.sinceWhen(), false, null));
		}
		for (RowError e : parsed.errors()) {
			rows.add(new StudentCsvPreviewRow(e.rowNumber(), null, null, null, null, null,
					null, true, e.messageKey()));
		}

		rows.sort(Comparator.comparingInt(StudentCsvPreviewRow::rowNumber));
		return rows;
	}
}
