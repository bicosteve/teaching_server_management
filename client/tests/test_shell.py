"""Tests for shell helpers, incl. run_sudo_with_content (F9)."""

from __future__ import annotations

from unittest.mock import Mock, patch

import pytest

from operations.shell import (
    ShellCommandError,
    SudoAuthenticationError,
    run_sudo_with_content,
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
