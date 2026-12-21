package cz.fit.tsm.service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.Project;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.ProjectRepository;
import cz.fit.tsm.repository.ServerOperationProjectRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.TeamRepository;

/**
 * Conservative poll-time ownership check for the legacy shared Linux namespace.
 * The global inventory stays internal: shared operation responses expose only
 * target attestations, never names/IDs from another course or operation.
 * This is a snapshot, not an execution lease (see the client runbook).
 */
@Component
public class TeamGroupScope {
    private final CourseRepository courses;
    private final ProjectRepository projects;
    private final TeamRepository teams;
    private final ServerOperationRepository operations;
    private final ServerOperationProjectRepository links;

    public TeamGroupScope(CourseRepository courses, ProjectRepository projects, TeamRepository teams,
            ServerOperationRepository operations, ServerOperationProjectRepository links) {
        this.courses = courses;
        this.projects = projects;
        this.teams = teams;
        this.operations = operations;
        this.links = links;
    }

    private record Claim(UUID projectId, String teamName) { }

    public Map<String, Object> build(UUID targetProjectId, Collection<String> targetTeamNames) {
        Map<UUID, Course> courseById = courses.findAll().stream()
            .collect(Collectors.toMap(Course::getId, Function.identity()));
        Map<UUID, Project> projectById = projects.findAll().stream()
            .collect(Collectors.toMap(Project::getId, Function.identity()));
        boolean complete = projectById.containsKey(targetProjectId);
        Set<String> courseGroups = new HashSet<>();
        for (Course course : courseById.values()) {
            try { courseGroups.add(LinuxGroupNames.course(course.getName(), course.getAcademicYear())); }
            catch (IllegalArgumentException ex) { complete = false; }
        }
        for (Project project : projectById.values()) {
            if (!courseById.containsKey(project.getCourseId())) complete = false;
        }

        Set<Claim> claims = new LinkedHashSet<>();
        for (var team : teams.findAll()) claims.add(new Claim(team.getProjectId(), team.getName()));
        var claimedOps = operations.findByTypeAndStatusInOrderByCreatedAtDesc(ServerOperationType.IMPORT_TEAMS,
            List.of(ServerOperationStatus.PENDING, ServerOperationStatus.APPROVED,
                ServerOperationStatus.FAILED, ServerOperationStatus.COMPLETED));
        Map<UUID, UUID> projectByOperation = links.findAllByOperationIdIn(
            claimedOps.stream().map(op -> op.getId()).toList()).stream()
            .collect(Collectors.toMap(link -> link.getOperationId(), link -> link.getProjectId()));
        for (var operation : claimedOps) {
            UUID projectId = projectByOperation.get(operation.getId());
            if (projectId == null || !projectById.containsKey(projectId)) {
                complete = false;
                continue;
            }
            try {
                for (var row : TeamImportPayload.decodeRows(operation.getPayload())) {
                    claims.add(new Claim(projectId, row.teamName()));
                }
            } catch (ClassCastException | NullPointerException | IndexOutOfBoundsException ex) {
                // Malformed legacy payloads cannot safely attest exclusive ownership.
                complete = false;
            }
        }
        for (String name : targetTeamNames) claims.add(new Claim(targetProjectId, name));

        Map<String, Set<Claim>> owners = new HashMap<>();
        Map<Claim, String> groupByClaim = new HashMap<>();
        for (Claim claim : claims) {
            Project project = projectById.get(claim.projectId());
            Course course = project == null ? null : courseById.get(project.getCourseId());
            if (course == null) { complete = false; continue; }
            try {
                String group = LinuxGroupNames.team(course.getName(), course.getAcademicYear(), claim.teamName());
                owners.computeIfAbsent(group, ignored -> new HashSet<>()).add(claim);
                groupByClaim.put(claim, group);
            } catch (IllegalArgumentException ex) { complete = false; }
        }
        List<Map<String, Object>> targets = new ArrayList<>();
        for (String name : new LinkedHashSet<>(targetTeamNames)) {
            String group = groupByClaim.get(new Claim(targetProjectId, name));
            if (group == null) { complete = false; continue; }
            targets.add(Map.of("team_name", name, "group_name", group,
                "exclusive", owners.get(group).size() == 1 && !courseGroups.contains(group)));
        }
        return Map.of("version", 1, "complete", complete,
            "target_project_id", targetProjectId.toString(), "targets", targets);
    }
}
