"""F18 — client SSH-lockout recovery cron: watcher + applier (direct-root).

The cron runs as root, so it NEVER uses sudo (``run_sudo`` is interactive-only).
The watcher parses ``faillock`` output and reports locked-out students; the
applier drains APPROVED recoveries from the agent API, unlocks each account by
running ``faillock --user <login> --reset`` directly, and posts feedback. A login
that fails ``STUDENT_LOGIN_PATTERN`` is never turned into an argv (N3).
"""

from __future__ import annotations

from unittest.mock import Mock, call, patch
from uuid import uuid4

import pytest

from config import FAILLOCK
from operations import ssh_recovery


# A realistic `faillock` report: a per-user section header line "login:" then a
# table of timestamped failures. xnovak01 has 3 (>= threshold), ygamma02 has 1
# (sub-threshold), root has 5 (skipped — system account), "Bad Name" is malformed.
FAILLOCK_OUTPUT = """\
xnovak01:
When                Type  Source                                           Valid
2026-12-19 08:00:01 RHOST 10.0.0.5                                           V
2026-12-19 08:00:04 RHOST 10.0.0.5                                           V
2026-12-19 08:00:09 RHOST 10.0.0.5                                           V

ygamma02:
When                Type  Source                                           Valid
2026-12-19 07:10:00 RHOST 10.0.0.9                                           V

root:
When                Type  Source                                           Valid
2026-12-19 06:00:00 RHOST 10.0.0.1                                           V
2026-12-19 06:00:02 RHOST 10.0.0.1                                           V
2026-12-19 06:00:05 RHOST 10.0.0.1                                           V
2026-12-19 06:00:07 RHOST 10.0.0.1                                           V
2026-12-19 06:00:09 RHOST 10.0.0.1                                           V
"""


def test_detect_locked_students_returns_only_at_threshold_students() -> None:
    """Only logins at/above threshold, matching the pattern, non-system."""
    with patch(
        "operations.ssh_recovery.run_root",
        return_value=Mock(returncode=0, stdout=FAILLOCK_OUTPUT, stderr=""),
    ):
        locked = ssh_recovery.detect_locked_students()

    assert locked == ["xnovak01"]  # ygamma02 sub-threshold; root skipped


def test_detect_skips_malformed_and_system_lines() -> None:
    """Malformed section headers and system accounts never appear."""
    noisy = FAILLOCK_OUTPUT + "\nBad Name:\n2026-12-19 09:00:00 RHOST x V\n" * 3
    with patch(
        "operations.ssh_recovery.run_root",
        return_value=Mock(returncode=0, stdout=noisy, stderr=""),
    ):
        locked = ssh_recovery.detect_locked_students()

    assert "root" not in locked
    assert all(login == login.strip() and " " not in login for login in locked)


def test_detect_counts_only_valid_rows() -> None:
    """Only Valid (V) rows count; expired (I) rows and post-unlock stragglers don't."""
    # zmixed03 has 3 rows but only 2 are Valid -> sub-threshold, not reported.
    output = (
        "zmixed03:\n"
        "When                Type  Source      Valid\n"
        "2026-12-19 08:00:01 RHOST 10.0.0.5     V\n"
        "2026-12-19 08:00:04 RHOST 10.0.0.5     I\n"
        "2026-12-19 08:00:09 RHOST 10.0.0.5     V\n"
    )
    with patch(
        "operations.ssh_recovery.run_root",
        return_value=Mock(returncode=0, stdout=output, stderr=""),
    ):
        locked = ssh_recovery.detect_locked_students()

    assert "zmixed03" not in locked


def test_report_lockouts_posts_each_and_tolerates_suppression() -> None:
    """Each login is POSTed; a benign/suppressed response does not raise."""
    client = Mock()
    client.report_ssh_lockout.side_effect = [
        {"status": "CREATED"},
        {"status": "SUPPRESSED_COOLDOWN"},
    ]

    ssh_recovery.report_lockouts(client, ["xnovak01", "ymaly02"])

    client.report_ssh_lockout.assert_has_calls(
        [call("xnovak01"), call("ymaly02")]
    )
    assert client.report_ssh_lockout.call_count == 2


def test_report_lockouts_logs_and_skips_a_rejected_login() -> None:
    """A 400 for one login is logged and skipped; the tick does not crash."""
    import httpx

    client = Mock()
    bad = httpx.HTTPStatusError(
        "400", request=Mock(), response=Mock(status_code=400)
    )
    client.report_ssh_lockout.side_effect = [bad, {"status": "CREATED"}]

    # Must not raise even though the first login is rejected.
    ssh_recovery.report_lockouts(client, ["Bad", "xnovak01"])

    assert client.report_ssh_lockout.call_count == 2


def test_drain_recoveries_unlocks_directly_without_sudo_and_feeds_back() -> None:
    """Each recovery runs faillock --reset (no sudo) then posts success."""
    op_id = str(uuid4())
    client = Mock()
    client.list_ssh_recoveries.return_value = [{"id": op_id, "login": "xnovak01"}]

    with patch(
        "operations.ssh_recovery.run_root",
        return_value=Mock(returncode=0, stdout="", stderr=""),
    ) as mock_root:
        ssh_recovery.drain_recoveries(client)

    # The unlock argv is EXACTLY faillock --user <login> --reset, run directly.
    argv = mock_root.call_args_list[-1].args[0]
    assert argv == [FAILLOCK, "--user", "xnovak01", "--reset"]
    assert "sudo" not in argv[0]
    client.report_recovery_feedback.assert_called_once()
    kwargs = client.report_recovery_feedback.call_args.kwargs
    assert kwargs.get("success") is True or client.report_recovery_feedback.call_args.args[1] is True


def test_drain_recovery_unlock_failure_reports_failure_and_continues() -> None:
    """An unlock failure posts success=False and does not stop the loop."""
    client = Mock()
    client.list_ssh_recoveries.return_value = [
        {"id": str(uuid4()), "login": "xnovak01"},
        {"id": str(uuid4()), "login": "ymaly02"},
    ]

    with patch(
        "operations.ssh_recovery.run_root",
        return_value=Mock(returncode=1, stdout="", stderr="no such user"),
    ):
        ssh_recovery.drain_recoveries(client)

    # Both ops attempted; both reported (as failures).
    assert client.report_recovery_feedback.call_count == 2
    for c in client.report_recovery_feedback.call_args_list:
        success = c.kwargs.get("success")
        if success is None and len(c.args) >= 2:
            success = c.args[1]
        assert success is False


def test_drain_recoveries_never_builds_argv_from_an_invalid_login() -> None:
    """A login that fails the pattern is never turned into an unlock argv (N3)."""
    client = Mock()
    client.list_ssh_recoveries.return_value = [
        {"id": str(uuid4()), "login": "a; rm -rf /"},
    ]

    with patch("operations.ssh_recovery.run_root") as mock_root:
        ssh_recovery.drain_recoveries(client)

    mock_root.assert_not_called()  # injection payload never executed
