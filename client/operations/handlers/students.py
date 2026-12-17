"""Handler for IMPORT_STUDENTS server operations — per-student OS provisioning."""

from __future__ import annotations

from typing import Any

from config import (
    GETENT,
    GROUP_LOOKUP_TIMEOUT,
    STUDENT_LOGIN_PATTERN,
    USERADD,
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


class StudentImportHandler(OperationHandler):
    """Provision OS accounts for imported students in an IMPORT_STUDENTS operation."""

    def validate(self, params: dict[str, Any]) -> None:
        provisioning = params.get("provisioning")
        if not isinstance(provisioning, dict):
            raise ValueError("Missing or invalid provisioning block")

        name = require_str(provisioning, "name")
        require_str(provisioning, "academic_year")

        students = provisioning.get("students")
        if not isinstance(students, list) or not students:
            raise ValueError("provisioning.students must be a non-empty list")

        for idx, student in enumerate(students):
            if not isinstance(student, dict):
                raise ValueError(f"Student at index {idx} is not a dict")
            login = student.get("login")
            if not isinstance(login, str) or not STUDENT_LOGIN_PATTERN.fullmatch(login):
                raise ValueError(
                    f"Student at index {idx} has an invalid login: {login!r}"
                )

        # Also validates name/year through course_group_name derivation.
        course_group_name(name, provisioning["academic_year"])

    def execute(
        self, params: dict[str, Any], *, sudo_password: str
    ) -> dict:
        provisioning = params["provisioning"]
        group = course_group_name(
            provisioning["name"], provisioning["academic_year"]
        )

        # Hard-fail if course group doesn't exist yet.
        group_check = run_command(
            [GETENT, "group", group], timeout=GROUP_LOOKUP_TIMEOUT
        )
        if group_check.returncode != 0:
            raise RuntimeError(
                f"Course group {group} not provisioned yet — "
                f"approve/run course creation first"
            )

        students: list[dict[str, Any]] = provisioning["students"]
        provisioned_logins: list[str] = []
        failed: list[dict[str, str]] = []

        for student in students:
            login = student["login"]

            # Check if OS user already exists (idempotent).
            user_exists = (
                run_command(
                    [GETENT, "passwd", login], timeout=GROUP_LOOKUP_TIMEOUT
                ).returncode
                == 0
            )

            if not user_exists:
                try:
                    run_sudo(
                        [USERADD, "-M", "-s", "/usr/sbin/nologin", login],
                        sudo_password,
                    )
                except SudoAuthenticationError:
                    raise
                except ShellCommandError as exc:
                    failed.append({"login": login, "error": str(exc)})
                    continue

            # Add to course group (always, even for existing users).
            try:
                run_sudo(
                    [USERMOD, "-aG", group, login],
                    sudo_password,
                )
            except SudoAuthenticationError:
                raise
            except ShellCommandError as exc:
                failed.append({"login": login, "error": str(exc)})
                continue

            provisioned_logins.append(login)

        total = len(students)
        ok = len(provisioned_logins)
        return {
            "action": "IMPORT_STUDENTS",
            "operation": "IMPORT_STUDENTS",
            "provisioned_logins": provisioned_logins,
            "failed": failed,
            "message": f"IMPORT_STUDENTS provisioned {ok}/{total} students",
        }
