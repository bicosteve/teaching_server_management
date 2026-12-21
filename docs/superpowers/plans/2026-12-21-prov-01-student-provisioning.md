# PROV-01 Student Provisioning Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking. The user requires native/direct execution and self-review; do not dispatch subagents.

**Goal:** Keep web registration immediate while making approved Linux student provisioning independently queued, truthfully reported and recoverable.

**Architecture:** Retain `IMPORT_STUDENTS` for web registration/credentials and introduce OS-only `PROVISION_STUDENTS` with immutable identity targets and live eligibility filtering. Immediate web changes, credentials and OS enqueue share one database transaction; email runs after commit. Separate payload/view/result/service components keep provisioning decisions out of the generic operation dispatcher and prevent OS feedback from replaying CSV enrollment.

**Tech Stack:** Existing Java 25 / Spring Boot 4.1.2 / Spring Data JPA / PostgreSQL; Python client with pytest, httpx and mocked Linux command boundaries. No new dependencies, ORM replacement, schema migration or deployment.

**Spec:** `docs/superpowers/specs/2026-12-21-prov-01-student-provisioning-design.md` (user approved 2026-12-21).

## Global Constraints

- Implement PROV-01 before PROV-02 through PROV-05; TSM-06 stays paused.
- Work only in the isolated checkout, on `fix/prov-01-student-provisioning`, based on `origin/main` at `f6993c2` (includes merged PR #48).
- Direct execution and self-review only; no subagents or claim of independent review.
- Mock every Linux command boundary. Database integration tests must use disposable PostgreSQL, never the live development database.
- No deployment, live migration, privileged account commands, session termination, merges, push or new PR without the applicable separate approval.
- Keep current account creation policy (`-M`, `nologin`, no Linux password synchronization). Interactive login policy remains PROV-05.
- Poll-time eligibility is not a distributed lease. Document one operator and no concurrent roster/account/course-namespace administration during execution.
- Do not fix folder skips, general backend-status-aware UI reporting, sudo diagnostic classification, or interactive login policy in this branch.

## Review Focus

1. Malformed or absent original targets must fail closed; only a valid nonempty original target configuration can become an intentional empty eligible set (Tasks 2–3).
2. A target renamed, withdrawn or re-enrolled after polling must never transfer approval to a different username or admit an unrelated confirmation (Tasks 2 and 7).
3. A successful commit followed by email failure must not be reported as a rolled-back registration; rollback must send no credential email (Task 4).
4. Concurrent/repeated feedback must produce one terminal result and at most one credential-email scheduling event; recovery requests must not duplicate in-flight work (Tasks 2, 5 and 7).
5. A newer failed legacy attempt without credentials must not hide the prior credential batch, and OS-only work must never become a credential source (Task 5).

## Files and boundaries

- Modify `client/operations/handlers/students.py`: shared additive account provisioning and explicit outcomes; keep deletion behavior outside this task.
- Modify `client/operations/dispatcher.py`: register the new provisioning variant.
- Create `server/src/main/java/cz/fit/tsm/service/StudentProvisioningPayload.java`: versioned fixed identity targets and strict codec.
- Create `server/src/main/java/cz/fit/tsm/service/StudentProvisioningView.java`: original-target-only live eligibility snapshot and client block.
- Create `server/src/main/java/cz/fit/tsm/service/StudentProvisioningResult.java`: pure confirmation validation and versioned JSON OS result; never credentials.
- Create `server/src/main/java/cz/fit/tsm/service/StudentProvisioningService.java`: transactional enqueue, recovery requests and feedback finalization. Never import web rows or issue credentials.
- Modify `ServerOperationType.java`, `ServerOperationService.java`, `ServerOperationResponse.java`, `ServerOperationRepository.java` in their existing model/service/dto/repository packages: integrate OS-only lifecycle without course-state ownership.
- Modify `StudentRowImporter.java`, `StudentImportService.java`, `StudentEmailService.java`, `IssuedCredentialCodec.java` in the service package: atomic immediate import, after-commit delivery, legacy partial result and credential recovery.
- Create `server/src/main/java/cz/fit/tsm/dto/StudentProvisioningResponse.java`; modify the existing import response additively if needed to expose the queued operation ID without changing count meanings.
- Modify teacher controller/bean, the student fragment and `i18n/messages.properties`: ownership-checked recovery, registration explanation and operation labels.
- Add focused tests next to the existing corresponding tests and `StudentProvisioningIT.java`; create `docs/operations/student-provisioning.md` for rollout/recovery limitations.
- Constructor changes must update every direct test construction; do not retain production overloads solely to avoid updating tests.

## Verification harness

Keep orchestration outside the product: derive `/tmp/opencode/prov01-tests.py` from inspected `/tmp/opencode/tsm05-tests.py`, using distinct `prov01-it-net` / `prov01-it-db` names and `/tmp/opencode/prov01-<label>.log`. Preserve internal Docker networking, ephemeral PostgreSQL 18 storage, random secret injection without printing, JDK 25 `tsm-server` image, cached Maven volume and finally-cleanup limited to those disposable resources. Add safe selector support for `Class#method`; never use shell interpolation of arbitrary input. Do not touch live compose resources.

Commands below assume this external runner exists. Its `suite` mode runs default server tests without enabling ITs; named IT execution requires both `TSM_IT_DATASOURCE_*` and `TSM_IT_DISPOSABLE_DB=true`. A `red-*` label must require a real assertion failure, not a compilation/configuration failure. Python commands run from `client/`; server verification mounts `server/` in the disposable test container.

---

### Task 1: Reproduce and correct current student-handler false success

**Files:** Modify `client/operations/handlers/students.py`, `client/tests/test_students_handler.py`; create `client/tests/test_student_provisioning_flow.py`. Prepare the external test runner described above.

**Interfaces:** Preserve `StudentImportHandler.validate(params: dict[str, Any]) -> None` and `execute(params: dict[str, Any], *, sudo_password: str) -> dict`. The result additionally has `success: bool`; `provisioned_logins` contains only logins whose necessary commands returned success. `failed` retains per-login bounded diagnostics. `StudentDeleteHandler` is unchanged.

- [ ] **Step 1 — Write regressions:** `test_useradd_failure_reports_unsuccessful_zero_provisioned`, `test_usermod_failure_is_not_confirmed`, `test_partial_import_posts_false_with_successful_logins`, `test_lookup_infrastructure_error_never_creates_account`, and `test_timeout_retains_prior_confirmations`. Assert `result['success'] is False`, the exact successful-login list, and UI feedback `success=False` with an error summary. Use actual UI/dispatcher/handler and mock both command helpers plus a fail-closed `subprocess.run` guard.
- [ ] **Step 2 — Run RED:** `/tmp/opencode/tsm05-venv/bin/python -m pytest -q tests/test_students_handler.py tests/test_student_provisioning_flow.py`; require assertion failures demonstrating absent success or false successful completion, not missing imports.
- [ ] **Step 3 — Implement:** explicitly return `success = not failed`. `getent passwd` rc 0 means present, rc 2 means absent, other values fail closed before mutation. Catch per-target `ShellCommandError`, `subprocess.TimeoutExpired` and `OSError` to retain already-confirmed work; continue only when safe, never confirm the failed target. Re-raise `SudoAuthenticationError` unchanged. Bound each displayed error, include partial/zero-success summary, and retain `usermod -aG` and current `useradd` policy.
- [ ] **Step 4 — Run GREEN:** same focused command, then `/tmp/opencode/tsm05-venv/bin/python -m pytest -q`; require all passing. Update old import mocks that incorrectly model not-found as rc 1 to rc 2; do not change delete mocks/semantics.
- [ ] **Step 5 — Self-review and commit:** `fix: report student account provisioning failures truthfully (PROV-01)`. Save RED/GREEN evidence externally.

### Task 2: Implement the server's OS-only operation and confirmation contract

**Files:** Create the four `StudentProvisioning*` service files listed above; modify `ServerOperationType.java`, `ServerOperationRepository.java`, `ServerOperationService.java`, `ServerOperationResponse.java`, `i18n/messages.properties`. Create `StudentProvisioningPayloadTest.java`, `StudentProvisioningViewTest.java`, `StudentProvisioningFeedbackTest.java`, `StudentProvisioningServiceTest.java` under `server/src/test/java/cz/fit/tsm/service/`; update direct-construction fixtures and `i18n/OperationTypeLabelsTest.java` as needed.

**Interfaces:**
- `StudentProvisioningPayload.Target(UUID studentId, String login)`; `encode(UUID sourceRegistrationId, List<Target> targets) -> Map<String,Object>`; `decode(Map<String,Object> payload) -> List<Target>`. Keys: `version=1`, optional `source_registration_id`, `targets=[{student_id,login}]`. Strict UUID/login/type/version/nonempty/uniqueness checks; use existing login validation rules.
- `StudentProvisioningView.resolve(UUID courseId, Map<String,Object> payload) -> Snapshot`; nested `Snapshot` carries course name/year, requested and eligible target lists, excluded-login reason map, and optional blocked reason. `build(UUID courseId, Map<String,Object> payload) -> Map<String,Object>` produces `name`, `academic_year`, `students=[{login}]`, `no_work` and optional `blocked_reason`; invalid configuration yields a blocked block, never accidental no-work or whole-list failure.
- `StudentProvisioningResult.evaluate(Snapshot snapshot, boolean success, String summary, List<String> confirmations) -> Outcome`; `Outcome(boolean completed, String executionResult)`. Encode `kind=student_provisioning`, `version=1`, counts, confirmed/unconfirmed/excluded lists and bounded client summary in JSON with existing Jackson support. Lists are limited by original targets, not truncated.
- `StudentProvisioningService.enqueueRegistered(UUID courseId, UUID requesterId, UUID registrationId, Collection<String> successfulLogins) -> Optional<ServerOperation>` joins the caller's transaction; empty input means no enqueue. Missing/ambiguous identity for a supposedly successful row is an invariant failure that rolls back registration.
- `StudentProvisioningService.requestRecovery(UUID courseId, UUID teacherId) -> ServerOperation` snapshots currently ACTIVE STUDENT users with ACTIVE enrollment. Ownership/mutability checks, nonempty roster, and no PENDING/APPROVED same-course `PROVISION_STUDENTS` required.
- `StudentProvisioningService.applyFeedback(ServerOperation operation, boolean success, String summary, List<String> confirmations) -> void` joins generic feedback transaction; locks course then operation, refreshes previously loaded entities, revalidates APPROVED and records the terminal OS-only result. No user/course/enrollment writes or credential/email calls. Consistent course-before-operation lock order avoids recovery/feedback deadlocks.

- [x] **Step 1 — Write failing cases:** payload round-trip and rejection of malformed/empty/version/duplicate targets; no PII/credentials in payload; eligibility for inactive/non-student/withdrawn/renamed/cross-course targets; valid all-excluded snapshot vs malformed block; full, false, null/missing/unknown/duplicate/non-string/incomplete confirmations; archived/in-flight-archive failure; original target confirmed after becoming excluded is recorded, never reassigned. Test `success=true` cannot complete a nonempty unconfirmed eligible set.
- [x] **Step 2 — Run RED:** `python3 /tmp/opencode/prov01-tests.py red-server-contract StudentProvisioningPayloadTest,StudentProvisioningViewTest,StudentProvisioningFeedbackTest,StudentProvisioningServiceTest`. Add the minimal public type/signature skeletons needed to compile only after recording the first missing-queue reproduction in Task 4; meaningful RED is failing behavioral assertions.
- [x] **Step 3 — Implement contract and integration:** add enum `PROVISION_STUDENTS` and label `Provision student Linux accounts`. Integrate its live provisioning block in operation responses and its feedback branch before the generic mutation/failure paths. Exclude it from `ownsCourseStatus`; approval/rejection/deletion/feedback must never change course state. In-flight recovery check is across the whole course, not requester-only. Serialize recovery requests with existing `CourseRepository.lockById`; refresh and recheck ownership/mutability after acquiring the lock. `applyFeedback` uses existing `lockStatusById` plus refresh to validate current status, not a cached status. Unknown/duplicate/malformed confirmations produce FAILED with a generic validation reason; never copy untrusted unknown logins into the reconciliation lists.
- [x] **Step 4 — Run GREEN:** focused command with label `green-server-contract`; add approve/reject/delete/feedback isolation assertions (`never()` user/enrollment/course save, importer/token/mail calls). Recovery must not mutate an already-approved payload, and a malformed operation must not prevent listing other operations.
- [x] **Step 5 — Self-review and commit:** `feat: add independent student Linux provisioning operations (PROV-01)`. Keep the original payload immutable; structured execution result is separate.

### Task 3: Route the new operation through the real client

**Files:** Modify `client/operations/handlers/students.py`, `client/operations/dispatcher.py`, `client/tests/test_dispatcher.py`, `client/tests/test_student_provisioning_flow.py`.

**Interfaces:** Add `StudentProvisioningHandler` using the shared provisioning logic from Task 1; its result identifies `PROVISION_STUDENTS`. Register it under that exact dispatcher key. New variant accepts explicitly empty `students` only when `no_work is True` and no `blocked_reason` exists. Legacy `StudentImportHandler` keeps nonempty-list validation.

- [ ] **Step 1 — Write regressions:** real dispatcher routes new operation; success/partial/zero results have correct operation label; valid no-work calls neither `getent` nor `sudo`; missing `students`, duplicate logins, truthy-string `no_work`, blocked course and malformed entries fail closed. Retry after useradd success/usermod failure reuses the account and never deletes it or changes unrelated groups/password/shell.
- [ ] **Step 2 — Run RED:** `/tmp/opencode/tsm05-venv/bin/python -m pytest -q tests/test_dispatcher.py tests/test_student_provisioning_flow.py`; confirm unsupported-operation/validation assertions fail as expected.
- [ ] **Step 3 — Implement:** reuse shared command path; validate again before execution; blocked block is an explicit failed result without privileged commands, not a successful skip. Handle duplicate/malformed requests before mutation. Keep sudo authentication local-only.
- [ ] **Step 4 — Run GREEN:** full client suite; retain tests for timeout and getent failure with prior confirmations and add authentication failure after earlier success (no false feedback; documented manual inspection required).
- [ ] **Step 5 — Self-review and commit:** `feat: execute separate student provisioning work in client (PROV-01)`.

### Task 4: Make immediate registration atomic and enqueue OS work

**Files:** Modify `StudentRowImporter.java`, `StudentImportService.java`, `StudentEmailService.java`, `StudentImportResultResponse.java` and their existing unit tests; create `StudentProvisioningIT.java`. Update direct-construction test fixtures and controller/bean documentation referring to registration semantics.

**Interfaces:**
- Add `StudentRowImporter.importRowInRegistration(UUID courseId, ParsedStudentRow row) -> ImportRowResult` with `MANDATORY` propagation, delegating to the same private row logic as the retained `REQUIRES_NEW importRow`. Immediate import calls only the MANDATORY entry point and does not swallow unexpected runtime/persistence failure; legacy path keeps its row isolation.
- Add `StudentEmailService.sendCredentialEmailsAfterCommit(UUID operationId, List<IssuedCredential> credentials) -> void`: requires transaction synchronization, copies credentials, registers delivery after commit, and delegates delivery to `sendCredentialEmails` through `TransactionTemplate` with `PROPAGATION_REQUIRES_NEW`. Inject `PlatformTransactionManager`; do not rely on a self-invoked transactional annotation. Catch/report delivery exceptions without leaking credentials or converting a committed registration into a failure. Mock mail transport. No synchronous fallback that can send rolled-back credentials.
- Extend `StudentImportResultResponse` additively with nullable `UUID provisioningOperationId`, retain the existing seven-argument construction through a convenience constructor, preserve `.from`/`.withDiff`, and add `.withProvisioningOperationId(UUID)`. Never repurpose `pending`.

- [ ] **Step 1 — Write missing-queue RED first, before Task 2 product code:** extend `StudentImportServiceEnrollNowTest` to inspect all saved operations by `getType().name()` and assert one COMPLETED `IMPORT_STUDENTS` plus one PENDING `PROVISION_STUDENTS`; successful rows only; credential record unchanged. Do not reference a nonexistent enum/method for this initial assertion. Save the failure from `python3 /tmp/opencode/prov01-tests.py red-missing-queue StudentImportServiceEnrollNowTest` before implementing the contract in Task 2.
- [ ] **Step 2 — Add registration regressions:** successful/conflicted CSV rows queue only successful identities; header-only/all-error input queues none; another pending OS attempt does not block web registration; response counts remain web counts and carries queue ID. Replace the old test expecting swallowed unexpected row failure with an assertion that it propagates. Preserve existing roster withdrawal/restore/cross-course rules and legacy REQUIRES_NEW tests.
- [ ] **Step 3 — Add disposable IT RED:** real proxied service creates web users/enrollments/tokens plus linked queue in one transaction. Force a late registration/queue/audit failure after a row was processed and assert no user/token/enrollment/registration/queue from that attempt remains. Verify credentials and queue commit before the mocked email callback, no mail on rollback, and mail exception does not fail a committed registration. Use distinct fixture identities and both environment guards from existing ITs.
- [ ] **Step 4 — Implement:** validate ownership, acquire course lock and refresh before mutability check/registration; call shared registration loop with MANDATORY row entry point and runtime failure propagation. Save web-completed credentials, enqueue via Task 2 interface and attach queue ID; all in caller transaction. Schedule after-commit email. Do not call legacy feedback importer to execute the new operation.
- [ ] **Step 5 — Run GREEN and commit:** `python3 /tmp/opencode/prov01-tests.py green-registration StudentImportServiceEnrollNowTest,StudentRowImporterTest,StudentImportApprovalTest,StudentProvisioningIT,TeacherStudentControllerTest,TeacherStudentImportFlowTest`; require passing including rollback/email tests. Commit `fix: atomically register students and queue Linux provisioning (PROV-01)`.

### Task 5: Preserve legacy feedback and recover partial-import credentials

**Files:** Modify `ServerOperationService.java`, `StudentImportService.java`, `IssuedCredentialCodec.java`; create `StudentImportExecutionResultCodec.java` in the service package; update `ServerOperationFeedbackTest.java`, `StudentImportApprovalTest.java`, `AuditLoggingTest.java`, `TeacherStudentEmailLogTest.java`; create `StudentImportExecutionResultCodecTest.java`.

**Interfaces:** `StudentImportExecutionResultCodec.encode(ImportExecutionResult result) -> String` emits a versioned JSON envelope with `kind=student_import`, row summary and issued credentials for FAILED legacy imports with row errors. `credentials(String result) -> List<IssuedCredential>` reads that envelope or the existing line format; invalid envelopes fail closed without logging reset URLs. Keep existing completed credential encoding compatible. Add `StudentImportService.latestCredentialImportOperationId(UUID courseId, UUID teacherId) -> Optional<UUID>` and use the same ownership-checked, credential-bearing selection in download and email-log readers.

- [ ] **Step 1 — Write legacy RED:** full requested confirmation triggers importer once; explicit false or partial/empty/null/extra/duplicate confirmations marks FAILED, never runs partial CSV reconciliation, preserves supplied successes in non-secret recovery text and does not fail the course. Full OS success followed by any web-row error is FAILED, not completed. Save behavioral RED with `red-legacy-feedback` runner label.
- [ ] **Step 2 — Write credential/replay RED:** failed legacy operation with one issued link round-trips through owner download/email batch selection; newer failed/no-credential or OS-only operation does not mask previous batch; wrong owner denied; old successful line-format result still readable. A late roster-diff exception after a successful legacy row must retain its issued link in the failed result. Repeated/concurrent feedback schedules no second email and cannot overwrite terminal status. Update tests that presently encode incomplete-confirmation completion; do not weaken unrelated team feedback tests.
- [ ] **Step 3 — Implement:** lock legacy operation status before validating APPROVED and before importing. Require exact valid-row login set (nonempty valid configuration), explicit success and no foreign/duplicate confirmations; do not acquire the outer course lock across legacy `REQUIRES_NEW` enrollment inserts (would risk waiting on its own FK locks). On fully confirmed legacy execution, inspect row outcomes; store compatible credentials when clean or versioned failed envelope when row errors occur. Inside `executeApprovedInternal`, collect per-row results first; if later legacy roster reconciliation throws, preserve those results/credentials and return an explicit error outcome instead of losing already committed row credentials. Immediate registration still propagates such errors and rolls back. Schedule issued emails after feedback commit; no automatic re-import. Retain terminal audit rules and do not mark linked course failed for student provisioning failure.
- [ ] **Step 4 — Run GREEN:** `python3 /tmp/opencode/prov01-tests.py green-legacy-feedback ServerOperationFeedbackTest,StudentImportApprovalTest,StudentImportExecutionResultCodecTest,AuditLoggingTest,TeacherStudentEmailLogTest,StudentProvisioningIT`; test mixed legacy and new operation history and fresh-transaction email behavior.
- [ ] **Step 5 — Self-review and commit:** `fix: fail incomplete legacy student imports without losing credentials (PROV-01)`.

### Task 6: Expose provisioning-only recovery and accurate messages

**Files:** Create `dto/StudentProvisioningResponse.java`; modify `controller/teacher/TeacherStudentController.java`, `faces/teacher/TeacherStudentBean.java`, `resources/META-INF/resources/teacher/fragments/course-students.xhtml`, `resources/i18n/messages.properties`; extend corresponding controller/bean/import-flow/form/i18n tests.

**Interfaces:** `StudentProvisioningResponse(UUID operationId, ServerOperationStatus status, int targetCount)` contains no credentials. Add `POST /api/teacher/courses/{courseId}/students/provision` delegating to `requestRecovery`. Add `TeacherStudentBean.requestProvisioning() -> void`, protected with `@PreAuthorize("hasRole('TEACHER')")`, using current course/user and reporting service validation errors without mutating registration/credentials.

- [ ] **Step 1 — Write RED:** controller returns operation ID/PENDING/target count; STUDENT, TA and unauthenticated mutation forbidden; wrong teacher gets 404; no selected course produces localized error. Bean action calls recovery only, not `enrollNow`, token service or credential email. Fragment has a teacher-only button using ambient form, no new nested form. Registration success copy distinguishes queue ID present from no eligible rows, and REST response exposes the additive queue field.
- [ ] **Step 2 — Run RED:** named controller/bean/fragment tests via runner with `red-recovery-ui` label; verify behavioral failures before implementation.
- [ ] **Step 3 — Implement:** exact button label `Request Linux provisioning`; queue confirmation `Linux provisioning requested; awaiting administrator approval.` Registration copy explicitly says web registration completed independently of Linux approval/execution. Add empty-roster/in-flight recovery errors through existing service error handling and keep archived guards. Update stale touched comments, not broad TSM-06 content.
- [ ] **Step 4 — Run GREEN:** focused controller, bean, import-flow, credential/email-log, form and operation-label tests plus `StudentProvisioningServiceTest`; verify no role expansion and no changes to current security configuration.
- [ ] **Step 5 — Self-review and commit:** `feat: add provisioning-only recovery for registered students (PROV-01)`.

### Task 7: Exercise cross-layer recovery, concurrency and rollout limitations

**Files:** Extend `StudentProvisioningIT.java`, `client/tests/test_student_provisioning_flow.py`; create `docs/operations/student-provisioning.md`; maintain this plan's evidence/checklist. No live resources.

**Interfaces:** Consume all prior interfaces. No new product API unless an uncovered failing regression demonstrates a defect within the approved design.

- [ ] **Step 1 — Add lifecycle ITs:** register -> approve -> successful or partial/zero feedback -> fresh recovery -> approve -> completion. Assert original web users/enrollments/password hashes/token rows/credential batch and course status remain unchanged by OS work. Test historical completed web-only registrations recover without re-uploading CSV. Test all-ineligible no-work and post-poll rename/withdrawal plus forged confirmations.
- [ ] **Step 2 — Add deterministic concurrency ITs:** use bounded futures/latches and distinct transactions (no timing-only sleep assertion) to prove two recovery requests yield exactly one in-flight operation; concurrent feedback yields one terminal result; repeated legacy full feedback cannot issue two credential batches. Immediate registration remains allowed with older OS work pending and preserves approved target payloads.
- [ ] **Step 3 — Run cross-layer checks:** use real client dispatcher/handler/UI and mock HTTP/subprocess to assert request bodies and actual displayed local success/failure for both operation variants. Keep PROV-03's general backend-status-response limitation explicitly unfixed; do not claim these tests prove real Linux interoperability.
- [ ] **Step 4 — Document:** web vs OS state; per-target/JSON result interpretation; reviewed recovery; partial useradd/usermod and lost-feedback handling; legacy pending cancellation/replacement; single-operator/post-poll races; no account/session/shell/password rollback; no real Linux verification; coordinated server/client rollout and new-enum downgrade caveat. State old clients cannot execute new operations. Force-add only intended documentation paths because `docs/` is ignored; do not broaden `.gitignore`.
- [ ] **Step 5 — Final verification:** full client `pytest -q`; `python3 /tmp/opencode/prov01-tests.py suite`; run all existing guarded `*IT.java` classes plus new IT in disposable mode; run new IT without safety variables and confirm skipped; `git diff --check`. Record actual counts and limitations externally in `/tmp/opencode/prov01-completion.md`.
- [ ] **Step 6 — Mutation checks and self-review:** temporarily remove explicit student success, omit enqueue, bypass complete-confirmation gate and revert MANDATORY atomic behavior one at a time; relevant regressions must fail, then restore and rerun. Review diff for secrets/PII, no privileged invocations, transaction/proxy correctness, locking order, unrelated changes and unsupported performance/reversibility claims. Label review self-review, not independent review.
- [ ] **Step 7 — Commit and handoff:** `test: verify student provisioning isolation and recovery (PROV-01)`. Confirm clean tracked tree and list outstanding limitations. Ask before push/new PR. No merge, deployment or next provisioning item automatically.

## Execution order and progress

- [x] Research root causes and record baseline evidence in the approved design.
- [x] User approved the full design and requested proceeding.
- [x] Write and self-review this plan against every design section and the five review focus cases.
- [ ] User reviews this plan before implementation (native/direct and self-review method already selected).
- [ ] Prepare external runner, then record Task 1 false-success RED and Task 4 missing-queue RED **before any product implementation**.
- [ ] Execute Tasks 1–7, updating checkboxes and recording test evidence per task.
- [ ] Ask separately before push/PR.

## Plan self-review

Coverage: design sections 1/2/3/4/5/6 map to Tasks 4/2/1+3/2+5/2+6/5 respectively; acceptance and rollout map to Task 7. Shared signature/type names above are authoritative; do not invent alternate copies downstream. Preserve old successful credential formats and default test safety gates. The explicit Task 4 RED runs before Task 2 implementation to demonstrate the existing missing queue with behavioral evidence, not a nonexistent enum compilation error.

Recovery duplicate protection covers concurrent recovery/registration requests that cooperate on the course lock; it is not a claim that all existing course/archive services participate in that locking convention. Recheck current mutable state and document external races. Expected CSV errors can coexist with committed successful rows; unexpected DB failures must roll back the immediate transaction. SMTP is best-effort, not exactly-once durable delivery.
