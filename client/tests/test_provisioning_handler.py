"""Tests for the PROVISION_FOLDERS client handler (F8 Task 3)."""

from __future__ import annotations

import subprocess
from unittest.mock import Mock, patch

import pytest

from operations.handlers.files import (
    FILE_PERMISSION,
    assignment_submission_path,
    team_submission_path,
    team_workspace_path,
)
from operations.handlers.groups import team_group_name
from operations.handlers.provisioning import ProvisionFoldersHandler
from operations.shell import ShellCommandError, SudoAuthenticationError


@pytest.fixture
def handler() -> ProvisionFoldersHandler:
    return ProvisionFoldersHandler()


@pytest.fixture
def assignment_params() -> dict:
    return {
        "provisioning": {
            "course_name": "PA1",
            "academic_year": "2026/2027",
            "assignments": [{"name": "Lab 1", "logins": ["ann"]}],
            "projects": [],
        }
    }


@pytest.fixture
def project_params() -> dict:
    return {
        "provisioning": {
            "course_name": "PA1",
            "academic_year": "2026/2027",
            "assignments": [],
            "projects": [
                {
                    "name": "Proj A",
                    "teams": [{"team_name": "Alpha Team", "logins": ["ann", "bob"]}],
                }
            ],
        }
    }


def _sudo_commands(mock_run_sudo) -> list[list[str]]:
    return [call.args[0] for call in mock_run_sudo.call_args_list]


def test_creates_assignment_folder_with_owner_and_mode(handler, assignment_params):
    path = str(assignment_submission_path("PA1", "2026/2027", "Lab 1", "ann"))
    with (
        patch(
            "operations.handlers.provisioning.run_command",
            return_value=Mock(returncode=0),  # getent passwd ann → user exists
        ),
        patch("operations.handlers.provisioning.run_sudo") as mock_run_sudo,
    ):
        result = handler.execute(assignment_params, sudo_password="pw")

    assert result["operation"] == "PROVISION_FOLDERS"
    assert result["provisioned_logins"] == ["ann"]
    commands = _sudo_commands(mock_run_sudo)
    assert any(c[0].endswith("mkdir") and "-p" in c and path in c for c in commands)
    assert any(c[0].endswith("chown") and "ann:ann" in c and path in c for c in commands)
    assert any(
        c[0].endswith("chmod")
        and FILE_PERMISSION["PRIVATE_USER_ONLY"] in c
        and path in c
        for c in commands
    )


def test_creates_team_workspace_and_submission(handler, project_params):
    group = team_group_name("PA1", "2026/2027", "Alpha Team")
    ws = str(team_workspace_path("PA1", "2026/2027", "Proj A", "Alpha Team"))
    sub = str(team_submission_path("PA1", "2026/2027", "Proj A", "Alpha Team"))
    with (
        patch(
            "operations.handlers.provisioning.run_command",
            return_value=Mock(returncode=0),  # getent group → exists
        ),
        patch("operations.handlers.provisioning.run_sudo") as mock_run_sudo,
    ):
        result = handler.execute(project_params, sudo_password="pw")

    assert result["operation"] == "PROVISION_FOLDERS"
    commands = _sudo_commands(mock_run_sudo)
    for folder in (ws, sub):
        assert any(c[0].endswith("mkdir") and folder in c for c in commands)
        assert any(
            c[0].endswith("chown") and f"root:{group}" in c and folder in c
            for c in commands
        )
        assert any(
            c[0].endswith("chmod")
            and FILE_PERMISSION["COURSE_GROUP_ONLY"] in c
            and folder in c
            for c in commands
        )


def test_skips_missing_linux_user(handler):
    params = {
        "provisioning": {
            "course_name": "PA1",
            "academic_year": "2026/2027",
            "assignments": [{"name": "Lab 1", "logins": ["ann", "ghost"]}],
            "projects": [],
        }
    }

    def run_command_side_effect(command, timeout=None):
        # getent passwd ghost → missing (returncode 2); ann exists (0).
        return Mock(returncode=0 if "ann" in command else 2)

    with (
        patch(
            "operations.handlers.provisioning.run_command",
            side_effect=run_command_side_effect,
        ),
        patch("operations.handlers.provisioning.run_sudo") as mock_run_sudo,
    ):
        result = handler.execute(params, sudo_password="pw")

    assert result["provisioned_logins"] == ["ann"]
    assert any(f.get("login") == "ghost" for f in result["failed"])
    # No chown for the missing user ever reaches a command line.
    for c in _sudo_commands(mock_run_sudo):
        assert "ghost:ghost" not in c


def test_idempotent_rechown_rechmod(handler, assignment_params):
    # mkdir -p never raises on an existing dir; chown/chmod are issued regardless.
    with (
        patch(
            "operations.handlers.provisioning.run_command",
            return_value=Mock(returncode=0),
        ),
        patch("operations.handlers.provisioning.run_sudo") as mock_run_sudo,
    ):
        handler.execute(assignment_params, sudo_password="pw")

    commands = _sudo_commands(mock_run_sudo)
    assert any(c[0].endswith("chown") for c in commands)
    assert any(c[0].endswith("chmod") for c in commands)


def test_validate_rejects_missing_block(handler):
    with pytest.raises(ValueError):
        handler.validate({})


def test_validate_rejects_bad_login(handler):
    with pytest.raises(ValueError):
        handler.validate(
            {
                "provisioning": {
                    "course_name": "PA1",
                    "academic_year": "2026/2027",
                    "assignments": [{"name": "Lab 1", "logins": ["-bad"]}],
                    "projects": [],
                }
            }
        )


def test_sudo_auth_error_propagates(handler, assignment_params):
    with (
        patch(
            "operations.handlers.provisioning.run_command",
            return_value=Mock(returncode=0),
        ),
        patch(
            "operations.handlers.provisioning.run_sudo",
            side_effect=SudoAuthenticationError("incorrect sudo password"),
        ),
    ):
        with pytest.raises(SudoAuthenticationError):
            handler.execute(assignment_params, sudo_password="wrong")


def test_message_summarizes_created_and_skipped(handler):
    params = {
        "provisioning": {
            "course_name": "PA1",
            "academic_year": "2026/2027",
            "assignments": [{"name": "Lab 1", "logins": ["ann", "ghost"]}],
            "projects": [],
        }
    }

    def run_command_side_effect(command, timeout=None):
        return Mock(returncode=0 if "ann" in command else 2)

    with (
        patch(
            "operations.handlers.provisioning.run_command",
            side_effect=run_command_side_effect,
        ),
        patch("operations.handlers.provisioning.run_sudo"),
    ):
        result = handler.execute(params, sudo_password="pw")

    assert "message" in result
    # Summary mentions a created count and a skipped/failed signal.
    assert "ghost" in result["message"] or "skip" in result["message"].lower()


def test_success_true_when_no_hard_errors(handler, assignment_params):
    # A clean run (user exists, all shell ops succeed) reports success.
    with (
        patch(
            "operations.handlers.provisioning.run_command",
            return_value=Mock(returncode=0),
        ),
        patch("operations.handlers.provisioning.run_sudo"),
    ):
        result = handler.execute(assignment_params, sudo_password="pw")

    assert result["success"] is True
    assert result["errors"] == []


def test_missing_user_skip_is_not_a_hard_error(handler):
    # An intended skip (missing linux user) must NOT flip success to False —
    # it lands in `failed`, keeping the op COMPLETED and idempotent re-runs safe.
    params = {
        "provisioning": {
            "course_name": "PA1",
            "academic_year": "2026/2027",
            "assignments": [{"name": "Lab 1", "logins": ["ghost"]}],
            "projects": [],
        }
    }

    with (
        patch(
            "operations.handlers.provisioning.run_command",
            return_value=Mock(returncode=2),  # getent passwd ghost → missing
        ),
        patch("operations.handlers.provisioning.run_sudo"),
    ):
        result = handler.execute(params, sudo_password="pw")

    assert result["success"] is True
    assert result["errors"] == []
    assert any(f.get("login") == "ghost" for f in result["failed"])


def test_hard_shell_failure_reports_success_false(handler, assignment_params):
    # A genuine failure (e.g. EPERM/disk-full) during chown is a HARD error:
    # it must flip success to False (→ server marks the op FAILED), distinct
    # from an intended missing-user skip.
    def run_sudo_side_effect(command, sudo_password):
        if command[0].endswith("chown"):
            raise ShellCommandError(command, 1, stderr="operation not permitted")
        return Mock(returncode=0)

    with (
        patch(
            "operations.handlers.provisioning.run_command",
            return_value=Mock(returncode=0),  # user exists
        ),
        patch(
            "operations.handlers.provisioning.run_sudo",
            side_effect=run_sudo_side_effect,
        ),
    ):
        result = handler.execute(assignment_params, sudo_password="pw")

    assert result["success"] is False
    assert any("chown" in e.get("error", "") for e in result["errors"])
    # The hard error is NOT silently filed as an intended skip.
    assert result["failed"] == []


def test_getent_infrastructure_error_reports_success_false(handler, assignment_params):
    # rc=1 (e.g., SSSD error) is an infrastructure error, NOT an intended absent-user skip.
    with (
        patch(
            "operations.handlers.provisioning.run_command",
            return_value=Mock(returncode=1),
        ),
        patch("operations.handlers.provisioning.run_sudo") as mock_sudo,
    ):
        result = handler.execute(assignment_params, sudo_password="pw")

    assert result["success"] is False
    assert len(result["errors"]) == 1
    assert "infrastructure error" in result["errors"][0]["error"]
    mock_sudo.assert_not_called()


def test_getent_lookup_timeout_reports_success_false(handler, assignment_params):
    # Lookup timeout is a hard error, NOT an intended absent-user skip.
    with (
        patch(
            "operations.handlers.provisioning.run_command",
            side_effect=subprocess.TimeoutExpired(["getent"], 5),
        ),
        patch("operations.handlers.provisioning.run_sudo") as mock_sudo,
    ):
        result = handler.execute(assignment_params, sudo_password="pw")

    assert result["success"] is False
    assert len(result["errors"]) == 1
    assert "lookup timed out" in result["errors"][0]["error"]
    mock_sudo.assert_not_called()


def test_missing_team_group_skip_is_not_a_hard_error(handler, project_params):
    # Missing team group (rc=2) is an intended skip.
    with (
        patch(
            "operations.handlers.provisioning.run_command",
            return_value=Mock(returncode=2),
        ),
        patch("operations.handlers.provisioning.run_sudo") as mock_sudo,
    ):
        result = handler.execute(project_params, sudo_password="pw")

    assert result["success"] is True
    assert result["errors"] == []
    assert len(result["failed"]) == 1
    assert "no linux group" in result["failed"][0]["error"]
    mock_sudo.assert_not_called()


def test_getent_group_infrastructure_error_reports_success_false(handler, project_params):
    # Group lookup error (rc=1) is a hard error.
    with (
        patch(
            "operations.handlers.provisioning.run_command",
            return_value=Mock(returncode=1),
        ),
        patch("operations.handlers.provisioning.run_sudo") as mock_sudo,
    ):
        result = handler.execute(project_params, sudo_password="pw")

    assert result["success"] is False
    assert len(result["errors"]) == 1
    assert "infrastructure error" in result["errors"][0]["error"]
    mock_sudo.assert_not_called()


def test_getent_launch_error_reports_success_false(handler, assignment_params):
    # An OS-level launch failure (e.g. getent missing) is a hard error, not an absent-user skip.
    with (
        patch(
            "operations.handlers.provisioning.run_command",
            side_effect=FileNotFoundError("/usr/bin/getent"),
        ),
        patch("operations.handlers.provisioning.run_sudo") as mock_sudo,
    ):
        result = handler.execute(assignment_params, sudo_password="pw")

    assert result["success"] is False
    assert len(result["errors"]) == 1
    assert "/usr/bin/getent" in result["errors"][0]["error"]
    mock_sudo.assert_not_called()


def test_lookup_error_continues_with_remaining_users(handler):
    # An infrastructure error for one login must not stop later folders being created.
    params = {
        "provisioning": {
            "course_name": "PA1",
            "academic_year": "2026/2027",
            "assignments": [{"name": "Lab 1", "logins": ["erruser", "ann"]}],
            "projects": [],
        }
    }

    def run_command_side_effect(command, timeout=None):
        return Mock(returncode=1 if "erruser" in command else 0)

    with (
        patch(
            "operations.handlers.provisioning.run_command",
            side_effect=run_command_side_effect,
        ),
        patch("operations.handlers.provisioning.run_sudo") as mock_run_sudo,
    ):
        result = handler.execute(params, sudo_password="pw")

    assert result["success"] is False
    assert result["provisioned_logins"] == ["ann"]
    assert [e["login"] for e in result["errors"]] == ["erruser"]
    assert result["failed"] == []
    commands = _sudo_commands(mock_run_sudo)
    assert any("ann:ann" in c for c in commands)
    assert all("erruser:erruser" not in c for c in commands)


def test_long_error_detail_is_bounded(handler, assignment_params):
    # Result entries sent back to the server must stay bounded.
    long_detail = "E" * 2000

    def run_sudo_side_effect(command, sudo_password):
        if command[0].endswith("chown"):
            raise ShellCommandError(command, 1, stderr=long_detail)
        return Mock(returncode=0)

    with (
        patch(
            "operations.handlers.provisioning.run_command",
            return_value=Mock(returncode=0),
        ),
        patch(
            "operations.handlers.provisioning.run_sudo",
            side_effect=run_sudo_side_effect,
        ),
    ):
        result = handler.execute(assignment_params, sudo_password="pw")

    assert result["success"] is False
    assert len(result["errors"]) == 1
    assert len(result["errors"][0]["error"]) <= 300
    assert result["errors"][0]["error"].endswith("...")


def test_dispatcher_registers_provision_folders():
    from operations.dispatcher import OperationDispatcher

    dispatcher = OperationDispatcher()
    assert "PROVISION_FOLDERS" in dispatcher.handlers
    assert isinstance(dispatcher.handlers["PROVISION_FOLDERS"], ProvisionFoldersHandler)
