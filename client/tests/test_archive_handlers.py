"""Tests for ArchiveCourseHandler / UnarchiveCourseHandler (F12 client handlers).

Archiving a course locks (`usermod --lock`) each ACTIVE enrolled student's OS
account; unarchiving unlocks (`usermod --unlock`) them. Both are best-effort per
login (one failure is collected, never aborts the batch) and idempotent (a login
with no OS account is skipped). Mirrors the StudentDeleteHandler test style.
"""

from __future__ import annotations

from unittest.mock import Mock, patch

import pytest

from config import USERMOD
from operations.handlers.archive import ArchiveCourseHandler, UnarchiveCourseHandler
from operations.shell import ShellCommandError, SudoAuthenticationError


@pytest.fixture
def archive_handler() -> ArchiveCourseHandler:
    return ArchiveCourseHandler()


@pytest.fixture
def unarchive_handler() -> UnarchiveCourseHandler:
    return UnarchiveCourseHandler()


@pytest.fixture
def two_logins() -> dict:
    return {"provisioning": {"logins": ["student_a", "student_b"]}}


@pytest.fixture
def single_login() -> dict:
    return {"provisioning": {"logins": ["student_a"]}}


# ── ArchiveCourseHandler: locks each present login ────────────────────


def test_archive_locks_each_present_login(
    archive_handler: ArchiveCourseHandler, two_logins: dict
) -> None:
    """Both users present → each is locked AND expired; none failed."""
    with (
        patch("operations.handlers.archive.run_command", return_value=Mock(returncode=0)),
        patch("operations.handlers.archive.run_sudo") as mock_run_sudo,
    ):
        result = archive_handler.execute(two_logins, sudo_password="password123")

    assert result["action"] == "ARCHIVE_COURSE"
    assert result["operation"] == "ARCHIVE_COURSE"
    assert result["success"] is True
    assert result["provisioned_logins"] == ["student_a", "student_b"]
    assert result["failed"] == []
    assert "locked 2/2" in result["message"]
    commands = [call[0][0] for call in mock_run_sudo.call_args_list]
    # --lock alone does not stop public-key SFTP (a key-only account has no hash to lock);
    # the expiry date does, so every student gets both.
    assert commands == [
        [USERMOD, "--lock", "student_a"],
        [USERMOD, "--expiredate", "1", "student_a"],
        [USERMOD, "--lock", "student_b"],
        [USERMOD, "--expiredate", "1", "student_b"],
    ]


# ── ArchiveCourseHandler: missing user skipped (no usermod) ───────────


def test_archive_missing_user_skipped(
    archive_handler: ArchiveCourseHandler, single_login: dict
) -> None:
    """getent passwd rc != 0 → login skipped, no usermod, still counted done."""
    with (
        patch("operations.handlers.archive.run_command", return_value=Mock(returncode=2)),
        patch("operations.handlers.archive.run_sudo") as mock_run_sudo,
    ):
        result = archive_handler.execute(single_login, sudo_password="password123")

    assert result["success"] is True
    assert result["provisioned_logins"] == ["student_a"]
    assert result["failed"] == []
    mock_run_sudo.assert_not_called()


# ── ArchiveCourseHandler: partial failure (Review Focus #2) ───────────


def test_archive_partial_failure_one_login(
    archive_handler: ArchiveCourseHandler, two_logins: dict
) -> None:
    """ShellCommandError on student_b → a locked, b failed, batch not aborted."""

    def run_sudo_side_effect(command: list[str], password: str) -> None:
        if "student_b" in command:
            raise ShellCommandError(command=command, returncode=1, stderr="usermod: failure")
        return None

    with (
        patch("operations.handlers.archive.run_command", return_value=Mock(returncode=0)),
        patch("operations.handlers.archive.run_sudo", side_effect=run_sudo_side_effect) as mock_run_sudo,
    ):
        result = archive_handler.execute(two_logins, sudo_password="password123")

    assert result["success"] is False  # partial lock failure => op reported FAILED (archived_at left as-is)
    assert result["provisioned_logins"] == ["student_a"]
    assert len(result["failed"]) == 1
    assert result["failed"][0]["login"] == "student_b"
    assert "error" in result["failed"][0]
    # student_a: lock + expire; student_b: the first command fails, the second is not attempted
    assert mock_run_sudo.call_count == 3


# ── ArchiveCourseHandler: sudo auth error propagates ──────────────────


def test_archive_sudo_authentication_error_propagates(
    archive_handler: ArchiveCourseHandler, single_login: dict
) -> None:
    with (
        patch("operations.handlers.archive.run_command", return_value=Mock(returncode=0)),
        patch(
            "operations.handlers.archive.run_sudo",
            side_effect=SudoAuthenticationError("incorrect sudo password"),
        ),
    ):
        with pytest.raises(SudoAuthenticationError, match="incorrect sudo password"):
            archive_handler.execute(single_login, sudo_password="wrong_password")


# ── UnarchiveCourseHandler: unlocks each present login ────────────────


def test_unarchive_unlocks_each_present_login(
    unarchive_handler: UnarchiveCourseHandler, two_logins: dict
) -> None:
    with (
        patch("operations.handlers.archive.run_command", return_value=Mock(returncode=0)),
        patch("operations.handlers.archive.run_sudo") as mock_run_sudo,
    ):
        result = unarchive_handler.execute(two_logins, sudo_password="password123")

    assert result["action"] == "UNARCHIVE_COURSE"
    assert result["operation"] == "UNARCHIVE_COURSE"
    assert result["success"] is True
    assert result["provisioned_logins"] == ["student_a", "student_b"]
    assert result["failed"] == []
    assert "unlocked 2/2" in result["message"]
    commands = [call[0][0] for call in mock_run_sudo.call_args_list]
    # the expiry is cleared first: it is what gives key-based access back
    assert commands == [
        [USERMOD, "--expiredate", "-1", "student_a"],
        [USERMOD, "--unlock", "student_a"],
        [USERMOD, "--expiredate", "-1", "student_b"],
        [USERMOD, "--unlock", "student_b"],
    ]


def test_unarchive_tolerates_the_no_password_unlock_message(
    unarchive_handler: UnarchiveCourseHandler, two_logins: dict
) -> None:
    """Key-only accounts have no hash to unlock: that warning is not a failure."""

    def sudo(command: list[str], password: str) -> None:
        if "--unlock" in command:
            raise ShellCommandError(
                command=command,
                returncode=1,
                stderr="usermod: unlocking the user's password would result in a passwordless account.",
            )

    with (
        patch("operations.handlers.archive.run_command", return_value=Mock(returncode=0)),
        patch("operations.handlers.archive.run_sudo", side_effect=sudo),
    ):
        result = unarchive_handler.execute(two_logins, sudo_password="password123")

    assert result["success"] is True
    assert result["failed"] == []


def test_unarchive_still_reports_other_unlock_errors(
    unarchive_handler: UnarchiveCourseHandler, two_logins: dict
) -> None:
    def sudo(command: list[str], password: str) -> None:
        if "--unlock" in command and "student_b" in command:
            raise ShellCommandError(command=command, returncode=1, stderr="usermod: cannot lock /etc/shadow")

    with (
        patch("operations.handlers.archive.run_command", return_value=Mock(returncode=0)),
        patch("operations.handlers.archive.run_sudo", side_effect=sudo),
    ):
        result = unarchive_handler.execute(two_logins, sudo_password="password123")

    assert result["success"] is False
    assert [f["login"] for f in result["failed"]] == ["student_b"]


# ── validate: logins must be a list of valid logins ───────────────────


def test_validate_rejects_missing_logins(archive_handler: ArchiveCourseHandler) -> None:
    with pytest.raises(ValueError):
        archive_handler.validate({"provisioning": {}})

    with pytest.raises(ValueError):
        archive_handler.validate({"provisioning": {"logins": "notalist"}})


def test_validate_rejects_invalid_login(unarchive_handler: UnarchiveCourseHandler) -> None:
    with pytest.raises(ValueError, match="Invalid login"):
        unarchive_handler.validate({"provisioning": {"logins": ["bad;login"]}})

    with pytest.raises(ValueError, match="Invalid login"):
        unarchive_handler.validate({"provisioning": {"logins": ["-rf"]}})


def test_validate_empty_logins_is_valid(archive_handler: ArchiveCourseHandler) -> None:
    archive_handler.validate({"provisioning": {"logins": []}})
