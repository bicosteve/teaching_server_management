# F1 CSV Student Import Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Let a teacher upload a CSV of students for a course they own, validating each row, creating/updating and enrolling students, reporting bad rows, and producing a one-time credentials file.

**Architecture:** A pure parsing/validation core (no Spring) sits under a transactional `StudentImportService` that performs per-row create/update + enrol. A JSF `@SessionScope` bean calls the service directly (matching `TeacherCourseBean → CourseService`) and streams a session-held credentials CSV; a parallel REST controller exposes the same import for API clients. New `Enrollment` entity maps the existing `enrollments` table.

**Tech Stack:** Spring Boot 4.1, Java 25, JPA/Hibernate, Spring Security (BCrypt), JSF/PrimeFaces (JoinFaces), Apache Commons CSV, JUnit 5.

**Spec:** `docs/superpowers/specs/2026-12-04-f1-csv-student-import-design.md`

## Global Constraints

- Java target: 25 (project setting; not the PRD's 17). Build/run via `make` (JDK 25 + `.env`).
- No plaintext passwords persisted to DB or disk; BCrypt via the existing `PasswordEncoder` bean. (N2)
- All CSV input validated; `login` constrained against shell injection. (N3)
- Import is idempotent: re-running the same file creates no duplicates and no errors. (N4)
- Package root: `cz.fit.tsm`. DTOs are Java `record`s with a static `from(...)` where they wrap an entity (existing style).
- CSV: UTF-8, comma-delimited, **header row required**, header `first_name,last_name,email,login` (case-insensitive, order-independent).
- Login policy regex: `^[a-z_][a-z0-9_-]{0,31}$` (mirrors `client/config` `LINUX_GROUP_NAME_PATTERN`).
- Teacher-only; course ownership enforced (reuse `findByIdAndTeacherId` pattern).

## Review Focus

- **BOM / non-UTF-8 bytes at file start** — a CSV saved by Excel often begins with a UTF-8 BOM; the first header must still be recognised, not treated as `\ufefffirst_name`. Pinned in Task 2 tests.
- **Blank / whitespace-only rows and trailing newline** — must be skipped silently, not reported as errors. Pinned in Task 2 tests.
- **Duplicate login/email within the same file** — first occurrence wins; later ones reported as errors, not imported. Pinned in Task 2 tests.
- **DB-level UNIQUE race on username** not caught by the in-memory pre-check — the row fails without rolling back already-imported good rows. Pinned in Task 4 tests (per-row isolation).
- **Login collision on update** (existing email, new login belongs to a *different* user) — reported as a row error; user neither updated nor enrolled. Pinned in Task 4 tests.

---

### Task 1: `Enrollment` entity + repository

**Files:**
- Create: `server/src/main/java/cz/fit/tsm/model/Enrollment.java`
- Create: `server/src/main/java/cz/fit/tsm/repository/EnrollmentRepository.java`

**Interfaces:**
- Consumes: existing `enrollments` table (`id UUID pk`, `course_id UUID`, `student_id UUID`, UNIQUE `(course_id, student_id)`).
- Produces:
  - `Enrollment(UUID courseId, UUID studentId)` constructor; `getId()`, `getCourseId()`, `getStudentId()`; protected no-arg ctor; `@GeneratedValue(strategy = UUID)` id (match `Course.java` style).
  - `EnrollmentRepository extends JpaRepository<Enrollment, UUID>` with `boolean existsByCourseIdAndStudentId(UUID courseId, UUID studentId)` and `List<Enrollment> findByCourseId(UUID courseId)`.

- [ ] **Step 1: Implement `Enrollment` entity** in the file above, `@Entity @Table(name = "enrollments")`, fields `courseId`→`course_id`, `studentId`→`student_id`, mirroring `Course.java` annotation style.
- [ ] **Step 2: Implement `EnrollmentRepository`** with the two query methods above.
- [ ] **Step 3: Compile** — Run: `make compile`. Expected: exit 0.
- [ ] **Step 4: Commit**
```bash
git add server/src/main/java/cz/fit/tsm/model/Enrollment.java server/src/main/java/cz/fit/tsm/repository/EnrollmentRepository.java
git commit -m "feat(f1): Enrollment entity and repository"
```

---

### Task 2: CSV parsing + validation core (pure, no Spring)

**Files:**
- Create: `server/src/main/java/cz/fit/tsm/service/csv/StudentCsvParser.java`
- Create: `server/src/main/java/cz/fit/tsm/service/csv/ParsedStudentRow.java`
- Create: `server/src/main/java/cz/fit/tsm/service/csv/RowError.java`
- Create: `server/src/main/java/cz/fit/tsm/service/csv/ParsedStudentCsv.java`
- Modify: `server/pom.xml` (add `org.apache.commons:commons-csv`)
- Test: `server/src/test/java/cz/fit/tsm/service/csv/StudentCsvParserTest.java`

**Interfaces:**
- Produces:
  - `record ParsedStudentRow(int rowNumber, String firstName, String lastName, String email, String login)`
  - `record RowError(int rowNumber, String messageKey)` — `messageKey` is an i18n key, e.g. `f1.import.row.missingField`.
  - `record ParsedStudentCsv(List<ParsedStudentRow> validRows, List<RowError> errors)`
  - `class StudentCsvParser` with `ParsedStudentCsv parse(InputStream in)` — UTF-8, strips a leading BOM, requires header, skips blank rows, applies per-row validation, dedupes login+email within the file (first wins), trims fields. Throws `CsvFormatException` (new, in same package) only when the **header** is missing/unrecognised (whole-file failure).
  - `static boolean isValidLogin(String login)` and `static boolean isValidEmail(String email)` on `StudentCsvParser` (or a small `Validations` helper in the same package — builder's call).

- [ ] **Step 1: Add dependency** — in `server/pom.xml`, add `org.apache.commons:commons-csv` (version via Spring Boot BOM if managed; else a fixed recent version). Run `make compile` to confirm it resolves.
- [ ] **Step 2: Write the failing tests** in `StudentCsvParserTest.java` (JUnit 5, plain `@Test`, no Spring — mirror `MarkdownTest`):

```java
@Test void parsesGoodFile() // 2 valid rows -> 2 validRows, 0 errors, fields trimmed
@Test void stripsUtf8Bom()  // header line starts with \ufeff -> still parsed, 1 validRow
@Test void skipsBlankAndWhitespaceRows() // blank line + "  ,,, " between rows -> not errors
@Test void reportsMissingRequiredField() // empty login -> 0 validRows, 1 error key f1.import.row.missingField
@Test void reportsInvalidEmail()         // "not-an-email" -> error key f1.import.row.invalidEmail
@Test void reportsInvalidLogin()         // "Bad Login!" -> error key f1.import.row.invalidLogin
@Test void dedupesLoginWithinFile()      // same login twice -> first valid, second error f1.import.row.duplicateLoginInFile
@Test void dedupesEmailWithinFile()      // same email twice -> first valid, second error f1.import.row.duplicateEmailInFile
@Test void missingHeaderThrows()         // body with no recognised header -> CsvFormatException
@Test void headerCaseAndOrderInsensitive() // "LOGIN,Email,Last_Name,First_Name" -> parses, maps correctly
@Test void isValidLoginEnforcesPolicy()  // "ab", "a_b-1" true; "A", "1x", "a b", "" false
```

- [ ] **Step 3: Run tests to verify they fail** — Run: `cd server && JAVA_HOME="$(/usr/libexec/java_home -v 25)" ./mvnw -q -Dtest=StudentCsvParserTest test`. Expected: FAIL (classes not defined).
- [ ] **Step 4: Implement** the records and `StudentCsvParser.parse` using Commons CSV with `setHeader().setSkipHeaderRecord(true).setIgnoreEmptyLines(true).setTrim(true)` and case-insensitive header mapping; BOM strip via reading through a `BOMInputStream`-equivalent or manual check; email via a conservative regex; login via the policy regex.
- [ ] **Step 5: Run tests to verify they pass** — same command. Expected: PASS.
- [ ] **Step 6: Commit**
```bash
git add server/pom.xml server/src/main/java/cz/fit/tsm/service/csv/ server/src/test/java/cz/fit/tsm/service/csv/
git commit -m "feat(f1): CSV student parser and validation core"
```

---

### Task 3: Generated-password + result DTOs

**Files:**
- Create: `server/src/main/java/cz/fit/tsm/service/PasswordGenerator.java`
- Create: `server/src/main/java/cz/fit/tsm/dto/StudentImportResultResponse.java`
- Create: `server/src/main/java/cz/fit/tsm/dto/StudentImportRowOutcome.java`
- Create: `server/src/main/java/cz/fit/tsm/dto/GeneratedCredential.java`
- Test: `server/src/test/java/cz/fit/tsm/service/PasswordGeneratorTest.java`

**Interfaces:**
- Produces:
  - `class PasswordGenerator` with `String generate()` — `SecureRandom`, length 16, from an unambiguous alphanumeric alphabet; builder picks exact charset.
  - `enum ImportOutcome { CREATED, UPDATED_ENROLLED, UPDATED_ALREADY_ENROLLED, ALREADY_ENROLLED, ERROR }`
  - `record StudentImportRowOutcome(int rowNumber, ImportOutcome outcome, String messageKey, String login)`
  - `record GeneratedCredential(String login, String password)` — used only for the one-time file.
  - `record StudentImportResultResponse(int created, int updated, int alreadyEnrolled, int errors, List<StudentImportRowOutcome> rows)` with `static from(...)`; does NOT carry plaintext passwords (those stay in the session bean, Task 5).

- [ ] **Step 1: Write failing test** `PasswordGeneratorTest`:
```java
@Test void generatesRequestedLengthFromAllowedAlphabet() // length 16, all chars in alphabet
@Test void successiveCallsDiffer()                        // 100 calls -> all unique
```
- [ ] **Step 2: Run to verify fail** — `./mvnw -q -Dtest=PasswordGeneratorTest test`. Expected: FAIL.
- [ ] **Step 3: Implement** `PasswordGenerator`, the enum, and the DTO records.
- [ ] **Step 4: Run to verify pass.** Expected: PASS.
- [ ] **Step 5: Commit**
```bash
git add server/src/main/java/cz/fit/tsm/service/PasswordGenerator.java server/src/main/java/cz/fit/tsm/dto/StudentImport*.java server/src/main/java/cz/fit/tsm/dto/GeneratedCredential.java server/src/test/java/cz/fit/tsm/service/PasswordGeneratorTest.java
git commit -m "feat(f1): password generator and import result DTOs"
```

---

### Task 4: `StudentImportService` — create/update/enrol with per-row isolation

**Files:**
- Create: `server/src/main/java/cz/fit/tsm/service/StudentImportService.java`
- Test: `server/src/test/java/cz/fit/tsm/service/StudentImportServiceTest.java`

**Interfaces:**
- Consumes: `StudentCsvParser`/`ParsedStudentCsv` (Task 2), `PasswordGenerator`, DTOs + `ImportOutcome` (Task 3), `EnrollmentRepository` (Task 1), existing `UserRepository`, `CourseRepository` (for ownership via `findByIdAndTeacherId`), `PasswordEncoder` bean, `User` entity.
- Produces:
  - `record ImportResult(StudentImportResultResponse response, List<GeneratedCredential> credentials)` (credentials for Task 5's session holder).
  - `ImportResult importStudents(UUID courseId, UUID teacherId, InputStream csv)` — verifies ownership (404 `ResponseStatusException` if not owned, matching existing style); parses; then **per row** (own transaction/savepoint so one failure doesn't roll back others):
    - new email → create `User`(STUDENT, ACTIVE, BCrypt(generated)), enrol, add `GeneratedCredential`, outcome `CREATED`.
    - existing email → update firstName/lastName/login, set status ACTIVE, enrol if needed; outcome `UPDATED_ENROLLED` or `UPDATED_ALREADY_ENROLLED`.
    - existing email + new login taken by a **different** user → outcome `ERROR`, key `f1.import.row.loginTaken`, no change.
  - Add `User` mutators as needed (`updateProfile(firstName,lastName,username)`, `activate()`) — behaviour-method style like `Course`.

**Per-row isolation note:** inject a self-reference or a small helper bean with `@Transactional(propagation = REQUIRES_NEW)` applied to a single-row method, so each row commits independently. Builder implements; tests below pin the behaviour.

- [ ] **Step 1: Write failing tests** `StudentImportServiceTest` (unit style with Mockito mocks for the repositories + a real `BCryptPasswordEncoder`; no Spring context):
```java
@Test void createsNewStudentsAndEnrols()        // 2 new -> created=2, 2 credentials, users saved ACTIVE/STUDENT, hashes verify
@Test void existingEmailUpdatedAndEnrolled()    // email exists, different name/login -> user updated, ACTIVE, enrolled, no credential
@Test void existingEmailAlreadyEnrolledNoOp()   // exists + enrolled -> outcome UPDATED_ALREADY_ENROLLED (fields still updated), no dup enrolment
@Test void reactivatesInactiveExistingUser()    // existing INACTIVE -> status becomes ACTIVE
@Test void loginCollisionWithDifferentUserIsRowError() // new login taken by other user -> ERROR key loginTaken, user not changed
@Test void badRowsSkippedGoodRowsImported()     // file with 1 bad + 1 good -> created=1, errors=1
@Test void notCourseOwnerThrows404()            // findByIdAndTeacherId empty -> ResponseStatusException 404
@Test void idempotentReRun()                    // running same good file twice -> second run created=0, updated=n, no exception
```
- [ ] **Step 2: Run to verify fail** — `./mvnw -q -Dtest=StudentImportServiceTest test`. Expected: FAIL.
- [ ] **Step 3: Implement** `StudentImportService` + required `User` mutators.
- [ ] **Step 4: Run to verify pass.** Expected: PASS.
- [ ] **Step 5: Full compile + test** — `make test` (whole suite, excludes nothing). Expected: PASS except pre-existing `@SpringBootTest contextLoads` which needs a DB — run with env: note it may require `.env`; if it fails only on DB connection, that is pre-existing, not introduced here.
- [ ] **Step 6: Commit**
```bash
git add server/src/main/java/cz/fit/tsm/service/StudentImportService.java server/src/main/java/cz/fit/tsm/model/User.java server/src/test/java/cz/fit/tsm/service/StudentImportServiceTest.java
git commit -m "feat(f1): student import service with per-row isolation"
```

---

### Task 5: JSF upload view + session bean + credentials download

**Files:**
- Modify: `server/src/main/resources/META-INF/resources/teacher/fragments/course-students.xhtml`
- Create: `server/src/main/java/cz/fit/tsm/faces/teacher/TeacherStudentBean.java`
- Modify: `server/src/main/resources/i18n/messages.properties`
- Modify: `server/src/main/resources/application.properties` (enable servlet multipart / PrimeFaces upload)

**Interfaces:**
- Consumes: `StudentImportService.importStudents(...)` (Task 4), `HomeBean.getCurrentUser()` + `TeacherCourseBean.getSelectedCourse()` (existing), `Messages` (existing).
- Produces: `TeacherStudentBean` (`@Named @Component @SessionScope`) with:
  - `void handleUpload(FileUploadEvent event)` — calls service with selected course + current user id; stores `StudentImportResultResponse` and the `List<GeneratedCredential>` in the bean; posts `Messages` info/error.
  - `StudentImportResultResponse getResult()`, `boolean isHasCredentials()`.
  - `StreamedContent getCredentialsFile()` — builds the credentials CSV (`login,password` header) on demand from the held list (re-downloadable for the session; cleared on next upload).

- [ ] **Step 1: Enable upload** in `application.properties`: `spring.servlet.multipart.max-file-size`, `spring.servlet.multipart.max-request-size`, and the JoinFaces/PrimeFaces native upload setting; keep values modest (e.g. 5MB).
- [ ] **Step 2: Implement `TeacherStudentBean`** per interface above.
- [ ] **Step 3: Replace `course-students.xhtml`** placeholder with: `p:fileUpload` (mode listener → `handleUpload`, accept `.csv`), a results `p:dataTable` over `result.rows` (row#, outcome chip, localized message, login), and a `p:commandButton`/`p:fileDownload` for `credentialsFile` shown when `hasCredentials`. Reuse `page-header.xhtml` include like sibling fragments.
- [ ] **Step 4: Add i18n keys** to `messages.properties`: all `f1.import.*` row/outcome keys referenced in Tasks 2–4 plus view labels (`f1.import.upload`, `f1.import.downloadCredentials`, `f1.import.summary`, column headers). Keep English values.
- [ ] **Step 5: Manual verification** — `make run`, log in as `teacher`/`password`, open a course → Manage Students, upload a small CSV (2 new + 1 bad row), confirm: summary counts, per-row outcomes, credentials download contains only the new logins; re-upload the same file confirms idempotency (created=0). Record the result in the commit message.
- [ ] **Step 6: Commit**
```bash
git add server/src/main/java/cz/fit/tsm/faces/teacher/TeacherStudentBean.java server/src/main/resources/META-INF/resources/teacher/fragments/course-students.xhtml server/src/main/resources/i18n/messages.properties server/src/main/resources/application.properties
git commit -m "feat(f1): student import UI, session bean, credentials download"
```

---

### Task 6: REST controller (parallel API surface)

**Files:**
- Create: `server/src/main/java/cz/fit/tsm/controller/teacher/TeacherStudentController.java`
- Test: `server/src/test/java/cz/fit/tsm/controller/teacher/TeacherStudentControllerTest.java`

**Interfaces:**
- Consumes: `StudentImportService` (Task 4), `UserPrincipal` (existing `@AuthenticationPrincipal`).
- Produces: `@RestController @RequestMapping("/api/teacher/courses/{courseId}/students")` with
  `@PostMapping(path="/import", consumes=MULTIPART_FORM_DATA) StudentImportResultResponse importCsv(@AuthenticationPrincipal UserPrincipal principal, @PathVariable UUID courseId, @RequestParam("file") MultipartFile file)` → returns the response (not credentials; credentials are the browser/session concern only).

- [ ] **Step 1: Write failing test** (`@WebMvcTest(TeacherStudentController.class)` + `spring-security-test`, mocking `StudentImportService`):
```java
@Test void importReturnsResultForOwner()   // multipart upload -> 200, body has counts (service mocked)
@Test void importRequiresTeacherRole()     // student principal -> 403
```
- [ ] **Step 2: Run to verify fail** — `./mvnw -q -Dtest=TeacherStudentControllerTest test`. Expected: FAIL.
- [ ] **Step 3: Implement** the controller.
- [ ] **Step 4: Run to verify pass.** Expected: PASS.
- [ ] **Step 5: Commit**
```bash
git add server/src/main/java/cz/fit/tsm/controller/teacher/TeacherStudentController.java server/src/test/java/cz/fit/tsm/controller/teacher/TeacherStudentControllerTest.java
git commit -m "feat(f1): REST endpoint for student CSV import"
```
