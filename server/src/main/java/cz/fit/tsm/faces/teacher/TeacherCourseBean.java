package cz.fit.tsm.faces.teacher;

import java.io.Serializable;
import java.time.Year;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import org.springframework.context.annotation.Lazy;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.SessionScope;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.dto.CourseRequestResponse;
import cz.fit.tsm.dto.CourseResponse;
import cz.fit.tsm.dto.CreateCourseRequest;
import cz.fit.tsm.dto.UserResponse;
import cz.fit.tsm.faces.common.HomeBean;
import cz.fit.tsm.faces.common.Messages;
import cz.fit.tsm.model.CourseStatus;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.security.UserPrincipal;
import cz.fit.tsm.service.AssistantScopeService;
import cz.fit.tsm.service.CourseArchiveService;
import cz.fit.tsm.service.CourseService;
import cz.fit.tsm.service.FolderProvisioningService;
import cz.fit.tsm.service.SubmissionScanService;
import cz.fit.tsm.service.SubmissionStatusView;
import jakarta.faces.context.FacesContext;
import jakarta.inject.Named;

@Named
@Component
@SessionScope
public class TeacherCourseBean implements Serializable {

	private static final long serialVersionUID = 1L;
	private static final int ACADEMIC_YEAR_OPTIONS = 2;

	private final CourseService courseService;
	private final HomeBean homeBean;
	private final TeacherNavBean nav;
	private final AssistantScopeService assistantScopeService;
	private final FolderProvisioningService folderProvisioningService;
	private final SubmissionScanService submissionScanService;
	private final SubmissionStatusView submissionStatusView;
	private final CourseArchiveService courseArchiveService;

	private String editId;
	private String name;
	private String description;
	private String academicYear;
	private CourseResponse selectedCourse;
	private List<CourseResponse> courses = Collections.emptyList();

	public TeacherCourseBean(CourseService courseService, HomeBean homeBean, @Lazy TeacherNavBean nav,
			AssistantScopeService assistantScopeService,
			FolderProvisioningService folderProvisioningService,
			SubmissionScanService submissionScanService,
			SubmissionStatusView submissionStatusView,
			CourseArchiveService courseArchiveService) {
		this.courseService = courseService;
		this.homeBean = homeBean;
		this.nav = nav;
		this.assistantScopeService = assistantScopeService;
		this.folderProvisioningService = folderProvisioningService;
		this.submissionScanService = submissionScanService;
		this.submissionStatusView = submissionStatusView;
		this.courseArchiveService = courseArchiveService;
		reloadCourses();
		prepareCreate();
	}

	public void reloadCourses() {
		UserPrincipal principal = homeBean.getCurrentPrincipal();
		courses = principal == null ? List.of() : courseService.listReadableCourses(principal);
		selectedCourse = null;
	}

	public boolean selectCourse(UUID courseId) {
		UserPrincipal principal = homeBean.getCurrentPrincipal();
		if (principal == null) {
			Messages.errorKey("teacher.course.forbidden");
			selectedCourse = null;
			return false;
		}
		if (!assistantScopeService.canRead(principal, courseId)) {
			Messages.errorKey("teacher.course.forbidden");
			selectedCourse = null;
			return false;
		}
		try {
			selectedCourse = courseService.getReadableCourse(principal, courseId);
			return true;
		}
		catch (ResponseStatusException ex) {
			Messages.error(ex.getReason() != null ? ex.getReason() : Messages.get("teacher.course.notFound"));
			selectedCourse = null;
			return false;
		}
	}

	public void prepareCreate() {
		editId = null;
		name = null;
		description = null;
		List<String> years = getAcademicYearOptions();
		academicYear = years.isEmpty() ? null : years.get(0);
	}

	public boolean prepareManage() {
		if (selectedCourse == null) {
			Messages.errorKey("teacher.course.notFound");
			return false;
		}
		UserResponse user = homeBean.getCurrentUser();
		if (user == null) {
			Messages.errorKey("teacher.course.forbidden");
			return false;
		}
		try {
			selectedCourse = courseService.getCourse(selectedCourse.id(), user.id());
			editId = null;
			name = selectedCourse.name();
			description = selectedCourse.description();
			academicYear = selectedCourse.academicYear();
			return true;
		}
		catch (ResponseStatusException ex) {
			Messages.error(ex.getReason() != null ? ex.getReason() : Messages.get("teacher.course.notFound"));
			selectedCourse = null;
			return false;
		}
	}

	@PreAuthorize("hasRole('TEACHER')")
	public void saveManagedCourse() {
		UserResponse user = homeBean.getCurrentUser();
		if (user == null || selectedCourse == null) {
			Messages.errorKey("teacher.course.forbidden");
			return;
		}
		try {
			selectedCourse = courseService.updateCourse(
					selectedCourse.id(),
					user.id(),
					new CreateCourseRequest(name, description, academicYear));
			name = selectedCourse.name();
			description = selectedCourse.description();
			academicYear = selectedCourse.academicYear();
			Messages.infoKey("teacher.course.manageSaved");
		}
		catch (ResponseStatusException ex) {
			Messages.error(ex.getReason() != null ? ex.getReason() : Messages.get("teacher.course.manageSaveFailed"));
		}
	}

	@PreAuthorize("hasRole('TEACHER')")
	public void removeManagedCourse() {
		UserResponse user = homeBean.getCurrentUser();
		if (user == null || selectedCourse == null) {
			Messages.errorKey("teacher.course.forbidden");
			return;
		}
		try {
			boolean pending = selectedCourse.status() == CourseStatus.PENDING;
			courseService.removeCourse(selectedCourse.id(), user.id());
			if (pending) {
				prepareCreate();
				nav.showCourses();
				return;
			}
			selectedCourse = courseService.getCourse(selectedCourse.id(), user.id());
			Messages.infoKey("teacher.course.manageRemoveRequested");
		}
		catch (ResponseStatusException ex) {
			Messages.error(ex.getReason() != null ? ex.getReason() : Messages.get("teacher.course.manageRemoveFailed"));
		}
	}

	@PreAuthorize("hasRole('TEACHER')")
	public void provisionFolders() {
		UserResponse user = homeBean.getCurrentUser();
		if (user == null || selectedCourse == null) {
			Messages.errorKey("teacher.course.forbidden");
			return;
		}
		try {
			folderProvisioningService.requestProvisioning(selectedCourse.id(), user.id());
			Messages.infoKey("teacher.course.provisionRequested");
		}
		catch (ResponseStatusException ex) {
			Messages.error(ex.getReason() != null ? ex.getReason()
					: Messages.get("teacher.course.provisionFailed"));
		}
	}

	@PreAuthorize("hasRole('TEACHER')")
	public void archiveCourse() {
		UserResponse user = homeBean.getCurrentUser();
		if (user == null || selectedCourse == null) {
			Messages.errorKey("teacher.course.forbidden");
			return;
		}
		try {
			CourseArchiveService.ArchiveRequestResult result =
					courseArchiveService.requestArchive(selectedCourse.id(), user.id());
			if (result == CourseArchiveService.ArchiveRequestResult.FLIPPED) {
				Messages.infoKey("teacher.course.archivedNow");
				prepareCreate();
				nav.showCourses();
			}
			else {
				Messages.infoKey("teacher.course.archiveRequested");
			}
		}
		catch (ResponseStatusException ex) {
			Messages.error(ex.getReason() != null ? ex.getReason()
					: Messages.get("teacher.course.archiveFailed"));
		}
	}

	@PreAuthorize("hasRole('TEACHER')")
	public void unarchiveCourse(UUID courseId) {
		UserResponse user = homeBean.getCurrentUser();
		if (user == null) {
			Messages.errorKey("teacher.course.forbidden");
			return;
		}
		try {
			CourseArchiveService.ArchiveRequestResult result =
					courseArchiveService.requestUnarchive(courseId, user.id());
			if (result == CourseArchiveService.ArchiveRequestResult.FLIPPED) {
				Messages.infoKey("teacher.course.unarchivedNow");
			}
			else {
				Messages.infoKey("teacher.course.unarchiveRequested");
			}
		}
		catch (ResponseStatusException ex) {
			Messages.error(ex.getReason() != null ? ex.getReason()
					: Messages.get("teacher.course.unarchiveFailed"));
		}
	}

	/** Archived courses owned by the current teacher (empty for TA / anonymous). */
	public List<CourseResponse> getArchivedCourses() {
		UserResponse user = homeBean.getCurrentUser();
		if (user == null || user.role() != UserRole.TEACHER) {
			return List.of();
		}
		return courseService.listArchivedCourses(user.id());
	}

	@PreAuthorize("hasRole('TEACHER')")
	public void scanSubmissions() {
		UserResponse user = homeBean.getCurrentUser();
		if (user == null || selectedCourse == null) {
			Messages.errorKey("teacher.course.forbidden");
			return;
		}
		try {
			submissionScanService.requestScan(selectedCourse.id(), user.id());
			FacesContext.getCurrentInstance().getAttributes().remove(submissionStatusKey(selectedCourse.id()));
			Messages.infoKey("teacher.submission.scanRequested");
		}
		catch (ResponseStatusException ex) {
			Messages.error(ex.getReason() != null ? ex.getReason()
					: Messages.get("teacher.submission.scanFailed"));
		}
	}

	/**
	 * Current submission status for the selected course (live roster × submissions).
	 * Readable by TA; only the "Scan now" action is TEACHER-gated.
	 */
	public SubmissionStatusView.CourseStatus getSubmissionStatus() {
		if (selectedCourse == null) {
			return new SubmissionStatusView.CourseStatus(java.util.List.of(), java.util.List.of());
		}
		UUID courseId = selectedCourse.id();
		// The view reads this several times per render, so keep it for this request only: scan results
		// are uploaded outside this session and must show on the next page view.
		return (SubmissionStatusView.CourseStatus) FacesContext.getCurrentInstance().getAttributes()
				.computeIfAbsent(submissionStatusKey(courseId), key -> submissionStatusView.build(courseId));
	}

	private static String submissionStatusKey(UUID courseId) {
		return "submissionStatus:" + courseId;
	}

	public void cancelManage() {
		nav.showCourseProjects();
	}

	public void prepareEdit(UUID operationId) {
		UserResponse user = homeBean.getCurrentUser();
		if (user == null) {
			Messages.errorKey("teacher.course.forbidden");
			prepareCreate();
			return;
		}
		try {
			CourseRequestResponse request = courseService.getCourseRequest(operationId, user.id());
			if (request.status() == ServerOperationStatus.COMPLETED) {
				Messages.errorKey("teacher.requests.notEditable");
				prepareCreate();
				return;
			}
			editId = request.id().toString();
			name = request.name();
			description = request.description();
			academicYear = request.academicYear();
		}
		catch (ResponseStatusException ex) {
			Messages.error(ex.getReason() != null ? ex.getReason() : Messages.get("teacher.requests.notFound"));
			prepareCreate();
		}
	}

	@PreAuthorize("hasRole('TEACHER')")
	public void saveCourse() {
		UserResponse user = homeBean.getCurrentUser();
		if (user == null) {
			Messages.errorKey("teacher.course.forbidden");
			return;
		}
		try {
			CreateCourseRequest request = new CreateCourseRequest(name, description, academicYear);
			if (!isEditMode()) {
				courseService.requestCourse(user.id(), request);
				reloadCourses();
				prepareCreate();
				nav.showCourses();
				return;
			}
			courseService.updateCourseRequest(UUID.fromString(editId), user.id(), request);
			prepareCreate();
			nav.showRequests();
		}
		catch (ResponseStatusException ex) {
			Messages.error(ex.getReason() != null ? ex.getReason() : Messages.get("teacher.course.failed"));
		}
	}

	public void cancelCourseForm() {
		boolean editing = isEditMode();
		prepareCreate();
		if (editing) {
			nav.showRequests();
		}
		else {
			nav.showCourses();
		}
	}

	public boolean isEditMode() {
		return editId != null && !editId.isBlank();
	}

	public boolean isReadOnly() {
		UserResponse u = homeBean.getCurrentUser();
		return u != null && u.role() == UserRole.TA;
	}

	public String getEditId() {
		return editId;
	}

	public void setEditId(String editId) {
		this.editId = editId;
	}

	public List<CourseResponse> getCourses() {
		return courses;
	}

	public CourseResponse getSelectedCourse() {
		return selectedCourse;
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

	public String getAcademicYear() {
		return academicYear;
	}

	public void setAcademicYear(String academicYear) {
		this.academicYear = academicYear;
	}

	public List<String> getAcademicYearOptions() {
		int startYear = Year.now().getValue();
		List<String> options = new ArrayList<>(ACADEMIC_YEAR_OPTIONS);
		for (int i = 0; i < ACADEMIC_YEAR_OPTIONS; i++) {
			int year = startYear + i;
			options.add(year + "/" + (year + 1));
		}
		return options;
	}
}
