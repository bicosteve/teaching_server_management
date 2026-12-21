package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.CourseStatus;
import cz.fit.tsm.model.Enrollment;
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
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.ProjectRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.TeamMembershipRepository;
import cz.fit.tsm.repository.UserRepository;
import cz.fit.tsm.repository.TeamRepository;
import cz.fit.tsm.service.csv.ParsedTeamCsv;
import cz.fit.tsm.service.csv.ParsedTeamRow;

/**
 * Database-backed regression tests for student-team provisioning (TSM-01).
 *
 * <p>Uses the real registration, approval and execution-feedback services
 * against PostgreSQL initialised from {@code scripts/init-db.sql}. Repository
 * mocks cannot catch this class of defect: it depends on memberships committed
 * by one operation surviving the execution of a later operation.
 *
 * <p>Requires a disposable database. Runs only when
 * {@code TSM_IT_DATASOURCE_URL} is set and {@code TSM_IT_DISPOSABLE_DB=true}
 * confirms the target may be polluted, so the ordinary unit-test run does not
 * need PostgreSQL. Each test creates uniquely named rows and does not clean up,
 * because {@code TeamImportService#executeApproved} commits in its own
 * {@code REQUIRES_NEW} transaction; never point it at a shared database.
 * Running it by name without both variables reports it as skipped, not failed.
 */
@SpringBootTest(properties = {
        "spring.profiles.active=test",
        "spring.datasource.url=${TSM_IT_DATASOURCE_URL}",
        "spring.datasource.username=${TSM_IT_DATASOURCE_USERNAME}",
        "spring.datasource.password=${TSM_IT_DATASOURCE_PASSWORD}",
        "app.jwt.secret=integration-test-secret-at-least-32-characters",
        "app.jwt.expiration-ms=3600000",
        "app.jwt.refresh-expiration-ms=86400000",
        "logging.level.cz.fit.tsm=INFO" })
@EnabledIfEnvironmentVariable(named = "TSM_IT_DATASOURCE_URL", matches = ".+")
@EnabledIfEnvironmentVariable(named = "TSM_IT_DISPOSABLE_DB", matches = "true")
class StudentTeamProvisioningIT {

    @Autowired private TeamImportService teamImportService;
 @Autowired private TeamRepository teamRepository;
 @Autowired private StudentTeamService studentTeamService;
    @Autowired private ServerOperationService serverOperationService;
    @Autowired private UserRepository userRepository;
    @Autowired private CourseRepository courseRepository;
    @Autowired private EnrollmentRepository enrollmentRepository;
    @Autowired private ProjectRepository projectRepository;
    @Autowired private ServerOperationRepository serverOperationRepository;
    @Autowired private TeamMembershipRepository teamMembershipRepository;

    /**
     * Breaks if executing one student's IMPORT_TEAMS operation removes the
     * memberships of another team already provisioned on the same project.
     */
    @Test
    void provisioningSecondStudentTeamKeepsFirstTeamMembership() {
        String run = UUID.randomUUID().toString().substring(0, 8);
        User admin = saveUser(UserRole.ADMIN, "it-admin-" + run, null);
        User teacher = saveUser(UserRole.TEACHER, "it-teacher-" + run, null);
        User ann = saveUser(UserRole.STUDENT, "it-ann-" + run, "IT-A-" + run);
        User bob = saveUser(UserRole.STUDENT, "it-bob-" + run, "IT-B-" + run);

        Course course = courseRepository.save(
                new Course(teacher.getId(), "TSM-01 " + run, null, "2026/2027", CourseStatus.SYNCED));
        enrollmentRepository.save(new Enrollment(course.getId(), ann.getId()));
        enrollmentRepository.save(new Enrollment(course.getId(), bob.getId()));
        Project project = projectRepository.save(new Project(
                course.getId(), "Team project " + run, "TEAM", Instant.now().plus(30, ChronoUnit.DAYS)));

        UUID annOperation = studentTeamService.registerTeam(ann.getId(), course.getId(), project.getId(), List.of());
        UUID bobOperation = studentTeamService.registerTeam(bob.getId(), course.getId(), project.getId(), List.of());
        serverOperationService.approve(annOperation, admin.getId());
        serverOperationService.approve(bobOperation, admin.getId());

        serverOperationService.reportExecutionFeedback(
                annOperation, true, "client applied ann team", List.of(ann.getUsername()));
        assertEquals(Set.of(ann.getId()), memberIds(project.getId()),
                "first team's membership must be committed before provisioning the second team");

        serverOperationService.reportExecutionFeedback(
                bobOperation, true, "client applied bob team", List.of(bob.getUsername()));

        assertEquals(ServerOperationStatus.COMPLETED,
                serverOperationRepository.findById(annOperation).orElseThrow().getStatus());
        assertEquals(ServerOperationStatus.COMPLETED,
                serverOperationRepository.findById(bobOperation).orElseThrow().getStatus());
        assertEquals(Set.of(ann.getId(), bob.getId()), memberIds(project.getId()),
                "both separately provisioned student teams must keep their memberships");
    }

    /** TSM-02's feedback guard is separate; exercise the real executor directly. */
 @Test
 void rosterReplacementRemovesDroppedMemberButPreservesOmittedTeam() {
 Fixture f = fixture();
 seedTeam(f.project(), "Alpha", f.ann(), f.bob());
 seedTeam(f.project(), "Beta", f.cara());

 execute(f, List.of(new ParsedTeamRow(1, "Alpha", f.ann().getAdmissionNumber())),
 List.of(f.ann().getUsername()));

 assertEquals(Set.of(f.ann().getId()), teamMemberIds(f.project(), "Alpha"));
 assertEquals(Set.of(f.cara().getId()), teamMemberIds(f.project(), "Beta"));
 }

 @Test
 void teacherCsvReimportPreservesTeamsOmittedFromFile() {
 Fixture f = fixture();
 seedTeam(f.project(), "Alpha", f.ann());
 seedTeam(f.project(), "Beta", f.bob());
 String csv = "team_name,admission_number\nAlpha," + f.ann().getAdmissionNumber() + "\n";
 teamImportService.requestImport(f.project().getId(), f.teacher().getId(),
 new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)));
 ServerOperation op = serverOperationRepository.findByRequestedByOrderByCreatedAtDesc(f.teacher().getId())
 .getFirst();
 op.markApproved(f.teacher().getId());
 op = serverOperationRepository.save(op);

 teamImportService.executeApproved(f.project().getId(), op, List.of(f.ann().getUsername()));

 assertEquals(Set.of(f.ann().getId()), teamMemberIds(f.project(), "Alpha"));
 assertEquals(Set.of(f.bob().getId()), teamMemberIds(f.project(), "Beta"));
 }

 @Test
 void reimportMovesStudentsBetweenNamedTeamsWithoutTouchingOmittedTeam() {
 Fixture f = fixture();
 seedTeam(f.project(), "Alpha", f.ann());
 seedTeam(f.project(), "Beta", f.bob());
 seedTeam(f.project(), "Gamma", f.cara());

 // Both teams are named: clear both before inserting, even when a student
 // moves into a team whose old membership is processed later in the payload.
 execute(f, List.of(new ParsedTeamRow(1, "Alpha", f.bob().getAdmissionNumber()),
 new ParsedTeamRow(2, "Beta", f.ann().getAdmissionNumber())),
 List.of(f.ann().getUsername(), f.bob().getUsername()));

 assertEquals(Set.of(f.bob().getId()), teamMemberIds(f.project(), "Alpha"));
 assertEquals(Set.of(f.ann().getId()), teamMemberIds(f.project(), "Beta"));
 assertEquals(Set.of(f.cara().getId()), teamMemberIds(f.project(), "Gamma"));
 }

 @Test
 void partialFeedbackRebuildsOnlyNamedTeamFromConfirmedMembers() {
 Fixture f = fixture();
 seedTeam(f.project(), "Alpha", f.ann(), f.bob());
 seedTeam(f.project(), "Beta", f.cara());
 var result = execute(f, List.of(new ParsedTeamRow(1, "Alpha", f.ann().getAdmissionNumber()),
 new ParsedTeamRow(2, "Alpha", f.bob().getAdmissionNumber())), List.of(f.ann().getUsername()));
 assertEquals(1, result.created());
 assertEquals(1, result.errors());
 assertEquals(Set.of(f.ann().getId()), teamMemberIds(f.project(), "Alpha"));
 assertEquals(Set.of(f.cara().getId()), teamMemberIds(f.project(), "Beta"));
 }

 @Test
 void emptyPayloadLeavesAllMembershipsUnchanged() {
 Fixture f = fixture();
 seedTeam(f.project(), "Alpha", f.ann());
 execute(f, List.of(), List.of());
 assertEquals(Set.of(f.ann().getId()), teamMemberIds(f.project(), "Alpha"));
 }

 @Test
 void sameTeamNameOnAnotherProjectIsNotCleared() {
 Fixture f = fixture();
 Project other = projectRepository.save(new Project(f.project().getCourseId(),
 "Other project", "TEAM", Instant.now().plus(31, ChronoUnit.DAYS)));
 seedTeam(f.project(), "Alpha", f.ann());
 seedTeam(other, "Alpha", f.bob());
 execute(f, List.of(new ParsedTeamRow(1, "Alpha", f.ann().getAdmissionNumber())),
 List.of(f.ann().getUsername()));
 assertEquals(Set.of(f.ann().getId()), teamMemberIds(f.project(), "Alpha"));
 assertEquals(Set.of(f.bob().getId()), teamMemberIds(other, "Alpha"));
 }

 @Test
 void memberOfOmittedTeamIsReportedAsConflictNotCreated() {
 Fixture f = fixture();
 seedTeam(f.project(), "Alpha", f.ann());
 seedTeam(f.project(), "Beta", f.bob());
 var result = execute(f, List.of(new ParsedTeamRow(1, "Alpha", f.bob().getAdmissionNumber())),
 List.of(f.bob().getUsername()));
 assertEquals(0, result.created());
 assertEquals(1, result.errors());
 assertEquals("f7.teamImport.row.assignedToOtherTeam", result.rows().getFirst().messageKey());
 assertEquals(Set.of(f.bob().getId()), teamMemberIds(f.project(), "Beta"));
 }

 @Test
 void noConfirmationsClearsNamedTeamButPreservesOmittedTeam() {
 Fixture f = fixture();
 seedTeam(f.project(), "Alpha", f.ann());
 seedTeam(f.project(), "Beta", f.bob());
 var result = execute(f, List.of(new ParsedTeamRow(1, "Alpha", f.ann().getAdmissionNumber())), List.of());
 assertEquals(0, result.created());
 assertEquals(1, result.errors());
 assertEquals(Set.of(), teamMemberIds(f.project(), "Alpha"));
 assertEquals(Set.of(f.bob().getId()), teamMemberIds(f.project(), "Beta"));
 }

 private cz.fit.tsm.dto.StudentImportResultResponse execute(Fixture f,
 List<ParsedTeamRow> rows, List<String> confirmed) {
 ServerOperation op = new ServerOperation(ServerOperationType.IMPORT_TEAMS,
 TeamImportPayload.encode(new ParsedTeamCsv(rows, List.of())),
 ServerOperationStatus.APPROVED, f.teacher().getId());
 return teamImportService.executeApproved(f.project().getId(), op, confirmed);
 }

 private Fixture fixture() {
 String run = UUID.randomUUID().toString();
 User teacher = saveUser(UserRole.TEACHER, "teacher-" + run, null);
 Course course = courseRepository.save(new Course(teacher.getId(), "Course " + run,
 null, "2026/2027", CourseStatus.SYNCED));
 Project project = projectRepository.save(new Project(course.getId(), "Project", "TEAM",
 Instant.now().plus(30, ChronoUnit.DAYS)));
 return new Fixture(teacher, project,
 saveUser(UserRole.STUDENT, "ann-" + run, "A-" + run),
 saveUser(UserRole.STUDENT, "bob-" + run, "B-" + run),
 saveUser(UserRole.STUDENT, "cara-" + run, "C-" + run));
 }

 private void seedTeam(Project project, String name, User... users) {
 Team team = teamRepository.save(new Team(project.getId(), name, "/test/" + name));
 for (User user : users) {
 teamMembershipRepository.save(new TeamMembership(team.getId(), user.getId(), project.getId()));
 }
 }

 private Set<UUID> teamMemberIds(Project project, String name) {
 UUID teamId = teamRepository.findByProjectIdAndName(project.getId(), name).orElseThrow().getId();
 return teamMembershipRepository.findByProjectId(project.getId()).stream()
 .filter(m -> teamId.equals(m.getTeamId())).map(TeamMembership::getStudentId).collect(Collectors.toSet());
 }

 private record Fixture(User teacher, Project project, User ann, User bob, User cara) { }

 private User saveUser(UserRole role, String username, String admissionNumber) {
        return userRepository.save(new User("Integration", "Test", username + "@tsm.test",
                "not-used", role, username, UserStatus.ACTIVE, admissionNumber, "2026"));
    }

    private Set<UUID> memberIds(UUID projectId) {
        return teamMembershipRepository.findByProjectId(projectId).stream()
                .map(TeamMembership::getStudentId)
                .collect(Collectors.toSet());
    }
}
