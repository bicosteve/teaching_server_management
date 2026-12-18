"""Tests for the widened require_under_files_root guard (F8 Task 1)."""

from __future__ import annotations

from pathlib import Path

import pytest

from config import FILES_ROOT
from operations.handlers.files import (
    assignment_submission_path,
    firewall_dir_path,
    firewall_rules_path,
    require_under_files_root,
    team_submission_path,
    team_workspace_path,
)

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


# --- Task 2: canonical path helpers ---


def test_assignment_submission_path():
    assert assignment_submission_path("PA1", "2026/2027", "Lab 1", "ann") == (
        ROOT / "2026-2027" / "pa1" / "assignments" / "lab-1" / "ann"
    )


def test_team_workspace_path():
    assert team_workspace_path("PA1", "2026/2027", "Proj A", "Alpha Team") == (
        ROOT / "2026-2027" / "pa1" / "projects" / "proj-a" / "alpha-team" / "workspace"
    )


def test_team_submission_path():
    assert team_submission_path("PA1", "2026/2027", "Proj A", "Alpha Team") == (
        ROOT / "2026-2027" / "pa1" / "projects" / "proj-a" / "alpha-team" / "submission"
    )


def test_helper_rejects_empty_slug():
    with pytest.raises(ValueError):
        assignment_submission_path("", "2026/2027", "Lab 1", "ann")


def test_helper_result_validated_under_root():
    # Each helper's output passes the guard (it is validated internally).
    assert require_under_files_root(
        assignment_submission_path("PA1", "2026/2027", "Lab 1", "ann")
    )
    assert require_under_files_root(
        team_workspace_path("PA1", "2026/2027", "Proj A", "Alpha Team")
    )
    assert require_under_files_root(
        team_submission_path("PA1", "2026/2027", "Proj A", "Alpha Team")
    )


# --- F9: firewall/ grammar + helpers ---


def test_firewall_dir_path_valid():
    assert firewall_dir_path("PA1", "2026/2027", "Proj A", "Alpha Team") == (
        ROOT / "2026-2027" / "pa1" / "projects" / "proj-a" / "alpha-team" / "firewall"
    )


def test_firewall_rules_path_valid():
    for filename in ("iptables.rules", "hosts.allow"):
        assert firewall_rules_path("PA1", "2026/2027", "Proj A", "Alpha Team", filename) == (
            ROOT / "2026-2027" / "pa1" / "projects" / "proj-a" / "alpha-team" / "firewall" / filename
        )


def test_firewall_rules_path_rejects_bad_filename():
    with pytest.raises(ValueError):
        firewall_rules_path("PA1", "2026/2027", "Proj A", "Alpha Team", "evil.sh")


def test_firewall_rules_path_rejects_traversal():
    with pytest.raises(ValueError):
        firewall_rules_path("PA1", "2026/2027", "Proj A", "Alpha Team", "..")


def test_existing_grammars_still_accept():
    assert require_under_files_root(
        team_workspace_path("PA1", "2026/2027", "Proj A", "Alpha Team")
    )
    assert require_under_files_root(
        team_submission_path("PA1", "2026/2027", "Proj A", "Alpha Team")
    )
