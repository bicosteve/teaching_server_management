# PROV-02: Folder Skip Semantics & Provisioning Resilience — Design Document

**Status:** Implemented and verified on `fix/prov-02-folder-skip-semantics`.

---

## 1. Context and Problem Statement

When the client executes a `PROVISION_FOLDERS` operation:
1. It creates per-student submission directories (`0700`, `login:login`) for course assignments.
2. It creates shared project/team workspace and submission directories (`2770`, `root:team_group`) for course project teams.

Previously:
- When `getent passwd <login>` or `getent group <group>` returned exit code `0`, the user/group existed and folder creation proceeded using `mkdir -p`, `chown`, and `chmod`.
- A missing user/group was skipped and recorded in `failed`, keeping `success = True`.
- However, `_user_exists()` and `_group_exists()` treated **any** non-zero exit code or exception from `getent` as `False` (absent). A lookup infrastructure failure (`rc=1`, e.g. SSSD/LDAP) or `TimeoutExpired` was therefore falsely reported as an intended skip (`failed`), causing the server to mark `PROVISION_FOLDERS` as `COMPLETED`. A launch error (e.g. `getent` missing) could also escape the handler without feedback.

---

## 2. Requirements & Behavior Contract

### 2.1 Intended Skips vs. Hard Errors

- **Intended Skips (`failed` list; `success = True` when `errors` is empty)**:
  - `getent passwd <login>` returns exit code `2` (user absent on OS).
  - `getent group <group>` returns exit code `2` (group absent on OS).
  - Recorded in `failed` with bounded detail, e.g. `{"login": login, "error": "assignments/Lab 1: no linux user 'student_a' — skipped"}` or `{"team": team_name, "error": "no linux group 'pa1_2026_alpha' — skipped"}`.
  - The run continues for remaining logins/teams. The operation completes for all present users/groups, keeping `PROVISION_FOLDERS` idempotent and resilient when some accounts have not been provisioned yet.

- **Hard Errors (`errors` list; `success = False`)**:
  - `getent passwd` or `getent group` returns any exit code other than `0` or `2`, times out, or fails to launch (`OSError`, subprocess error, invalid invocation).
  - Path derivation or `mkdir`, `chown`, or `chmod` fails (`ShellCommandError`, `ValueError`, e.g. permission denied, read-only filesystem, disk full).
  - Recorded in `errors` with bounded detail, e.g. `getent passwd <login>: infrastructure error (rc=1)` or lookup timeout text.
  - Each error entry is isolated: remaining logins/teams continue to be processed.
  - `success = False`; on feedback, the server marks `PROVISION_FOLDERS` as `FAILED` without changing the linked course's `CourseStatus`.

- **Sudo Authentication Error**:
  - `SudoAuthenticationError` is re-raised immediately (local sudo password failure, not reported to the server).

### 2.2 Idempotency, Summary, and Bounds

- `mkdir -p` never fails on an existing directory. `chown` and `chmod` are applied unconditionally. Re-running `PROVISION_FOLDERS` creates missing folders for newly provisioned users/groups without failing or duplicating existing folders.
- Every `failed` and `errors` entry's `error` text is stripped and bounded to at most 300 characters (truncated with `...`). This stays consistent with student provisioning entries and keeps aggregate feedback within the server's 1000-character `executionResult` limit.
- The handler message summarises `created`, `skipped` (`failed`), and `failed` (`errors`) counts.

---

## 3. Architecture & Impacted Components

### 3.1 Client Handler (`client/operations/handlers/provisioning.py`)
- Replaced the boolean `_user_exists` / `_group_exists` helpers with `_lookup_status(database, key)`:
  - `EXISTS` (`rc=0`): proceed with directory creation.
  - `ABSENT` (`rc=2`): record in `failed` (skip).
  - `ERROR` (any other return code, `TimeoutExpired`, `OSError`, other subprocess failure): record in `errors` (hard failure).
- Removed the old boolean lookup helpers so future callers cannot accidentally collapse lookup errors into absent-account skips.
- Added `_bounded_error()` and applied it to entries appended to `failed` and `errors`.

### 3.2 Server Operations Service (`server/src/main/java/cz/fit/tsm/service/ServerOperationService.java`)
- No server code change was required; the existing feedback contract already maps `PROVISION_FOLDERS` `success=true` to `COMPLETED` and `success=false` to `FAILED`, without mutating the linked course's status.

---

## 4. Verification Strategy

1. **Client Handler Unit Tests (`client/tests/test_provisioning_handler.py`)**:
   - Absent user/group (`rc=2`) is recorded in `failed` and leaves `success = True`.
   - Lookup infrastructure error (`rc=1`), timeout (`TimeoutExpired`), and launch failure (`FileNotFoundError`) are recorded in `errors` with `success = False` and no filesystem commands issued.
   - A lookup error for one login does not stop later valid logins from having folders created.
   - Filesystem `chown` error (`ShellCommandError`) is a hard error, not an intended skip.
   - Long error details are bounded to 300 characters with `...`.
   - Sudo authentication errors propagate; idempotent re-runs issue re-`chown`/re-`chmod` without treating existing directories as errors.

2. **Server Feedback Tests (`server/src/test/java/cz/fit/tsm/service/ServerOperationFeedbackTest.java`)**:
   - Existing `provisionFolders_success_marksCompleted_noCourseMutation` and `provisionFolders_failure_marksFailed_noCourseMutation` verify the operation status and no course mutation for both feedback paths.
