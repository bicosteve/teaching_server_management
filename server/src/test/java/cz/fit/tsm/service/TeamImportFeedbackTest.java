package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import cz.fit.tsm.dto.ImportOutcome;
import cz.fit.tsm.dto.StudentImportResultResponse;
import cz.fit.tsm.dto.StudentImportRowOutcome;
import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.CourseStatus;
import cz.fit.tsm.model.Project;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.model.Team;
import cz.fit.tsm.model.TeamMembership;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.ProjectRepository;
import cz.fit.tsm.repository.ServerOperationProjectRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.TeamMembershipRepository;
import cz.fit.tsm.repository.TeamRepository;
import cz.fit.tsm.repository.UserRepository;
import cz.fit.tsm.service.csv.ParsedTeamCsv;
import cz.fit.tsm.service.csv.ParsedTeamRow;
import cz.fit.tsm.service.csv.TeamCsvParser;

/**
 * Tests the feedback-success (execute) side of {@link TeamImportService}: on a
 * client-reported successful apply, create {@code Team}/{@code TeamMembership}
 * rows ONLY for the logins the client actually provisioned (F7 Task 8). Mirrors
 * {@code StudentImportApprovalTest} / the IMPORT_STUDENTS feedback flow.
 */
class TeamImportFeedbackTest {

    private static final UUID PROJECT_ID = UUID.randomUUID();
    private static final UUID COURSE_ID = UUID.randomUUID();

    private ProjectRepository projectRepository;
    private CourseRepository courseRepository;
    private UserRepository userRepository;
    private TeamRepository teamRepository;
    private TeamMembershipRepository teamMembershipRepository;
    private TeamCsvParser parser;
    private ServerOperationRepository operationRepository;
    private ServerOperationProjectRepository operationProjectRepository;
    private StudentTeamQuery studentTeamQuery;
    private TeamImportService service;

    @BeforeEach
    void setUp() {
        studentTeamQuery = Mockito.mock(StudentTeamQuery.class);
        projectRepository = Mockito.mock(ProjectRepository.class);
        courseRepository = Mockito.mock(CourseRepository.class);
        userRepository = Mockito.mock(UserRepository.class);
        teamRepository = Mockito.mock(TeamRepository.class);
        teamMembershipRepository = Mockito.mock(TeamMembershipRepository.class);
        parser = Mockito.mock(TeamCsvParser.class);
        operationRepository = Mockito.mock(ServerOperationRepository.class);
        operationProjectRepository = Mockito.mock(ServerOperationProjectRepository.class);

        service = new TeamImportService(projectRepository, courseRepository, parser,
                operationRepository, operationProjectRepository, userRepository,
                teamRepository, teamMembershipRepository, studentTeamQuery);

        Project project = new Project(COURSE_ID, "Project A", "TEAM", java.time.Instant.now());
        setIdViaReflection(project, PROJECT_ID);
        when(projectRepository.findById(PROJECT_ID)).thenReturn(Optional.of(project));

		Course course = new Course(UUID.randomUUID(), "PA1", null, "2026/2027", CourseStatus.SYNCED);
		setIdViaReflection(course, COURSE_ID);
		when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.of(course));
        when(courseRepository.lockById(COURSE_ID)).thenReturn(Optional.of(course));

        when(teamRepository.save(any(Team.class))).thenAnswer(inv -> {
            Team t = inv.getArgument(0);
            if (t.getId() == null) {
                setIdViaReflection(t, UUID.randomUUID());
            }
            return t;
        });
        when(teamMembershipRepository.save(any(TeamMembership.class)))
                .thenAnswer(inv -> inv.getArgument(0));
    }

    private static void setIdViaReflection(Object target, UUID id) {
        try {
            java.lang.reflect.Field f = target.getClass().getDeclaredField("id");
            f.setAccessible(true);
            f.set(target, id);
        }
        catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
    }

    private User student(String admissionNumber, String login) {
        User u = new User("First", "Last", login + "@x.com", "hash",
                UserRole.STUDENT, login, UserStatus.ACTIVE, admissionNumber, "2024");
        setIdViaReflection(u, UUID.randomUUID());
        when(userRepository.findByAdmissionNumber(admissionNumber)).thenReturn(Optional.of(u));
        return u;
    }

    private ServerOperation teamOp(ParsedTeamRow... rows) {
        ParsedTeamCsv parsed = new ParsedTeamCsv(List.of(rows), List.of());
        Map<String, Object> payload = TeamImportPayload.encode(parsed);
        ServerOperation op = new ServerOperation(
                ServerOperationType.IMPORT_TEAMS, payload,
                ServerOperationStatus.APPROVED, UUID.randomUUID());
        setIdViaReflection(op, UUID.randomUUID());
        return op;
    }

    /**
     * (a) Payload assigns ann and bob to team Alpha, but the client confirms it
     * only provisioned ["ann"]. Alpha is created and ann gets a membership;
     * bob's row is ERROR notProvisioned and no membership is created for bob.
     */
    @Test
    void feedbackSuccess_createsMembershipsOnlyForProvisionedLogins() {
        User ann = student("A001", "ann");
        student("A002", "bob");
        ServerOperation op = teamOp(
                new ParsedTeamRow(1, "Alpha", "A001"),
                new ParsedTeamRow(2, "Alpha", "A002"));

        when(teamRepository.findByProjectIdAndName(PROJECT_ID, "Alpha")).thenReturn(Optional.empty());

        StudentImportResultResponse response =
                service.executeApproved(PROJECT_ID, op, List.of("ann"));

        verify(teamMembershipRepository, never()).deleteByProjectId(PROJECT_ID);

        ArgumentCaptor<TeamMembership> captor = ArgumentCaptor.forClass(TeamMembership.class);
        verify(teamMembershipRepository).save(captor.capture());
        assertEquals(ann.getId(), captor.getValue().getStudentId());
        assertEquals(PROJECT_ID, captor.getValue().getProjectId());

        assertEquals(1, response.created());
        StudentImportRowOutcome bobRow = response.rows().stream()
                .filter(r -> r.rowNumber() == 2).findFirst().orElseThrow();
        assertEquals(ImportOutcome.ERROR, bobRow.outcome());
        assertEquals("f7.teamImport.row.notProvisioned", bobRow.messageKey());
    }

    /**
     * (b) Null provisionedLogins means "import nobody" (the feedback branch
     * coerces null to empty). No memberships are created; every row is ERROR.
     */
    @Test
    void feedbackSuccess_nullProvisionedLogins_importsNobody() {
        student("A001", "ann");
        student("A002", "bob");
        ServerOperation op = teamOp(
                new ParsedTeamRow(1, "Alpha", "A001"),
                new ParsedTeamRow(2, "Alpha", "A002"));

        StudentImportResultResponse response =
                service.executeApproved(PROJECT_ID, op, List.of());

        verify(teamMembershipRepository, never()).deleteByProjectId(PROJECT_ID);
        verify(teamMembershipRepository, never()).save(any(TeamMembership.class));

        assertEquals(0, response.created());
        assertEquals(2, response.errors());
        assertTrue(response.rows().stream()
                .allMatch(r -> r.outcome() == ImportOutcome.ERROR
                        && "f7.teamImport.row.notProvisioned".equals(r.messageKey())));
    }

    /**
     * (b') Same "import nobody" outcome when provisionedLogins is a direct
     * {@code null} argument (not just an empty list): the per-row
     * {@code provisionedLogins == null} guard coerces it to empty, so no
     * memberships are created and every row is ERROR notProvisioned.
     */
    @Test
    void executeApproved_nullProvisionedLogins_importsNobody() {
        student("A001", "ann");
        student("A002", "bob");
        ServerOperation op = teamOp(
                new ParsedTeamRow(1, "Alpha", "A001"),
                new ParsedTeamRow(2, "Alpha", "A002"));

        StudentImportResultResponse response =
                service.executeApproved(PROJECT_ID, op, null);

        verify(teamMembershipRepository, never()).deleteByProjectId(PROJECT_ID);
        verify(teamMembershipRepository, never()).save(any(TeamMembership.class));

        assertEquals(0, response.created());
        assertEquals(2, response.errors());
        assertTrue(response.rows().stream()
                .allMatch(r -> r.outcome() == ImportOutcome.ERROR
                        && "f7.teamImport.row.notProvisioned".equals(r.messageKey())));
    }

    /**
 * (c) Re-import clears the named Beta team and rebuilds ann's membership.
 * PostgreSQL-backed tests assert that omitted teams are preserved.
 */
 @Test
    void feedbackSuccess_reimport_replacesNamedTeamOnly() {
        User ann = student("A001", "ann");
        ServerOperation op = teamOp(new ParsedTeamRow(1, "Beta", "A001"));

        Team beta = new Team(PROJECT_ID, "Beta", "/srv/courses/x/beta");
        UUID betaId = UUID.randomUUID();
        setIdViaReflection(beta, betaId);
        when(teamRepository.findByProjectIdAndName(PROJECT_ID, "Beta")).thenReturn(Optional.of(beta));

        StudentImportResultResponse response =
                service.executeApproved(PROJECT_ID, op, List.of("ann"));

        verify(teamMembershipRepository, never()).deleteByProjectId(PROJECT_ID);

        ArgumentCaptor<TeamMembership> captor = ArgumentCaptor.forClass(TeamMembership.class);
        verify(teamMembershipRepository).save(captor.capture());
        verify(teamMembershipRepository).deleteByTeamIdIn(java.util.Set.of(betaId));
 verify(teamMembershipRepository).flush();
 assertEquals(betaId, captor.getValue().getTeamId());
        assertEquals(ann.getId(), captor.getValue().getStudentId());
        assertEquals(1, response.created());
    }

    @Test
    void executeLocksCourseBeforeConflictCheckAndWrites() {
        student("A001", "ann");
        ParsedTeamRow row = new ParsedTeamRow(1, "Alpha", "A001");
        ServerOperation op = teamOp(row);
        service.executeApproved(PROJECT_ID, op, List.of("ann"));
        var order = Mockito.inOrder(courseRepository, studentTeamQuery, teamMembershipRepository);
        order.verify(courseRepository).lockById(COURSE_ID);
        order.verify(studentTeamQuery).hasProvisionedTeamConflict(COURSE_ID, PROJECT_ID, List.of(row));
        order.verify(teamMembershipRepository).save(any());
    }

    @Test
    void executeConflictThrowsWithoutTouchingMemberships() {
        ServerOperation op = teamOp(new ParsedTeamRow(1, "Alpha", "A001"));
        when(studentTeamQuery.hasProvisionedTeamConflict(eq(COURSE_ID), eq(PROJECT_ID), any())).thenReturn(true);
        assertThrows(TeamImportConflictException.class, () -> service.executeApproved(PROJECT_ID, op, List.of("ann")));
        Mockito.verifyNoInteractions(teamRepository, teamMembershipRepository);
    }

    @Test
    void missingCourseSkipsLockAndGuard() {
        when(courseRepository.findById(COURSE_ID)).thenReturn(Optional.empty());
        student("A001", "ann");
        assertEquals(1, service.executeApproved(PROJECT_ID, teamOp(new ParsedTeamRow(1, "Alpha", "A001")), List.of("ann")).created());
        verify(courseRepository, never()).lockById(any());
        Mockito.verifyNoInteractions(studentTeamQuery);
    }

	/**
	 * (F8 Task 6) A newly-created team's cosmetic storage_path must use the
	 * canonical slug SHAPE so the stored label mirrors the on-disk tree the
	 * client builds: <FILES_ROOT>/<year-slug>/<course-slug>/projects/<project-slug>/<team-slug>.
	 * The path is a display mirror only (never compared against disk), so this
	 * asserts shape — derived from course year/name, project name, team name —
	 * not byte-equality with the client's slugify.
	 */
	@Test
	void feedbackSuccess_newTeam_usesCanonicalStoragePathShape() {
		student("A001", "ann");
		ServerOperation op = teamOp(new ParsedTeamRow(1, "Alpha", "A001"));

		when(teamRepository.findByProjectIdAndName(PROJECT_ID, "Alpha")).thenReturn(Optional.empty());

		service.executeApproved(PROJECT_ID, op, List.of("ann"));

		ArgumentCaptor<Team> teamCaptor = ArgumentCaptor.forClass(Team.class);
		verify(teamRepository).save(teamCaptor.capture());
		// Course "PA1" / "2026/2027", project "Project A", team "Alpha".
		assertEquals(
				"/srv/teaching-server-management/2026-2027/pa1/projects/project-a/alpha",
				teamCaptor.getValue().getStoragePath());
	}
}
