package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.lang.reflect.Field;
import java.time.Instant;
import java.util.*;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import cz.fit.tsm.model.*;
import cz.fit.tsm.repository.*;

class TeamGroupScopeTest {
    private final CourseRepository courses = mock(CourseRepository.class);
    private final ProjectRepository projects = mock(ProjectRepository.class);
    private final TeamRepository teams = mock(TeamRepository.class);
    private final ServerOperationRepository operations = mock(ServerOperationRepository.class);
    private final ServerOperationProjectRepository links = mock(ServerOperationProjectRepository.class);
    private final List<Course> allCourses = new ArrayList<>();
    private final List<Project> allProjects = new ArrayList<>();
    private final List<Team> allTeams = new ArrayList<>();
    private final List<ServerOperation> allOperations = new ArrayList<>();
    private final List<ServerOperationProject> allLinks = new ArrayList<>();
    private TeamGroupScope scope;
    private Course course;
    private Project project;

    @BeforeEach
    void setup() {
        course = course("OS", "2025");
        project = project(course);
        when(courses.findAll()).thenReturn(allCourses);
        when(projects.findAll()).thenReturn(allProjects);
        when(teams.findAll()).thenReturn(allTeams);
        when(operations.findByTypeAndStatusInOrderByCreatedAtDesc(eq(ServerOperationType.IMPORT_TEAMS), anyCollection()))
            .thenAnswer(call -> allOperations.stream().filter(op ->
                ((Collection<?>) call.getArgument(1)).contains(op.getStatus())).toList());
        when(links.findAllByOperationIdIn(anyCollection())).thenReturn(allLinks);
        scope = new TeamGroupScope(courses, projects, teams, operations, links);
    }

    @Test
    void ownPersistedAndHistoricalClaimsDeduplicateWithoutLeakingOtherCourses() {
        allTeams.add(new Team(project.getId(), "Alpha", "unused"));
        operation(project, "Alpha", ServerOperationStatus.COMPLETED);
        Course other = course("Private course", "2024");
        allTeams.add(new Team(project(other).getId(), "Private team", "unused"));
        var result = build("Alpha", "Alpha");
        assertEquals(Map.of("version", 1, "complete", true, "target_project_id", project.getId().toString(),
            "targets", List.of(Map.of("team_name", "Alpha", "group_name", "c-os-alpha", "exclusive", true))), result);
    }

    @Test
    void otherProjectEmptyTeamBlocksEvenWithSameName() {
        allTeams.add(new Team(project(course).getId(), "Alpha", "unused"));
        assertExclusive(false);
    }

    @Test
    void archivedOtherYearBlocks() {
        Course old = course("OS", "2024");
        old.archive(Instant.now());
        allTeams.add(new Team(project(old).getId(), "Alpha", "unused"));
        assertExclusive(false);
    }

    @Test
    void normalizedAliasInSameProjectBlocks() {
        allTeams.add(new Team(project.getId(), "ALPHA!", "unused"));
        assertExclusive(false);
    }

    @Test
    void truncatedCourseAliasBlocks() {
        course.updateDetails("ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789", null, "2025");
        Course other = course("ABCDEFGHIJKLMNOPQRSTUVWXYZ-other", "2024");
        allTeams.add(new Team(project(other).getId(), "Alpha", "unused"));
        assertExclusive(false);
    }

    @Test
    void courseGroupAlsoReservesItsName() {
        course.updateDetails("OS", null, "Alpha");
        assertExclusive(false);
    }

    @ParameterizedTest
    @EnumSource(ServerOperationStatus.class)
    void queuedAndHistoricalClaimsReserveButRejectedDoesNot(ServerOperationStatus status) {
        operation(project(course), "Alpha", status);
        assertExclusive(status == ServerOperationStatus.REJECTED);
    }

    @Test
    void targetAliasesConflictBeforeEitherIsPersisted() {
        var result = build("Alpha", "ALPHA!");
        assertEquals(true, result.get("complete"));
        for (var target : targets(result)) assertEquals(false, target.get("exclusive"));
    }

    @Test
    void missingOperationLinkFailsClosed() {
        operation(project, "Alpha", ServerOperationStatus.APPROVED);
        allLinks.clear();
        assertEquals(false, build("Alpha").get("complete"));
    }

    @Test
    void danglingTeamProjectFailsClosed() {
        allTeams.add(new Team(UUID.randomUUID(), "Alpha", "unused"));
        assertEquals(false, build("Alpha").get("complete"));
    }

    @Test
    void danglingProjectCourseFailsClosed() {
        allCourses.clear();
        assertEquals(false, build("Alpha").get("complete"));
    }

    @Test
    void malformedHistoricalRowsFailClosedWithoutThrowing() {
        var op = new ServerOperation(ServerOperationType.IMPORT_TEAMS, Map.of("rows", "bad"),
            ServerOperationStatus.FAILED, UUID.randomUUID());
        id(op);
        allOperations.add(op);
        allLinks.add(new ServerOperationProject(op.getId(), project.getId()));
        assertEquals(false, build("Alpha").get("complete"));
    }

    @Test
    void invalidHistoricalGroupNameFailsClosed() {
        operation(project, "!!!", ServerOperationStatus.FAILED);
        assertEquals(false, build("Alpha").get("complete"));
    }

    private Map<String, Object> build(String... names) { return scope.build(project.getId(), List.of(names)); }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> targets(Map<String, Object> result) {
        return (List<Map<String, Object>>) result.get("targets");
    }

    private void assertExclusive(boolean expected) {
        var result = build("Alpha");
        assertEquals(true, result.get("complete"));
        assertEquals(expected, targets(result).getFirst().get("exclusive"));
    }

    private Course course(String name, String year) {
        Course c = new Course(UUID.randomUUID(), name, null, year, CourseStatus.SYNCED);
        id(c); allCourses.add(c); return c;
    }

    private Project project(Course c) {
        Project p = new Project(c.getId(), "Project", "TEAM", Instant.now());
        id(p); allProjects.add(p); return p;
    }

    private void operation(Project p, String name, ServerOperationStatus status) {
        ServerOperation op = new ServerOperation(ServerOperationType.IMPORT_TEAMS,
            Map.of("rows", List.of(List.of(1, name, "PRIVATE-ADMISSION"))), status, UUID.randomUUID());
        id(op); allOperations.add(op); allLinks.add(new ServerOperationProject(op.getId(), p.getId()));
    }

    private static void id(Object entity) {
        try { Field f = entity.getClass().getDeclaredField("id"); f.setAccessible(true); f.set(entity, UUID.randomUUID()); }
        catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }
}
