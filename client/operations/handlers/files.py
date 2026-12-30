"""Course directory helpers for course operation handlers."""

from __future__ import annotations

from pathlib import Path

from config import (
	CHMOD,
	CHOWN,
	FILES_ROOT,
	MKDIR,
	MV,
	RM,
	RMDIR,
	SLUG_SEGMENT_PATTERN,
	STUDENT_LOGIN_PATTERN,
)
from operations.handlers.groups import slugify
from operations.shell import run_sudo

FILE_PERMISSION = {
	# Despite the name this is the TEAM folder mode (workspace and submission): the team group
	# writes inside. The course folder itself uses COURSE_DIR. Kept as is: renaming would touch
	# every test that pins it.
	"COURSE_GROUP_ONLY": "2770",
	# the course folder itself: course members only pass through it to reach their own folders,
	# so they get read+search but cannot create anything at this level
	"COURSE_DIR": "2750",
	"PRIVATE_USER_ONLY": "0700",
	"FIREWALL_DIR": "0750",
	"FIREWALL_FILE": "0640",
}

# Canonical folder grammars admitted under FILES_ROOT. Each tuple is a sequence
# of segment matchers applied positionally to the path parts relative to
# FILES_ROOT; "slug" and "login" are validated by pattern, any other string is
# a literal segment matched exactly.
_PATH_GRAMMARS = (
	("slug", "slug"),  # {year}/{course} — course root
	("slug", "slug", "assignments", "slug", "login"),  # assignment submission
	("slug", "slug", "projects", "slug", "slug", "workspace"),  # team workspace
	("slug", "slug", "projects", "slug", "slug", "submission"),  # team submission
	("slug", "slug", "projects", "slug", "slug", "firewall"),  # team firewall dir
	("slug", "slug", "projects", "slug", "slug", "firewall", "firewall_file"),  # firewall rule file
)

# The only filenames admitted inside a team's firewall/ directory (F9).
_FIREWALL_FILENAMES = ("iptables.rules", "hosts.allow")


def _segment_matches(matcher: str, value: str) -> bool:
	if matcher == "slug":
		return bool(SLUG_SEGMENT_PATTERN.fullmatch(value))
	if matcher == "login":
		return bool(STUDENT_LOGIN_PATTERN.fullmatch(value))
	if matcher == "firewall_file":
		return value in _FIREWALL_FILENAMES
	return matcher == value


def course_directory_path(name: str, academic_year: str) -> Path:
	course = slugify(name)
	year = slugify(academic_year)
	if not course or not year:
		raise ValueError("Cannot derive course path from empty name or academic_year")
	return Path(FILES_ROOT) / year / course


def require_under_files_root(path: Path) -> Path:
	"""Admit only the canonical folder grammars under FILES_ROOT.

	Accepts {year}/{course} course roots plus the assignment-submission,
	team-workspace, and team-submission shapes (see _PATH_GRAMMARS). Any path
	outside FILES_ROOT, of unknown depth/shape, containing traversal, or whose
	slug/login segments fail validation is rejected with ValueError.
	"""
	root = Path(FILES_ROOT)
	try:
		relative = path.resolve(strict=False).relative_to(root.resolve(strict=False))
	except ValueError as exc:
		raise ValueError(f"Path must be under {FILES_ROOT}: {path}") from exc
	parts = relative.parts
	for grammar in _PATH_GRAMMARS:
		if len(parts) != len(grammar):
			continue
		if all(_segment_matches(m, p) for m, p in zip(grammar, parts)):
			return path
	raise ValueError(f"Path is not a recognised folder shape under {FILES_ROOT}: {path}")


def _course_root(course_name: str, academic_year: str) -> Path:
	course = slugify(course_name)
	year = slugify(academic_year)
	if not course or not year:
		raise ValueError("Cannot derive path from empty course name or academic_year")
	return Path(FILES_ROOT) / year / course


def assignment_submission_path(
	course_name: str, academic_year: str, assignment_name: str, login: str
) -> Path:
	"""Private per-student assignment drop: <root>/assignments/<slug>/<login>."""
	assignment = slugify(assignment_name)
	if not assignment:
		raise ValueError("Cannot derive path from empty assignment name")
	path = _course_root(course_name, academic_year) / "assignments" / assignment / login
	return require_under_files_root(path)


def team_workspace_path(
	course_name: str, academic_year: str, project_name: str, team_name: str
) -> Path:
	"""Shared team workspace: <root>/projects/<slug>/<team-slug>/workspace."""
	return require_under_files_root(_team_root(course_name, academic_year, project_name, team_name) / "workspace")


def team_submission_path(
	course_name: str, academic_year: str, project_name: str, team_name: str
) -> Path:
	"""Shared team submission: <root>/projects/<slug>/<team-slug>/submission."""
	return require_under_files_root(_team_root(course_name, academic_year, project_name, team_name) / "submission")

def firewall_dir_path(
	course_name: str, academic_year: str, project_name: str, team_name: str
) -> Path:
	"""Team firewall dir: <root>/projects/<slug>/<team-slug>/firewall."""
	return require_under_files_root(_team_root(course_name, academic_year, project_name, team_name) / "firewall")

def firewall_rules_path(
	course_name: str, academic_year: str, project_name: str, team_name: str, filename: str
) -> Path:
	"""A single firewall rule file (iptables.rules or hosts.allow) under the team firewall dir."""
	return require_under_files_root(
		_team_root(course_name, academic_year, project_name, team_name) / "firewall" / filename
	)


def _team_root(
	course_name: str, academic_year: str, project_name: str, team_name: str
) -> Path:
	project = slugify(project_name)
	team = slugify(team_name)
	if not project or not team:
		raise ValueError("Cannot derive path from empty project or team name")
	return _course_root(course_name, academic_year) / "projects" / project / team


class CourseDirectoryManager:
	"""Create, rename, and delete course directories under FILES_ROOT."""

	def create(self, path: Path, *, group_name: str, sudo_password: str) -> dict:
		path = require_under_files_root(path)
		if path.is_dir():
			raise RuntimeError(f"Directory already exists: {path}")
		run_sudo([MKDIR, "-p", str(path)], sudo_password)
		self._secure(path, group_name, sudo_password)
		return {"action": "CREATE", "path": str(path), "message": f"Directory {path} created successfully"}

	def delete(self, path: Path, *, sudo_password: str) -> dict:
		path = require_under_files_root(path)
		if not path.is_dir():
			raise RuntimeError(f"Directory does not exist: {path}")
		run_sudo([RM, "-rf", str(path)], sudo_password)
		self._rmdir_if_empty(path.parent, sudo_password)
		return {"action": "DELETE", "path": str(path), "message": f"Directory {path} deleted successfully"}

	def rename(
		self,
		old_path: Path,
		new_path: Path,
		*,
		group_name: str,
		sudo_password: str,
	) -> dict:
		old_path = require_under_files_root(old_path)
		new_path = require_under_files_root(new_path)
		if old_path == new_path:
			return {
				"action": "RENAME",
				"path": str(new_path),
				"previous_path": str(old_path),
				"message": f"Directory {old_path} already has the requested path",
			}
		if not old_path.is_dir():
			raise RuntimeError(f"Directory does not exist: {old_path}")
		if new_path.is_dir():
			raise RuntimeError(f"Directory already exists: {new_path}")
		run_sudo([MKDIR, "-p", str(new_path.parent)], sudo_password)
		run_sudo([MV, str(old_path), str(new_path)], sudo_password)
		self._secure(new_path, group_name, sudo_password)
		self._rmdir_if_empty(old_path.parent, sudo_password)
		return {
			"action": "RENAME",
			"path": str(new_path),
			"previous_path": str(old_path),
			"message": f"Directory {old_path} renamed to {new_path}",
		}

	@staticmethod
	def _secure(path: Path, group_name: str, sudo_password: str) -> None:
		run_sudo([CHOWN, f"root:{group_name}", str(path)], sudo_password)
		run_sudo([CHMOD, FILE_PERMISSION["COURSE_DIR"], str(path)], sudo_password)

	@staticmethod
	def _rmdir_if_empty(year_dir: Path, sudo_password: str) -> None:
		root = Path(FILES_ROOT)
		try:
			year_dir.resolve(strict=False).relative_to(root.resolve(strict=False))
		except ValueError:
			return
		if year_dir == root or not year_dir.is_dir() or any(year_dir.iterdir()):
			return
		run_sudo([RMDIR, str(year_dir)], sudo_password)
