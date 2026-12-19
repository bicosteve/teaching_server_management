package cz.fit.tsm.faces.teacher;

import java.io.IOException;
import java.io.InputStream;
import java.io.Serializable;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import org.primefaces.event.FileUploadEvent;
import org.springframework.context.annotation.Lazy;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.SessionScope;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.dto.CourseResponse;
import cz.fit.tsm.dto.ProjectResponse;
import cz.fit.tsm.dto.ProjectTeamView;
import cz.fit.tsm.dto.StudentImportResultResponse;
import cz.fit.tsm.dto.UserResponse;
import cz.fit.tsm.faces.common.HomeBean;
import cz.fit.tsm.faces.common.Messages;
import cz.fit.tsm.model.FirewallRules;
import cz.fit.tsm.model.Team;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.repository.FirewallRulesRepository;
import cz.fit.tsm.repository.ProjectRepository;
import cz.fit.tsm.repository.TeamRepository;
import cz.fit.tsm.service.FirewallRuleService;
import cz.fit.tsm.service.ProjectService;
import cz.fit.tsm.service.StudentTeamQuery;
import cz.fit.tsm.service.TeamImportService;
import cz.fit.tsm.service.csv.CsvFormatException;
import jakarta.inject.Named;

import java.util.UUID;

/**
 * Backs the teacher's "Manage Projects" view (F7): lists the selected course's
 * team-projects, creates a team-project, and accepts a
 * {@code team_name,admission_number} CSV upload for a project. The upload
 * validates the rows and enqueues an admin-approval request — no Team or Linux
 * group is created here; the teacher sees a preview of the row outcomes.
 *
 * <p>Mirrors {@link TeacherStudentBean}: {@link #handleUpload(FileUploadEvent)}
 * reads the uploaded file's stream, calls the service, and stores the result
 * rows for display, handling errors via {@link Messages}.
 */
@Named
@Component
@SessionScope
public class TeacherProjectBean implements Serializable {

	private static final long serialVersionUID = 1L;

	private final ProjectService projectService;
	private final TeamImportService teamImportService;
	private final ProjectRepository projectRepository;
	private final HomeBean homeBean;
	private final TeacherCourseBean courseBean;
	private final FirewallRuleService firewallRuleService;
	private final TeamRepository teamRepository;
	private final FirewallRulesRepository firewallRulesRepository;
	private final StudentTeamQuery studentTeamQuery;

	private String newProjectName;
	private LocalDateTime newProjectDeadline;
	private ProjectResponse selectedProject;
	private StudentImportResultResponse result;

	private TeamRow selectedTeam;
	private String firewallIptables;
	private String firewallHostsAllow;

	public TeacherProjectBean(ProjectService projectService, TeamImportService teamImportService,
			ProjectRepository projectRepository, HomeBean homeBean, @Lazy TeacherCourseBean courseBean,
			FirewallRuleService firewallRuleService, TeamRepository teamRepository,
			FirewallRulesRepository firewallRulesRepository, StudentTeamQuery studentTeamQuery) {
		this.projectService = projectService;
		this.teamImportService = teamImportService;
		this.projectRepository = projectRepository;
		this.homeBean = homeBean;
		this.courseBean = courseBean;
		this.firewallRuleService = firewallRuleService;
		this.teamRepository = teamRepository;
		this.firewallRulesRepository = firewallRulesRepository;
		this.studentTeamQuery = studentTeamQuery;
	}

	/**
	 * A team row for the firewall editor: the team id + name, plus the current
	 * firewall rule state ({@code none}/{@code set}) and last write status.
	 */
	public record TeamRow(UUID id, String name, String ruleStatus, String lastWriteStatus) {
	}

	/**
	 * Creates a team-project in the selected course from {@link #newProjectName},
	 * then clears the form. No teams are created — the teacher imports a CSV
	 * afterwards.
	 */
	@PreAuthorize("hasRole('TEACHER')")
	public void createProject() {
		UserResponse user = homeBean.getCurrentUser();
		CourseResponse course = courseBean.getSelectedCourse();
		if (user == null || course == null) {
			Messages.errorKey("f7.teamImport.noCourse");
			return;
		}
		if (newProjectName == null || newProjectName.isBlank()) {
			Messages.errorKey("teacher.project.nameRequired");
			return;
		}
		if (newProjectDeadline == null) {
			Messages.errorKey("teacher.project.deadlineRequired");
			return;
		}
		try {
			projectService.createTeamProject(course.id(), user.id(), newProjectName.trim(),
					newProjectDeadline.atZone(ZoneId.systemDefault()).toInstant());
			newProjectName = null;
			newProjectDeadline = null;
			Messages.infoKey("teacher.project.created");
		}
		catch (ResponseStatusException ex) {
			Messages.error(ex.getReason() != null ? ex.getReason()
					: Messages.get("teacher.project.createFailed"));
		}
	}

	/**
	 * Handles a team CSV upload for the selected project: reads the file's stream,
	 * enqueues the import (PENDING — no users/teams created), and stores the
	 * per-row preview for display. Mirrors
	 * {@link TeacherStudentBean#handleUpload(FileUploadEvent)}.
	 */
	@PreAuthorize("hasRole('TEACHER')")
	public void handleUpload(FileUploadEvent event) {
		UserResponse user = homeBean.getCurrentUser();
		if (user == null || selectedProject == null) {
			Messages.errorKey("f7.teamImport.noProject");
			return;
		}

		this.result = null;
		try (InputStream in = event.getFile().getInputStream()) {
			this.result = teamImportService.requestImport(selectedProject.id(), user.id(), in);
			Messages.info(Messages.get("f7.teamImport.requested"));
		}
		catch (CsvFormatException ex) {
			Messages.errorKey("f7.teamImport.badHeader");
		}
		catch (ResponseStatusException ex) {
			Messages.error(ex.getReason() != null ? ex.getReason() : Messages.get("f7.teamImport.failed"));
		}
		catch (IOException ex) {
			Messages.errorKey("f7.teamImport.failed");
		}
	}

	/** Selects the project a subsequent team-CSV upload applies to. */
	public void selectProject(ProjectResponse project) {
		this.selectedProject = project;
		this.result = null;
	}

	/**
	 * The team-projects in the selected course, loaded fresh on each render so it
	 * never depends on a transient summary. Empty when no course is selected.
	 */
	public List<ProjectResponse> getProjects() {
		CourseResponse course = courseBean.getSelectedCourse();
		if (course == null) {
			return List.of();
		}
		return projectRepository.findByCourseId(course.id()).stream()
				.map(ProjectResponse::from)
				.toList();
	}

	public ProjectResponse getSelectedProject() {
		return selectedProject;
	}

	public StudentImportResultResponse getResult() {
		return result;
	}

	public boolean isHasResult() {
		return result != null;
	}

	public boolean isReadOnly() {
		UserResponse u = homeBean.getCurrentUser();
		return u != null && u.role() == UserRole.TA;
	}

	/** Localised one-line summary of the import counts for the view. */
	public String getSummary() {
		if (result == null) {
			return "";
		}
		return Messages.get("f1.import.previewCounts")
				.replace("{0}", Integer.toString(result.pending()))
				.replace("{1}", Integer.toString(result.errors()));
	}

	public String getNewProjectName() {
		return newProjectName;
	}

	public void setNewProjectName(String newProjectName) {
		this.newProjectName = newProjectName;
	}

	public LocalDateTime getNewProjectDeadline() {
		return newProjectDeadline;
	}

	public void setNewProjectDeadline(LocalDateTime newProjectDeadline) {
		this.newProjectDeadline = newProjectDeadline;
	}

	/**
	 * The teams of a project, each decorated with its firewall rule state, loaded
	 * fresh on render. (Per-project N+1 on firewall_rules — acceptable for the
	 * small team counts here; batch-later nit.)
	 */
	public List<TeamRow> getTeams(UUID projectId) {
		if (projectId == null) {
			return List.of();
		}
		return teamRepository.findByProjectId(projectId).stream()
				.map(this::toTeamRow)
				.toList();
	}

	/**
	 * The provisioned student teams on a project with their members' display info,
	 * for the teacher's read-only "who is on each team" view. Thin pass-through to
	 * {@link StudentTeamQuery#teamsForProject(UUID)}, loaded fresh on render. Empty
	 * when {@code projectId} is null.
	 */
	public List<ProjectTeamView> projectTeams(UUID projectId) {
		if (projectId == null) {
			return List.of();
		}
		return studentTeamQuery.teamsForProject(projectId);
	}

	private TeamRow toTeamRow(Team team) {
		FirewallRules row = firewallRulesRepository.findByTeamId(team.getId()).orElse(null);
		String ruleStatus = row == null ? "none" : "set";
		String lastWriteStatus = row == null ? null : row.getLastWriteStatus();
		return new TeamRow(team.getId(), team.getName(), ruleStatus, lastWriteStatus);
	}

	/**
	 * Selects a team for the firewall editor and pre-fills the two rule fields
	 * from its stored row (empty if none yet).
	 */
	public void editFirewallRules(TeamRow team) {
		this.selectedTeam = team;
		FirewallRules row = firewallRulesRepository.findByTeamId(team.id()).orElse(null);
		this.firewallIptables = row == null ? "" : nullToEmpty(row.getIptablesRules());
		this.firewallHostsAllow = row == null ? "" : nullToEmpty(row.getHostsAllow());
	}

	/**
	 * Validates (via the service) and submits the selected team's firewall rules,
	 * enqueuing the write op. Surfaces validation errors via {@link Messages}
	 * without throwing (mirrors {@link #handleUpload}).
	 */
	@PreAuthorize("hasRole('TEACHER')")
	public void saveFirewallRules() {
		UserResponse user = homeBean.getCurrentUser();
		if (user == null || selectedTeam == null) {
			Messages.errorKey("teacher.firewall.noTeam");
			return;
		}
		try {
			firewallRuleService.submit(selectedTeam.id(), user.id(),
					firewallIptables != null ? firewallIptables : "",
					firewallHostsAllow != null ? firewallHostsAllow : "");
			Messages.infoKey("teacher.firewall.saved");
		}
		catch (ResponseStatusException ex) {
			// The reason is an i18n key for a validation failure; resolve it.
			String reason = ex.getReason();
			Messages.error(reason != null ? Messages.get(reason)
					: Messages.get("teacher.firewall.saveFailed"));
		}
	}

	private static String nullToEmpty(String value) {
		return value == null ? "" : value;
	}

	public TeamRow getSelectedTeam() {
		return selectedTeam;
	}

	public String getFirewallIptables() {
		return firewallIptables;
	}

	public void setFirewallIptables(String firewallIptables) {
		this.firewallIptables = firewallIptables;
	}

	public String getFirewallHostsAllow() {
		return firewallHostsAllow;
	}

	public void setFirewallHostsAllow(String firewallHostsAllow) {
		this.firewallHostsAllow = firewallHostsAllow;
	}
}
