package cz.fit.tsm.faces.teacher;

import java.io.Serializable;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.primefaces.PrimeFaces;
import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.SessionScope;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.dto.CourseResponse;
import cz.fit.tsm.dto.CreateProjectRequest;
import cz.fit.tsm.dto.ProjectResponse;
import cz.fit.tsm.dto.UserResponse;
import cz.fit.tsm.faces.common.HomeBean;
import cz.fit.tsm.faces.common.Messages;
import cz.fit.tsm.model.ProjectType;
import cz.fit.tsm.service.ProjectService;
import jakarta.faces.model.SelectItem;
import jakarta.inject.Named;

/**
 * Backing bean for the "Manage Projects" page of the selected course.
 * The same dialog is used for creating and editing; editId tells us which one it is.
 */
@Named
@Component
@SessionScope
public class TeacherProjectBean implements Serializable {

	private static final long serialVersionUID = 1L;

	private final ProjectService projectService;
	private final HomeBean homeBean;
	private final TeacherCourseBean courseBean;

	private List<ProjectResponse> projects = List.of();
	// which course the list above belongs to, so we reload when the teacher switches course
	private UUID loadedCourseId;

	private String editId;
	private String name;
	private String description;
	private ProjectType type = ProjectType.INDIVIDUAL;
	private LocalDateTime deadline;

	public TeacherProjectBean(ProjectService projectService, HomeBean homeBean, TeacherCourseBean courseBean) {
		this.projectService = projectService;
		this.homeBean = homeBean;
		this.courseBean = courseBean;
	}

	public List<ProjectResponse> getProjects() {
		ensureLoaded();
		return projects;
	}

	// JSF calls the getter several times per render, so we only hit the database when needed.
	private void ensureLoaded() {
		UserResponse user = homeBean.getCurrentUser();
		CourseResponse course = courseBean.getSelectedCourse();
		if (user == null || course == null) {
			projects = List.of();
			loadedCourseId = null;
			return;
		}
		if (course.id().equals(loadedCourseId)) {
			return;
		}
		try {
			projects = projectService.listProjects(course.id(), user.id());
			loadedCourseId = course.id();
		}
		catch (ResponseStatusException ex) {
			projects = List.of();
			loadedCourseId = null;
		}
	}

	private void reload() {
		loadedCourseId = null;
		ensureLoaded();
	}

	public void prepareCreate() {
		editId = null;
		name = null;
		description = null;
		type = ProjectType.INDIVIDUAL;
		deadline = null;
	}

	public void prepareEdit(UUID projectId) {
		ProjectResponse project = projects.stream()
				.filter(p -> p.id().equals(projectId))
				.findFirst()
				.orElse(null);
		if (project == null) {
			Messages.errorKey("project.notFound");
			prepareCreate();
			return;
		}
		editId = project.id().toString();
		name = project.name();
		description = project.description();
		type = project.type();
		deadline = project.deadlineLocal();
	}

	public void saveProject() {
		UserResponse user = homeBean.getCurrentUser();
		CourseResponse course = courseBean.getSelectedCourse();
		if (user == null || course == null) {
			Messages.errorKey("project.forbidden");
			return;
		}
		try {
			CreateProjectRequest request = new CreateProjectRequest(name, description, type, toInstantDeadline());
			if (isEditMode()) {
				projectService.updateProject(course.id(), UUID.fromString(editId), user.id(), request);
			}
			else {
				projectService.createProject(course.id(), user.id(), request);
			}
			reload();
			// the page uses this to know when it can close the dialog
			PrimeFaces.current().ajax().addCallbackParam("saved", true);
		}
		catch (ResponseStatusException ex) {
			Messages.error(ex.getReason() != null ? ex.getReason() : Messages.get("project.saveFailed"));
		}
	}

	public void removeProject(UUID projectId) {
		UserResponse user = homeBean.getCurrentUser();
		CourseResponse course = courseBean.getSelectedCourse();
		if (user == null || course == null) {
			Messages.errorKey("project.forbidden");
			return;
		}
		try {
			projectService.removeProject(course.id(), projectId, user.id());
			Messages.infoKey("project.removed");
			reload();
		}
		catch (ResponseStatusException ex) {
			Messages.error(ex.getReason() != null ? ex.getReason() : Messages.get("project.removeFailed"));
		}
	}

	private Instant toInstantDeadline() {
		return deadline == null ? null : deadline.atZone(ZoneId.systemDefault()).toInstant();
	}

	public boolean isEditMode() {
		return editId != null && !editId.isBlank();
	}

	public List<SelectItem> getTypeItems() {
		List<SelectItem> items = new ArrayList<>();
		for (ProjectType t : ProjectType.values()) {
			items.add(new SelectItem(t, Messages.get("project.type." + t.name())));
		}
		return items;
	}

	public String getEditId() {
		return editId;
	}

	public void setEditId(String editId) {
		this.editId = editId;
	}

	public String getName() {
		return name;
	}

	public void setName(String name) {
		this.name = name;
	}

	public String getDescription() {
		return description;
	}

	public void setDescription(String description) {
		this.description = description;
	}

	public ProjectType getType() {
		return type;
	}

	public void setType(ProjectType type) {
		this.type = type;
	}

	public LocalDateTime getDeadline() {
		return deadline;
	}

	public void setDeadline(LocalDateTime deadline) {
		this.deadline = deadline;
	}
}
