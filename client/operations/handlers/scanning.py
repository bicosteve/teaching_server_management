"""Handler for SCAN_SUBMISSIONS server operations — read-only submission scan.

Lists the F8-provisioned folder tree and reports which assignment and team
submission folders are present + non-empty, with the newest content mtime.
It is purely read-only: no ``sudo``, no ``mkdir``/``chown``/``chmod``. A folder
that is absent or empty is reported as not submitted, never an error (mirrors
``ProvisionFoldersHandler``'s skip-not-fail stance).

Each result is keyed on the <em>stable id</em> the server put in the scan block
(assignment / project / team UUID, plus the student login within an assignment)
so the server attributes each folder to the exact DB row despite one-way
slugging. Paths are resolved through the same ``require_under_files_root``
grammars F8 uses, so no un-validated segment ever reaches a filesystem call.
"""

from __future__ import annotations

import os
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

from config import STUDENT_LOGIN_PATTERN
from operations.base import OperationHandler
from operations.handlers.courses import require_str
from operations.handlers.files import (
    assignment_submission_path,
    team_submission_path,
)
from operations.shell import run_sudo  # imported for test symmetry; never called


class SubmissionScanHandler(OperationHandler):
    """Read-only scan of a course's submission folders (SCAN_SUBMISSIONS)."""

    def validate(self, params: dict[str, Any]) -> None:
        scan = params.get("scan")
        if not isinstance(scan, dict):
            raise ValueError("Missing or invalid scan block")

        require_str(scan, "course_name")
        require_str(scan, "academic_year")

        assignments = scan.get("assignments")
        if not isinstance(assignments, list):
            raise ValueError("scan.assignments must be a list")
        for idx, assignment in enumerate(assignments):
            if not isinstance(assignment, dict):
                raise ValueError(f"Assignment at index {idx} is not a dict")
            require_str(assignment, "id")
            if not isinstance(assignment.get("name"), str) or not assignment["name"].strip():
                raise ValueError(f"Assignment at index {idx} has an invalid name")
            self._validate_logins(assignment.get("logins"), f"assignment {idx}")

        projects = scan.get("projects")
        if not isinstance(projects, list):
            raise ValueError("scan.projects must be a list")
        for idx, project in enumerate(projects):
            if not isinstance(project, dict):
                raise ValueError(f"Project at index {idx} is not a dict")
            require_str(project, "id")
            if not isinstance(project.get("name"), str) or not project["name"].strip():
                raise ValueError(f"Project at index {idx} has an invalid name")
            teams = project.get("teams")
            if not isinstance(teams, list):
                raise ValueError(f"Project at index {idx} has an invalid teams list")
            for team_idx, team in enumerate(teams):
                if not isinstance(team, dict):
                    raise ValueError(f"Team {team_idx} of project {idx} is not a dict")
                require_str(team, "id")
                team_name = team.get("team_name")
                if not isinstance(team_name, str) or not team_name.strip():
                    raise ValueError(
                        f"Team {team_idx} of project {idx} has an invalid team_name"
                    )

    @staticmethod
    def _validate_logins(logins: Any, where: str) -> None:
        if not isinstance(logins, list):
            raise ValueError(f"logins for {where} must be a list")
        for login in logins:
            if not isinstance(login, str) or not STUDENT_LOGIN_PATTERN.fullmatch(login):
                raise ValueError(f"Invalid login in {where}: {login!r}")

    def execute(self, params: dict[str, Any], *, sudo_password: str) -> dict:
        # sudo_password is accepted for dispatcher symmetry but never used: the scan is
        # read-only, so the account running the client has to be able to read the folders.
        scan = params["scan"]
        course_name = scan["course_name"]
        academic_year = scan["academic_year"]

        results: list[dict[str, Any]] = []
        # folders we could not look into. They get no result entry at all, so the server keeps
        # whatever it recorded before instead of being told "not submitted".
        unreadable: list[str] = []

        for assignment in scan.get("assignments", []):
            assignment_id = assignment["id"]
            name = assignment["name"]
            for login in assignment.get("logins", []):
                path = assignment_submission_path(course_name, academic_year, name, login)
                submitted, submitted_at = self._scan(path)
                if submitted is None:
                    unreadable.append(str(path))
                    continue
                results.append(
                    {
                        "track": "assignment",
                        "assignment_id": assignment_id,
                        "student_login": login,
                        "submitted": submitted,
                        "submitted_at": submitted_at,
                        "storage_path": str(path),
                    }
                )

        for project in scan.get("projects", []):
            project_id = project["id"]
            project_name = project["name"]
            for team in project.get("teams", []):
                team_id = team["id"]
                team_name = team["team_name"]
                path = team_submission_path(course_name, academic_year, project_name, team_name)
                submitted, submitted_at = self._scan(path)
                if submitted is None:
                    unreadable.append(str(path))
                    continue
                results.append(
                    {
                        "track": "project",
                        "project_id": project_id,
                        "team_id": team_id,
                        "submitted": submitted,
                        "submitted_at": submitted_at,
                        "storage_path": str(path),
                    }
                )

        if unreadable and not results:
            # Nothing could be checked, so don't pretend the scan worked.
            raise RuntimeError(
                f"None of the {len(unreadable)} submission folder(s) could be read "
                f"(permission denied or I/O error), for example {unreadable[0]}. "
                "Run the scan from an account that can read them, such as root. "
                "The stored submissions were left unchanged."
            )

        return {
            "operation": "SCAN_SUBMISSIONS",
            "results": results,
            "unreadable": unreadable,
            "message": self._summary(results, unreadable),
        }

    @staticmethod
    def _scan(path: Path) -> tuple[bool | None, str | None]:
        """Read-only: True + newest content mtime if the folder is non-empty.

        Returns (None, None) when the folder cannot be read (permission denied, I/O error).
        That is "unknown", not "not submitted": the server clears the stored submission for
        every ``submitted: false`` entry, so reporting an unreadable folder as not submitted
        would erase a submission that was recorded earlier.
        """
        newest: float | None = None
        unreadable_entries = 0
        try:
            with os.scandir(str(path)) as entries:
                for entry in entries:
                    try:
                        mtime = entry.stat().st_mtime
                    except OSError:
                        unreadable_entries += 1
                        continue
                    if newest is None or mtime > newest:
                        newest = mtime
        except (FileNotFoundError, NotADirectoryError):
            # not provisioned yet: nothing has been submitted
            return False, None
        except OSError:
            return None, None
        if newest is None:
            # empty folder, unless we simply could not look at what is inside it
            return (None, None) if unreadable_entries else (False, None)
        submitted_at = datetime.fromtimestamp(newest, tz=timezone.utc).isoformat()
        return True, submitted_at

    @staticmethod
    def _summary(results: list[dict[str, Any]], unreadable: list[str]) -> str:
        submitted = sum(1 for r in results if r.get("submitted"))
        message = f"Scanned {len(results)} folder(s); {submitted} submitted."
        if unreadable:
            message += f" {len(unreadable)} folder(s) could not be read and were left unchanged."
        return message
