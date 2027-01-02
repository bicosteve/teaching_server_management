"""Tests for shell helpers, incl. run_sudo_with_content (F9)."""

from __future__ import annotations

from unittest.mock import Mock, patch

import pytest

from operations.shell import (
    ShellCommandError,
    SudoAuthenticationError,
    run_sudo_with_content,
    is_sudo_auth_failure,
    sudo_auth_messages,
)


def test_run_sudo_with_content_passes_password_then_content():
    with patch(
        "operations.shell.run_command", return_value=Mock(returncode=0)
    ) as mock_run:
        run_sudo_with_content(["/usr/bin/tee", "/path/file"], "pw", "CONTENT")

    assert mock_run.call_count == 1
    call = mock_run.call_args
    assert call.kwargs["input_text"] == "pw\nCONTENT"


def test_run_sudo_with_content_raises_auth_on_bad_password():
    with patch(
        "operations.shell.run_command",
        return_value=Mock(returncode=1, stderr="Sorry, try again.", stdout=""),
    ):
        with pytest.raises(SudoAuthenticationError):
            run_sudo_with_content(["/usr/bin/tee", "/path/file"], "pw", "CONTENT")


def test_run_sudo_with_content_raises_shell_error_on_failure():
    with patch(
        "operations.shell.run_command",
        return_value=Mock(returncode=2, stderr="disk full", stdout=""),
    ):
        with pytest.raises(ShellCommandError):
            run_sudo_with_content(["/usr/bin/tee", "/path/file"], "pw", "CONTENT")

# Sudo error classification and diagnostics (PROV-04).
def test_incorrect_password():
    assert is_sudo_auth_failure("sudo: 1 incorrect password attempt")


def test_missing_password():
    assert is_sudo_auth_failure("sudo: no password was provided")


def test_unrelated_command_error():
    assert not is_sudo_auth_failure("usermod: authentication failed")


def test_ignore_stdout():
    assert not is_sudo_auth_failure("", "authentication failed")


def test_incorrect_password_message():
    assert sudo_auth_messages("Sorry, try again.") == (
        "Incorrect sudo password. Please try again."
    )


def test_missing_password_message():
    assert sudo_auth_messages("sudo: no password was provided") == (
        "No sudo password was provided."
    )


def test_multiple_error_messages():
    error = (
        "Warning: previous incorrect password attempt\n"
        "sudo: no password was provided"
    )

    assert sudo_auth_messages(error) == (
        "No sudo password was provided."
    )