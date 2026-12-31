"""Handlers for IMPORT_STUDENTS, PROVISION_STUDENTS and DELETE_STUDENTS operations."""

from __future__ import annotations

from typing import Any

import subprocess

from config import (
    GETENT,
    GROUP_LOOKUP_TIMEOUT,
    STUDENT_KEYS_DIR,
    STUDENT_LOGIN_GROUP,
    STUDENT_LOGIN_PATTERN,
    STUDENT_SHELL,
    USERADD,
    RM,
    USERDEL,
    USERMOD,
)
from operations.base import OperationHandler
from operations.handlers.courses import require_str
from operations.handlers.groups import course_group_name
from operations.shell import (
    ShellCommandError,
    SudoAuthenticationError,
    run_command,
    run_sudo,
)


def _validate_student_entries(students: Any, *, allow_empty: bool) -> None:
    if not isinstance(students, list):
        raise ValueError("provisioning.students must be a list")
    if not students and not allow_empty:
        raise ValueError("provisioning.students must be a non-empty list")

    seen: set[str] = set()
    for idx, student in enumerate(students):
        if not isinstance(student, dict):
            raise ValueError(f"Student at index {idx} is not a dict")
        login = student.get("login")
        if not isinstance(login, str) or not STUDENT_LOGIN_PATTERN.fullmatch(login):
            raise ValueError(
                f"Student at index {idx} has an invalid login: {login!r}"
            )
        if login in seen:
            raise ValueError(f"Duplicate student login: {login!r}")
        seen.add(login)


def _require_course_group(provisioning: dict[str, Any]) -> str:
    group = course_group_name(provisioning["name"], provisioning["academic_year"])
    # Hard-fail before any account is created if the course group or the student login
    # group (created by client/scripts/setup-student-sftp.sh) is missing. One getent call asks
    # for both; it returns non-zero if either is unknown, and stdout says which ones exist.
    group_check = run_command(
        [GETENT, "group", group, STUDENT_LOGIN_GROUP], timeout=GROUP_LOOKUP_TIMEOUT
    )
    if group_check.returncode != 0:
        stdout = group_check.stdout if isinstance(group_check.stdout, str) else ""
        known = {line.split(":", 1)[0] for line in stdout.splitlines() if line}
        if group in known and STUDENT_LOGIN_GROUP not in known:
            raise RuntimeError(
                f"Student login group {STUDENT_LOGIN_GROUP} does not exist — "
                f"run client/scripts/setup-student-sftp.sh on this server first"
            )
        raise RuntimeError(
            f"Course group {group} not provisioned yet — "
            f"approve/run course creation first"
        )
    return group


def _provision_accounts(
    group: str, students: list[dict[str, Any]], sudo_password: str
) -> tuple[list[str], list[dict[str, str]]]:
    provisioned_logins: list[str] = []
    failed: list[dict[str, str]] = []

    for student in students:
        login = student["login"]

        # Check if OS user already exists (idempotent).
        try:
            passwd_check = run_command(
                [GETENT, "passwd", login], timeout=GROUP_LOOKUP_TIMEOUT
            )
        except (subprocess.TimeoutExpired, OSError) as exc:
            failed.append({"login": login, "error": f"getent passwd lookup failed: {exc}"})
            continue

        if passwd_check.returncode == 0:
            user_exists = True
        elif passwd_check.returncode == 2:
            user_exists = False
        else:
            err_detail = (
                (passwd_check.stderr or passwd_check.stdout or "").strip()
                or f"exit {passwd_check.returncode}"
            )
            failed.append({"login": login, "error": f"getent passwd failed ({err_detail})"})
            continue

        if not user_exists:
            try:
                run_sudo(
                    [USERADD, "-M", "-U", "-s", STUDENT_SHELL, login],
                    sudo_password,
                )
            except SudoAuthenticationError:
                raise
            except (ShellCommandError, subprocess.TimeoutExpired, OSError) as exc:
                failed.append({"login": login, "error": str(exc)})
                continue

        # Add to the course group and to the SFTP policy group (always, even for existing
        # users, so accounts created before the policy existed get it on the next run).
        try:
            run_sudo(
                [USERMOD, "-aG", f"{group},{STUDENT_LOGIN_GROUP}", login],
                sudo_password,
            )
        except SudoAuthenticationError:
            raise
        except (ShellCommandError, subprocess.TimeoutExpired, OSError) as exc:
            failed.append({"login": login, "error": str(exc)})
            continue

        provisioned_logins.append(login)

    return provisioned_logins, failed


def _student_provisioning_result(
    operation: str,
    total: int,
    provisioned_logins: list[str],
    failed: list[dict[str, str]],
    *,
    message: str | None = None,
) -> dict[str, Any]:
    for failure in failed:
        failure["error"] = str(failure.get("error", ""))[:300]
    success = not failed
    summary = message or (
        f"{operation} provisioned {len(provisioned_logins)}/{total} students"
        + (
            f"; {len(failed)} failed — inspect partial OS changes before retry"
            if failed
            else ""
        )
    )
    return {
        "action": operation,
        "operation": operation,
        "success": success,
        "provisioned_logins": provisioned_logins,
        "failed": failed,
        "message": summary,
    }


class StudentImportHandler(OperationHandler):
    """Provision OS accounts for imported students in an IMPORT_STUDENTS operation."""

    def validate(self, params: dict[str, Any]) -> None:
        provisioning = params.get("provisioning")
        if not isinstance(provisioning, dict):
            raise ValueError("Missing or invalid provisioning block")

        name = require_str(provisioning, "name")
        require_str(provisioning, "academic_year")

        _validate_student_entries(provisioning.get("students"), allow_empty=False)

        # Also validates name/year through course_group_name derivation.
        course_group_name(name, provisioning["academic_year"])

    def execute(
        self, params: dict[str, Any], *, sudo_password: str
    ) -> dict:
        provisioning = params["provisioning"]
        group = _require_course_group(provisioning)
        students: list[dict[str, Any]] = provisioning["students"]
        provisioned_logins, failed = _provision_accounts(
            group, students, sudo_password
        )
        return _student_provisioning_result(
            "IMPORT_STUDENTS", len(students), provisioned_logins, failed
        )


class StudentProvisioningHandler(OperationHandler):
    """Provision OS accounts for the fixed eligible targets of PROVISION_STUDENTS."""

    def validate(self, params: dict[str, Any]) -> None:
        provisioning = params.get("provisioning")
        if not isinstance(provisioning, dict):
            raise ValueError("Missing or invalid provisioning block")

        name = require_str(provisioning, "name")
        require_str(provisioning, "academic_year")
        course_group_name(name, provisioning["academic_year"])

        if "no_work" not in provisioning or not isinstance(provisioning["no_work"], bool):
            raise ValueError("provisioning.no_work must be a boolean")
        no_work = provisioning["no_work"]

        blocked_reason = provisioning.get("blocked_reason")
        if "blocked_reason" in provisioning and (
            not isinstance(blocked_reason, str) or not blocked_reason.strip()
        ):
            raise ValueError("provisioning.blocked_reason must be a non-empty string")

        students = provisioning.get("students")
        _validate_student_entries(students, allow_empty=True)

        if blocked_reason is not None:
            if students or no_work is not False:
                raise ValueError(
                    "Blocked student provisioning must have empty students and no_work false"
                )
        elif not students:
            if no_work is not True:
                raise ValueError("Empty student provisioning requires no_work=true")
        elif no_work is not False:
            raise ValueError(
                "Student provisioning with students requires no_work=false"
            )

    def execute(
        self, params: dict[str, Any], *, sudo_password: str
    ) -> dict:
        # Re-validate at execute time (belt-and-suspenders).
        self.validate(params)
        provisioning = params["provisioning"]
        blocked_reason = provisioning.get("blocked_reason")
        if blocked_reason is not None:
            return {
                "action": "PROVISION_STUDENTS",
                "operation": "PROVISION_STUDENTS",
                "success": False,
                "provisioned_logins": [],
                "failed": [],
                "message": f"PROVISION_STUDENTS blocked: {blocked_reason}",
            }

        students: list[dict[str, Any]] = provisioning["students"]
        if not students:
            return _student_provisioning_result(
                "PROVISION_STUDENTS",
                0,
                [],
                [],
                message="PROVISION_STUDENTS no eligible students to provision",
            )

        group = _require_course_group(provisioning)
        provisioned_logins, failed = _provision_accounts(
            group, students, sudo_password
        )
        return _student_provisioning_result(
            "PROVISION_STUDENTS", len(students), provisioned_logins, failed
        )


class StudentDeleteHandler(OperationHandler):
    """Delete OS accounts for students in a DELETE_STUDENTS operation."""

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

    def execute(
        self, params: dict[str, Any], *, sudo_password: str
    ) -> dict:
        logins: list[str] = params["provisioning"]["logins"]
        deleted: list[str] = []
        failed: list[dict[str, str]] = []

        for login in logins:
            # Re-validate at execute time (belt-and-suspenders).
            if not STUDENT_LOGIN_PATTERN.fullmatch(login):
                failed.append({"login": login, "error": "invalid login"})
                continue

            # Idempotent: if the OS user is already gone, count as success.
            user_exists = (
                run_command(
                    [GETENT, "passwd", login], timeout=GROUP_LOOKUP_TIMEOUT
                ).returncode
                == 0
            )
            # getent passwd returns 2 for "not found". We treat ANY non-zero as
            # "already gone" and count it deleted (idempotent). A transient getent
            # failure could thus skip a present user, but the server re-filters the
            # live set on each poll, so such a user simply reappears and is retried.
            if user_exists:
                try:
                    run_sudo([USERDEL, "--", login], sudo_password)
                except SudoAuthenticationError:
                    raise
                except ShellCommandError as exc:
                    failed.append({"login": login, "error": str(exc)})
                    continue

            # Revoke the student's SSH key as well. Done even when the account was already
            # gone, so a re-run cleans up after an earlier deletion; `rm -f` is idempotent.
            try:
                run_sudo([RM, "-f", "--", f"{STUDENT_KEYS_DIR}/{login}"], sudo_password)
            except SudoAuthenticationError:
                raise
            except ShellCommandError as exc:
                # Not counted as deleted: the server offers the login again and we retry.
                failed.append(
                    {"login": login, "error": f"account removed but its SSH key was not: {exc}"}
                )
                continue

            deleted.append(login)

        total = len(logins)
        ok = len(deleted)
        return {
            "action": "DELETE_STUDENTS",
            "operation": "DELETE_STUDENTS",
            "provisioned_logins": deleted,
            "failed": failed,
            "message": f"DELETE_STUDENTS removed {ok}/{total} accounts",
        }
