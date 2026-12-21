package cz.fit.tsm.service;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.dto.ImportOutcome;
import cz.fit.tsm.dto.StudentImportResultResponse;
import cz.fit.tsm.dto.StudentImportRowOutcome;
import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.Project;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationProject;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.model.Team;
import cz.fit.tsm.model.TeamMembership;
import cz.fit.tsm.model.User;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.ProjectRepository;
import cz.fit.tsm.repository.ServerOperationProjectRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.TeamMembershipRepository;
import cz.fit.tsm.repository.TeamRepository;
import cz.fit.tsm.repository.UserRepository;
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

	/**
	 * Root of the canonical on-disk tree (F8 §7.1). Used only to build the
	 * cosmetic {@code storage_path} display label; the client owns the real
	 * filesystem layout under the same root.
	 */
	private static final String FILES_ROOT = "/srv/teaching-server-management";

	private final ProjectRepository projectRepository;
	private final CourseRepository courseRepository;
	private final TeamCsvParser parser;
	private final ServerOperationRepository operationRepository;
	private final ServerOperationProjectRepository operationProjectRepository;
	private final UserRepository userRepository;
	private final TeamRepository teamRepository;
	private final TeamMembershipRepository teamMembershipRepository;
	private final StudentTeamQuery studentTeamQuery;

	public TeamImportService(ProjectRepository projectRepository, CourseRepository courseRepository,
			TeamCsvParser parser, ServerOperationRepository operationRepository,
			ServerOperationProjectRepository operationProjectRepository,
			UserRepository userRepository, TeamRepository teamRepository,
			TeamMembershipRepository teamMembershipRepository, StudentTeamQuery studentTeamQuery) {
		this.studentTeamQuery = studentTeamQuery;
		this.projectRepository = projectRepository;
		this.courseRepository = courseRepository;
		this.parser = parser;
		this.operationRepository = operationRepository;
		this.operationProjectRepository = operationProjectRepository;
		this.userRepository = userRepository;
		this.teamRepository = teamRepository;
		this.teamMembershipRepository = teamMembershipRepository;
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

	/**
	 * Executes an approved IMPORT_TEAMS operation on client-reported success:
	 * rebuilds the app-side {@code Team}/{@code TeamMembership} rows for the
	 * project, but ONLY for the logins the client confirms it provisioned.
	 *
	 * <p>Per-team replacement: clear memberships only for existing teams named
	 * in the decoded payload, then rebuild from confirmed rows. Omitted teams
	 * remain unchanged. All target teams are cleared before rebuilding, allowing
	 * moves between named teams without violating project-student uniqueness.
	 * Team rows and Linux groups remain intact; the client reconciles named groups
 * before reporting success. Failed reconciliation must not apply this import.
	 * Empty payloads clear nothing. Named teams with no confirmed logins are
	 * cleared but not rebuilt, preserving the existing confirmed-login gate.
	 *
	 * <p>For each decoded row: the student is resolved by {@code admission_number}
	 * and, if the client did NOT provision that student's login, the row is an
	 * ERROR ({@code f7.teamImport.row.notProvisioned}) and no membership is
	 * created. Otherwise the team is created-or-fetched and a membership is
	 * inserted (idempotent per student). The team's {@code storage_path} is a
	 * derived NOT-NULL placeholder — no directory is created here.
	 *
	 * <p>Runs in its OWN transaction ({@code REQUIRES_NEW}), mirroring
	 * {@link StudentImportService#executeApproved}, so an execution failure here
	 * does not mark the feedback transaction rollback-only. The course row lock,
	 * conflict check and membership writes all run inside this transaction, serializing
	 * imports with student reservation requests. Conflicts are detected before any writes.
	 *
	 * @throws TeamImportConflictException if a decoded row conflicts with a provisioned
	 *         team in this course (all rows are checked, not just confirmed logins)
	 */
	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public StudentImportResultResponse executeApproved(UUID projectId, ServerOperation operation,
			Collection<String> provisionedLogins) {
		Project project = projectRepository.findById(projectId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Project not found"));
		// Course supplies the year/course slug segments of the cosmetic
		// storage_path label (F8). Tolerate a missing course row (null) so a
		// legacy project without a resolvable course still imports.
		Course course = courseRepository.findById(project.getCourseId()).orElse(null);

		List<ParsedTeamRow> rows = TeamImportPayload.decodeRows(operation.getPayload());
		List<RowError> parseErrors = TeamImportPayload.decodeErrors(operation.getPayload());

		if (course != null) {
			// Hold the same course lock as student requests until all membership writes commit.
			// Lock and guard belong to this transaction, NOT the outer feedback transaction:
			// a lock waiter must not hold the lock while borrowing another pooled connection.
			courseRepository.lockById(project.getCourseId())
					.orElseThrow(() -> new IllegalStateException("Course disappeared during team import"));
			if (studentTeamQuery.hasProvisionedTeamConflict(project.getCourseId(), projectId, rows)) {
				throw new TeamImportConflictException();
			}
		}

		// Resolve names within THIS project; identically named teams elsewhere
		// must not be touched. Clear every target before inserting any rows.
		Set<UUID> replacedTeamIds = new HashSet<>();
		Set<String> teamNames = new HashSet<>();
		for (ParsedTeamRow row : rows) {
			if (teamNames.add(row.teamName())) {
				teamRepository.findByProjectIdAndName(projectId, row.teamName())
						.map(Team::getId).ifPresent(replacedTeamIds::add);
			}
		}
		if (!replacedTeamIds.isEmpty()) {
			teamMembershipRepository.deleteByTeamIdIn(replacedTeamIds);
			// Hibernate may schedule inserts before deletes: force deletion now
			// so reimports respect uq_team_members_project_student.
			teamMembershipRepository.flush();
		}

		List<StudentImportRowOutcome> outcomes = new ArrayList<>();
		for (RowError error : parseErrors) {
			outcomes.add(new StudentImportRowOutcome(error.rowNumber(), ImportOutcome.ERROR,
					error.messageKey(), null));
		}

		Set<UUID> createdFor = new HashSet<>();
		for (ParsedTeamRow row : rows) {
			Optional<User> maybeUser = userRepository.findByAdmissionNumber(row.admissionNumber());
			if (maybeUser.isEmpty()) {
				// An unknown user was never provisioned by the client — same gate.
				outcomes.add(new StudentImportRowOutcome(row.rowNumber(), ImportOutcome.ERROR,
						"f7.teamImport.row.notProvisioned", row.admissionNumber()));
				continue;
			}
			User user = maybeUser.get();
			if (provisionedLogins == null || !provisionedLogins.contains(user.getUsername())) {
				log.info("executeApproved: skipping row {} (login={}) — not in provisionedLogins",
						row.rowNumber(), user.getUsername());
				outcomes.add(new StudentImportRowOutcome(row.rowNumber(), ImportOutcome.ERROR,
						"f7.teamImport.row.notProvisioned", user.getUsername()));
				continue;
			}
			if (!createdFor.add(user.getId())) {
				// Idempotent within this batch: a student joins exactly one team.
				continue;
			}
			Team team = teamRepository.findByProjectIdAndName(projectId, row.teamName())
					.orElseGet(() -> teamRepository.save(
							new Team(projectId, row.teamName(), storagePath(course, project, row.teamName()))));
			if (teamMembershipRepository.existsByProjectIdAndStudentId(projectId, user.getId())) {
				// A membership surviving the named-team delete belongs to an omitted
				// team. Preserve it, but never claim the requested move succeeded.
				outcomes.add(new StudentImportRowOutcome(row.rowNumber(), ImportOutcome.ERROR,
						"f7.teamImport.row.assignedToOtherTeam", user.getUsername()));
				continue;
			}
			teamMembershipRepository.save(new TeamMembership(team.getId(), user.getId(), projectId));
			outcomes.add(new StudentImportRowOutcome(row.rowNumber(), ImportOutcome.CREATED,
					"f7.teamImport.row.created", user.getUsername()));
		}

		outcomes.sort(Comparator.comparingInt(StudentImportRowOutcome::rowNumber));
		log.info("executeApproved: project={} op={} memberships={} total={}",
				projectId, operation.getId(), createdFor.size(), outcomes.size());
		return StudentImportResultResponse.from(outcomes);
	}

	/**
	 * Cosmetic NOT-NULL {@code storage_path} label for a team's DB row (F8). This
	 * is a DISPLAY MIRROR only — no directory is created here and the value is
	 * never compared against disk (the client's {@code slugify} is the sole
	 * on-disk path authority). It mirrors the canonical on-disk SHAPE:
	 * {@code <FILES_ROOT>/<year-slug>/<course-slug>/projects/<project-slug>/<team-slug>}.
	 *
	 * <p>A missing (null) course degrades gracefully to empty year/course slug
	 * segments so a legacy project still yields a valid, if coarser, label.
	 */
	private static String storagePath(Course course, Project project, String teamName) {
		String yearSlug = course != null ? slug(course.getAcademicYear()) : "";
		String courseSlug = course != null ? slug(course.getName()) : "";
		return FILES_ROOT
				+ "/" + yearSlug
				+ "/" + courseSlug
				+ "/projects/" + slug(project.getName())
				+ "/" + slug(teamName);
	}

	private static String slug(String value) {
		if (value == null) {
			return "";
		}
		String slug = value.toLowerCase().replaceAll("[^a-z0-9]+", "-");
		return slug.replaceAll("(^-+)|(-+$)", "");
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
