# F1 — CSV Student Import (Design)

Date: 2026-12-04
Branch: `feat/csv-student-import`
Requirement: PRD F1 (Must) — "Import the yearly student list from CSV, with
validation and an error report for bad rows."

## Intent and why

Each year a teacher must get a class list of students into the system and
enrolled in a course. Doing this by hand is slow and error-prone. F1 lets a
teacher upload a CSV of students for a course they own; the system validates
each row, creates/enrols students, reports bad rows, and produces a
one-time credentials file the teacher distributes.

This is the first of the "server management" domain features. It is a
prerequisite for F2 (re-import with diff), F4/F5 (account commands), F7
(team groups), and F11 (submission tracking).

## Scope

### In scope
- A **Students** area on the teacher's course-management view (the existing
  `teacher/fragments/course-students.xhtml` placeholder) with a CSV file
  upload.
- Server-side CSV parsing (Apache Commons CSV), per-row validation, and
  import.
- For each **valid** row:
  - **New email:** create a `users` row (role `STUDENT`, status `ACTIVE`,
    randomly generated password stored only as a BCrypt hash) and enrol the
    student in the course (`enrollments` row).
  - **Existing email:** do not recreate. **Update** the existing user's
    `first_name`, `last_name`, and `login` from the CSV row, **reactivate**
    them (set status `ACTIVE`) if currently `INACTIVE`/`PENDING`, and enrol
    them into the course if not already enrolled. Report as "existing user
    updated & enrolled" / "existing user updated, already enrolled".
    - If the CSV's new `login` for that user collides with a **different**
      existing user's username (UNIQUE violation), that row is an **error**
      (reported, skipped) — the user is neither updated nor enrolled.
- **Bad rows** are skipped; good rows still import. The teacher sees a
  per-row **error report** in the UI (row number + reason).
- A downloadable **credentials CSV** listing each *newly created* student's
  `login` and plaintext generated password, for the teacher to distribute.
  Plaintext passwords exist only in this download, never in the DB. The
  credentials remain **re-downloadable for the teacher's browser session**
  (cleared on logout or when a new import replaces them) so an interrupted
  or closed download is not a lockout; existing/updated users are never in
  this file (they keep their passwords).
- Idempotent import (N4): re-running the same file creates no duplicates and
  no errors (existing users are simply enrolled / already-enrolled).

### Out of scope (deferred to the email feature, F6)
- Forced password reset on first login.
- Student profile password-change screen.
- Any email sending.

### Non-goals
- No name splitting: the CSV carries `first_name` and `last_name` directly.
- No removing of enrolled students in this feature (F2 handles removal via
  re-import diff).

### Relationship to F2
F1 applies updates to matched users silently as part of import. F2 ("re-import
with diff") will layer a **preview-and-confirm** step on top: showing added /
removed / changed before applying. F1's update semantics (name/login/status)
define the change-set F2 will visualise.

## CSV contract

- Encoding: UTF-8. Delimiter: comma. **Header row required.**
- Header (exact, case-insensitive, order-independent):
  `first_name,last_name,email,login`
- Data rows follow the header.

Example:
```
first_name,last_name,email,login
Sam,Student,sam.student@example.com,sstudent
Pat,Pupil,pat.pupil@example.com,ppupil
```

## Validation rules (per row)

A row is **invalid** (skipped, reported) if any of:
- A required field (`first_name`, `last_name`, `email`, `login`) is missing
  or blank.
- `email` is not a syntactically valid email address.
- `login` fails the login policy (see below).
- `login` is duplicated **within the uploaded file** (first occurrence wins;
  later duplicates are reported).
- `email` is duplicated **within the uploaded file** (first occurrence wins;
  later duplicates reported).

Cross-system outcomes for **valid** rows (reported, not errors):
- Email already exists in DB → existing user enrolled (or already enrolled).
- A new `login` collides with an existing **different** user's username →
  this IS an error for that row (username UNIQUE); report and skip. (A login
  that belongs to the *same* user matched by email is fine.)

### Login policy (N3 — injection safety)
Logins will eventually feed `useradd`, so they are constrained now in the
same spirit as the existing `LINUX_GROUP_NAME_PATTERN` in the Python client.
Proposed: `^[a-z_][a-z0-9_-]{0,31}$` (lowercase start letter/underscore,
then lowercase alphanumerics / `_` / `-`, max 32). Builder's call; chosen to
match the group-name constraints already in `client/config/__init__.py`.

## Data model changes

New JPA entity + repository for the existing `enrollments` table (schema
already defines it in `init-db.sql`; no migration needed):

- `Enrollment` entity: `id UUID`, `courseId UUID`, `studentId UUID`,
  mirroring the table. Unique `(course_id, student_id)`.
- `EnrollmentRepository`: `existsByCourseIdAndStudentId`,
  `findByCourseId`, etc.

`users` creation uses existing `User` entity. New students:
`role=STUDENT`, `status=ACTIVE`, `passwordHash=BCrypt(randomPassword)`.

## Decisions settled during review

- **UI ↔ logic path:** the JSF upload bean calls `StudentImportService`
  **directly** (consistent with the existing `TeacherCourseBean → CourseService`
  pattern). A REST endpoint is provided **alongside** as a parallel surface for
  programmatic API clients; the browser upload does NOT route through `/api/**`
  (which is stateless Bearer-JWT only and would reject session traffic).
- **Credentials download delivery:** JSF streamed download from the
  `@SessionScope` bean (no token store); re-downloadable for the session as
  above. The REST surface returns the import result; the credentials-file
  download is a browser/session concern.
- **Transaction / failure isolation (builder's call, recorded here):**
  **per-row isolation** — each row's create/update + enrol runs so that a
  failure on one row (e.g. a DB-level UNIQUE race not caught by the in-memory
  pre-check) does NOT roll back already-imported good rows. This is the only
  behaviour consistent with "bad rows skipped, good rows still import" and
  idempotency (N4). The generated credentials file reflects exactly the rows
  that actually persisted.
- **Existing-user update semantics:** see Scope — update name/login,
  reactivate, enrol; login collision with a different user is a row error.

## Backend design (layered, matches existing style)

- **DTOs:**
  - `StudentImportResultResponse` — summary counts + per-row outcomes
    (created / enrolled-existing / already-enrolled / error), plus a token
    or in-memory handle for the credentials download.
  - A row-outcome record: `rowNumber`, `status`, `message`, and (for
    created rows) `login`.
- **Service:** `StudentImportService`
  - `importStudents(UUID courseId, UUID teacherId, InputStream csv)`:
    verifies the teacher owns the course (reuse `CourseService` ownership
    pattern), parses with Commons CSV, validates, performs creation +
    enrolment in a transaction, collects outcomes, and holds the generated
    plaintext credentials for the one-time download.
  - Password generation: a secure random generator (`SecureRandom`),
    reasonable length/charset; hashed with the existing `PasswordEncoder`
    bean before persisting.
- **Controller:** `TeacherStudentController`
  (`/api/teacher/courses/{courseId}/students/import`, `POST`,
  `multipart/form-data`) returning `StudentImportResultResponse`; plus a
  download endpoint for the credentials CSV.
- **Dependency:** add `org.apache.commons:commons-csv` to `server/pom.xml`.

### Credentials CSV delivery
The plaintext passwords must not be persisted. Design: the import response
carries the newly-created credentials in memory tied to the teacher's
session (JSF `@SessionScope` bean) so the "Download credentials" button can
stream them once, then they are cleared. (Builder's call on the exact
holder; the invariant is: plaintext never written to DB or disk by the
server beyond the streamed download.)

## UI design (JSF / PrimeFaces, matches existing fragments)

Replace the empty `teacher/fragments/course-students.xhtml` with:
- A PrimeFaces `p:fileUpload` (single CSV, `.csv`, size cap). **Setup note:**
  PrimeFaces upload needs an upload mode configured (native servlet multipart
  or the commons-fileupload `FileUploadFilter`); the current config has
  neither. The plan must add this (native multipart preferred) plus a
  server-side size/row cap, or the upload fails silently at runtime. This
  upload lands on the browser (session) security chain, not `/api/**`.
- On upload: show a **result panel** — summary counts and a table of
  per-row outcomes (row #, status chip, message).
- A **"Download credentials"** button, shown only when ≥1 student was
  created, streaming the credentials CSV.
- New `TeacherStudentBean` (`@SessionScope`) calling `StudentImportService`.
- i18n keys added to `i18n/messages.properties`.

## Testing

- **Unit tests** (JUnit 5, mirrors `MarkdownTest` style) for the parsing +
  validation core: good file, missing fields, bad email, bad login,
  in-file duplicate login/email, header missing, header case/order variance.
- **Service tests** for: new-user creation + enrolment, existing-email →
  enrol existing, already-enrolled → no-op, idempotent re-run.
- Target ≥70% coverage of the import/validation logic (PRD success metric).

## Constraints / alignment

- N2/N3: no plaintext passwords in DB; all input validated; logins
  constrained against shell injection.
- N4: idempotent re-import.
- N8 caveat: PRD says Java 17+, but this project already targets Java 25;
  F1 follows the project's existing target, not the PRD's (pre-existing
  deviation, out of scope to fix here).

## Open decisions left to the builder
- Exact random-password length/charset.
- Exact session-holder mechanism for the one-time credentials download.
- Login regex final form (proposed above).
- File-size / row-count upload caps.
