"""F18 — SSH-lockout recovery: watcher + applier, run from root's crontab.

Two halves, both direct-root (NEVER sudo — this module runs AS root and must
not prompt):

* **watcher** — :func:`detect_locked_students` parses ``faillock`` output and
  returns the student logins at/above the lockout threshold, pre-filtered to
  plausible student usernames (the server is the final student-vs-staff
  authority; it 400s a non-student). :func:`report_lockouts` POSTs each to the
  agent API, tolerating suppression (cooldown / in-progress) and skipping a
  rejected login without crashing the tick.
* **applier** — :func:`drain_recoveries` pulls APPROVED recoveries from the
  agent API and, for each, unlocks the account by running
  ``faillock --user <login> --reset`` DIRECTLY, then posts feedback. A login
  that fails ``STUDENT_LOGIN_PATTERN`` is never turned into an argv (N3).

The server, not this module, issues the set-password token and emails the
student — the cron only unlocks the OS account and reports the outcome.
"""

from __future__ import annotations

import logging

from config import (
    FAILLOCK,
    SSH_FAILLOCK_THRESHOLD,
    SSH_RECOVERY_SKIP_LOGINS,
    STUDENT_LOGIN_PATTERN,
)
from operations.shell import run_root

log = logging.getLogger("tsm.ssh_recovery")


def detect_locked_students() -> list[str]:
    """Return student logins at/above the lockout threshold, pre-filtered.

    Parses ``faillock`` report output: each user has a ``login:`` header line
    followed by a table of failed attempts. A login is returned only if it
    matches :data:`STUDENT_LOGIN_PATTERN`, is not in
    :data:`SSH_RECOVERY_SKIP_LOGINS`, and has at least
    :data:`SSH_FAILLOCK_THRESHOLD` failure rows.
    """
    completed = run_root([FAILLOCK])
    counts = _parse_faillock(completed.stdout or "")
    locked: list[str] = []
    for login, failures in counts.items():
        if login in SSH_RECOVERY_SKIP_LOGINS:
            continue
        if not STUDENT_LOGIN_PATTERN.fullmatch(login):
            continue
        if failures >= SSH_FAILLOCK_THRESHOLD:
            locked.append(login)
    return locked


def _parse_faillock(output: str) -> dict[str, int]:
    """Map each ``login:`` section header to its count of VALID failure rows.

    A header is a line ending in ``:`` whose text before the colon is a single
    token (no whitespace). Of the rows until the next header, only those whose
    last column is ``V`` (Valid) count toward the deny tally — ``faillock`` also
    lists ``I`` (invalid/expired-interval) rows and keeps rows after an unlock
    until ``--reset``, and neither of those counts toward the live lock. The
    ``When ...`` column-header row is skipped.
    """
    counts: dict[str, int] = {}
    current: str | None = None
    for raw in output.splitlines():
        line = raw.rstrip()
        if not line:
            continue
        if line.endswith(":"):
            name = line[:-1]
            # A real header is a bare username token; "Bad Name:" is malformed.
            if name and " " not in name and "\t" not in name:
                current = name
                counts.setdefault(current, 0)
            else:
                current = None
            continue
        if current is None:
            continue
        # Skip the table's column-header row; count only Valid (V) attempt rows.
        if line.lstrip().startswith("When"):
            continue
        if line.split()[-1:] == ["V"]:
            counts[current] += 1
    return counts


def report_lockouts(client, logins: list[str]) -> None:
    """POST each locked-out login to the agent API, best-effort.

    A suppressed/benign response returns normally (no action). A rejected login
    (e.g. HTTP 400 — not a student, or invalid) is logged and skipped so one bad
    login never aborts the tick.
    """
    for login in logins:
        try:
            result = client.report_ssh_lockout(login)
            log.info("reported lockout login=%s status=%s",
                     login, _status_of(result))
        except Exception as exc:  # noqa: BLE001 — a bad login must not crash the tick
            log.warning("skipped lockout report login=%s: %s", login, exc)


def drain_recoveries(client) -> None:
    """Unlock each APPROVED recovery directly, then post feedback.

    For each ``{id, login}``: re-validate the login against
    :data:`STUDENT_LOGIN_PATTERN` (defence-in-depth — never build an argv from
    an unvalidated login), run ``faillock --user <login> --reset`` directly, and
    post ``success`` feedback. An unlock failure posts ``success=False`` and the
    loop continues to the next recovery.
    """
    for recovery in client.list_ssh_recoveries():
        op_id = recovery.get("id")
        login = recovery.get("login", "")
        if not STUDENT_LOGIN_PATTERN.fullmatch(login or ""):
            log.error("refusing to unlock invalid login=%r (op=%s)", login, op_id)
            try:
                client.report_recovery_feedback(
                    op_id, success=False,
                    execution_result="invalid login; unlock not attempted")
            except Exception as exc:  # noqa: BLE001
                log.warning("feedback failed op=%s: %s", op_id, exc)
            continue

        completed = run_root([FAILLOCK, "--user", login, "--reset"])
        ok = completed.returncode == 0
        detail = (
            f"faillock --reset login={login} ok"
            if ok
            else f"faillock --reset login={login} failed: "
            f"{(completed.stderr or completed.stdout or '').strip()}"
        )
        try:
            client.report_recovery_feedback(
                op_id, success=ok, execution_result=detail)
            log.info("recovery op=%s login=%s success=%s", op_id, login, ok)
        except Exception as exc:  # noqa: BLE001
            log.warning("feedback failed op=%s: %s", op_id, exc)


def _status_of(result) -> str:
    return result.get("status", "?") if isinstance(result, dict) else "?"
