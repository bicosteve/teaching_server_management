package cz.fit.tsm.faces.teacher;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import org.springframework.context.annotation.Lazy;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.SessionScope;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.dto.AssignmentResponse;
import cz.fit.tsm.dto.CourseResponse;
import cz.fit.tsm.dto.UserResponse;
import cz.fit.tsm.faces.common.HomeBean;
import cz.fit.tsm.faces.common.Messages;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.repository.AssignmentRepository;
import cz.fit.tsm.service.AssignmentService;
import jakarta.inject.Named;

/**
 * Backs the teacher's "Manage Assignments" view: lists the selected course's
 * individual assignments and creates one with a required deadline. The
 * individual counterpart to {@link TeacherProjectBean} — the two tracks share
 * only the folder tree, never entities or submission rows.
 */
@Named
@Component
@SessionScope
public class TeacherAssignmentBean implements Serializable {

	private static final long serialVersionUID = 1L;

	private final AssignmentService assignmentService;
	private final AssignmentRepository assignmentRepository;
	private final HomeBean homeBean;
	private final TeacherCourseBean courseBean;

	private String newAssignmentName;
	private String newAssignmentDescription;
	private LocalDateTime newAssignmentDeadline;

	public TeacherAssignmentBean(AssignmentService assignmentService, AssignmentRepository assignmentRepository,
			HomeBean homeBean, @Lazy TeacherCourseBean courseBean) {
		this.assignmentService = assignmentService;
		this.assignmentRepository = assignmentRepository;
		this.homeBean = homeBean;
		this.courseBean = courseBean;
	}

	/**
	 * Creates an assignment in the selected course from the form fields, then
	 * clears the form. Name and deadline are required.
	 */
	@PreAuthorize("hasRole('TEACHER')")
	public void createAssignment() {
		UserResponse user = homeBean.getCurrentUser();
		CourseResponse course = courseBean.getSelectedCourse();
		if (user == null || course == null) {
			Messages.errorKey("teacher.assignment.noCourse");
			return;
		}
		if (newAssignmentName == null || newAssignmentName.isBlank()) {
			Messages.errorKey("teacher.assignment.nameRequired");
			return;
		}
		if (newAssignmentDeadline == null) {
			Messages.errorKey("teacher.assignment.deadlineRequired");
			return;
		}
		try {
			assignmentService.createAssignment(course.id(), user.id(), newAssignmentName.trim(),
					newAssignmentDescription, newAssignmentDeadline.atZone(ZoneId.systemDefault()).toInstant());
			newAssignmentName = null;
			newAssignmentDescription = null;
			newAssignmentDeadline = null;
			Messages.infoKey("teacher.assignment.created");
		}
		catch (ResponseStatusException ex) {
			Messages.error(ex.getReason() != null ? ex.getReason()
					: Messages.get("teacher.assignment.createFailed"));
		}
	}

	/**
	 * The assignments in the selected course, loaded fresh on each render. Empty
	 * when no course is selected.
	 */
	public List<AssignmentResponse> getAssignments() {
		CourseResponse course = courseBean.getSelectedCourse();
		if (course == null) {
			return List.of();
		}
		return assignmentRepository.findByCourseId(course.id()).stream()
				.map(AssignmentResponse::from)
				.toList();
	}

	public boolean isReadOnly() {
		UserResponse u = homeBean.getCurrentUser();
		return u != null && u.role() == UserRole.TA;
	}

	public String getNewAssignmentName() {
		return newAssignmentName;
	}

	public void setNewAssignmentName(String newAssignmentName) {
		this.newAssignmentName = newAssignmentName;
	}

	public String getNewAssignmentDescription() {
		return newAssignmentDescription;
	}

	public void setNewAssignmentDescription(String newAssignmentDescription) {
		this.newAssignmentDescription = newAssignmentDescription;
	}

	public LocalDateTime getNewAssignmentDeadline() {
		return newAssignmentDeadline;
	}

	public void setNewAssignmentDeadline(LocalDateTime newAssignmentDeadline) {
		this.newAssignmentDeadline = newAssignmentDeadline;
	}
}
