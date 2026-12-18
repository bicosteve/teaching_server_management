package cz.fit.tsm.controller.teacher;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import cz.fit.tsm.dto.CreateProjectRequest;
import cz.fit.tsm.dto.ProjectResponse;
import cz.fit.tsm.dto.StudentImportResultResponse;
import cz.fit.tsm.model.Project;
import cz.fit.tsm.security.UserPrincipal;
import cz.fit.tsm.service.ProjectService;
import cz.fit.tsm.service.TeamImportService;
import jakarta.validation.Valid;

/**
 * REST parallel surface for team-projects (F7): create a team-project in a
 * course and upload a {@code team_name,admission_number} CSV. The JSF UI
 * ({@link cz.fit.tsm.faces.teacher.TeacherProjectBean}) is the primary surface;
 * this mirrors {@link TeacherStudentController}.
 *
 * <p>The import endpoint accepts a multipart CSV and returns the import
 * <em>result</em> — counts and per-row outcomes. No teams/groups are created
 * here: the upload only enqueues a PENDING approval request (the teams and their
 * Linux groups are created after an admin approves and the client reports a
 * successful apply).
 */
@RestController
@RequestMapping("/api/teacher")
public class TeacherProjectController {

	private static final Logger log = LoggerFactory.getLogger(TeacherProjectController.class);

	private final ProjectService projectService;
	private final TeamImportService teamImportService;

	public TeacherProjectController(ProjectService projectService, TeamImportService teamImportService) {
		this.projectService = projectService;
		this.teamImportService = teamImportService;
	}

	@PreAuthorize("hasRole('TEACHER')")
	@PostMapping(path = "/courses/{courseId}/projects", consumes = MediaType.APPLICATION_JSON_VALUE)
	public ProjectResponse createProject(@AuthenticationPrincipal UserPrincipal principal,
			@PathVariable UUID courseId, @Valid @RequestBody CreateProjectRequest request) {
		log.info("createProject: teacher={} course={} name={}", principal != null ? principal.getId() : null,
				courseId, request.name());

		Project project = projectService.createTeamProject(courseId, principal.getId(), request.name(),
				request.deadline());
		return ProjectResponse.from(project);
	}

	@PreAuthorize("hasRole('TEACHER')")
	@PostMapping(path = "/projects/{projectId}/teams/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	public StudentImportResultResponse importTeams(@AuthenticationPrincipal UserPrincipal principal,
			@PathVariable UUID projectId, @RequestParam("file") MultipartFile file) {
		log.info("importTeams: teacher={} project={} file={} bytes={}",
				principal != null ? principal.getId() : null, projectId, file.getOriginalFilename(), file.getSize());

		try (InputStream in = file.getInputStream()) {
			return teamImportService.requestImport(projectId, principal.getId(), in);
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Failed to read uploaded CSV", ex);
		}
	}
}
