"""Tests for the widened require_under_files_root guard (F8 Task 1)."""

from __future__ import annotations

from pathlib import Path

import pytest

from config import FILES_ROOT
from operations.handlers.files import require_under_files_root

ROOT = Path(FILES_ROOT)


def test_accepts_course_root():
    path = ROOT / "2026-2027" / "pa1"
    assert require_under_files_root(path) == path


def test_accepts_assignment_submission():
    path = ROOT / "2026-2027" / "pa1" / "assignments" / "lab-1" / "ann"
    assert require_under_files_root(path) == path


def test_accepts_team_workspace():
    path = ROOT / "2026-2027" / "pa1" / "projects" / "proj-a" / "alpha-team" / "workspace"
    assert require_under_files_root(path) == path


def test_accepts_team_submission():
    path = ROOT / "2026-2027" / "pa1" / "projects" / "proj-a" / "alpha-team" / "submission"
    assert require_under_files_root(path) == path


def test_accepts_leading_digit_slug():
    path = ROOT / "2026-2027" / "3d-graphics"
    assert require_under_files_root(path) == path


def test_rejects_traversal_escaping_root():
    # Enough ".." segments to climb above FILES_ROOT escapes the root entirely.
    with pytest.raises(ValueError):
        require_under_files_root(ROOT / "2026-2027" / ".." / ".." / ".." / "etc")


def test_rejects_unknown_depth():
    with pytest.raises(ValueError):
        require_under_files_root(
            ROOT / "2026-2027" / "pa1" / "assignments" / "lab-1" / "ann" / "extra"
        )


def test_rejects_wrong_literal():
    with pytest.raises(ValueError):
        require_under_files_root(
            ROOT / "2026-2027" / "pa1" / "homework" / "lab-1" / "ann"
        )


def test_rejects_bad_login_segment():
    with pytest.raises(ValueError):
        require_under_files_root(
            ROOT / "2026-2027" / "pa1" / "assignments" / "lab-1" / "-bad"
        )


def test_rejects_outside_root():
    with pytest.raises(ValueError):
        require_under_files_root(Path("/etc/passwd"))
