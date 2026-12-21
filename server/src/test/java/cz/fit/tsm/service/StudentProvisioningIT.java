package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import cz.fit.tsm.dto.IssuedCredential;
import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.CourseStatus;
import cz.fit.tsm.model.EmailSendLog;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationCourse;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.service.csv.ParsedStudentCsv;
import cz.fit.tsm.service.csv.StudentCsvParser;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.EmailSendLogRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.ServerOperationCourseRepository;
import cz.fit.tsm.repository.ServerOperationRepository;
import cz.fit.tsm.repository.UserRepository;
import cz.fit.tsm.service.StudentProvisioningPayload.Target;

/**
 * Database-backed verification for immediate student registration and legacy
 * failed-import credential recovery (PROV-01 Tasks 4-5).
 *
 * <p>Proves through real proxies and PostgreSQL that web registration rows,
 * credentials, the completed web operation and the separate queued Linux
 * operation commit or roll back together; that after-commit credential email is
 * not sent on rollback and cannot fail a committed registration; legacy failed
 * feedback preserves credentials and schedules fresh-transaction mail after
 * commit; and an earlier pending provisioning attempt never blocks another web
 * registration.
 *
 * <p>Requires a disposable database: both environment guards must be present.
 * Every test creates unique teacher/course/student identities and does not clean
 * up. Mocks exist only at the external mail transport and the late audit seam
 * used to force rollback after a row has been processed.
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
class StudentProvisioningIT {

    @Autowired private StudentImportService studentImportService;
    @Autowired private ServerOperationService serverOperationService;
    @Autowired private StudentCsvParser csvParser;
    @Autowired private UserRepository userRepository;
    @Autowired private CourseRepository courseRepository;
    @Autowired private EnrollmentRepository enrollmentRepository;
    @Autowired private ServerOperationRepository serverOperationRepository;
    @Autowired private ServerOperationCourseRepository serverOperationCourseRepository;
    @Autowired private EmailSendLogRepository emailSendLogRepository;
    @Autowired private JdbcTemplate jdbcTemplate;

    @MockitoBean private JavaMailSender mailSender;
    @MockitoBean private AuditService auditService;

    @BeforeEach
    void resetBoundaryMocks() {
        reset(mailSender, auditService);
    }

    @Test
    void immediateRegistrationCommitsWebCredentialsAndLinkedQueueBeforeEmailCallback() {
        Fixture f = fixture();
        String loginA = "it-sam-" + f.run();
        String loginB = "it-pat-" + f.run();
        String emailA = loginA + "@students.tsm.test";
        String emailB = loginB + "@students.tsm.test";
        AtomicBoolean callbackObservedCommit = new AtomicBoolean(false);

        doAnswer(inv -> {
            // The mocked transport callback runs only after commit and inside the
            // REQUIRES_NEW delivery transaction. Every registration artifact must
            // already be visible from the committed database state here.
            assertEquals(2, count("select count(*) from users where email in (?, ?)", emailA, emailB));
            assertEquals(2, count("select count(*) from enrollments where course_id = ?", f.course().getId()));
            assertEquals(2, count("select count(*) from password_reset_tokens t "
                    + "join users u on u.id = t.user_id where u.email in (?, ?)", emailA, emailB));
            assertEquals(1, count("select count(*) from server_operations o "
                    + "join server_operation_courses loc on loc.operation_id = o.id "
                    + "where loc.course_id = ? and o.type = 'IMPORT_STUDENTS' and o.status = 'COMPLETED'",
                    f.course().getId()));
            assertEquals(1, count("select count(*) from server_operations o "
                    + "join server_operation_courses loc on loc.operation_id = o.id "
                    + "where loc.course_id = ? and o.type = 'PROVISION_STUDENTS' and o.status = 'PENDING'",
                    f.course().getId()));
            assertEquals(2, count("select count(*) from server_operation_courses where course_id = ?",
                    f.course().getId()));
            callbackObservedCommit.set(true);
            return null;
        }).when(mailSender).send(any(SimpleMailMessage.class));

        StudentImportService.ImportExecutionResult result = studentImportService.enrollNow(
                f.course().getId(), f.teacher().getId(), csv(loginA, loginB, f));

        assertEquals(2, result.response().created());
        assertEquals(0, result.response().errors());
        assertEquals(0, result.response().pending());
        assertEquals(2, result.credentials().size());
        assertTrue(callbackObservedCommit.get(), "transport callback must observe committed registration data");
        verify(mailSender, times(2)).send(any(SimpleMailMessage.class));

        UUID importId = studentImportService.latestCredentialImportOperationId(
                f.course().getId(), f.teacher().getId()).orElseThrow();
        ServerOperation importOperation = serverOperationRepository.findById(importId).orElseThrow();
        assertEquals(ServerOperationStatus.COMPLETED, importOperation.getStatus());
        assertEquals(2, IssuedCredentialCodec.decode(importOperation.getExecutionResult()).size());

        UUID provisioningId = result.response().provisioningOperationId();
        assertNotNull(provisioningId);
        ServerOperation provisioning = serverOperationRepository.findById(provisioningId).orElseThrow();
        assertEquals(ServerOperationType.PROVISION_STUDENTS, provisioning.getType());
        assertEquals(ServerOperationStatus.PENDING, provisioning.getStatus());
        assertEquals(f.teacher().getId(), provisioning.getRequestedBy());
        assertEquals(importId, StudentProvisioningPayload.sourceRegistrationId(provisioning.getPayload()));
        List<Target> targets = StudentProvisioningPayload.decode(provisioning.getPayload());
        assertEquals(List.of(
                new Target(userRepository.findByUsername(loginA).orElseThrow().getId(), loginA),
                new Target(userRepository.findByUsername(loginB).orElseThrow().getId(), loginB)), targets);
        ServerOperationCourse link = serverOperationCourseRepository.findByOperationId(provisioningId).orElseThrow();
        assertEquals(f.course().getId(), link.getCourseId());

        List<EmailSendLog> logs = emailSendLogRepository.findByOperationIdOrderBySentAtAsc(importId);
        assertEquals(2, logs.size());
        assertTrue(logs.stream().allMatch(row -> "SENT".equals(row.getStatus())));
    }

    @Test
    void lateFailureAfterRowProcessedRollsBackAllRegistrationArtifactsAndSendsNoMail() {
        Fixture f = fixture();
        String login = "it-roll-" + f.run();
        String email = login + "@students.tsm.test";
        doThrow(new RuntimeException("forced late audit failure"))
                .when(auditService).record(any(), any());

        assertThrows(RuntimeException.class, () -> studentImportService.enrollNow(
                f.course().getId(), f.teacher().getId(), csv(login, f)));

        // The failure happened after a row was processed, credential issued and
        // queue enqueued; the single transaction must roll every artifact back.
        verify(auditService).record(eq(f.teacher().getId()), anyString());
        verifyNoInteractions(mailSender);
        assertEquals(0, count("select count(*) from users where email = ?", email));
        assertEquals(0, count("select count(*) from enrollments where course_id = ?", f.course().getId()));
        assertEquals(0, count("select count(*) from password_reset_tokens t "
                + "join users u on u.id = t.user_id where u.email = ?", email));
        assertEquals(0, count("select count(*) from server_operations where requested_by = ?",
                f.teacher().getId()));
        assertEquals(0, count("select count(*) from server_operation_courses where course_id = ?",
                f.course().getId()));
    }

    @Test
    void mailFailureDoesNotFailOrRollBackCommittedRegistration() {
        Fixture f = fixture();
        String login = "it-mail-" + f.run();
        String email = login + "@students.tsm.test";
        doThrow(new MailSendException("smtp unavailable"))
                .when(mailSender).send(any(SimpleMailMessage.class));

        StudentImportService.ImportExecutionResult result = studentImportService.enrollNow(
                f.course().getId(), f.teacher().getId(), csv(login, f));

        assertEquals(1, result.response().created());
        assertEquals(0, result.response().errors());
        assertNotNull(result.response().provisioningOperationId());
        verify(mailSender).send(any(SimpleMailMessage.class));
        assertTrue(userRepository.findByUsername(login).isPresent(), "committed user must survive mail failure");
        assertEquals(1, count("select count(*) from enrollments where course_id = ?", f.course().getId()));
        UUID importId = studentImportService.latestCredentialImportOperationId(
                f.course().getId(), f.teacher().getId()).orElseThrow();
        assertEquals(ServerOperationStatus.COMPLETED,
                serverOperationRepository.findById(importId).orElseThrow().getStatus());
        ServerOperation provisioning = serverOperationRepository
                .findById(result.response().provisioningOperationId()).orElseThrow();
        assertEquals(ServerOperationStatus.PENDING, provisioning.getStatus());
        assertEquals(f.course().getId(), serverOperationCourseRepository.findByOperationId(provisioning.getId())
                .orElseThrow().getCourseId());
        List<EmailSendLog> logs = emailSendLogRepository.findByOperationIdOrderBySentAtAsc(importId);
        assertEquals(1, logs.size());
        assertEquals("FAILED", logs.getFirst().getStatus());
        assertEquals(login, logs.getFirst().getLogin());
    }

    @Test
    void earlierPendingProvisioningAttemptDoesNotBlockAnotherImmediateRegistration() {
        Fixture f = fixture();
        String firstLogin = "it-first-" + f.run();
        String secondLogin = "it-second-" + f.run();
        String firstEmail = firstLogin + "@students.tsm.test";
        String secondEmail = secondLogin + "@students.tsm.test";

        StudentImportService.ImportExecutionResult first = studentImportService.enrollNow(
                f.course().getId(), f.teacher().getId(), csv(firstLogin, f));
        StudentImportService.ImportExecutionResult second = studentImportService.enrollNow(
                f.course().getId(), f.teacher().getId(), csv(firstLogin, secondLogin, f));

        assertNotNull(first.response().provisioningOperationId());
        assertNotNull(second.response().provisioningOperationId());
        assertFalse(first.response().provisioningOperationId().equals(second.response().provisioningOperationId()));
        assertTrue(userRepository.findByUsername(firstLogin).isPresent());
        assertTrue(userRepository.findByUsername(secondLogin).isPresent());
        assertEquals(2, count("select count(*) from users where email in (?, ?)", firstEmail, secondEmail));
        assertEquals(2, count("select count(*) from enrollments where course_id = ?", f.course().getId()));
        assertEquals(2, count("select count(*) from server_operations o "
                + "join server_operation_courses loc on loc.operation_id = o.id "
                + "where loc.course_id = ? and o.type = 'PROVISION_STUDENTS' and o.status = 'PENDING'",
                f.course().getId()));
        assertEquals(2, count("select count(*) from server_operations o "
                + "join server_operation_courses loc on loc.operation_id = o.id "
                + "where loc.course_id = ? and o.type = 'IMPORT_STUDENTS' and o.status = 'COMPLETED'",
                f.course().getId()));
    }

    @Test
    void legacyFeedbackStoresFailedCredentialEnvelopeAndDeliversAfterCommitWithoutMasking() {
        Fixture f = fixture();
        String login = "it-legacy-" + f.run();
        String email = login + "@students.tsm.test";
        String body = "first_name,last_name,admission_number,school_email,since_when\n"
                + "Legacy,Student,IT-L-" + f.run() + "," + email + ",2024\n"
                + "Missing,Field,,bad-" + f.run() + "@students.tsm.test,2024\n";
        ParsedStudentCsv parsed = csvParser.parse(
                new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
        assertEquals(1, parsed.validRows().size());
        assertEquals(1, parsed.errors().size());

        ServerOperation pending = serverOperationRepository.save(new ServerOperation(
                ServerOperationType.IMPORT_STUDENTS, StudentImportPayload.encode(parsed),
                ServerOperationStatus.PENDING, f.teacher().getId()));
        User admin = userRepository.save(new User("IT", "Admin", "it-admin-" + f.run() + "@tsm.test",
                "not-used", UserRole.ADMIN, "it-admin-" + f.run(), UserStatus.ACTIVE));
        pending.markApproved(admin.getId());
        ServerOperation legacyOp = serverOperationRepository.save(pending);
        UUID legacyOpId = legacyOp.getId();
        serverOperationCourseRepository.save(new ServerOperationCourse(legacyOpId, f.course().getId()));

        AtomicBoolean callbackObservedCommit = new AtomicBoolean(false);
        doAnswer(inv -> {
            assertEquals(1, count("select count(*) from users where email = ?", email));
            assertEquals(1, count("select count(*) from enrollments where course_id = ?", f.course().getId()));
            assertEquals(1, count("select count(*) from password_reset_tokens t "
                    + "join users u on u.id = t.user_id where u.email = ?", email));
            String stored = jdbcTemplate.queryForObject(
                    "select execution_result from server_operations where id = ?", String.class, legacyOpId);
            assertNotNull(stored);
            assertEquals(1, count("select count(*) from server_operations where id = ? and status = 'FAILED'",
                    legacyOpId));
            List<IssuedCredential> decoded = StudentImportExecutionResultCodec.credentials(stored);
            assertEquals(1, decoded.size());
            assertEquals(login, decoded.getFirst().login());
            assertTrue(decoded.getFirst().setPasswordUrl().contains("/set-password?token="));
            callbackObservedCommit.set(true);
            return null;
        }).when(mailSender).send(any(SimpleMailMessage.class));

        // Full valid-row confirmation exercises legacy import; the parse error makes
        // the stored outcome FAILED while the issued credential stays recoverable.
        serverOperationService.reportExecutionFeedback(legacyOpId, true, "ok", List.of(login));

        assertTrue(callbackObservedCommit.get(), "fresh email transaction must observe the committed FAILED outcome");
        verify(mailSender, times(1)).send(any(SimpleMailMessage.class));
        verify(auditService, never()).record(any(), anyString());
        ServerOperation storedOp = serverOperationRepository.findById(legacyOpId).orElseThrow();
        assertEquals(ServerOperationStatus.FAILED, storedOp.getStatus());
        assertEquals(1, StudentImportExecutionResultCodec.credentials(storedOp.getExecutionResult()).size());
        List<EmailSendLog> logs = emailSendLogRepository.findByOperationIdOrderBySentAtAsc(legacyOpId);
        assertEquals(1, logs.size());
        assertEquals("SENT", logs.getFirst().getStatus());
        assertEquals(login, logs.getFirst().getLogin());

        // Newer failed attempts without credentials and unrelated OS-only work must
        // not mask the credential-bearing failed legacy batch.
        ServerOperation newerNoCreds = serverOperationRepository.save(new ServerOperation(
                ServerOperationType.IMPORT_STUDENTS, Map.of(), ServerOperationStatus.PENDING,
                f.teacher().getId()));
        newerNoCreds.markFailed("Import execution failed: boom");
        newerNoCreds = serverOperationRepository.save(newerNoCreds);
        serverOperationCourseRepository.save(new ServerOperationCourse(newerNoCreds.getId(), f.course().getId()));
        ServerOperation osOnly = serverOperationRepository.save(new ServerOperation(
                ServerOperationType.PROVISION_STUDENTS, Map.of("kind", "student_provisioning", "version", 1),
                ServerOperationStatus.COMPLETED, f.teacher().getId()));
        serverOperationCourseRepository.save(new ServerOperationCourse(osOnly.getId(), f.course().getId()));

        assertEquals(legacyOpId, studentImportService.latestCredentialImportOperationId(
                f.course().getId(), f.teacher().getId()).orElseThrow());
        List<IssuedCredential> downloadable = studentImportService.credentialsFor(
                f.course().getId(), f.teacher().getId());
        assertEquals(1, downloadable.size());
        assertEquals(login, downloadable.getFirst().login());
        assertThrows(org.springframework.web.server.ResponseStatusException.class, () ->
                studentImportService.latestCredentialImportOperationId(f.course().getId(), UUID.randomUUID()));
    }

    private Fixture fixture() {
        String run = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        User teacher = userRepository.save(new User("IT", "Teacher", "it-teacher-" + run + "@tsm.test",
                "not-used", UserRole.TEACHER, "it-teacher-" + run, UserStatus.ACTIVE));
        Course course = courseRepository.save(new Course(teacher.getId(), "PROV-01 " + run, null,
                "2026/2027", CourseStatus.SYNCED));
        return new Fixture(run, teacher, course);
    }

    private static ByteArrayInputStream csv(String login, Fixture f) {
        return csv(login, null, f);
    }

    private static ByteArrayInputStream csv(String firstLogin, String secondLogin, Fixture f) {
        String header = "first_name,last_name,admission_number,school_email,since_when\n";
        StringBuilder body = new StringBuilder(header)
                .append("Sam,Student,IT-A-").append(f.run()).append(",")
                .append(firstLogin).append("@students.tsm.test,2024\n");
        if (secondLogin != null) {
            body.append("Pat,Pupil,IT-B-").append(f.run()).append(",")
                    .append(secondLogin).append("@students.tsm.test,2024\n");
        }
        return new ByteArrayInputStream(body.toString().getBytes(StandardCharsets.UTF_8));
    }

    private int count(String sql, Object... args) {
        Integer result = jdbcTemplate.queryForObject(sql, Integer.class, args);
        if (result == null) {
            fail("Count query returned null: " + sql);
        }
        return result;
    }

    private record Fixture(String run, User teacher, Course course) {
    }
}
