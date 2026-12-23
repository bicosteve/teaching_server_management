# PROV-01: immediate web registration, separate Linux provisioning

Status: approved by the user on 2026-12-21; implementation plan written and self-reviewed, awaiting plan review. No product implementation yet.

## Intent and agreed direction

Teachers must be able to register students in the web application immediately. Linux account provisioning must separately require administrator approval and real client execution. A failed or partially executed Linux operation must not be presented as completed registration/provisioning, remove web access, or lose issued credentials.

The user approved the separation in principle and subsequently approved this complete design. The detailed choices below originated as engineering recommendations and are now the implementation baseline.

## Constraints

- Implement PROV-01 before PROV-02 through PROV-05; TSM-06 stays paused.
- Work only in the isolated checkout, on `fix/prov-01-student-provisioning`, based on `origin/main` at `f6993c2` (includes merged PR #48).
- Direct execution and self-review only; no subagents or claim of independent review.
- Mock every Linux command boundary. Database integration tests must use disposable PostgreSQL, never the live development database.
- No deployment, live migration, privileged account commands, session termination, merges, push or new PR without the applicable separate approval.
- Keep current account creation policy (`-M`, `nologin`, no Linux password synchronization). Interactive login policy remains PROV-05.

## Evidence and root causes

Inspected student import service/row importer, teacher web/REST entry points, operation serialization/feedback, client dispatcher/handler/UI, schema and existing tests.

1. Both teacher registration entry points call `StudentImportService.enrollNow`. It creates an already-completed `IMPORT_STUDENTS` record; no OS work enters the approval queue.
2. `StudentImportHandler` collects command failures but omits `success`. The UI defaults the missing flag to true, allowing failed `useradd` to report successful completion.
3. Legacy successful feedback imports only confirmed logins, but still marks the operation completed even when the requested set was not confirmed. False feedback does not import any rows. Simply adding a false flag is not a complete recovery contract.
4. `StudentRowImporter.importRow` uses `REQUIRES_NEW`; `enrollNow` cannot actually atomically commit student changes, credential storage and queue creation by wrapping that method in an outer transaction.
5. Credential downloads/email logs depend on completed `IMPORT_STUDENTS` records. Reusing that record for OS status would mix independent lifecycles and risk credential loss.
6. `server_operations.type` is unconstrained text and Hibernate DDL is disabled. An additional Java operation enum value needs coordinated software rollout, not a database schema migration.

The [official Spring transaction propagation reference](https://docs.spring.io/spring-framework/reference/data-access/transaction/declarative/tx-propagation.html), consulted during this investigation, confirms that REQUIRES_NEW uses independent physical transactions whereas REQUIRED joins the outer transaction. The repository targets Java 25 and Spring Boot 4.1.2; use its existing build and persistence conventions, not a framework replacement.

Baseline on the new branch: 161 client tests passed; 34 focused server tests passed, including the tests that currently expect immediate web-only completion. Earlier mocked reproductions established zero/partial OS false-success behavior. No real OS provisioning was performed.

## Recommended design

### 1. Web registration remains immediate and becomes transactionally coherent

Keep completed `IMPORT_STUDENTS` as the web-registration/credential record. Its completion means web registration only, never Linux readiness. Preserve existing CSV identity rules, expected per-row validation errors, roster reconciliation and set-password credentials.

For this immediate path, row changes join the registration transaction rather than committing independently. Expected conflicts still yield row-level errors before modifying that row. Unexpected persistence/runtime failures propagate and roll back the entire registration transaction, including credentials and queued OS work; do not catch a persistence failure and continue a rollback-only transaction. Retain the independently transactional row-import entry point for legacy queued imports.

Serialize immediate registrations and recovery requests for the same course with the existing course-row lock, acquired after ownership validation and before roster changes. Unique constraints remain the final cross-course identity guard; unexpected conflicts roll back the whole immediate registration.

The same transaction saves successful web changes, the completed web-registration record with credentials, and a separate PENDING Linux operation for successfully registered rows. Rows with ERROR outcomes are excluded from Linux work. No successful rows means no Linux operation. Credential email is best-effort after commit, keyed to the web-registration record, and never triggered again by OS feedback/retry. Credential download remains available even if email or OS provisioning fails.

This deliberately changes handling of unexpected database failures from partial independent commits to atomic rollback on the immediate path. It does not promise distributed transactions with SMTP or the Linux host.

### 2. Add `PROVISION_STUDENTS` as a distinct OS-only operation

Add a dedicated operation type, translated label and client dispatch entry. Store a source registration ID when created by registration (absent for a standalone recovery request), a payload version, and a minimal fixed list of target student IDs plus their expected logins; no password/reset URL, email or admission number in this payload. Preserve the existing completed registration record and credential readers.

Administrator approval/rejection affects only this operation. Neither its approval, rejection, deletion nor success/failure may change course status, users, enrollments, credentials or email delivery. Queue visibility must clearly distinguish completed web registration from Linux work awaiting approval/execution.

A registration may enqueue another additive operation while an earlier registration's OS work is pending. Do not block web registration waiting for Linux. Do not merge new targets into an already-approved operation.

At poll/serialization time resolve only its original targets that still match the expected login, have an ACTIVE student account and ACTIVE enrollment in the linked course, and whose course is mutable. Never substitute a new username or add unrelated current students to an approved operation. Ineligible targets are explicitly excluded. An all-ineligible target set is an explicit no-work result, not missing-prerequisite success.

The filtered provisioning block is a poll-time snapshot, not a lease: roster/namespace changes after polling cannot be made atomic with external Linux commands. Require one provisioning operator and no simultaneous roster/account/course-namespace administration while executing selected work; document this limitation. No new distributed locking protocol is in scope.

### 3. Truthful client execution

Reuse the student OS provisioning logic, without duplicating account-management code. Both student operation variants return an explicit boolean success and the list of confirmed successful logins. A target is confirmed only after the required account creation (if missing) and course-group addition succeed. Preserve unrelated supplementary groups.

- All eligible targets succeed: true, with their confirmed logins.
- Any per-student command fails: false, with successful logins plus bounded failure details and an explicit partial/zero-success summary.
- Course group missing, lookup infrastructure failure or timeout: failure, never success.
- New OS-only operation with explicitly empty eligible targets: successful no-op without privileged commands; legacy malformed/empty payload validation remains fail-closed.
- Recognized sudo authentication failure retains current local-only handling; PROV-04's broader classification remains separate.

Differentiate `getent` not-found from unexpected failure before deciding whether to create an account. Do not change shells, unlock accounts, set Linux passwords, delete partially created accounts, or remove unrelated groups.

### 4. OS feedback contract and partial failures

`PROVISION_STUDENTS` feedback never calls the web importer. Store a versioned JSON result in this operation's `execution_result`: the bounded client summary, counts, and confirmed/unconfirmed/excluded original logins. These lists are bounded by the fixed original target set, not silently truncated. No credentials or other personal data belong in this result. The existing operation-detail view can render it without needing a new result table. Validate confirmations against the operation's original target set; unknown/duplicate/malformed confirmations fail the operation with a validation explanation rather than being treated as proof of completion. Lock the operation row before finalizing feedback to prevent concurrent feedback from producing contradictory terminal results.

The server marks COMPLETED only when success is true and every currently eligible target is confirmed. Revalidate eligibility under the course-row lock before comparing feedback; confirmations for originally requested targets that became ineligible are recorded as such, not silently reassigned. Missing confirmations for eligible targets, explicit false, an invalid target configuration, an archived course or an in-flight archive/unarchive produce FAILED, regardless of an older client's success default. Ineligible original targets are distinguishable from failed eligible targets. Never call a partial result fully provisioned. A no-op requires a valid original target configuration and no eligible targets.

OS successes are retained on the host. There is no automatic rollback or compensation: deleting an account created before a later failure could destroy legitimate state. Web registration remains committed and independent. Existing-account detection and additive group updates permit a reviewed retry to finish incomplete work.

Lost feedback or a client crash may leave changed OS state and an APPROVED operation. Stop automatic execution, inspect the host, then re-run that same additive operation with one operator; do not assume failure means no changes occurred. A sudo failure after earlier successful work has the same inspection/retry requirement.

### 5. Explicit provisioning-only recovery

Provide a teacher action and ownership-checked REST endpoint to request Linux provisioning for the course's currently ACTIVE student roster, without uploading CSV, modifying enrollment, or issuing credentials. This repairs historical web-only registrations and retries partial OS failures.

A recovery request creates a fresh PENDING `PROVISION_STUDENTS` operation with a fixed target snapshot. Require approval again. Reject duplicate recovery requests while a same-course student-provisioning operation is PENDING or APPROVED, using a course-row lock for recovery request serialization. A terminal failed/rejected/completed attempt does not block a new request. This guard does not block immediate web registration or mutate an approved payload. Do not enqueue an empty recovery request.

Failed attempts remain visible as history. Recheck the live eligibility of fixed targets when polling the new request. Retry the current active roster, not a stale CSV snapshot; already-created accounts are retained and completed idempotently. New web registration is not a prerequisite for recovery.

### 6. Legacy queued `IMPORT_STUDENTS` compatibility

Do not reinterpret existing/import-audit rows as the new operation type and do not migrate historical completion into a claim of Linux readiness.

Preserve full-success execution of existing approved legacy imports, but require complete requested-login confirmation before recording completion. With partial/zero command failure or incomplete confirmation, mark the legacy operation FAILED with an explicit recovery-required explanation; retain any existing host changes and do not execute a partial CSV-based web reconciliation. This consciously leaves any successfully created legacy OS accounts without automatic web registration until recovery; it is not presented as synchronized state.

Recovery for those legacy failures is: inspect partial OS changes, register the intended current roster through the immediate web path, then approve/run the resulting OS-only operation (or use the provisioning-only recovery request if web registration already exists). The existing-account path must not delete/reset those accounts. Full-success legacy imports that encounter web-row errors must not be reported as fully completed. Store the resulting FAILED legacy operation's outcome and successfully issued credentials in a versioned result envelope; extend credential reading to recognize that envelope as well as the existing successful-import credential format. Select the latest credential-bearing registration attempt, not an OS-only operation; a failed legacy attempt without issued credentials must not hide the preceding credential batch. Send newly issued legacy credentials once after feedback commits, and retain existing ownership checks on downloads. Never copy this credential-bearing envelope into an OS-only retry.

Do not auto-run or auto-convert historical pending/approved legacy work. Operators must not run a legacy import against a roster that has since been immediately re-registered; document cancellation and replacement with OS-only recovery in that case.

## User-visible changes

- Registration confirmation states that web registration completed and Linux provisioning separately awaits approval, or that no eligible rows were queued.
- Admin/client operation labels distinguish web import history from Linux student provisioning.
- A teacher can request provisioning-only recovery from the course's student page; permissions and archived/in-flight-archive guards match existing teacher actions.
- OS result text distinguishes fully successful, partially successful, failed, and explicitly no-longer-eligible/no-work execution.
- Keep the existing created/updated/errors meanings; do not repurpose the import result's `pending` count to mean Linux readiness.

## Scope and alternatives

Preferred: separate operation type and an unchanged credential audit identity. Rejected: waiting for Linux before web registration (user chose immediate web registration); reusing the credential-bearing operation for both outcomes (couples independent states); merely setting success=false (loses recovery semantics); installing an outbox/distributed execution lease (unnecessary expansion here).

Out of scope: folder skip semantics (PROV-02), general UI interpretation of the returned backend status (PROV-03), unrecognized sudo diagnostics (PROV-04), interactive student login policy/private-group assumptions (PROV-05), team fixes, broad UI redesign, email delivery guarantees, automated account deletion/rollback, session termination and production deployment.

## Verification and acceptance criteria

1. Reproduce current missing-queue and zero/partial false-success defects with failing automated tests before product changes.
2. Registration creates web accounts/enrollments/credentials immediately and queues only successful rows; OS work is PENDING and credentials remain available regardless of its status.
3. Disposable PostgreSQL integration tests prove unexpected registration failure rolls back web data, credentials and OS queue together; legacy row-isolation behavior remains separately tested. Verify after-commit email timing with no real SMTP delivery.
4. Approval/rejection/success/partial/zero-failure for OS-only work never changes web state, credential issuance/email or course status. Null/empty/unknown/incomplete confirmations cannot falsely complete real work.
5. Mocked client dispatcher -> handler -> UI -> feedback tests cover all-success, failed useradd, failed usermod, partial success, missing course group, getent infrastructure failure, timeout, sudo authentication, retry and explicit no-work. No privileged tools execute.
6. Test target filtering: withdrawn/inactive/renamed students, archived courses, cross-course targets and original-target scope; document post-poll races rather than claiming leases.
7. Recovery tests cover historical registrations, authorization, empty roster, in-flight duplicate requests, concurrent recovery requests and idempotent retries. Credentials/tokens/email must be unchanged by recovery.
8. Test legacy complete/partial/incomplete feedback and recoverable credentials on row failure. Avoid stale full-CSV replay in recovery.
9. Run full client/server suites and disposable PostgreSQL ITs, plus self-review and appropriate mutation probes. Keep PROV-03's still-unfixed backend-status UI limitation explicit.

## Rollout and rollback

No schema change is expected. Updated server and client must be rolled out together before executing the new type; old clients reject unsupported `PROVISION_STUDENTS`, so operators must not approve/run new work with an old client. Back up and verify restore procedures separately before any authorized rollout.

Reverting code does not undo web registrations, emails, OS changes or queued new-type rows. Before a rollback, stop polling and inspect outstanding new-type operations; retain them and use a compatible server/client to resolve them rather than deleting data or claiming a clean application downgrade. No deployment/rollback commands are authorized by this design.

## Self-review checklist and remaining gate

- [x] Root causes traced across web registration, client execution, feedback and credentials.
- [x] Baseline client and focused server tests rerun on isolated PROV-01 branch.
- [x] Distinguish user-approved direction from recommended detailed choices.
- [x] Define atomic web persistence, post-commit email and separate OS status.
- [x] Define zero/partial failures, explicit no-work, recovery and legacy limitations.
- [x] Record compatibility, non-goals, external races and non-reversible effects.
- [x] Builder-style self-review without subagents; this is not independent review.
- [x] User approves this complete design (2026-12-21: “Yes, approve. Proceed”).
- [x] Write incremental implementation plan after design approval: `docs/superpowers/plans/2026-12-21-prov-01-student-provisioning.md`.
- [ ] Reproduce with failing regression tests, implement, verify and self-review.
- [ ] Ask separately before push/new PR; no merge/deployment approval implied.
