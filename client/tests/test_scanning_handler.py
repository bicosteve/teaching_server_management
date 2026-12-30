"""Tests for the SCAN_SUBMISSIONS client handler (F11 Task 4).

The scan is read-only: it lists the F8-provisioned folder tree (no sudo, no
mkdir/chown/chmod) and reports which assignment/team submission folders are
present + non-empty, keyed on the stable ids from the server-provided block.
"""

from __future__ import annotations

from types import SimpleNamespace
from unittest.mock import patch

import pytest

from operations.dispatcher import OperationDispatcher
from operations.handlers.scanning import SubmissionScanHandler


ASSIGNMENT_ID = "11111111-1111-1111-1111-111111111111"
PROJECT_ID = "22222222-2222-2222-2222-222222222222"
TEAM_ID = "33333333-3333-3333-3333-333333333333"


@pytest.fixture
def handler() -> SubmissionScanHandler:
    return SubmissionScanHandler()


@pytest.fixture
def assignment_params() -> dict:
    return {
        "scan": {
            "course_name": "PA1",
            "academic_year": "2026/2027",
            "assignments": [
                {"id": ASSIGNMENT_ID, "name": "Lab 1", "logins": ["ann"]}
            ],
            "projects": [],
        }
    }


@pytest.fixture
def project_params() -> dict:
    return {
        "scan": {
            "course_name": "PA1",
            "academic_year": "2026/2027",
            "assignments": [],
            "projects": [
                {
                    "id": PROJECT_ID,
                    "name": "Proj A",
                    "teams": [{"id": TEAM_ID, "team_name": "Alpha Team"}],
                }
            ],
        }
    }


def _entry(mtime: float):
    return SimpleNamespace(stat=lambda: SimpleNamespace(st_mtime=mtime))


def _result_for(result: dict, key: str, value: str) -> dict | None:
    for row in result["results"]:
        if row.get(key) == value:
            return row
    return None


def test_nonempty_folder_is_submitted(handler, assignment_params):
    with patch("operations.handlers.scanning.os.scandir") as scandir:
        scandir.return_value.__enter__.return_value = [_entry(1_700_000_000.0)]
        result = handler.execute(assignment_params, sudo_password="unused")

    row = _result_for(result, "assignment_id", ASSIGNMENT_ID)
    assert row is not None
    assert row["submitted"] is True
    assert row["student_login"] == "ann"
    assert row["submitted_at"] is not None


def test_empty_folder_not_submitted(handler, assignment_params):
    with patch("operations.handlers.scanning.os.scandir") as scandir:
        scandir.return_value.__enter__.return_value = []
        result = handler.execute(assignment_params, sudo_password="unused")

    row = _result_for(result, "assignment_id", ASSIGNMENT_ID)
    assert row is not None
    assert row["submitted"] is False


def test_absent_folder_not_submitted(handler, assignment_params):
    with patch("operations.handlers.scanning.os.scandir", side_effect=FileNotFoundError):
        result = handler.execute(assignment_params, sudo_password="unused")

    row = _result_for(result, "assignment_id", ASSIGNMENT_ID)
    assert row is not None
    assert row["submitted"] is False


def test_team_result_keys_on_stable_id(handler, project_params):
    with patch("operations.handlers.scanning.os.scandir") as scandir:
        scandir.return_value.__enter__.return_value = [_entry(1_700_000_000.0)]
        result = handler.execute(project_params, sudo_password="unused")

    row = _result_for(result, "team_id", TEAM_ID)
    assert row is not None
    assert row["project_id"] == PROJECT_ID
    assert row["submitted"] is True


def test_no_sudo_used(handler, assignment_params):
    with patch("operations.handlers.scanning.run_sudo") as run_sudo, patch(
        "operations.handlers.scanning.os.scandir"
    ) as scandir:
        scandir.return_value.__enter__.return_value = [_entry(1_700_000_000.0)]
        handler.execute(assignment_params, sudo_password="unused")
    run_sudo.assert_not_called()


def test_path_validated_rejects_bad_segment(handler):
    # A login that fails the path grammar must be rejected, not scanned.
    params = {
        "scan": {
            "course_name": "PA1",
            "academic_year": "2026/2027",
            "assignments": [{"id": ASSIGNMENT_ID, "name": "Lab 1", "logins": ["../etc"]}],
            "projects": [],
        }
    }
    with pytest.raises(ValueError):
        handler.validate(params)


def test_dispatcher_registers_scan_submissions():
    dispatcher = OperationDispatcher()
    assert "SCAN_SUBMISSIONS" in dispatcher.handlers
    assert isinstance(dispatcher.handlers["SCAN_SUBMISSIONS"], SubmissionScanHandler)


# --- unreadable folders: "unknown" must never be reported as "not submitted" ---------------


def _two_students() -> dict:
    return {
        "scan": {
            "course_name": "PA1",
            "academic_year": "2026/2027",
            "assignments": [{"id": ASSIGNMENT_ID, "name": "Lab 1", "logins": ["ann", "bob"]}],
            "projects": [],
        }
    }


def _scandir_where(unreadable_login: str):
    """os.scandir stand-in: ann's folder raises PermissionError, every other folder has a file."""
    from unittest.mock import MagicMock

    def fake(path):
        if f"/{unreadable_login}" in path:
            raise PermissionError(13, "Permission denied", path)
        listing = MagicMock()
        listing.__enter__.return_value = [_entry(1_700_000_000.0)]
        return listing

    return fake


def test_unreadable_folder_is_left_out_not_reported_as_not_submitted(handler):
    with patch("operations.handlers.scanning.os.scandir", side_effect=_scandir_where("ann")):
        result = handler.execute(_two_students(), sudo_password="unused")

    assert _result_for(result, "student_login", "ann") is None
    bob = _result_for(result, "student_login", "bob")
    assert bob is not None and bob["submitted"] is True
    assert len(result["unreadable"]) == 1 and "ann" in result["unreadable"][0]
    assert "could not be read" in result["message"]


def test_scan_reports_when_no_folder_can_be_read_without_raising(handler, assignment_params):
    # Raising would turn into a failed feedback on the server (and on the linked course).
    with patch("operations.handlers.scanning.os.scandir", side_effect=PermissionError(13, "denied")):
        result = handler.execute(assignment_params, sudo_password="unused")

    assert result["results"] == []
    assert len(result["unreadable"]) == 1
    assert "could not be read" in result["message"]


def test_folder_whose_entries_cannot_be_inspected_is_unknown(handler, assignment_params):
    from unittest.mock import MagicMock

    def deny():
        raise PermissionError(13, "denied")

    broken = SimpleNamespace(stat=deny)
    listing = MagicMock()
    listing.__enter__.return_value = [broken]
    with patch("operations.handlers.scanning.os.scandir", return_value=listing):
        result = handler.execute(assignment_params, sudo_password="unused")

    assert result["results"] == []
    assert len(result["unreadable"]) == 1


def test_one_unreadable_entry_does_not_hide_a_readable_one(handler, assignment_params):
    from unittest.mock import MagicMock

    def deny():
        raise PermissionError(13, "denied")

    listing = MagicMock()
    listing.__enter__.return_value = [SimpleNamespace(stat=deny), _entry(1_700_000_000.0)]
    with patch("operations.handlers.scanning.os.scandir", return_value=listing):
        result = handler.execute(assignment_params, sudo_password="unused")

    row = _result_for(result, "student_login", "ann")
    assert row is not None and row["submitted"] is True
    assert result["unreadable"] == []


def test_mixed_missing_and_unreadable_folders(handler):
    """A folder that does not exist is 'not submitted'; one we cannot read is left out."""
    from unittest.mock import MagicMock

    def fake(path):
        if "/ann" in path:
            raise PermissionError(13, "Permission denied", path)
        if "/bob" in path:
            raise FileNotFoundError(2, "No such file", path)
        listing = MagicMock()
        listing.__enter__.return_value = [_entry(1_700_000_000.0)]
        return listing

    params = _two_students()
    params["scan"]["assignments"][0]["logins"] = ["ann", "bob", "cleo"]
    with patch("operations.handlers.scanning.os.scandir", side_effect=fake):
        result = handler.execute(params, sudo_password="unused")

    assert _result_for(result, "student_login", "ann") is None
    assert _result_for(result, "student_login", "bob")["submitted"] is False
    assert _result_for(result, "student_login", "cleo")["submitted"] is True
    assert len(result["unreadable"]) == 1


def test_missing_folder_is_still_simply_not_submitted(handler, assignment_params):
    with patch("operations.handlers.scanning.os.scandir", side_effect=FileNotFoundError):
        result = handler.execute(assignment_params, sudo_password="unused")

    row = _result_for(result, "student_login", "ann")
    assert row is not None and row["submitted"] is False
    assert result["unreadable"] == []
