# PROV-03: Client UI Interpretation of Backend Status Responses — Design Document

**Status:** Implemented and verified on `fix/prov-03-client-status-reporting`.

---

## 1. Context and Problem Statement

The client runs APPROVED operations locally and reports execution feedback to the server. The server returns a `ServerOperationResponse` containing the authoritative `status` (`COMPLETED`, `FAILED`, etc.) and `executionResult`, and may reject or override a locally successful execution (for example, an archived course, incomplete legacy import confirmation, web-row errors, or a team conflict).

`App.run_checked()` currently ignores that response. It counts success from the local handler's `success` flag, discards checked operations, reloads only `APPROVED` operations, and leaves a success message in the one-line status bar. As a result, a server-side `FAILED` operation disappears from the UI after being reported as successfully completed, and its detailed reason is never shown.

The client also has no persistent display for per-operation run outcomes. Local handler failures and feedback errors are reduced to a single truncated status line that is lost on the next interaction.

---

## 2. Requirements & Behavior Contract

### 2.1 Authoritative Backend Status

- For feedback-based operations, `App.run_checked()` must consume the `ServerOperationResponse` returned by `POST /api/admin/operations/{id}/feedback`.
- The displayed operation status is the server's status string when present.
- An operation is counted as successful only when the server status is `COMPLETED` and the local handler did not report failure.
- A server `FAILED` (or `REJECTED`) response overrides a locally successful handler result and is reported as a failure.
- A response with a missing/invalid status is treated as `UNKNOWN`, never as success.
- A feedback transport/API error is shown as `UNCONFIRMED`; the operation stays checked so it can be retried, because the server may still hold it as `APPROVED`.
- A non-terminal server status (`APPROVED`, `PENDING`, or any unexpected status) is treated as unconfirmed, not completed, and the operation remains checked if still present in the approved list.
- Terminal responses (`COMPLETED`, `FAILED`, `REJECTED`) clear the operation's checked state; the subsequent approved-list reload prunes removed operations.

### 2.2 Run Results View

- Each run builds a list of `RunResult` entries: operation id, type, target, status, human-readable detail, and an internal outcome (`success`, `failure`, `uncertain`, or `reported`).
- After a run, the UI automatically opens a scrollable **Run results** panel showing every processed operation, its server/pseudo status, and its detail.
- `Up`/`Down` (and `j`/`k`) scroll the results; `Esc`/`Backspace`/`Left` return to the refreshed approved list.
- The last results remain in UI state and can be reopened from the list with `s`.
- The one-line status bar reports truthful counts. All-success runs preserve the existing `Ran N operation(s) successfully.` wording. Mixed/failed/unconfirmed runs begin with `Error:` and list completed/failed/uploaded/unconfirmed counts. A run with only uploaded scans reports them as uploaded, not completed.

### 2.3 Safe Detail Formatting

The server `executionResult` must never be rendered blindly.

- For `COMPLETED` results, display the safe local handler summary, never the raw server `executionResult` (successful legacy imports store issued set-password credential material there).
- For `FAILED`/`REJECTED` results:
  - Plain known server keys are mapped to readable text:
    - `operation.skipped.courseArchived`
    - `operation.skipped.memberAlreadyTeamed`
  - Structured `student_provisioning` results display `summary`, a human-readable reason, and confirmed/unconfirmed/excluded counts.
  - Structured `student_import` results display reason, row counts, and recovery text; the `credentials` field is never read or displayed.
  - Unknown structured JSON never echoes the raw payload; use the local safe fallback or a generic message.
  - Unstructured text is displayed after sanitization.
- Displayed detail is stripped of terminal control characters, normalized for CRLF, and bounded to 1000 characters with `...`.
- Unknown JSON arrays/objects and malformed JSON use the local safe fallback or a generic message so potentially sensitive fields are not exposed.
- Rich rendering uses `Text` objects, not markup strings, so server text is displayed literally.

### 2.4 Scan Operations

`POST /api/admin/operations/{id}/scan-result` returns no status body and has no feedback response. Therefore:

- A successful scan upload is recorded with pseudo-status `UPLOADED`, outcome `reported`, detail stating that no server operation status was returned. It is not counted as completed/successful.
- A scan upload failure is recorded with pseudo-status `UNCONFIRMED`, outcome `failure`, and the operation remains checked.
- No server scan lifecycle change is introduced by PROV-03.

---

## 3. Architecture & Impacted Components

### 3.1 New `client/ui/run_results.py`
Pure, UI-independent result model and formatting helpers:

- `RunResult` frozen dataclass (`operation_id`, `operation_type`, `target`, `status`, `detail`, `outcome`).
- `safe_text(value, limit=1000)` sanitization/bounding.
- `local_result_detail(result)` safe local summary for display.
- `format_execution_result(status, execution_result, fallback)` allowlisted backend detail formatter.
- `feedback_result(...)` builds a result from a feedback response or feedback error.
- `scan_result(operation, error=None)` builds a scan result.
- `summarize_results(results)` and outcome counts for UI title/summary.

### 3.2 `client/ui/state.py`
Adds `results`, `results_visible`, and `results_scroll` to `UiState`, plus `open_results`, `close_results`, and `scroll_results` methods. Results survive reloads and dismissal.

### 3.3 `client/ui/render.py`
Adds the `Results` hotkey, `results_body`, and `results_lines`, using the existing scrolling/wrapping pattern. `build_screen` chooses results view first, then operation detail, then the approved list.

### 3.4 `client/ui/app.py`
- `run_checked()` consumes feedback responses, appends `RunResult` entries for feedback, exception, and scan paths, sets results visible, and produces the truthful summary before reloading.
- `browse()` handles results-view navigation and the `s` key.
- `try_report_feedback` becomes a helper returning `(response, error)`; the feedback request payload remains unchanged.

### 3.5 Server
No server production or test code change is required. Existing `ServerOperationFeedbackTest` behavior remains the server contract; PROV-03 only fixes client interpretation and display.

---

## 4. Verification Strategy

1. **Pure formatter tests (`client/tests/test_run_results.py`)**
   - Completed results use local summary and never expose raw executionResult/credentials.
   - Server FAILED overrides local success; missing status becomes UNKNOWN; feedback error becomes UNCONFIRMED.
   - Failed `student_import` JSON shows row/recovery detail while omitting credentials.
   - Failed `student_provisioning` JSON shows mapped reason and counts.
   - Unknown JSON never echoes payload; known skip keys map to readable text.
   - Control characters are stripped and long text is bounded.
   - Scan upload is reported as UPLOADED, not COMPLETED.
   - Summary wording is truthful for all-success, mixed, and scan-only runs.

2. **UI/App tests (`client/tests/test_ui_results.py`)**
   - App records returned backend FAILED status, opens results, and never reports success.
   - Mixed run summary and result entries reflect server statuses.
   - Feedback failure keeps the operation checked and marks UNCONFIRMED.
   - Scan upload marks UPLOADED and clears checked without claiming completion.
   - State open/close/scroll retains results; results lines render status and wrapped detail.

3. **Regression and full suites**
   - Update the stale PROV-03 note in `client/tests/test_student_provisioning_flow.py`.
   - Run focused client tests, then the full client suite.
   - Run the full server suite with the disposable PostgreSQL/Maven runner to confirm no server regression.

---

## 5. Verification Evidence

- **Pre-fix RED baselines:**
  - Task 1 pure tests against absent `ui.run_results`: collection failed with `ModuleNotFoundError: No module named 'ui.run_results'`; after implementation 15 passed.
  - Task 2 state/render tests against missing exports: collection failed with `ImportError` for `RESULTS_HOTKEYS`; after implementation 6 passed.
  - Task 3 App integration tests against pre-integration `App`: 9 failed, 20 passed, including server `FAILED` masked as `Ran 1 operation(s) successfully.`
  - Browse keys regression check against Task 2 commit `d74405c` in a disposable detached worktree: 1 failed because `s` did not open results; after integration it passed.
  - Self-review test-gap fix pass added 3 parameterized non-terminal-status cases and 2 App tests (non-terminal status, local exception); both App tests failed against pre-integration `d74405c`, then passed.
- **Focused client:** `/tmp/opencode/tsm05-venv/bin/python -m pytest tests/test_run_results.py tests/test_ui_results.py tests/test_student_provisioning_flow.py tests/test_team_reconciliation.py -q` (from `client/`) -> 98 passed in 0.25s.
- **Full client:** `/tmp/opencode/tsm05-venv/bin/python -m pytest -q` (from `client/`) -> 219 passed in 0.46s.
- **Full server (guard-protected PostgreSQL/Maven runner):** `python3 /tmp/opencode/prov01-tests.py suite` -> 571 tests, 0 failures, 0 errors; `BUILD SUCCESS`.
- **Diff check:** `git diff --check` clean.
- **Limitations:** server production/test code unchanged; UI and feedback/scan boundaries verified with mocks and the existing server suite. No live terminal session, production, fresh environment, or real SSH/Linux provisioning was exercised.
