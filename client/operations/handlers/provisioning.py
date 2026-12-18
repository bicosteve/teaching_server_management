"""Handler for PROVISION_FOLDERS server operations — course folder tree.

Creates a course's canonical on-disk folder tree: a private per-student drop
per assignment (``0700``, ``<login>:<login>``) and a shared workspace +
submission directory per team (``2770`` setgid, ``root:<team-group>``).

Standalone of CourseDirectoryManager (whose ``create`` raises on an existing
directory): this handler does its own ``mkdir -p`` plus an unconditional
re-``chown``/re-``chmod`` so re-running provisions nothing new and errors on
nothing (idempotent). A folder whose Linux user (or team group) is missing is
skipped and recorded in ``failed``; the run continues. Mirrors
``TeamImportHandler`` for argv construction and failure isolation.
"""

from __future__ import annotations

from typing import Any

from config import (
	CHMOD,
	CHOWN,
	GETENT,
	GROUP_LOOKUP_TIMEOUT,
	MKDIR,
	STUDENT_LOGIN_PATTERN,
)
from operations.base import OperationHandler
from operations.handlers.courses import require_str
from operations.handlers.files import (
	FILE_PERMISSION,
	assignment_submission_path,
	team_submission_path,
	team_workspace_path,
)
from operations.handlers.groups import team_group_name
from operations.shell import (
	ShellCommandError,
	SudoAuthenticationError,
	run_command,
	run_sudo,
)


class ProvisionFoldersHandler(OperationHandler):
	"""Create a course's folder tree in a PROVISION_FOLDERS op (idempotent)."""

	def validate(self, params: dict[str, Any]) -> None:
		provisioning = params.get("provisioning")
		if not isinstance(provisioning, dict):
			raise ValueError("Missing or invalid provisioning block")

		require_str(provisioning, "course_name")
		require_str(provisioning, "academic_year")

		assignments = provisioning.get("assignments")
		if not isinstance(assignments, list):
			raise ValueError("provisioning.assignments must be a list")
		for idx, assignment in enumerate(assignments):
			if not isinstance(assignment, dict):
				raise ValueError(f"Assignment at index {idx} is not a dict")
			if not isinstance(assignment.get("name"), str) or not assignment["name"].strip():
				raise ValueError(f"Assignment at index {idx} has an invalid name")
			self._validate_logins(assignment.get("logins"), f"assignment {idx}")

		projects = provisioning.get("projects")
		if not isinstance(projects, list):
			raise ValueError("provisioning.projects must be a list")
		for idx, project in enumerate(projects):
			if not isinstance(project, dict):
				raise ValueError(f"Project at index {idx} is not a dict")
			if not isinstance(project.get("name"), str) or not project["name"].strip():
				raise ValueError(f"Project at index {idx} has an invalid name")
			teams = project.get("teams")
			if not isinstance(teams, list):
				raise ValueError(f"Project at index {idx} has an invalid teams list")
			for team_idx, team in enumerate(teams):
				if not isinstance(team, dict):
					raise ValueError(f"Team {team_idx} of project {idx} is not a dict")
				team_name = team.get("team_name")
				if not isinstance(team_name, str) or not team_name.strip():
					raise ValueError(
						f"Team {team_idx} of project {idx} has an invalid team_name"
					)
				self._validate_logins(
					team.get("logins"), f"team {team_idx} of project {idx}"
				)

	@staticmethod
	def _validate_logins(logins: Any, where: str) -> None:
		if not isinstance(logins, list):
			raise ValueError(f"logins for {where} must be a list")
		for login in logins:
			if not isinstance(login, str) or not STUDENT_LOGIN_PATTERN.fullmatch(login):
				raise ValueError(f"Invalid login in {where}: {login!r}")

	def execute(self, params: dict[str, Any], *, sudo_password: str) -> dict:
		provisioning = params["provisioning"]
		course_name = provisioning["course_name"]
		academic_year = provisioning["academic_year"]

		provisioned_logins: list[str] = []
		# `failed` holds INTENDED skips (missing linux user/group) — these keep
		# the op COMPLETED and idempotent re-runs safe. `errors` holds HARD
		# failures (mkdir/chown/chmod raised: EPERM, disk full, ...) which must
		# flip the op to FAILED so a genuinely broken run isn't reported as
		# success.
		failed: list[dict[str, str]] = []
		errors: list[dict[str, str]] = []
		created = 0

		for assignment in provisioning.get("assignments", []):
			name = assignment["name"]
			for login in assignment.get("logins", []):
				if not STUDENT_LOGIN_PATTERN.fullmatch(login):
					failed.append({"login": login, "error": f"Invalid login: {login!r}"})
					continue
				if not self._user_exists(login):
					failed.append(
						{
							"login": login,
							"error": f"assignments/{name}: no linux user {login!r} — skipped",
						}
					)
					continue
				try:
					path = str(
						assignment_submission_path(course_name, academic_year, name, login)
					)
					run_sudo([MKDIR, "-p", path], sudo_password)
					run_sudo([CHOWN, f"{login}:{login}", path], sudo_password)
					run_sudo(
						[CHMOD, FILE_PERMISSION["PRIVATE_USER_ONLY"], path], sudo_password
					)
				except SudoAuthenticationError:
					raise
				except (ShellCommandError, ValueError) as exc:
					errors.append({"login": login, "error": str(exc)})
					continue
				created += 1
				if login not in provisioned_logins:
					provisioned_logins.append(login)

		for project in provisioning.get("projects", []):
			project_name = project["name"]
			for team in project.get("teams", []):
				team_name = team["team_name"]
				try:
					group = team_group_name(course_name, academic_year, team_name)
				except ValueError as exc:
					errors.append({"team": team_name, "error": str(exc)})
					continue
				if not self._group_exists(group):
					failed.append(
						{
							"team": team_name,
							"error": f"no linux group {group!r} — skipped",
						}
					)
					continue
				try:
					for path in (
						str(team_workspace_path(course_name, academic_year, project_name, team_name)),
						str(team_submission_path(course_name, academic_year, project_name, team_name)),
					):
						run_sudo([MKDIR, "-p", path], sudo_password)
						run_sudo([CHOWN, f"root:{group}", path], sudo_password)
						run_sudo(
							[CHMOD, FILE_PERMISSION["COURSE_GROUP_ONLY"], path], sudo_password
						)
						created += 1
				except SudoAuthenticationError:
					raise
				except (ShellCommandError, ValueError) as exc:
					errors.append({"team": team_name, "error": str(exc)})
					continue
				for login in team.get("logins", []):
					if login not in provisioned_logins:
						provisioned_logins.append(login)

		message = self._summary(created, failed, errors)
		return {
			"operation": "PROVISION_FOLDERS",
			"success": not errors,
			"provisioned_logins": provisioned_logins,
			"failed": failed,
			"errors": errors,
			"message": message,
		}

	@staticmethod
	def _user_exists(login: str) -> bool:
		return (
			run_command([GETENT, "passwd", login], timeout=GROUP_LOOKUP_TIMEOUT).returncode
			== 0
		)

	@staticmethod
	def _group_exists(group: str) -> bool:
		return (
			run_command([GETENT, "group", group], timeout=GROUP_LOOKUP_TIMEOUT).returncode
			== 0
		)

	@staticmethod
	def _summary(
		created: int,
		failed: list[dict[str, str]],
		errors: list[dict[str, str]],
	) -> str:
		parts = [f"{created} folder(s) created"]
		if failed:
			details = "; ".join(f.get("error", "") for f in failed)
			parts.append(f"{len(failed)} skipped: {details}")
		if errors:
			details = "; ".join(e.get("error", "") for e in errors)
			parts.append(f"{len(errors)} failed: {details}")
		return ". ".join(parts)
