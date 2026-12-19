package cz.fit.tsm.faces.student;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.SessionScope;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.dto.ProjectResponse;
import cz.fit.tsm.dto.RosterEntry;
import cz.fit.tsm.dto.StudentEnrollmentView;
import cz.fit.tsm.dto.StudentTeamView;
import cz.fit.tsm.dto.UserResponse;
import cz.fit.tsm.faces.common.HomeBean;
import cz.fit.tsm.faces.common.Messages;
import cz.fit.tsm.model.EnrollmentStatus;
import cz.fit.tsm.repository.ProjectRepository;
import cz.fit.tsm.service.EnrollmentQueryService;
import cz.fit.tsm.service.StudentTeamQuery;
import cz.fit.tsm.service.StudentTeamService;
import jakarta.inject.Named;

/**
 * Backs the student's "My Team" page (PR #18): for each course the student is
 * ACTIVE in, they can see their current team (pending or provisioned), register
 * a new team by picking teammates and a target project, edit the roster, attach
 * the team to a (different) project, or withdraw a still-pending team.
 *
 * <p>Pure wiring over the existing backend contracts — all validation lives in
 * {@link StudentTeamService}, which throws {@link ResponseStatusException} whose
 * reason is an i18n key; each action resolves that key via {@link Messages} and
 * surfaces it as a FacesMessage. The current user is read fresh on every call
 * (never cached) so the page always reflects the live roster, and every reader
 * renders an empty state (never an error) when no one is logged in or no course
 * is selected.
 */
@Named
@Component
@SessionScope
public class StudentTeamBean implements Serializable {

    private static final long serialVersionUID = 1L;

    private final HomeBean homeBean;
    private final EnrollmentQueryService enrollmentQueryService;
    private final StudentTeamQuery studentTeamQuery;
    private final StudentTeamService studentTeamService;
    private final ProjectRepository projectRepository;

    private UUID selectedCourseId;
    private UUID selectedProjectId;
    private List<UUID> selectedMemberIds = new ArrayList<>();

    public StudentTeamBean(HomeBean homeBean, EnrollmentQueryService enrollmentQueryService,
            StudentTeamQuery studentTeamQuery, StudentTeamService studentTeamService,
            ProjectRepository projectRepository) {
        this.homeBean = homeBean;
        this.enrollmentQueryService = enrollmentQueryService;
        this.studentTeamQuery = studentTeamQuery;
        this.studentTeamService = studentTeamService;
        this.projectRepository = projectRepository;
    }

    /**
     * The id of the logged-in student, or {@code null} when no one is logged in.
     * Read fresh on every call so actions reflect the current session rather than
     * a stale, cached user.
     */
    private UUID currentUserId() {
        UserResponse user = homeBean.getCurrentUser();
        return user == null ? null : user.id();
    }

    /**
     * The student's courses they are currently ACTIVE in — the only courses in
     * which a team may be formed. Empty when no one is logged in.
     */
    public List<StudentEnrollmentView> getMyActiveCourses() {
        UUID studentId = currentUserId();
        if (studentId == null) {
            return List.of();
        }
        return enrollmentQueryService.listMyEnrollments(studentId).stream()
                .filter(e -> e.status() == EnrollmentStatus.ACTIVE)
                .toList();
    }

    public boolean isHasActiveCourses() {
        return !getMyActiveCourses().isEmpty();
    }

    /** The course the student is currently acting on, or {@code null} if none picked. */
    public UUID getSelectedCourseId() {
        return selectedCourseId;
    }

    public void setSelectedCourseId(UUID selectedCourseId) {
        this.selectedCourseId = selectedCourseId;
    }

    public boolean isCourseSelected() {
        return selectedCourseId != null;
    }

    /**
     * Picks the course to manage a team in and resets the register/edit form
     * selections so they do not leak across courses.
     */
    public void selectCourse(UUID courseId) {
        this.selectedCourseId = courseId;
        this.selectedProjectId = null;
        this.selectedMemberIds = new ArrayList<>();
    }

    /** The name of the selected course for display, empty when none is selected. */
    public String getSelectedCourseName() {
        if (selectedCourseId == null) {
            return "";
        }
        return getMyActiveCourses().stream()
                .filter(e -> selectedCourseId.equals(e.courseId()))
                .map(StudentEnrollmentView::courseName)
                .findFirst()
                .orElse("");
    }

    /**
     * The student's team in the selected course, or {@code null} if they are on no
     * team there (or no course is selected). Resolved fresh on each render.
     */
    public StudentTeamView getMyTeam() {
        UUID studentId = currentUserId();
        if (studentId == null || selectedCourseId == null) {
            return null;
        }
        return studentTeamQuery.myTeam(studentId, selectedCourseId).orElse(null);
    }

    public boolean isHasTeam() {
        return getMyTeam() != null;
    }

    /**
     * The selectable teammates for the selected course: ACTIVE course-mates not
     * already on a team (excludes self). Empty when no course is selected.
     */
    public List<RosterEntry> getCandidates() {
        UUID studentId = currentUserId();
        if (studentId == null || selectedCourseId == null) {
            return List.of();
        }
        return enrollmentQueryService.listTeammateCandidates(studentId, selectedCourseId);
    }

    /** The team-projects in the selected course to pick a target from. Empty when none selected. */
    public List<ProjectResponse> getCourseProjects() {
        if (selectedCourseId == null) {
            return List.of();
        }
        return projectRepository.findByCourseId(selectedCourseId).stream()
                .map(ProjectResponse::from)
                .toList();
    }

    public UUID getSelectedProjectId() {
        return selectedProjectId;
    }

    public void setSelectedProjectId(UUID selectedProjectId) {
        this.selectedProjectId = selectedProjectId;
    }

    public List<UUID> getSelectedMemberIds() {
        return selectedMemberIds;
    }

    public void setSelectedMemberIds(List<UUID> selectedMemberIds) {
        this.selectedMemberIds = selectedMemberIds;
    }

    /**
     * Registers a new team in the selected course from the picked project and
     * teammates. Validation failures surface as a FacesMessage via the i18n key.
     */
    public void register() {
        UUID studentId = currentUserId();
        if (studentId == null || selectedCourseId == null) {
            return;
        }
        try {
            studentTeamService.registerTeam(studentId, selectedCourseId, selectedProjectId,
                    selectedMemberIds);
            Messages.infoKey("studentTeam.registered");
            this.selectedMemberIds = new ArrayList<>();
            this.selectedProjectId = null;
        }
        catch (ResponseStatusException ex) {
            surface(ex);
        }
    }

    /** Edits the owner's roster in the selected course to the currently picked teammates. */
    public void saveRoster() {
        UUID studentId = currentUserId();
        if (studentId == null || selectedCourseId == null) {
            return;
        }
        try {
            studentTeamService.editRoster(studentId, selectedCourseId, selectedProjectId,
                    selectedMemberIds);
            Messages.infoKey("studentTeam.rosterSaved");
        }
        catch (ResponseStatusException ex) {
            surface(ex);
        }
    }

    /** Attaches the owner's team to the picked (possibly different) project in the course. */
    public void attach() {
        UUID studentId = currentUserId();
        if (studentId == null || selectedCourseId == null) {
            return;
        }
        try {
            studentTeamService.attachToProject(studentId, selectedCourseId, selectedProjectId,
                    selectedMemberIds);
            Messages.infoKey("studentTeam.attached");
        }
        catch (ResponseStatusException ex) {
            surface(ex);
        }
    }

    /** Withdraws (cancels) the owner's still-pending team in the selected course. */
    public void withdraw() {
        UUID studentId = currentUserId();
        if (studentId == null || selectedCourseId == null) {
            return;
        }
        try {
            studentTeamService.withdraw(studentId, selectedCourseId);
            Messages.infoKey("studentTeam.withdrawn");
        }
        catch (ResponseStatusException ex) {
            surface(ex);
        }
    }

    /**
     * Surfaces a validation failure: the exception's reason is an i18n key, so it
     * is resolved against the message bundle and shown as an error FacesMessage.
     */
    private void surface(ResponseStatusException ex) {
        String reason = ex.getReason();
        Messages.errorKey(reason != null ? reason : "studentTeam.actionFailed");
    }
}
