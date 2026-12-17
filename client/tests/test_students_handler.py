"""Tests for StudentImportHandler (IMPORT_STUDENTS client handler)."""

from __future__ import annotations

from unittest.mock import Mock, patch

import pytest

from operations.handlers.students import StudentImportHandler
from operations.shell import ShellCommandError, SudoAuthenticationError


@pytest.fixture
def handler() -> StudentImportHandler:
    return StudentImportHandler()


@pytest.fixture
def valid_params() -> dict:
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


@pytest.fixture
def single_student_params() -> dict:
    return {
        "provisioning": {
            "name": "Intro to Python",
            "academic_year": "2025-2026",
            "students": [
                {"login": "student_a", "first_name": "Alice", "last_name": "Smith"},
            ],
        },
    }


# ── (a) Missing course group → hard-fail, no useradd ──────────────────


def test_missing_course_group_hard_fails(handler: StudentImportHandler, valid_params: dict) -> None:
    """getent group returns non-zero → RuntimeError; run_sudo never called."""
    with (
        patch("operations.handlers.students.run_command", return_value=Mock(returncode=1)) as mock_run_cmd,
        patch("operations.handlers.students.run_sudo") as mock_run_sudo,
    ):
        with pytest.raises(RuntimeError, match="not provisioned"):
            handler.execute(valid_params, sudo_password="password123")

        mock_run_sudo.assert_not_called()


# ── (b) All students provisioned ──────────────────────────────────────


def test_provisions_each_student_and_reports_logins(handler: StudentImportHandler, valid_params: dict) -> None:
    """Group exists; two new students → both provisioned, none failed."""
    with (
        patch(
            "operations.handlers.students.run_command",
            side_effect=[Mock(returncode=0), Mock(returncode=1), Mock(returncode=1)],
        ),
        patch("operations.handlers.students.run_sudo") as mock_run_sudo,
    ):
        result = handler.execute(valid_params, sudo_password="password123")

    assert result["action"] == "IMPORT_STUDENTS"
    assert result["operation"] == "IMPORT_STUDENTS"
    assert result["provisioned_logins"] == ["student_a", "student_b"]
    assert result["failed"] == []
    assert "provisioned 2/2" in result["message"]
    # 2× useradd + 2× usermod = 4 calls
    assert mock_run_sudo.call_count == 4


# ── (c) Partial success ───────────────────────────────────────────────


def test_partial_success_one_student_fails(handler: StudentImportHandler, valid_params: dict) -> None:
    """ShellCommandError on student_b's useradd → a provisioned, b failed."""

    def run_sudo_side_effect(command: list[str], password: str) -> None:
        if "student_b" in command:
            raise ShellCommandError(command=command, returncode=1, stderr="useradd: failure")
        return None

    with (
        patch(
            "operations.handlers.students.run_command",
            side_effect=[Mock(returncode=0), Mock(returncode=1), Mock(returncode=1)],
        ),
        patch("operations.handlers.students.run_sudo", side_effect=run_sudo_side_effect) as mock_run_sudo,
    ):
        result = handler.execute(valid_params, sudo_password="password123")

    assert result["provisioned_logins"] == ["student_a"]
    assert len(result["failed"]) == 1
    assert result["failed"][0]["login"] == "student_b"
    assert "error" in result["failed"][0]
    # useradd+usermod for a (2), useradd for b (1, raised) = 3
    assert mock_run_sudo.call_count == 3


# ── (d) Idempotent existing OS user ───────────────────────────────────


def test_existing_os_user_is_idempotent(handler: StudentImportHandler, single_student_params: dict) -> None:
    """getent passwd finds user → skip useradd, still usermod into group."""
    with (
        patch(
            "operations.handlers.students.run_command",
            side_effect=[Mock(returncode=0), Mock(returncode=0)],
        ),
        patch("operations.handlers.students.run_sudo") as mock_run_sudo,
    ):
        result = handler.execute(single_student_params, sudo_password="password123")

    assert result["provisioned_logins"] == ["student_a"]
    assert result["failed"] == []
    # Only usermod called (not useradd)
    assert mock_run_sudo.call_count == 1
    call_args = mock_run_sudo.call_args_list[0]
    command: list[str] = call_args[0][0]
    assert "usermod" in command[0]


# ── Optional: SudoAuthenticationError propagation ─────────────────────


def test_sudo_authentication_error_propagates(handler: StudentImportHandler, single_student_params: dict) -> None:
    """SudoAuthenticationError is NOT caught as a per-student failure."""
    with (
        patch(
            "operations.handlers.students.run_command",
            side_effect=[Mock(returncode=0), Mock(returncode=1)],
        ),
        patch(
            "operations.handlers.students.run_sudo",
            side_effect=SudoAuthenticationError("incorrect sudo password"),
        ),
    ):
        with pytest.raises(SudoAuthenticationError, match="incorrect sudo password"):
            handler.execute(single_student_params, sudo_password="wrong_password")
