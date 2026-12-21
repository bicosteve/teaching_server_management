package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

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
 * Database-backed regression tests for student-team provisioning (TSM-01, TSM-02).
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
 @Autowired private StudentTeamQuery studentTeamQuery;
 @Autowired private PlatformTransactionManager transactionManager;
 @Autowired private JdbcTemplate jdbcTemplate;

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
 void memberOfOmittedTeamIsRejectedBeforeAnyWrite() {
 Fixture f = fixture();
 seedTeam(f.project(), "Alpha", f.ann());
 seedTeam(f.project(), "Beta", f.bob());
 // The locked import guard rejects this move before clearing even the named team.
 assertThrows(TeamImportConflictException.class, () -> execute(f,
 List.of(new ParsedTeamRow(1, "Alpha", f.bob().getAdmissionNumber())), List.of(f.bob().getUsername())));
 assertEquals(Set.of(f.ann().getId()), teamMemberIds(f.project(), "Alpha"));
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

 // ---- TSM-02: feedback must distinguish same-team updates from conflicts ----

 @Test
 void studentRosterEditAddingMemberIsProvisioned() {
 Fixture f = enrolledFixture();
 User admin = admin();
 assertEquals(ServerOperationStatus.COMPLETED, provision(registerTeam(f, f.ann(), f.bob()), admin, f.ann(), f.bob()));

 UUID edit = studentTeamService.editRoster(f.ann().getId(), f.project().getCourseId(),
 f.project().getId(), List.of(f.bob().getId(), f.cara().getId()));

 assertEquals(ServerOperationStatus.COMPLETED, provision(edit, admin, f.ann(), f.bob(), f.cara()));
 assertEquals(Set.of(f.ann().getId(), f.bob().getId(), f.cara().getId()),
 teamMemberIds(f.project(), f.ann().getUsername()));
 }

 @Test
 void studentRosterEditRemovingMemberDropsOnlyThatMember() {
 Fixture f = enrolledFixture();
 User admin = admin();
 assertEquals(ServerOperationStatus.COMPLETED, provision(registerTeam(f, f.ann(), f.bob()), admin, f.ann(), f.bob()));
 assertEquals(ServerOperationStatus.COMPLETED, provision(registerTeam(f, f.cara()), admin, f.cara()));

 UUID edit = studentTeamService.editRoster(f.ann().getId(), f.project().getCourseId(),
 f.project().getId(), List.of());

 assertEquals(ServerOperationStatus.COMPLETED, provision(edit, admin, f.ann()));
 assertEquals(Set.of(f.ann().getId()), teamMemberIds(f.project(), f.ann().getUsername()));
 assertEquals(Set.of(f.cara().getId()), teamMemberIds(f.project(), f.cara().getUsername()));
 }

 @Test
 void teacherReimportOfSameTeamsCompletes() {
 Fixture f = enrolledFixture();
 User admin = admin();
 String csv = csv("Alpha", f.ann(), "Beta", f.bob());
 assertEquals(ServerOperationStatus.COMPLETED, provision(teacherImport(f, csv), admin, f.ann(), f.bob()));

 assertEquals(ServerOperationStatus.COMPLETED, provision(teacherImport(f, csv), admin, f.ann(), f.bob()));
 assertEquals(Set.of(f.ann().getId()), teamMemberIds(f.project(), "Alpha"));
 assertEquals(Set.of(f.bob().getId()), teamMemberIds(f.project(), "Beta"));
 }

 @Test
 void teacherReimportMovingStudentsBetweenNamedTeamsCompletes() {
 Fixture f = enrolledFixture();
 User admin = admin();
 assertEquals(ServerOperationStatus.COMPLETED,
 provision(teacherImport(f, csv("Alpha", f.ann(), "Beta", f.bob())), admin, f.ann(), f.bob()));

 UUID swap = teacherImport(f, csv("Alpha", f.bob(), "Beta", f.ann()));

 assertEquals(ServerOperationStatus.COMPLETED, provision(swap, admin, f.ann(), f.bob()));
 assertEquals(Set.of(f.bob().getId()), teamMemberIds(f.project(), "Alpha"));
 assertEquals(Set.of(f.ann().getId()), teamMemberIds(f.project(), "Beta"));
 }

 @Test
 void attachingProvisionedTeamToSecondProjectCompletes() {
 Fixture f = enrolledFixture();
 User admin = admin();
 Project second = secondProject(f);
 assertEquals(ServerOperationStatus.COMPLETED, provision(registerTeam(f, f.ann(), f.bob()), admin, f.ann(), f.bob()));

 UUID attach = studentTeamService.attachToProject(f.ann().getId(), f.project().getCourseId(),
 second.getId(), List.of(f.bob().getId()));

 assertEquals(ServerOperationStatus.COMPLETED, provision(attach, admin, f.ann(), f.bob()));
 Set<UUID> team = Set.of(f.ann().getId(), f.bob().getId());
 assertEquals(team, teamMemberIds(second, f.ann().getUsername()));
 assertEquals(team, teamMemberIds(f.project(), f.ann().getUsername()),
 "attachment must not detach the original project");
 }

 /** Two DIFFERENT student teams claiming one member must still be refused. */
 @Test
 void memberOfAnotherStudentTeamIsStillRejected() {
 Fixture f = enrolledFixture();
 User admin = admin();
 UUID annTeam = registerTeam(f, f.ann(), f.bob());
 serverOperationService.approve(annTeam, admin.getId());
 // Student reservations block a second student request; teachers still enqueue unchecked.
 UUID caraTeam = teacherImport(f, csv("Cara team", f.cara(), "Cara team", f.bob()));
 serverOperationService.approve(caraTeam, admin.getId());
 serverOperationService.reportExecutionFeedback(annTeam, true, "ok",
 List.of(f.ann().getUsername(), f.bob().getUsername()));
 assertEquals(ServerOperationStatus.COMPLETED,
 serverOperationRepository.findById(annTeam).orElseThrow().getStatus());

 serverOperationService.reportExecutionFeedback(caraTeam, true, "ok",
 List.of(f.cara().getUsername(), f.bob().getUsername()));

 ServerOperation rejected = serverOperationRepository.findById(caraTeam).orElseThrow();
 assertEquals(ServerOperationStatus.FAILED, rejected.getStatus());
 assertEquals("operation.skipped.memberAlreadyTeamed", rejected.getExecutionResult());
 assertEquals(Set.of(f.ann().getId(), f.bob().getId()), memberIds(f.project().getId()));
 }

 @Test
 void teacherImportTakingMemberFromOmittedTeamIsRejected() {
 Fixture f = enrolledFixture();
 User admin = admin();
 assertEquals(ServerOperationStatus.COMPLETED,
 provision(teacherImport(f, csv("Alpha", f.ann(), "Beta", f.bob())), admin, f.ann(), f.bob()));

 UUID take = teacherImport(f, csv("Alpha", f.ann(), "Alpha", f.bob()));

 assertEquals(ServerOperationStatus.FAILED, provision(take, admin, f.ann(), f.bob()));
 assertEquals(Set.of(f.ann().getId()), teamMemberIds(f.project(), "Alpha"));
 assertEquals(Set.of(f.bob().getId()), teamMemberIds(f.project(), "Beta"));
 }

 /** A same-name team elsewhere must not mask a conflicting target membership. */
 @Test
 void attachIsRejectedWhenMemberIsOnDifferentTeamInTargetProject() {
 Fixture f = enrolledFixture();
 User admin = admin();
 Project second = secondProject(f);
 assertEquals(ServerOperationStatus.COMPLETED, provision(registerTeam(f, f.ann(), f.bob()), admin, f.ann(), f.bob()));
 seedTeam(second, "Beta", f.bob());

 // Bob's reservation on Beta must not be masked by his membership on the owner's team.
 assertRejected("studentTeam.alreadyTeamed", () -> studentTeamService.attachToProject(f.ann().getId(),
 f.project().getCourseId(), second.getId(), List.of(f.bob().getId())));
 assertEquals(Set.of(f.bob().getId()), teamMemberIds(second, "Beta"));
 }

 @Test
 void teacherCanApplySameTeamNamesToSecondProject() {
 Fixture f = enrolledFixture();
 User admin = admin();
 assertEquals(ServerOperationStatus.COMPLETED,
 provision(teacherImport(f, csv("Alpha", f.ann(), "Beta", f.bob())), admin, f.ann(), f.bob()));
 Project second = secondProject(f);
 Fixture target = new Fixture(f.teacher(), second, f.ann(), f.bob(), f.cara());

 assertEquals(ServerOperationStatus.COMPLETED,
 provision(teacherImport(target, csv("Alpha", f.ann(), "Beta", f.bob())), admin, f.ann(), f.bob()));
 assertEquals(Set.of(f.ann().getId()), teamMemberIds(second, "Alpha"));
 assertEquals(Set.of(f.bob().getId()), teamMemberIds(second, "Beta"));
 assertEquals(Set.of(f.ann().getId(), f.bob().getId()), memberIds(f.project().getId()));
 }

 /** Another project's Alpha is exempt only for an Alpha row, not every row
  * merely because some OTHER student in this payload targets Alpha. */
 @Test
 void crossProjectExemptionUsesEachStudentsDestinationNotAllPayloadNames() {
 Fixture f = enrolledFixture();
 User admin = admin();
 seedTeam(f.project(), "Alpha", f.ann());
 seedTeam(f.project(), "Beta", f.bob());
 Project second = secondProject(f);
 Fixture target = new Fixture(f.teacher(), second, f.ann(), f.bob(), f.cara());

 UUID swapped = teacherImport(target, csv("Beta", f.ann(), "Alpha", f.bob()));

 assertEquals(ServerOperationStatus.FAILED, provision(swapped, admin, f.ann(), f.bob()));
 assertEquals(Set.of(), memberIds(second.getId()));
 assertEquals(Set.of(f.ann().getId()), teamMemberIds(f.project(), "Alpha"));
 }

 @Test
 void membershipInAnotherCourseDoesNotBlockImport() {
 Fixture source = fixture();
 seedTeam(source.project(), "Other team", source.ann());
 Fixture f = fixture();
 User admin = admin();

 UUID imported = teacherImport(f, csv("Alpha", source.ann(), "Beta", f.bob()));

 assertEquals(ServerOperationStatus.COMPLETED, provision(imported, admin, source.ann(), f.bob()));
 assertEquals(Set.of(source.ann().getId()), teamMemberIds(source.project(), "Other team"));
 assertEquals(Set.of(source.ann().getId()), teamMemberIds(f.project(), "Alpha"));
 }

 // ---- TSM-03: APPROVED reservations and per-course serialization ----

 @Test
 void approvedTeamStillReservesMembers() {
 Fixture f = enrolledFixture();
 serverOperationService.approve(registerTeam(f, f.ann(), f.bob()), admin().getId());

 assertRejected("studentTeam.alreadyTeamed", () -> registerTeam(f, f.cara(), f.bob()));
 }

 @Test
 void approvedTeamIsVisibleToMemberAsApproved() {
 Fixture f = enrolledFixture();
 serverOperationService.approve(registerTeam(f, f.ann(), f.bob()), admin().getId());

 var view = studentTeamQuery.myTeam(f.bob().getId(), f.project().getCourseId());
 assertTrue(view.isPresent(), "an approved but unexecuted team must stay visible");
 assertEquals("APPROVED", view.get().status().name());
 assertEquals(f.ann().getUsername(), view.get().teamName());
 }

 @Test
 void failedFeedbackReleasesApprovedReservation() {
 Fixture f = enrolledFixture();
 UUID annTeam = registerTeam(f, f.ann(), f.bob());
 serverOperationService.approve(annTeam, admin().getId());
 serverOperationService.reportExecutionFeedback(annTeam, false, "client failed", List.of());

 UUID caraTeam = registerTeam(f, f.cara(), f.bob());
 assertEquals(ServerOperationStatus.PENDING,
 serverOperationRepository.findById(caraTeam).orElseThrow().getStatus());
 }

 @Test
 void withdrawApprovedTeamIsRefused() {
 Fixture f = enrolledFixture();
 UUID annTeam = registerTeam(f, f.ann(), f.bob());
 serverOperationService.approve(annTeam, admin().getId());

 assertRejected("studentTeam.withdrawApprovedUnsupported",
 () -> studentTeamService.withdraw(f.ann().getId(), f.project().getCourseId()));
 assertEquals(ServerOperationStatus.APPROVED,
 serverOperationRepository.findById(annTeam).orElseThrow().getStatus());
 }

 /** An approval committed while withdraw waits must win: the approved op survives. */
 @Test
 void withdrawRacingApprovalDoesNotDeleteApprovedTeam() throws Exception {
 Fixture f = enrolledFixture();
 UUID annTeam = registerTeam(f, f.ann(), f.bob());
 ExecutorService executor = Executors.newSingleThreadExecutor();
 try {
 Future<?> withdraw = inTransaction(() -> {
 // An admin approval in progress: the op row is updated but not yet committed.
 jdbcTemplate.update("update server_operations set status = 'APPROVED' where id = ?", annTeam);
 Future<?> started = executor.submit(
 () -> studentTeamService.withdraw(f.ann().getId(), f.project().getCourseId()));
 assertStillBlocked(started);
 return started;
 });
 ExecutionException failure = assertThrows(ExecutionException.class, () -> withdraw.get(30, TimeUnit.SECONDS));
 assertReason("studentTeam.withdrawApprovedUnsupported", failure.getCause());
 assertEquals(ServerOperationStatus.APPROVED,
 serverOperationRepository.findById(annTeam).orElseThrow().getStatus());
 }
 finally {
 executor.shutdownNow();
 }
 }

 @Test
 void requestForProjectInAnotherCourseIsRejected() {
 Fixture f = enrolledFixture();
 Fixture other = fixture();

 assertRejected("studentTeam.projectNotInCourse", () -> studentTeamService.registerTeam(
 f.ann().getId(), f.project().getCourseId(), other.project().getId(), List.of()));
 }

 /** A team request must wait for the course lock and then see the winner's reservation. */
 @Test
 void concurrentRequestWaitsForCourseLockAndIsRejected() throws Exception {
 Fixture f = enrolledFixture();
 UUID courseId = f.project().getCourseId();
 ExecutorService executor = Executors.newSingleThreadExecutor();
 try {
 Future<UUID> loser = inTransaction(() -> {
 lockCourse(courseId);
 Future<UUID> started = executor.submit(() -> registerTeam(f, f.cara(), f.bob()));
 assertStillBlocked(started);
 registerTeam(f, f.ann(), f.bob());
 return started;
 });

 ExecutionException failure = assertThrows(ExecutionException.class,
 () -> loser.get(30, TimeUnit.SECONDS));
 assertReason("studentTeam.alreadyTeamed", failure.getCause());
 }
 finally {
 executor.shutdownNow();
 }
 }

 /** Feedback for a conflicting op must wait for the course lock, then fail its guard. */
 @Test
 void concurrentFeedbackWaitsForCourseLockAndFailsConflict() throws Exception {
 Fixture f = enrolledFixture();
 User admin = admin();
 Project second = secondProject(f);
 Fixture target = new Fixture(f.teacher(), second, f.ann(), f.bob(), f.cara());
 UUID teacherTeam = teacherImport(target, csv("Alpha", f.cara(), "Alpha", f.bob()));
 serverOperationService.approve(teacherTeam, admin.getId());
 ExecutorService executor = Executors.newSingleThreadExecutor();
 try {
 Future<?> late = inTransaction(() -> {
 lockCourse(f.project().getCourseId());
 Future<?> started = executor.submit(() -> serverOperationService.reportExecutionFeedback(
 teacherTeam, true, "ok", List.of(f.cara().getUsername(), f.bob().getUsername())));
 assertStillBlocked(started);
 // Simulate the winning transaction's membership writes while holding its lock.
 // Calling feedback here would suspend this transaction (REQUIRES_NEW) and self-block.
 seedTeam(f.project(), f.ann().getUsername(), f.ann(), f.bob());
 return started;
 });
 late.get(30, TimeUnit.SECONDS);
 }
 finally {
 executor.shutdownNow();
 }

 ServerOperation rejected = serverOperationRepository.findById(teacherTeam).orElseThrow();
 assertEquals(ServerOperationStatus.FAILED, rejected.getStatus());
 assertEquals("operation.skipped.memberAlreadyTeamed", rejected.getExecutionResult());
 assertEquals(Set.of(), memberIds(second.getId()));
 }

 private <T> T inTransaction(java.util.concurrent.Callable<T> work) {
 return new TransactionTemplate(transactionManager).execute(status -> {
 try {
 return work.call();
 }
 catch (Exception ex) {
 throw new IllegalStateException(ex);
 }
 });
 }

 /** Holds the course row lock for the current transaction, as a competing request would. */
 private void lockCourse(UUID courseId) {
 jdbcTemplate.queryForObject("select id from courses where id = ? for no key update",
 UUID.class, courseId);
 }

 private void assertStillBlocked(Future<?> future) throws InterruptedException {
 long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
 while (System.nanoTime() < until) {
 assertTrue(!future.isDone(), "competing operation finished before waiting for the course lock");
 Boolean waiting = jdbcTemplate.queryForObject(
 // Count only a backend blocked by THIS transaction, not unrelated waiters.
 "select exists(select 1 from pg_stat_activity where pg_backend_pid() = any(pg_blocking_pids(pid)))",
 Boolean.class);
 if (Boolean.TRUE.equals(waiting)) {
 assertTrue(!future.isDone());
 return;
 }
 Thread.sleep(20);
 }
 fail("competing operation never waited for the course lock");
 }

 @Test
 void nonOwnerMemberCannotClaimTeammatesForOwnTeam() {
 Fixture f = enrolledFixture();
 UUID op = registerTeam(f, f.ann(), f.bob());
 serverOperationService.approve(op, admin().getId());
 assertRejected("studentTeam.alreadyTeamed", () -> studentTeamService.editRoster(
 f.bob().getId(), f.project().getCourseId(), f.project().getId(), List.of(f.cara().getId())));
 }

 @Test
 void ownerMayResubmitWhileOwnEditIsInFlight() {
 Fixture f = enrolledFixture();
 User admin = admin();
 assertEquals(ServerOperationStatus.COMPLETED, provision(registerTeam(f, f.ann(), f.bob()), admin, f.ann(), f.bob()));
 UUID edit = studentTeamService.editRoster(f.ann().getId(), f.project().getCourseId(),
 f.project().getId(), List.of(f.bob().getId(), f.cara().getId()));
 serverOperationService.approve(edit, admin.getId());
 UUID again = studentTeamService.editRoster(f.ann().getId(), f.project().getCourseId(),
 f.project().getId(), List.of(f.bob().getId(), f.cara().getId()));
 assertEquals(ServerOperationStatus.PENDING, serverOperationRepository.findById(again).orElseThrow().getStatus());
 }

 @Test
 void concurrentEditWaitsForCourseLock() throws Exception {
 Fixture f = enrolledFixture();
 UUID courseId = f.project().getCourseId();
 provision(registerTeam(f, f.ann(), f.bob()), admin(), f.ann(), f.bob());
 ExecutorService executor = Executors.newSingleThreadExecutor();
 try {
 Future<UUID> edit = inTransaction(() -> {
 lockCourse(courseId);
 Future<UUID> started = executor.submit(() -> studentTeamService.editRoster(f.ann().getId(),
 courseId, f.project().getId(), List.of(f.bob().getId(), f.cara().getId())));
 assertStillBlocked(started);
 // A different owner's reservation must be seen only after acquiring the lock.
 registerTeam(f, f.cara());
 return started;
 });
 ExecutionException failure = assertThrows(ExecutionException.class, () -> edit.get(30, TimeUnit.SECONDS));
 assertReason("studentTeam.alreadyTeamed", failure.getCause());
 }
 finally {
 executor.shutdownNow();
 }
 }

 private static void assertRejected(String key, org.junit.jupiter.api.function.Executable action) {
 assertReason(key, assertThrows(ResponseStatusException.class, action));
 }

 private static void assertReason(String key, Throwable thrown) {
 assertInstanceOf(ResponseStatusException.class, thrown);
 assertEquals(key, ((ResponseStatusException) thrown).getReason());
 }

 private User admin() {
 return saveUser(UserRole.ADMIN, "admin-" + UUID.randomUUID(), null);
 }

 private Fixture enrolledFixture() {
 Fixture f = fixture();
 for (User student : List.of(f.ann(), f.bob(), f.cara())) {
 enrollmentRepository.save(new Enrollment(f.project().getCourseId(), student.getId()));
 }
 return f;
 }

 private Project secondProject(Fixture f) {
 return projectRepository.save(new Project(f.project().getCourseId(), "Second project", "TEAM",
 Instant.now().plus(45, ChronoUnit.DAYS)));
 }

 private UUID registerTeam(Fixture f, User owner, User... others) {
 return studentTeamService.registerTeam(owner.getId(), f.project().getCourseId(), f.project().getId(),
 java.util.Arrays.stream(others).map(User::getId).toList());
 }

 private ServerOperationStatus provision(UUID operationId, User admin, User... confirmed) {
 serverOperationService.approve(operationId, admin.getId());
 serverOperationService.reportExecutionFeedback(operationId, true, "client applied",
 java.util.Arrays.stream(confirmed).map(User::getUsername).toList());
 return serverOperationRepository.findById(operationId).orElseThrow().getStatus();
 }

 private UUID teacherImport(Fixture f, String csv) {
 Set<UUID> before = serverOperationRepository.findByRequestedByOrderByCreatedAtDesc(f.teacher().getId())
 .stream().map(ServerOperation::getId).collect(Collectors.toSet());
 teamImportService.requestImport(f.project().getId(), f.teacher().getId(),
 new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)));
 return serverOperationRepository.findByRequestedByOrderByCreatedAtDesc(f.teacher().getId()).stream()
 .map(ServerOperation::getId).filter(id -> !before.contains(id)).findFirst().orElseThrow();
 }

 private static String csv(String team1, User student1, String team2, User student2) {
 return "team_name,admission_number\n" + team1 + "," + student1.getAdmissionNumber() + "\n"
 + team2 + "," + student2.getAdmissionNumber() + "\n";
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
