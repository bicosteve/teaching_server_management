# PROV-02: Folder Skip Semantics & Provisioning Resilience — Implementation Plan

**Spec:** `docs/superpowers/specs/2026-12-23-prov-02-folder-skip-semantics-design.md`

**Status:** Complete

---

## Tasks

### Task 1: Differentiate User/Group Absent vs. Infrastructure Lookup Errors in Client Handler
**Files:** `client/operations/handlers/provisioning.py`

- [x] Replace boolean lookup helpers with `_lookup_status(database, key)` returning `EXISTS` (`rc=0`), `ABSENT` (`rc=2`), or `ERROR` (other return code, timeout, launch/subprocess error).
- [x] Route `ABSENT` to `failed` (intended skip, `success` stays `True` when `errors` is empty).
- [x] Route `ERROR` to `errors` (hard failure, flips `success` to `False`), continuing with remaining logins/teams.
- [x] Keep `SudoAuthenticationError` propagating immediately.
- [x] Bound `failed` and `errors` detail strings to 300 characters.

### Task 2: Add Client Regression Coverage and Verify Server Feedback Contract
**Files:** `client/tests/test_provisioning_handler.py`; verify `server/src/test/java/cz/fit/tsm/service/ServerOperationFeedbackTest.java` (no server code change needed)

- [x] Test absent user/group (`rc=2`) -> recorded in `failed`, `success = True`.
- [x] Test lookup infrastructure error (`rc=1`) -> recorded in `errors`, `success = False`.
- [x] Test lookup timeout (`TimeoutExpired`) -> recorded in `errors`, `success = False`.
- [x] Test launch failure (`FileNotFoundError`) -> recorded in `errors`, `success = False`.
- [x] Test lookup error continues with remaining users and does not issue commands for the failed login.
- [x] Test filesystem `ShellCommandError` during `chown` -> recorded in `errors`, `success = False`, not in `failed`.
- [x] Test long error details are bounded to 300 characters.
- [x] Verify existing server `PROVISION_FOLDERS` feedback tests: `success=true` marks `COMPLETED`, `success=false` marks `FAILED`, and the linked course is untouched.

### Task 3: Commit Documentation and Final Verification
**Files:** `docs/superpowers/specs/2026-12-23-prov-02-folder-skip-semantics-design.md`, `docs/superpowers/plans/2026-12-23-prov-02-folder-skip-semantics.md`

- [x] Run full client test suite and full server test suite.
- [x] Force-add ignored documentation paths and commit.

---

## Verification Evidence

- **Pre-fix baseline (RED):** Updated `test_provisioning_handler.py` run against pre-fix handler in a temporary detached worktree -> 6 failed, 13 passed. Failures were the expected missing-aware cases: lookup `rc=1`, timeout, launch failure, lookup error continuation, and long-error bounding.
- **Client focused:** `/tmp/opencode/tsm05-venv/bin/python -m pytest tests/test_provisioning_handler.py` (from `client/`) -> 19 passed.
- **Client full:** `/tmp/opencode/tsm05-venv/bin/python -m pytest -q` (from `client/`) -> 168 passed.
- **Server focused:** `python3 /tmp/opencode/prov01-tests.py green-prov02 ServerOperationFeedbackTest` -> 22 tests, 0 failures/errors, `BUILD SUCCESS`.
- **Server full:** `python3 /tmp/opencode/prov01-tests.py suite` -> 484 tests, 0 failures/errors, `BUILD SUCCESS`.
