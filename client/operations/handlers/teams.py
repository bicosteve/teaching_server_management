"""Handler for IMPORT_TEAMS server operations — per-team OS group provisioning.

Creates one Linux group per team (``groupadd``) and adds each member to it
(``usermod -aG``, append-only). Mirrors ``StudentImportHandler`` for argv
construction, failure isolation, and exception handling.
"""

from __future__ import annotations

from typing import Any

from config import (
    GETENT,
    GROUP_LOOKUP_TIMEOUT,
    GROUPADD,
    STUDENT_LOGIN_PATTERN,
    USERMOD,
)
from operations.base import OperationHandler
from operations.handlers.courses import require_str
from operations.handlers.groups import team_group_name
from operations.shell import (
    ShellCommandError,
    SudoAuthenticationError,
    run_command,
    run_sudo,
)


class TeamImportHandler(OperationHandler):
    """Provision one Linux group per team and add members in an IMPORT_TEAMS op."""

    def validate(self, params: dict[str, Any]) -> None:
        provisioning = params.get("provisioning")
        if not isinstance(provisioning, dict):
            raise ValueError("Missing or invalid provisioning block")

        course_name = require_str(provisioning, "course_name")
        academic_year = require_str(provisioning, "academic_year")

        teams = provisioning.get("teams")
        if not isinstance(teams, list) or not teams:
            raise ValueError("provisioning.teams must be a non-empty list")

        for idx, team in enumerate(teams):
            if not isinstance(team, dict):
                raise ValueError(f"Team at index {idx} is not a dict")

            team_name = team.get("team_name")
            if not isinstance(team_name, str) or not team_name.strip():
                raise ValueError(f"Team at index {idx} has an invalid team_name")

            members = team.get("members")
            if not isinstance(members, list):
                raise ValueError(f"Team at index {idx} has an invalid members list")

            for member_idx, member in enumerate(members):
                if not isinstance(member, dict):
                    raise ValueError(
                        f"Member {member_idx} of team {idx} is not a dict"
                    )
                login = member.get("login")
                if not isinstance(login, str) or not STUDENT_LOGIN_PATTERN.fullmatch(
                    login
                ):
                    raise ValueError(
                        f"Member {member_idx} of team {idx} has an invalid login: "
                        f"{login!r}"
                    )

            # Validates derivability of the per-team group name (raises ValueError).
            team_group_name(course_name, academic_year, team_name)

    def execute(self, params: dict[str, Any], *, sudo_password: str) -> dict:
        provisioning = params["provisioning"]
        course_name = provisioning["course_name"]
        academic_year = provisioning["academic_year"]
        teams: list[dict[str, Any]] = provisioning["teams"]

        provisioned_logins: list[str] = []
        failed: list[dict[str, str]] = []

        for team in teams:
            team_name = team["team_name"]

            # Per-team isolation: a group-creation ShellCommandError for one
            # team must not abort the others or discard partial results. A
            # SudoAuthenticationError is systemic and still re-raises below.
            try:
                # Only derived group names reach the command line, never raw team_name.
                group = team_group_name(course_name, academic_year, team_name)

                # Idempotent: skip groupadd if the group already exists.
                group_exists = (
                    run_command(
                        [GETENT, "group", group], timeout=GROUP_LOOKUP_TIMEOUT
                    ).returncode
                    == 0
                )
                if not group_exists:
                    run_sudo([GROUPADD, group], sudo_password)
            except SudoAuthenticationError:
                raise
            except ShellCommandError as exc:
                failed.append({"team": team_name, "error": str(exc)})
                continue

            for member in team["members"]:
                login = member["login"]

                # Defense in depth: re-validate before placing on a command line.
                if not STUDENT_LOGIN_PATTERN.fullmatch(login):
                    failed.append(
                        {"login": login, "error": f"Invalid login: {login!r}"}
                    )
                    continue

                try:
                    run_sudo([USERMOD, "-aG", group, login], sudo_password)
                except SudoAuthenticationError:
                    raise
                except ShellCommandError as exc:
                    failed.append({"login": login, "error": str(exc)})
                    continue

                provisioned_logins.append(login)

        return {
            "operation": "IMPORT_TEAMS",
            "provisioned_logins": provisioned_logins,
            "failed": failed,
        }
