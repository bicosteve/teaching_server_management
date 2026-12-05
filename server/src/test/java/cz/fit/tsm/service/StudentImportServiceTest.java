package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

import cz.fit.tsm.dto.ImportOutcome;
import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.Enrollment;
import cz.fit.tsm.model.PasswordResetToken;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.repository.EnrollmentRepository;
import cz.fit.tsm.repository.UserRepository;
import cz.fit.tsm.service.csv.StudentCsvParser;

class StudentImportServiceTest {

    private static final UUID COURSE_ID = UUID.randomUUID();
    private static final UUID TEACHER_ID = UUID.randomUUID();

    private UserRepository userRepository;
    private EnrollmentRepository enrollmentRepository;
    private CourseRepository courseRepository;
    private PasswordEncoder passwordEncoder;
    private PasswordResetTokenService tokenService;
    private StudentImportService service;

    @BeforeEach
    void setUp() {
        userRepository = Mockito.mock(UserRepository.class);
        enrollmentRepository = Mockito.mock(EnrollmentRepository.class);
        courseRepository = Mockito.mock(CourseRepository.class);
        passwordEncoder = new BCryptPasswordEncoder();
        tokenService = Mockito.mock(PasswordResetTokenService.class);

        // Default: owned course, nothing exists yet, nothing enrolled.
        when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID))
                .thenReturn(Optional.of(new Course(TEACHER_ID, "OS", null, "2026", null)));
        when(userRepository.findByEmail(anyString())).thenReturn(Optional.empty());
        when(userRepository.findByUsername(anyString())).thenReturn(Optional.empty());
        when(userRepository.findByUsernameIgnoreCase(anyString())).thenReturn(Optional.empty());
        when(enrollmentRepository.existsByCourseIdAndStudentId(any(), any())).thenReturn(false);
        // save returns the same entity
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        // Each newly created student gets a one-time set-password token (no plaintext).
        when(tokenService.issueFor(any())).thenAnswer(inv ->
                new PasswordResetToken(inv.getArgument(0), "tok-" + inv.getArgument(0), java.time.Instant.now().plusSeconds(3600)));
        when(tokenService.setPasswordUrl(anyString()))
                .thenAnswer(inv -> "http://localhost:8080/set-password?token=" + inv.getArgument(0));

        StudentRowImporter rowImporter = new StudentRowImporter(
                userRepository, enrollmentRepository, passwordEncoder, tokenService);
        service = new StudentImportService(rowImporter, courseRepository, new StudentCsvParser());
    }

    private static InputStream csv(String content) {
        return new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));
    }

    private static User existing(String firstName, String lastName, String email, String username, UserStatus status) {
        return new User(firstName, lastName, email, "$2a$10$oldhasholdhasholdhasholdhasholdhasholdhasholdha",
                UserRole.STUDENT, username, status);
    }

    @Test
    void createsNewStudentsAndEnrols() {
        String file = """
                first_name,last_name,email,login
                Sam,Student,sam@example.com,sstudent
                Pat,Pupil,pat@example.com,ppupil
                """;

        StudentImportService.ImportResult result = service.importStudents(COURSE_ID, TEACHER_ID, csv(file));

        assertEquals(2, result.response().created());
        assertEquals(2, result.credentials().size());

        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(userRepository, Mockito.times(2)).save(saved.capture());
        for (User u : saved.getAllValues()) {
            assertEquals(UserRole.STUDENT, u.getRole());
            assertEquals(UserStatus.ACTIVE, u.getStatus());
        }
        // Each credential carries a set-password link, never a plaintext password (GDPR, C3).
        for (var cred : result.credentials()) {
            saved.getAllValues().stream()
                    .filter(x -> x.getUsername().equals(cred.login())).findFirst().orElseThrow();
            assertTrue(cred.setPasswordUrl().contains("/set-password?token="));
        }
        verify(enrollmentRepository, Mockito.times(2)).save(any(Enrollment.class));
    }

    @Test
    void existingEmailUpdatedAndEnrolled() {
        User current = existing("Old", "Name", "sam@example.com", "oldlogin", UserStatus.ACTIVE);
        when(userRepository.findByEmail("sam@example.com")).thenReturn(Optional.of(current));

        String file = """
                first_name,last_name,email,login
                Sam,Student,sam@example.com,newlogin
                """;

        StudentImportService.ImportResult result = service.importStudents(COURSE_ID, TEACHER_ID, csv(file));

        assertEquals(0, result.response().created());
        assertEquals(1, result.response().updated());
        assertEquals(0, result.credentials().size());
        assertEquals(ImportOutcome.UPDATED_ENROLLED, result.response().rows().get(0).outcome());
        assertEquals("Sam", current.getFirstName());
        assertEquals("Student", current.getLastName());
        assertEquals("newlogin", current.getUsername());
        assertEquals(UserStatus.ACTIVE, current.getStatus());
        verify(enrollmentRepository).save(any(Enrollment.class));
    }

    @Test
    void existingEmailAlreadyEnrolledNoOp() {
        User current = existing("Old", "Name", "sam@example.com", "sstudent", UserStatus.ACTIVE);
        when(userRepository.findByEmail("sam@example.com")).thenReturn(Optional.of(current));
        when(enrollmentRepository.existsByCourseIdAndStudentId(any(), any())).thenReturn(true);

        String file = """
                first_name,last_name,email,login
                Sam,Student,sam@example.com,sstudent
                """;

        StudentImportService.ImportResult result = service.importStudents(COURSE_ID, TEACHER_ID, csv(file));

        assertEquals(ImportOutcome.UPDATED_ALREADY_ENROLLED, result.response().rows().get(0).outcome());
        assertEquals("Sam", current.getFirstName());
        verify(enrollmentRepository, never()).save(any(Enrollment.class));
    }

    @Test
    void reactivatesInactiveExistingUser() {
        User current = existing("Sam", "Student", "sam@example.com", "sstudent", UserStatus.INACTIVE);
        when(userRepository.findByEmail("sam@example.com")).thenReturn(Optional.of(current));

        String file = """
                first_name,last_name,email,login
                Sam,Student,sam@example.com,sstudent
                """;

        service.importStudents(COURSE_ID, TEACHER_ID, csv(file));

        assertEquals(UserStatus.ACTIVE, current.getStatus());
    }

    @Test
    void loginCollisionWithDifferentUserIsRowError() {
        User current = existing("Sam", "Student", "sam@example.com", "oldlogin", UserStatus.ACTIVE);
        User otherOwner = existing("Other", "Person", "other@example.com", "taken", UserStatus.ACTIVE);
        when(userRepository.findByEmail("sam@example.com")).thenReturn(Optional.of(current));
        when(userRepository.findByUsernameIgnoreCase("taken")).thenReturn(Optional.of(otherOwner));

        String file = """
                first_name,last_name,email,login
                Sam,Student,sam@example.com,taken
                """;

        StudentImportService.ImportResult result = service.importStudents(COURSE_ID, TEACHER_ID, csv(file));

        assertEquals(1, result.response().errors());
        assertEquals(ImportOutcome.ERROR, result.response().rows().get(0).outcome());
        assertEquals("f1.import.row.loginTaken", result.response().rows().get(0).messageKey());
        // user unchanged
        assertEquals("oldlogin", current.getUsername());
        verify(enrollmentRepository, never()).save(any(Enrollment.class));
    }

    @Test
    void badRowsSkippedGoodRowsImported() {
        String file = """
                first_name,last_name,email,login
                Sam,Student,not-an-email,sstudent
                Pat,Pupil,pat@example.com,ppupil
                """;

        StudentImportService.ImportResult result = service.importStudents(COURSE_ID, TEACHER_ID, csv(file));

        assertEquals(1, result.response().created());
        assertEquals(1, result.response().errors());
    }

    @Test
    void notCourseOwnerThrows404() {
        when(courseRepository.findByIdAndTeacherId(COURSE_ID, TEACHER_ID)).thenReturn(Optional.empty());

        String file = """
                first_name,last_name,email,login
                Sam,Student,sam@example.com,sstudent
                """;

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.importStudents(COURSE_ID, TEACHER_ID, csv(file)));
        assertEquals(404, ex.getStatusCode().value());
    }

    @Test
    void loginTakenByDifferentUserOnNewEmailIsRowError() {
        // New email (would be created), but the login is already held by a DIFFERENT
        // user (case-insensitively). Must be reported as taken and NOT created, so a
        // case-only variant never slips past the case-sensitive username index.
        User otherOwner = existing("Other", "Person", "other@example.com", "Taken", UserStatus.ACTIVE);
        when(userRepository.findByEmail("new@example.com")).thenReturn(Optional.empty());
        when(userRepository.findByUsernameIgnoreCase("taken")).thenReturn(Optional.of(otherOwner));

        String file = """
                first_name,last_name,email,login
                New,Person,new@example.com,taken
                """;

        StudentImportService.ImportResult result = service.importStudents(COURSE_ID, TEACHER_ID, csv(file));

        assertEquals(0, result.response().created());
        assertEquals(1, result.response().errors());
        assertEquals("f1.import.row.loginTaken", result.response().rows().get(0).messageKey());
        verify(userRepository, never()).save(any(User.class));
        verify(enrollmentRepository, never()).save(any(Enrollment.class));
    }

    @Test
    void loginCollisionIsCaseInsensitive() {
        // Import logins are always lowercase (regex), but a username created by
        // another path may be mixed-case. A login that differs only by case from an
        // existing *different* user must still be reported as taken, so the two never
        // collide on a case-insensitive consumer (e.g. useradd).
        User current = existing("Sam", "Student", "sam@example.com", "oldlogin", UserStatus.ACTIVE);
        User otherOwner = existing("Other", "Person", "other@example.com", "Taken", UserStatus.ACTIVE);
        when(userRepository.findByEmail("sam@example.com")).thenReturn(Optional.of(current));
        when(userRepository.findByUsernameIgnoreCase("taken")).thenReturn(Optional.of(otherOwner));

        String file = """
                first_name,last_name,email,login
                Sam,Student,sam@example.com,taken
                """;

        StudentImportService.ImportResult result = service.importStudents(COURSE_ID, TEACHER_ID, csv(file));

        assertEquals(1, result.response().errors());
        assertEquals("f1.import.row.loginTaken", result.response().rows().get(0).messageKey());
        assertEquals("oldlogin", current.getUsername());
        verify(enrollmentRepository, never()).save(any(Enrollment.class));
    }

    @Test
    void idempotentReRun() {
        // First run: new user created. Simulate the user now existing for the second run.
        User created = existing("Sam", "Student", "sam@example.com", "sstudent", UserStatus.ACTIVE);

        String file = """
                first_name,last_name,email,login
                Sam,Student,sam@example.com,sstudent
                """;

        StudentImportService.ImportResult first = service.importStudents(COURSE_ID, TEACHER_ID, csv(file));
        assertEquals(1, first.response().created());

        // Second run: email now exists, and the student is already enrolled.
        when(userRepository.findByEmail("sam@example.com")).thenReturn(Optional.of(created));
        when(enrollmentRepository.existsByCourseIdAndStudentId(any(), any())).thenReturn(true);

        StudentImportService.ImportResult second = service.importStudents(COURSE_ID, TEACHER_ID, csv(file));
        assertEquals(0, second.response().created());
        assertEquals(1, second.response().updated());
        assertNotNull(second.response());
    }
}
