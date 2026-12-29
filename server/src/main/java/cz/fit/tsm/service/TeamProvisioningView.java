package cz.fit.tsm.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;

import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.EnrollmentStatus;
import cz.fit.tsm.model.Project;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.ProjectRepository;
import cz.fit.tsm.repository.UserRepository;
import cz.fit.tsm.service.csv.ParsedTeamRow;

/**
 * Resolves the {@code provisioning} block for an IMPORT_TEAMS operation LIVE
 * from the database at serialization time (F7). The block is never persisted:
 * group logins reflect the current DB state when the client polls.
 *
 * <p>The block carries only the parts the client needs to create per-team Linux
 * groups: {@code course_name} + {@code academic_year} (for group-name
 * derivation) and, per team, a {@code team_name} plus a {@code members} list of
 * {@code {login}}. It carries NO {@code admission_number}, email, or name — the
 * PII invariant (N-series). The login is read from the enrolled {@link User}.
 * Target-only group_scope attestations let the client reject namespace collisions
 * without exposing the global course/team inventory in shared responses.
 *
 * <p>A row whose {@code admission_number} is unknown or not actively enrolled in the
 * project's course (a withdrawn enrollment counts as not enrolled) is simply omitted here; it surfaces as an ERROR at feedback
 * time (Task 8). This component — not the DTO — touches the repositories.
 */
@Component
public class TeamProvisioningView {

    private final UserRepository userRepository;
 private final TeamGroupScope groupScope;
    private final ProjectRepository projectRepository;
    private final CourseRepository courseRepository;
    private final EnrollmentRepository enrollmentRepository;

    public TeamProvisioningView(UserRepository userRepository,
            ProjectRepository projectRepository,
            CourseRepository courseRepository,
            EnrollmentRepository enrollmentRepository, TeamGroupScope groupScope) {
        this.userRepository = userRepository;
 this.groupScope = groupScope;
        this.projectRepository = projectRepository;
        this.courseRepository = courseRepository;
        this.enrollmentRepository = enrollmentRepository;
    }

    public Map<String, Object> build(Map<String, Object> payload, UUID projectId) {
        Project project = projectRepository.findById(projectId).orElse(null);
        if (project == null) {
            return null;
        }
        Course course = courseRepository.findById(project.getCourseId()).orElse(null);
        if (course == null) {
            return null;
        }

        // Group rows by team, preserving first-seen team order and row order.
        Map<String, List<Map<String, Object>>> teams = new LinkedHashMap<>();
        for (ParsedTeamRow row : TeamImportPayload.decodeRows(payload)) {
            List<Map<String, Object>> members = teams.computeIfAbsent(row.teamName(), key -> new ArrayList<>());
            User user = userRepository.findByAdmissionNumber(row.admissionNumber()).orElse(null);
            if (user == null) {
                continue;
            }
            if (!isActiveInCourse(course.getId(), user)) {
                continue;
            }
            // Only the login — no admission_number, email, or name (PII invariant).
            members.add(Map.of("login", user.getUsername()));
        }

        List<Map<String, Object>> teamBlocks = new ArrayList<>();
        for (Map.Entry<String, List<Map<String, Object>>> entry : teams.entrySet()) {
            // Include the team even with zero resolved members so the client can
            // still create the (empty) Linux group; Task 7 handles empty members.
            Map<String, Object> team = new LinkedHashMap<>();
            team.put("team_name", entry.getKey());
            team.put("members", entry.getValue());
            teamBlocks.add(team);
        }

        Map<String, Object> block = new LinkedHashMap<>();
        block.put("course_name", course.getName());
        block.put("academic_year", course.getAcademicYear());
        block.put("teams", teamBlocks);
        block.put("group_scope", groupScope.build(projectId, teams.keySet()));
        return block;
    }

    /**
     * A student only counts as a member while both the account and the enrollment in THIS course
     * are ACTIVE. Withdrawn enrollments are kept as history, so asking "does a row exist" would
     * still resolve students who were removed from the course, and the client would add them to
     * the Linux team group. Same rule as {@link StudentProvisioningView}.
     */
    private boolean isActiveInCourse(UUID courseId, User user) {
        if (user.getStatus() != UserStatus.ACTIVE) {
            return false;
        }
        return enrollmentRepository.findByCourseIdAndStudentId(courseId, user.getId())
                .map(enrollment -> enrollment.getStatus() == EnrollmentStatus.ACTIVE)
                .orElse(false);
    }
}
