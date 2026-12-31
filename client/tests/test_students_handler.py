"""Tests for StudentImportHandler (IMPORT_STUDENTS client handler)."""

from __future__ import annotations

from unittest.mock import Mock, patch

import pytest

from config import RM, STUDENT_KEYS_DIR, USERDEL
from operations.handlers.students import StudentDeleteHandler, StudentImportHandler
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
            side_effect=[Mock(returncode=0), Mock(returncode=2), Mock(returncode=2)],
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
            side_effect=[Mock(returncode=0), Mock(returncode=2), Mock(returncode=2)],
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
            side_effect=[Mock(returncode=0), Mock(returncode=2)],
        ),
        patch(
            "operations.handlers.students.run_sudo",
            side_effect=SudoAuthenticationError("incorrect sudo password"),
        ),
    ):
        with pytest.raises(SudoAuthenticationError, match="incorrect sudo password"):
            handler.execute(single_student_params, sudo_password="wrong_password")


# ── StudentDeleteHandler tests ──────────────────────────────────────────


@pytest.fixture
def delete_handler() -> StudentDeleteHandler:
    return StudentDeleteHandler()


@pytest.fixture
def delete_params() -> dict:
    return {
        "provisioning": {
            "logins": ["student_a", "student_b"],
        },
    }


@pytest.fixture
def single_delete_params() -> dict:
    return {
        "provisioning": {
            "logins": ["student_a"],
        },
    }


@pytest.fixture
def empty_delete_params() -> dict:
    return {
        "provisioning": {
            "logins": [],
        },
    }


# ── (a) Present login → userdel called, added to deleted ──────────────


def test_present_login_deleted(delete_handler: StudentDeleteHandler, single_delete_params: dict) -> None:
    """getent passwd finds user → run_sudo called with [USERDEL, "--", login] (no -r)."""
    with (
        patch("operations.handlers.students.run_command", return_value=Mock(returncode=0)) as mock_run_cmd,
        patch("operations.handlers.students.run_sudo") as mock_run_sudo,
    ):
        result = delete_handler.execute(single_delete_params, sudo_password="password123")

        assert result["action"] == "DELETE_STUDENTS"
        assert result["operation"] == "DELETE_STUDENTS"
        assert result["provisioned_logins"] == ["student_a"]
        assert result["failed"] == []
        assert "removed 1/1" in result["message"]
        assert mock_run_sudo.call_count == 2
        command: list[str] = mock_run_sudo.call_args_list[0][0][0]
        assert command == [USERDEL, "--", "student_a"]
        assert "-r" not in command
        # the SSH key goes with the account, or a recreated login would inherit it
        assert mock_run_sudo.call_args_list[1][0][0] == [RM, "-f", "--", f"{STUDENT_KEYS_DIR}/student_a"]


# ── (b) Already-gone login → idempotent success, no run_sudo ──────────


def test_already_gone_login_is_idempotent(delete_handler: StudentDeleteHandler, single_delete_params: dict) -> None:
    """getent passwd rc != 0 → no userdel, but a leftover key file is still removed."""
    with (
        patch("operations.handlers.students.run_command", return_value=Mock(returncode=2)) as mock_run_cmd,
        patch("operations.handlers.students.run_sudo") as mock_run_sudo,
    ):
        result = delete_handler.execute(single_delete_params, sudo_password="password123")

        assert result["provisioned_logins"] == ["student_a"]
        assert result["failed"] == []
        assert "removed 1/1" in result["message"]
        # an earlier run (or an older client) may have removed the account but not the key
        mock_run_sudo.assert_called_once()
        assert mock_run_sudo.call_args[0][0] == [RM, "-f", "--", f"{STUDENT_KEYS_DIR}/student_a"]


# ── (c) ShellCommandError on one login → that login failed, others deleted ──


def test_partial_delete_one_fails(delete_handler: StudentDeleteHandler, delete_params: dict) -> None:
    """ShellCommandError on student_b's userdel → a deleted, b failed."""

    def run_sudo_side_effect(command: list[str], password: str) -> None:
        if "student_b" in command:
            raise ShellCommandError(command=command, returncode=1, stderr="userdel: failure")
        return None

    with (
        patch(
            "operations.handlers.students.run_command",
            side_effect=[Mock(returncode=0), Mock(returncode=0)],
        ),
        patch("operations.handlers.students.run_sudo", side_effect=run_sudo_side_effect) as mock_run_sudo,
    ):
        result = delete_handler.execute(delete_params, sudo_password="password123")

        assert result["provisioned_logins"] == ["student_a"]
        assert len(result["failed"]) == 1
        assert result["failed"][0]["login"] == "student_b"
        assert "error" in result["failed"][0]
        # student_a: userdel + key removal; student_b: userdel fails, so no key removal
        assert mock_run_sudo.call_count == 3


# ── (d) SudoAuthenticationError → re-raises ───────────────────────────


def test_delete_sudo_authentication_error_propagates(delete_handler: StudentDeleteHandler, single_delete_params: dict) -> None:
    """SudoAuthenticationError is NOT caught as a per-login failure."""
    with (
        patch("operations.handlers.students.run_command", return_value=Mock(returncode=0)),
        patch(
            "operations.handlers.students.run_sudo",
            side_effect=SudoAuthenticationError("incorrect sudo password"),
        ),
    ):
        with pytest.raises(SudoAuthenticationError, match="incorrect sudo password"):
            delete_handler.execute(single_delete_params, sudo_password="wrong_password")


# ── (e) Invalid login in validate → ValueError ────────────────────────


def test_delete_validate_rejects_invalid_login(delete_handler: StudentDeleteHandler) -> None:
    """Invalid login (e.g. with semicolon or leading dash) raises ValueError."""
    with pytest.raises(ValueError, match="Invalid login"):
        delete_handler.validate({"provisioning": {"logins": ["bad;login"]}})

    with pytest.raises(ValueError, match="Invalid login"):
        delete_handler.validate({"provisioning": {"logins": ["-rf"]}})


# ── (f) Empty logins list → valid, returns 0/0 ────────────────────────


def test_delete_empty_logins_is_valid(delete_handler: StudentDeleteHandler, empty_delete_params: dict) -> None:
    """Empty logins list validates OK and execute returns removed 0/0."""
    # Validate must NOT raise
    delete_handler.validate(empty_delete_params)

    with (
        patch("operations.handlers.students.run_command") as mock_run_cmd,
        patch("operations.handlers.students.run_sudo") as mock_run_sudo,
    ):
        result = delete_handler.execute(empty_delete_params, sudo_password="password123")

        assert result["provisioned_logins"] == []
        assert result["failed"] == []
        assert "removed 0/0" in result["message"]
        mock_run_cmd.assert_not_called()
        mock_run_sudo.assert_not_called()


# ── (g) No -r in any run_sudo command ─────────────────────────────────


def test_delete_no_r_flag_in_any_command(delete_handler: StudentDeleteHandler, delete_params: dict) -> None:
    """Assert -r is NOT passed to userdel in any run_sudo call."""
    with (
        patch("operations.handlers.students.run_command", side_effect=[Mock(returncode=0), Mock(returncode=0)]),
        patch("operations.handlers.students.run_sudo") as mock_run_sudo,
    ):
        delete_handler.execute(delete_params, sudo_password="password123")

        for call in mock_run_sudo.call_args_list:
            command: list[str] = call[0][0]
            assert "-r" not in command, f"-r found in command: {command}"


# ── (h) Execute-time re-validation failure ────────────────────────────


def test_delete_execute_time_revalidation_failure(delete_handler: StudentDeleteHandler) -> None:
    """A login that fails STUDENT_LOGIN_PATTERN at execute time → failed, not crashed, no shell calls."""
    with (
        patch("operations.handlers.students.run_command") as mock_run_cmd,
        patch("operations.handlers.students.run_sudo") as mock_run_sudo,
    ):
        result = delete_handler.execute(
            {"provisioning": {"logins": ["UPPER_CASE"]}}, sudo_password="password123"
        )
        assert result["failed"] == [{"login": "UPPER_CASE", "error": "invalid login"}]
        assert result["provisioned_logins"] == []
        mock_run_cmd.assert_not_called()
        mock_run_sudo.assert_not_called()


# ── SSH key revocation on delete ──────────────────────────────────────


def test_failed_key_removal_keeps_the_login_for_a_retry(
    delete_handler: StudentDeleteHandler, single_delete_params: dict
) -> None:
    """Account gone but key file not removable → reported failed, so the server offers it again."""

    def sudo(command: list[str], password: str) -> None:
        if command[0] == RM:
            raise ShellCommandError(command=command, returncode=1, stderr="rm: cannot remove: Read-only file system")

    with (
        patch("operations.handlers.students.run_command", return_value=Mock(returncode=0)),
        patch("operations.handlers.students.run_sudo", side_effect=sudo),
    ):
        result = delete_handler.execute(single_delete_params, sudo_password="password123")

    assert result["provisioned_logins"] == []
    assert result["failed"][0]["login"] == "student_a"
    assert "SSH key" in result["failed"][0]["error"]
