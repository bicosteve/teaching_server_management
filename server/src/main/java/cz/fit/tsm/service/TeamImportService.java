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
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.dto.ImportOutcome;
import cz.fit.tsm.dto.StudentImportResultResponse;
import cz.fit.tsm.dto.StudentImportRowOutcome;
import cz.fit.tsm.model.Project;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationProject;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.ProjectRepository;
import cz.fit.tsm.repository.ServerOperationProjectRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.service.csv.ParsedTeamCsv;
import cz.fit.tsm.service.csv.ParsedTeamRow;
import cz.fit.tsm.service.csv.RowError;
import cz.fit.tsm.service.csv.TeamCsvParser;

/**
 * Orchestrates a team-assignment CSV import for a team-project (F7).
 *
 * <p>This is the <b>upload</b> stage only: it verifies the project's course
 * belongs to the teacher, parses and validates the file, and enqueues a PENDING
 * {@code IMPORT_TEAMS} operation whose payload holds the validated rows and
 * parse errors. <b>No Team or TeamMembership rows are created</b> — the teams
 * (and their Linux groups) are created only when the client reports a successful
 * apply after an admin approves (Task 8). The teacher sees a preview.
 *
 * <p>Mirrors the shape of {@link StudentImportService#requestImport}, but links
 * a project rather than a course and uses {@link TeamCsvParser} /
 * {@link TeamImportPayload}.
 */
@Service
public class TeamImportService {

	private static final Logger log = LoggerFactory.getLogger(TeamImportService.class);

	private final ProjectRepository projectRepository;
	private final CourseRepository courseRepository;
	private final TeamCsvParser parser;
	private final ServerOperationRepository operationRepository;
	private final ServerOperationProjectRepository operationProjectRepository;

	public TeamImportService(ProjectRepository projectRepository, CourseRepository courseRepository,
			TeamCsvParser parser, ServerOperationRepository operationRepository,
			ServerOperationProjectRepository operationProjectRepository) {
		this.projectRepository = projectRepository;
		this.courseRepository = courseRepository;
		this.parser = parser;
		this.operationRepository = operationRepository;
		this.operationProjectRepository = operationProjectRepository;
	}

	/**
	 * Validates an uploaded team CSV and enqueues a PENDING IMPORT_TEAMS operation
	 * for admin approval, linked to the project. Creates no Team/TeamMembership
	 * rows. Returns a preview: the valid rows as {@code PENDING} and any parse
	 * errors as {@code ERROR}.
	 *
	 * @throws ResponseStatusException 404 if the project does not exist or its
	 *                                 course is not owned by this teacher.
	 */
	@Transactional
	public StudentImportResultResponse requestImport(UUID projectId, UUID teacherId, InputStream csv) {
		Project project = projectRepository.findById(projectId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Project not found"));
		courseRepository.findByIdAndTeacherId(project.getCourseId(), teacherId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Project not found"));

		ParsedTeamCsv parsed = parser.parse(csv);

		ServerOperation operation = new ServerOperation(
				ServerOperationType.IMPORT_TEAMS,
				TeamImportPayload.encode(parsed),
				ServerOperationStatus.PENDING,
				teacherId);
		ServerOperation saved = operationRepository.save(operation);
		operationProjectRepository.save(new ServerOperationProject(saved.getId(), projectId));
		log.info("requestImport: enqueued IMPORT_TEAMS op={} project={} teacher={} validRows={} errors={}",
				saved.getId(), projectId, teacherId, parsed.validRows().size(), parsed.errors().size());

		return previewResponse(parsed);
	}

	private static StudentImportResultResponse previewResponse(ParsedTeamCsv parsed) {
		List<StudentImportRowOutcome> rows = new ArrayList<>();
		for (RowError error : parsed.errors()) {
			rows.add(new StudentImportRowOutcome(error.rowNumber(), ImportOutcome.ERROR, error.messageKey(), null));
		}
		for (ParsedTeamRow row : parsed.validRows()) {
			rows.add(new StudentImportRowOutcome(row.rowNumber(), ImportOutcome.PENDING,
					"f7.teamImport.row.pending", row.admissionNumber()));
		}
		rows.sort(Comparator.comparingInt(StudentImportRowOutcome::rowNumber));
		return StudentImportResultResponse.from(rows);
	}
}
