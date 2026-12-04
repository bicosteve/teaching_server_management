package cz.fit.tsm.service;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.dto.GeneratedCredential;
import cz.fit.tsm.dto.ImportOutcome;
import cz.fit.tsm.dto.StudentImportResultResponse;
import cz.fit.tsm.dto.StudentImportRowOutcome;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.service.StudentRowImporter.ImportRowResult;
import cz.fit.tsm.service.csv.ParsedStudentCsv;
import cz.fit.tsm.service.csv.ParsedStudentRow;
import cz.fit.tsm.service.csv.RowError;
import cz.fit.tsm.service.csv.StudentCsvParser;

/**
 * Orchestrates a student CSV import for a course: verifies the teacher owns the
 * course, parses and validates the file, then imports each valid row in its own
 * transaction (via {@link StudentRowImporter}) so one failing row never rolls
 * back the others. Parse-level validation failures are reported as ERROR rows
 * alongside the per-row import outcomes.
 *
 * <p>Whole-file failures (a missing/unrecognised header) propagate as the
 * parser's {@code CsvFormatException}; the caller surfaces them to the UI.
 */
@Service
public class StudentImportService {

	private static final Logger log = LoggerFactory.getLogger(StudentImportService.class);

	private final StudentRowImporter rowImporter;
	private final CourseRepository courseRepository;
	private final StudentCsvParser parser;

	public StudentImportService(StudentRowImporter rowImporter, CourseRepository courseRepository,
			StudentCsvParser parser) {
		this.rowImporter = rowImporter;
		this.courseRepository = courseRepository;
		this.parser = parser;
	}

	/**
	 * The result of an import: the summary response (no plaintext passwords) and
	 * the generated credentials for newly created students, which the caller
	 * holds in the session for the teacher's one-time download.
	 */
	public record ImportResult(StudentImportResultResponse response, List<GeneratedCredential> credentials) {
	}

	public ImportResult importStudents(UUID courseId, UUID teacherId, InputStream csv) {
		courseRepository.findByIdAndTeacherId(courseId, teacherId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Course not found"));

		ParsedStudentCsv parsed = parser.parse(csv);

		List<StudentImportRowOutcome> rows = new ArrayList<>();
		List<GeneratedCredential> credentials = new ArrayList<>();

		// Rows that failed parse-level validation are reported as errors.
		for (RowError error : parsed.errors()) {
			rows.add(new StudentImportRowOutcome(error.rowNumber(), ImportOutcome.ERROR, error.messageKey(), null));
		}

		for (ParsedStudentRow row : parsed.validRows()) {
			ImportRowResult result;
			try {
				result = rowImporter.importRow(courseId, row);
			} catch (RuntimeException ex) {
				log.warn("Import failed for row {} (login={}): {}", row.rowNumber(), row.login(), ex.toString());
				rows.add(new StudentImportRowOutcome(row.rowNumber(), ImportOutcome.ERROR,
						"f1.import.row.importFailed", row.login()));
				continue;
			}
			rows.add(result.outcome());
			if (result.credential() != null) {
				credentials.add(result.credential());
			}
		}

		rows.sort(Comparator.comparingInt(StudentImportRowOutcome::rowNumber));
		return new ImportResult(StudentImportResultResponse.from(rows), List.copyOf(credentials));
	}
}
