"""WRITE_FIREWALL_RULES handler (F9).

A teacher/TA submits a team's ``iptables`` and ``hosts.allow`` rule texts on
the server; the server validates and stores them (source of truth) and enqueues
a ``WRITE_FIREWALL_RULES`` operation whose flat payload carries the team path
context plus the two validated rule texts. This handler writes those two
root-owned text files under the team's ``firewall/`` directory.

Safety:
  * Rule text is written via ``sudo tee`` reading **stdin** — it never appears
    in argv, so no rule text can be interpreted as a shell token.
  * The derived file paths are validated against the firewall grammar
    (``require_under_files_root``), so a crafted team/project name cannot escape
    the team's ``firewall/`` directory.
  * An empty field writes an **empty file** (not an absent one), so on-disk
    mirrors the DB.
  * Files end ``0640 root:<team-group>``; the ``firewall/`` dir is
    ``0750 root:<team-group>``.
"""

from __future__ import annotations

from typing import Any

from config import (
	CHMOD,
	CHOWN,
	GETENT,
	GROUP_LOOKUP_TIMEOUT,
	MKDIR,
	TEE,
)
from operations.base import OperationHandler
from operations.handlers.courses import require_str
from operations.handlers.files import (
	FILE_PERMISSION,
	firewall_dir_path,
	firewall_rules_path,
)
from operations.handlers.groups import team_group_name
from operations.shell import run_command, run_sudo, run_sudo_with_content


class FirewallRulesHandler(OperationHandler):
	"""Write a team's two firewall rule files from a WRITE_FIREWALL_RULES op."""

	def validate(self, params: dict[str, Any]) -> None:
		require_str(params, "team_id")
		require_str(params, "course_name")
		require_str(params, "academic_year")
		require_str(params, "project_name")
		require_str(params, "team_name")
		# Rule texts may be empty (a team may clear its rules); require the keys.
		if not isinstance(params.get("iptables_rules"), str):
			raise ValueError("Missing or invalid iptables_rules")
		if not isinstance(params.get("hosts_allow"), str):
			raise ValueError("Missing or invalid hosts_allow")

	def execute(self, params: dict[str, Any], *, sudo_password: str) -> dict:
		course_name = require_str(params, "course_name")
		academic_year = require_str(params, "academic_year")
		project_name = require_str(params, "project_name")
		team_name = require_str(params, "team_name")
		team_id = require_str(params, "team_id")
		iptables_rules = params.get("iptables_rules") or ""
		hosts_allow = params.get("hosts_allow") or ""

		group = team_group_name(course_name, academic_year, team_name)
		if not self._group_exists(group):
			raise ValueError(f"no linux group {group!r} for team {team_name!r}")

		# Paths are grammar-validated (traversal-guarded) on derivation.
		directory = firewall_dir_path(course_name, academic_year, project_name, team_name)
		iptables_path = firewall_rules_path(
			course_name, academic_year, project_name, team_name, "iptables.rules"
		)
		hosts_path = firewall_rules_path(
			course_name, academic_year, project_name, team_name, "hosts.allow"
		)

		# Directory: root-owned, group-readable, 0750.
		dir_str = str(directory)
		run_sudo([MKDIR, "-p", dir_str], sudo_password)
		run_sudo([CHOWN, f"root:{group}", dir_str], sudo_password)
		run_sudo([CHMOD, FILE_PERMISSION["FIREWALL_DIR"], dir_str], sudo_password)

		written = []
		for path, content in ((iptables_path, iptables_rules), (hosts_path, hosts_allow)):
			path_str = str(path)
			# Content travels on stdin to tee; never in argv.
			run_sudo_with_content([TEE, path_str], sudo_password, content)
			run_sudo([CHOWN, f"root:{group}", path_str], sudo_password)
			run_sudo([CHMOD, FILE_PERMISSION["FIREWALL_FILE"], path_str], sudo_password)
			written.append(path_str)

		return {
			"operation": "WRITE_FIREWALL_RULES",
			"team_id": team_id,
			"written": written,
			"message": f"Wrote {len(written)} firewall file(s) for team {team_name!r}",
		}

	@staticmethod
	def _group_exists(group: str) -> bool:
		return (
			run_command([GETENT, "group", group], timeout=GROUP_LOOKUP_TIMEOUT).returncode
			== 0
		)
