"""Regression tests for student provisioning flow and truthful failure reporting."""

from __future__ import annotations

import subprocess
from unittest.mock import Mock, patch

import pytest

from operations.handlers.students import StudentImportHandler
from operations.shell import ShellCommandError
from ui.app import App


@pytest.fixture(autouse=True)
def no_subprocess():
    with patch("subprocess.run", side_effect=AssertionError("Real subprocess forbidden")):
        yield


@pytest.fixture
def import_handler() -> StudentImportHandler:
    return StudentImportHandler()


@pytest.fixture
def import_params() -> dict:
    return {
        "provisioning": {
            "name": "Intro to Python",
            "academic_year": "2025-2026",
            "students": [
                {"login": "student_a", "first_name": "Alice", "last_name": "Smith"},
                {"login": "student_b", "first_name": "Bob", "last_name": "Jones"},
            ],
        },
    }


def test_useradd_failure_reports_unsuccessful_zero_provisioned(import_handler: StudentImportHandler) -> None:
    """When useradd fails for student_a, result has success=False and provisioned_logins=[]."""
    params = {
        "provisioning": {
            "name": "Intro to Python",
            "academic_year": "2025-2026",
            "students": [{"login": "student_a", "first_name": "Alice", "last_name": "Smith"}],
        }
    }
    with (
        patch("operations.handlers.students.run_command", side_effect=[Mock(returncode=0), Mock(returncode=2)]),
        patch("operations.handlers.students.run_sudo", side_effect=ShellCommandError(["useradd"], 1, stderr="useradd error")),
    ):
        result = import_handler.execute(params, sudo_password="pw")

    assert result["success"] is False
    assert result["provisioned_logins"] == []
    assert len(result["failed"]) == 1
    assert result["failed"][0]["login"] == "student_a"


def test_usermod_failure_is_not_confirmed(import_handler: StudentImportHandler) -> None:
    """When usermod fails after successful useradd, student is not in provisioned_logins and success=False."""
    params = {
        "provisioning": {
            "name": "Intro to Python",
            "academic_year": "2025-2026",
            "students": [{"login": "student_a", "first_name": "Alice", "last_name": "Smith"}],
        }
    }

    def run_sudo_side_effect(cmd: list[str], sudo_password: str) -> None:
        if "usermod" in cmd[0] or (len(cmd) > 1 and "usermod" in cmd[1]):
            raise ShellCommandError(cmd, 1, stderr="usermod error")

    with (
        patch("operations.handlers.students.run_command", side_effect=[Mock(returncode=0), Mock(returncode=2)]),
        patch("operations.handlers.students.run_sudo", side_effect=run_sudo_side_effect),
    ):
        result = import_handler.execute(params, sudo_password="pw")

    assert result["success"] is False
    assert result["provisioned_logins"] == []
    assert len(result["failed"]) == 1
    assert result["failed"][0]["login"] == "student_a"


def test_partial_import_posts_false_with_successful_logins(import_handler: StudentImportHandler, import_params: dict) -> None:
    """When student_a succeeds but student_b fails, success=False and provisioned_logins=['student_a']."""

    def run_sudo_side_effect(cmd: list[str], sudo_password: str) -> None:
        if "student_b" in cmd:
            raise ShellCommandError(cmd, 1, stderr="student_b failed")

    with (
        patch(
            "operations.handlers.students.run_command",
            side_effect=[
                Mock(returncode=0),  # course group exists
                Mock(returncode=2),  # student_a absent
                Mock(returncode=2),  # student_b absent
            ],
        ),
        patch("operations.handlers.students.run_sudo", side_effect=run_sudo_side_effect),
    ):
        result = import_handler.execute(import_params, sudo_password="pw")

    assert result["success"] is False
    assert result["provisioned_logins"] == ["student_a"]
    assert len(result["failed"]) == 1
    assert result["failed"][0]["login"] == "student_b"


def test_lookup_infrastructure_error_never_creates_account(import_handler: StudentImportHandler) -> None:
    """When getent passwd returns exit code other than 0 or 2, treat as infrastructure error without running useradd."""
    params = {
        "provisioning": {
            "name": "Intro to Python",
            "academic_year": "2025-2026",
            "students": [{"login": "student_a", "first_name": "Alice", "last_name": "Smith"}],
        }
    }
    with (
        patch(
            "operations.handlers.students.run_command",
            side_effect=[
                Mock(returncode=0),  # group check ok
                Mock(returncode=1, stderr="SSSD connection error"),  # getent passwd rc=1
            ],
        ),
        patch("operations.handlers.students.run_sudo") as mock_sudo,
    ):
        result = import_handler.execute(params, sudo_password="pw")

    assert result["success"] is False
    assert result["provisioned_logins"] == []
    assert len(result["failed"]) == 1
    assert result["failed"][0]["login"] == "student_a"
    mock_sudo.assert_not_called()


def test_timeout_retains_prior_confirmations(import_handler: StudentImportHandler, import_params: dict) -> None:
    """When student_a succeeds and student_b times out, student_a is retained in provisioned_logins."""

    def run_cmd_side_effect(cmd: list[str], timeout: int = 10) -> Mock:
        if cmd[1] == "group":
            return Mock(returncode=0)
        if cmd[2] == "student_a":
            return Mock(returncode=2)
        if cmd[2] == "student_b":
            raise subprocess.TimeoutExpired(cmd, timeout)
        return Mock(returncode=0)

    with (
        patch("operations.handlers.students.run_command", side_effect=run_cmd_side_effect),
        patch("operations.handlers.students.run_sudo"),
    ):
        result = import_handler.execute(import_params, sudo_password="pw")

    assert result["success"] is False
    assert result["provisioned_logins"] == ["student_a"]
    assert len(result["failed"]) == 1
    assert result["failed"][0]["login"] == "student_b"


def test_ui_run_checked_posts_handler_success_flag() -> None:
    """App.run_checked forwards handler's explicit success=False to report_execution_feedback."""
    app = App("http://localhost:8080")
    op = {
        "id": "op-1",
        "type": "IMPORT_STUDENTS",
        "target": "Intro to Python",
        "payload": {
            "provisioning": {
                "name": "Intro to Python",
                "academic_year": "2025-2026",
                "students": [{"login": "student_a", "first_name": "Alice", "last_name": "Smith"}],
            }
        },
    }
    app.state.operations = [op]
    app.state.checked = {"op-1"}

    client = Mock()
    client.list_approved_operations.return_value = []
    client.report_execution_feedback.return_value = {"status": "FAILED"}

    def run_sudo_fail(cmd: list[str], sudo_password: str) -> None:
        raise ShellCommandError(cmd, 1, stderr="useradd error")

    with (
        patch("ui.app.ask_password", return_value="pw"),
        patch("operations.handlers.students.run_command", side_effect=[Mock(returncode=0), Mock(returncode=2)]),
        patch("operations.handlers.students.run_sudo", side_effect=run_sudo_fail),
    ):
        app.run_checked(client)

    assert client.report_execution_feedback.call_args.kwargs["success"] is False
    assert client.report_execution_feedback.call_args.kwargs["provisioned_logins"] == []
    assert "Error:" in app.state.status


def test_failure_details_are_bounded(import_handler, import_params):
    with (patch('operations.handlers.students.run_command', return_value=Mock(returncode=0)),
          patch('operations.handlers.students.run_sudo', side_effect=ShellCommandError(['usermod'], 1, stderr='x' * 4000))):
        result = import_handler.execute(import_params, sudo_password='pw')
    assert all(len(item['error']) <= 300 for item in result['failed'])
    assert 'failed' in result['message'].lower()
