"""Handlers for ARCHIVE_COURSE / UNARCHIVE_COURSE server operations (F12).

Archiving a finished course locks (`usermod --lock`) each ACTIVE enrolled
student's OS account so the course can be hidden without deleting any data;
unarchiving unlocks (`usermod --unlock`) them. The server resolves the ACTIVE
logins live at serialization time and delivers them in the nested
``provisioning.logins`` block — read here exactly like DELETE_STUDENTS.

Both handlers are:

* **best-effort per login** — a failed usermod is collected into ``failed`` and
  never aborts the batch (Review Focus #2);
* **idempotent** — a login with no OS account is skipped (the account may have
  been deleted since; a locked/unlocked ghost is moot), and ``usermod --lock`` /
  ``--unlock`` are themselves no-ops when the account is already in that state.

A :class:`SudoAuthenticationError` is NOT swallowed as a per-login failure — a
wrong sudo password should fail the whole run, not silently "succeed" on zero
accounts.
"""

from __future__ import annotations

from typing import Any

from config import GETENT, GROUP_LOOKUP_TIMEOUT, STUDENT_LOGIN_PATTERN, USERMOD
from operations.base import OperationHandler
from operations.shell import (
    ShellCommandError,
    SudoAuthenticationError,
    run_command,
    run_sudo,
)


class _UsermodLockHandler(OperationHandler):
    """Shared base: run ``usermod <flag>`` over each present login, best-effort.

    Subclasses set :attr:`operation`, :attr:`flag` (``--lock`` / ``--unlock``)
    and :attr:`verb` (``locked`` / ``unlocked``) for the result message.
    """

    operation: str
    flag: str
    verb: str

    def validate(self, params: dict[str, Any]) -> None:
        provisioning = params.get("provisioning")
        if not isinstance(provisioning, dict):
            raise ValueError("Missing or invalid provisioning block")

        logins = provisioning.get("logins")
        if not isinstance(logins, list):
            raise ValueError("provisioning.logins must be a list")

        for login in logins:
            if not isinstance(login, str) or not STUDENT_LOGIN_PATTERN.fullmatch(login):
                raise ValueError(f"Invalid login: {login!r}")

    def execute(self, params: dict[str, Any], *, sudo_password: str) -> dict:
        logins: list[str] = params["provisioning"]["logins"]
        done: list[str] = []
        failed: list[dict[str, str]] = []

        for login in logins:
            # Re-validate at execute time (belt-and-suspenders against injection).
            if not STUDENT_LOGIN_PATTERN.fullmatch(login):
                failed.append({"login": login, "error": "invalid login"})
                continue

            # Idempotent: a login with no OS account is skipped (counted done).
            # The server re-filters the live ACTIVE set on each poll, so a
            # transient getent failure that skips a present user simply retries.
            user_exists = (
                run_command(
                    [GETENT, "passwd", login], timeout=GROUP_LOOKUP_TIMEOUT
                ).returncode
                == 0
            )
            if not user_exists:
                done.append(login)
                continue

            try:
                run_sudo([USERMOD, self.flag, login], sudo_password)
            except SudoAuthenticationError:
                raise
            except ShellCommandError as exc:
                failed.append({"login": login, "error": str(exc)})
                continue

            done.append(login)

        total = len(logins)
        ok = len(done)
        return {
            "action": self.operation,
            "operation": self.operation,
            # A partial lock/unlock failure must be reported as a FAILED op so
            # the server leaves archived_at exactly as it was (recoverable,
            # re-runnable) — NOT a silent success that archives a course whose
            # accounts are still unlocked. Mirrors ProvisionFoldersHandler.
            "success": not failed,
            "provisioned_logins": done,
            "failed": failed,
            "message": f"{self.operation} {self.verb} {ok}/{total} accounts",
        }


class ArchiveCourseHandler(_UsermodLockHandler):
    """Lock each ACTIVE enrolled student's OS account for an ARCHIVE_COURSE op."""

    operation = "ARCHIVE_COURSE"
    flag = "--lock"
    verb = "locked"


class UnarchiveCourseHandler(_UsermodLockHandler):
    """Unlock each ACTIVE enrolled student's OS account for an UNARCHIVE_COURSE op."""

    operation = "UNARCHIVE_COURSE"
    flag = "--unlock"
    verb = "unlocked"
