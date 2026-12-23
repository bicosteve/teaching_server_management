# PROV-03: Client UI Interpretation of Backend Status Responses — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [x]`) syntax for tracking.

**Goal:** Make the terminal UI consume and truthfully display backend operation statuses and detailed, sanitized failure reasons, and keep run results visible instead of masking server-side failures as success.

**Architecture:** Add a pure `ui.run_results` module for safe result formatting and summary calculation; extend `UiState` and Rich rendering with a scrollable run-results view; then update `App.run_checked`/`browse` to use the returned `ServerOperationResponse` and display per-operation results. No server changes.

**Tech Stack:** Python 3.12 client, pytest, Rich, httpx, existing mocked handlers and dispatcher.

**Spec:** `docs/superpowers/specs/2026-12-23-prov-03-backend-status-ui-design.md`

## Global Constraints

- Branch: `fix/prov-03-client-status-reporting` from merged `origin/main`.
- Do not change server production code; `report_execution_feedback` request payload fields remain unchanged.
- Never display raw successful `executionResult` or credential fields/tokens/URLs from structured results.
- Bound displayed details to 1000 characters, strip terminal control characters, and render server text literally.
- Preserve existing all-completed status wording: `Ran N operation(s) successfully.`
- Mock all Linux commands and HTTP boundaries in tests; no production deployment, migration, or push/PR without approval.
- Use native/direct execution and self-review, not subagents.
- `docs/...` is git-ignored; force-add docs when committing if committing docs.

## Review Focus

- A feedback response returns `FAILED` after a locally successful handler (e.g. archived course/team conflict) — must be shown as failed with the server reason, not success.
- A failed `student_import` envelope contains `credentials` entries with set-password URLs — must never appear in UI state or rendered text.
- A feedback transport/API error leaves the operation `APPROVED` server-side — must remain checked and be labeled `UNCONFIRMED`, not success.
- Malformed/unknown structured `executionResult` or control characters — must not leak raw payload or disturb the terminal.
- A scan-result upload returns no status — must be labeled `UPLOADED`/reported, never `COMPLETED`/successful.

---

### Task 1: Pure Run-Result Model and Safe Backend Formatting

**Files:**
- Create: `client/ui/run_results.py`
- Test: `client/tests/test_run_results.py`

**Interfaces:**
- Produces:
  - `DETAIL_LIMIT = 1000`
  - `RunResult(operation_id: str, operation_type: str, target: str, status: str, detail: str, outcome: str)` (`outcome` in `success|failure|uncertain|reported`)
  - `safe_text(value: Any, limit: int = DETAIL_LIMIT) -> str`
  - `local_result_detail(result: dict[str, Any]) -> str`
  - `format_execution_result(status: str, execution_result: Any, fallback: str) -> str`
  - `feedback_result(operation, *, status, execution_result, local_detail, local_failed, feedback_error=None) -> RunResult`
  - `scan_result(operation, *, error: str | None = None) -> RunResult`
  - `result_counts(results) -> dict[str, int]` and `summarize_results(results) -> str`

- [x] **Step 1: Write failing tests in `client/tests/test_run_results.py`:**
  - Completed result uses local summary; raw secret credential URL/line in `execution_result` is absent.
  - Server `FAILED` with plain `operation.skipped.courseArchived` maps to readable reason.
  - `operation.skipped.memberAlreadyTeamed` maps to readable reason.
  - `student_provisioning` failure decodes summary, mapped reason (e.g. `incomplete_confirmations`), and counts.
  - `student_import` failure shows reason, row counts, and recovery, and omits `credentials` values/URLs.
  - Unknown JSON failure and malformed JSON never echo payload secrets; fallback/generic used.
  - `safe_text` strips ESC/control chars, normalizes CRLF, bounds length to limit with `...`.
  - `feedback_result` missing status -> `UNKNOWN`/uncertain; feedback error -> `UNCONFIRMED` (uncertain if local ok, failure if local failed).
  - `scan_result(error=None)` -> `UPLOADED`/reported; with error -> `UNCONFIRMED`/failure.
  - `summarize_results` preserves all-completed wording and reports mixed/scan-only counts truthfully.
  - `local_result_detail` extracts message or failed item errors for team-style results.

- [x] **Step 2: Run RED:** `/tmp/opencode/tsm05-venv/bin/python -m pytest tests/test_run_results.py -q` from `client/`; confirm failures are from missing module/behavior, not test setup.

- [x] **Step 3: Implement `client/ui/run_results.py`:**
  - Sanitize via regex removing `[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]`, normalize CRLF/CR, trim, truncate with `...` to limit.
  - For `COMPLETED`, return sanitized fallback (never raw executionResult).
  - For `FAILED`/`REJECTED`: allowlist structured kinds `student_provisioning` and `student_import`; read only documented safe fields; never serialize/read `credentials`; map known plain keys; unknown structured/malformed JSON uses fallback or generic.
  - Never dump raw payload for non-terminal/unknown statuses.
  - `feedback_result`: feedback_error -> `UNCONFIRMED`; missing/non-string/blank status -> `UNKNOWN`; normalize status uppercase; outcome success only when status `COMPLETED` and not `local_failed`; `FAILED`/`REJECTED` or local failure -> failure; other statuses -> uncertain; append explicit note when local failure conflicts with COMPLETED.
  - `scan_result`: success pseudo `UPLOADED` outcome `reported`, detail states no server status returned; failure `UNCONFIRMED` outcome `failure`.
  - Summary: counts by outcome; all success (nonempty) returns `Ran N operation(s) successfully.`; otherwise `Run finished - ...` with completed/failed/uploaded/unconfirmed counts, prefixed `Error: ` if failure or uncertain count > 0.

- [x] **Step 4: Run GREEN:** focused test file passes.

- [x] **Step 5: Commit:** `feat(client): format backend operation status and safe result details (PROV-03)`.

---

### Task 2: UI State and Scrollable Results Rendering

**Files:**
- Modify: `client/ui/state.py`
- Modify: `client/ui/render.py`
- Test: `client/tests/test_ui_results.py` (state/render tests)

**Interfaces:**
- Consumes Task 1 `RunResult`, `result_counts`, `summarize_results`.
- Produces on `UiState`:
  - fields `results: list[RunResult]`, `results_visible: bool = False`, `results_scroll: int = 0`
  - `open_results() -> None`, `close_results() -> None`, `scroll_results(delta: int) -> None`
- Produces in render: `results_body(state, body_height, width) -> RenderableType`, `results_lines(results, width) -> list[Text]`, `RESULTS_HOTKEYS`.

- [x] **Step 1: Write failing tests in `client/tests/test_ui_results.py`:**
  - `UiState.open_results` shows when results exist, sets status when empty; `close_results` hides but retains results; `scroll_results` never goes below zero.
  - `results_lines` includes `Status`, server status value, and wrapped detail text; detail with `[red]` is literal when rendered (use Rich `Console`/plain text check), and lines are bounded/wrapped.
  - `results_body` clamps `results_scroll` and exposes a scroll title when content exceeds visible height.
  - `build_screen` footer uses results hotkeys when results visible and list footer includes `s Results`.

- [x] **Step 2: Run RED** for these tests; confirm missing state methods/attributes.

- [x] **Step 3: Implement state and rendering:**
  - Import `RunResult`; add fields/methods (do not clear results in `reload`).
  - Add `LIST_HOTKEYS` `s Results` and `RESULTS_HOTKEYS`.
  - `build_screen` selects results view before detail/list.
  - Render a panel titled with counts (e.g. `Run results | 1 completed, 1 failed`), each entry showing operation type/target, id, status styled by status/outcome, and wrapped detail; use `Text` exclusively; clamp scroll like `detail_body`.

- [x] **Step 4: Run GREEN** for state/render tests.

- [x] **Step 5: Commit:** `feat(client): add scrollable run results view (PROV-03)`.

---

### Task 3: App Integration, Feedback Consumption, and Navigation

**Files:**
- Modify: `client/ui/app.py`
- Modify: `client/tests/test_ui_results.py` (App integration tests)
- Modify: `client/tests/test_student_provisioning_flow.py` (remove stale PROV-03 limitation note; keep existing assertions)

**Interfaces:**
- Consumes Task 1 `feedback_result`, `scan_result`, `local_result_detail`, `summarize_results`; Task 2 state/render.
- Changes `App.try_report_feedback` to return `tuple[dict[str, Any] | None, str | None]` (or equivalent helper) while keeping feedback request args unchanged.

- [x] **Step 1: Write failing App tests in `client/tests/test_ui_results.py`:**
  - Local handler success + server response `FAILED` with reason -> status bar not success, starts `Error:`, results visible, entry status `FAILED`, detail contains mapped reason.
  - Local handler failure + server `FAILED` -> entry status `FAILED`, detail retains failure detail; checked terminal op cleared/removed after reload.
  - Mixed two-op run (COMPLETED + FAILED) -> summary counts `1 completed, 1 failed`; results contain both statuses.
  - Feedback transport exception -> entry `UNCONFIRMED`, operation remains checked, summary not success.
  - Feedback response `{}` -> entry `UNKNOWN`, remains checked, not success.
  - Scan success -> entry `UPLOADED`, summary says uploaded and not success; checked discarded.
  - Scan report failure -> entry `UNCONFIRMED`, checked retained, summary starts `Error:`.
  - `App.reload` failure after a run surfaces reload error while results remain visible.
  - Use `patch("ui.app.OperationDispatcher")` or real dispatcher with monkeypatched handler; mock `ask_password`, HTTP client methods; no real subprocess.

- [x] **Step 2: Run RED:** these tests must fail because App currently discards feedback response and does not populate results/show failures as backend FAILED.

- [x] **Step 3: Implement `App` changes:**
  - `run_checked`: collect `list[RunResult]`; feedback helper returns `(response, error)`; build entries for exception, normal feedback, and scan paths.
  - For normal path, pass `local_detail=local_result_detail(result)`, `local_failed=not handler_ok`, response `status`/`executionResult`, feedback error.
  - Keep checked on feedback error/non-terminal/unknown status; discard on `COMPLETED`/`FAILED`/`REJECTED` or successful scan upload.
  - Set `state.results`, `state.results_visible=True`, `state.results_scroll=0`, `state.status=summarize_results(results)`; then `reload(client, keep_status=True)` so successful reload preserves summary and failed reload replaces status with its error.
  - `browse`: handle results view keys before detail/list; `s` opens last results; redraw on changes.
  - `status_line` remains compatible; existing `success_result` remains the feedback payload formatter.
  - On `SudoAuthenticationError`, preserve existing local-only error behavior (no server failure feedback).
- [x] **Step 4: Run GREEN** on `test_run_results.py`, `test_ui_results.py`, `test_student_provisioning_flow.py`, `test_team_reconciliation.py`.
- [x] **Step 5: Commit:** `fix(client): report authoritative backend operation status in UI (PROV-03)`.

---

### Task 4: Document Status and Full Verification

**Files:**
- Modify: `docs/superpowers/specs/2026-12-23-prov-03-backend-status-ui-design.md` (status/verification evidence)
- Modify: `docs/superpowers/plans/2026-12-23-prov-03-backend-status-ui.md` (checked steps/evidence)

- [x] **Step 1:** Run focused client tests: `/tmp/opencode/tsm05-venv/bin/python -m pytest tests/test_run_results.py tests/test_ui_results.py tests/test_student_provisioning_flow.py tests/test_team_reconciliation.py -q` from `client/`.
- [x] **Step 2:** Run full client suite: `/tmp/opencode/tsm05-venv/bin/python -m pytest -q` from `client/`.
- [x] **Step 3:** Run full server suite: `python3 /tmp/opencode/prov01-tests.py suite` from repository root; confirm BUILD SUCCESS and test counts.
- [x] **Step 4:** Run `git diff --check`.
- [x] **Step 5:** Force-add ignored spec/plan docs and commit: `docs: record PROV-03 backend status UI design and verification`.
- [x] **Step 6:** Report actual test counts, RED baseline, limitations, and ask approval before pushing/opening PR.

---

## Verification Evidence

- **Task 1 RED:** missing `ui.run_results` module; GREEN focused -> 15 passed.
- **Task 2 RED:** missing `render` results API; GREEN focused -> 6 state/render tests passed.
- **Task 3 RED:** pre-integration App run -> 9 failed, 20 passed; browse regression check against `d74405c` -> 1 failed; GREEN focused -> 93 passed.
- **Self-review test-gap fix pass:** added 3 parameterized non-terminal cases and 2 App tests (non-terminal status, local exception); the 2 App tests failed against `d74405c` (missing results) and passed after integration; focused -> 98 passed.
- **Full client:** 219 passed in 0.46s.
- **Full server:** 571 tests, 0 failures, 0 errors, `BUILD SUCCESS`.
- **Diff check:** `git diff --check` clean.
- **Limitations:** mock-backed client boundaries and existing server suite only; no real SSH/Linux provisioning, production, or fresh-environment verification performed.
