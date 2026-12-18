"""Tests for the FirewallRulesHandler (F9) and run_sudo_with_content."""

from __future__ import annotations

from unittest.mock import Mock, patch

import pytest

from operations.handlers.files import FILE_PERMISSION, firewall_rules_path
from operations.handlers.firewall import FirewallRulesHandler
from operations.handlers.groups import team_group_name


@pytest.fixture
def handler() -> FirewallRulesHandler:
    return FirewallRulesHandler()


@pytest.fixture
def params() -> dict:
    return {
        "team_id": "11111111-1111-1111-1111-111111111111",
        "course_name": "PA1",
        "academic_year": "2026/2027",
        "project_name": "Proj A",
        "team_name": "Alpha Team",
        "iptables_rules": "-A INPUT -j DROP",
        "hosts_allow": "sshd : ALL",
    }


def _content_calls(mock_content):
    """(command_list, content) tuples from run_sudo_with_content calls."""
    return [(call.args[0], call.args[2]) for call in mock_content.call_args_list]


def test_writes_both_files_via_tee_stdin(handler, params):
    ip_path = str(firewall_rules_path("PA1", "2026/2027", "Proj A", "Alpha Team", "iptables.rules"))
    ha_path = str(firewall_rules_path("PA1", "2026/2027", "Proj A", "Alpha Team", "hosts.allow"))
    with (
        patch("operations.handlers.firewall.run_command", return_value=Mock(returncode=0)),
        patch("operations.handlers.firewall.run_sudo"),
        patch("operations.handlers.firewall.run_sudo_with_content") as mock_content,
    ):
        result = handler.execute(params, sudo_password="pw")

    assert result["operation"] == "WRITE_FIREWALL_RULES"
    calls = _content_calls(mock_content)
    assert len(calls) == 2
    written_paths = {cmd[-1] for cmd, _ in calls}
    assert ip_path in written_paths
    assert ha_path in written_paths
    # content matched to the right path
    by_path = {cmd[-1]: content for cmd, content in calls}
    assert by_path[ip_path] == "-A INPUT -j DROP"
    assert by_path[ha_path] == "sshd : ALL"


def test_rule_text_never_in_argv(handler, params):
    params["iptables_rules"] = "-A INPUT `whoami`"
    with (
        patch("operations.handlers.firewall.run_command", return_value=Mock(returncode=0)),
        patch("operations.handlers.firewall.run_sudo"),
        patch("operations.handlers.firewall.run_sudo_with_content") as mock_content,
    ):
        handler.execute(params, sudo_password="pw")

    for cmd, _ in _content_calls(mock_content):
        for token in cmd:
            assert "`whoami`" not in token


def test_empty_field_writes_empty_file(handler, params):
    params["hosts_allow"] = ""
    ha_path = str(firewall_rules_path("PA1", "2026/2027", "Proj A", "Alpha Team", "hosts.allow"))
    with (
        patch("operations.handlers.firewall.run_command", return_value=Mock(returncode=0)),
        patch("operations.handlers.firewall.run_sudo"),
        patch("operations.handlers.firewall.run_sudo_with_content") as mock_content,
    ):
        handler.execute(params, sudo_password="pw")

    by_path = {cmd[-1]: content for cmd, content in _content_calls(mock_content)}
    assert by_path[ha_path] == ""


def test_traversal_team_name_is_neutralized(handler, params):
    # A traversal-shaped team name is slugified (../../etc -> etc), so the
    # written paths stay under the team's firewall/ dir and cannot escape root.
    params["team_name"] = "../../etc"
    with (
        patch("operations.handlers.firewall.run_command", return_value=Mock(returncode=0)),
        patch("operations.handlers.firewall.run_sudo"),
        patch("operations.handlers.firewall.run_sudo_with_content") as mock_content,
    ):
        handler.execute(params, sudo_password="pw")

    for cmd, _ in _content_calls(mock_content):
        path = cmd[-1]
        assert "/firewall/" in path
        assert ".." not in path
        assert path.startswith("/srv/teaching-server-management/")


def test_empty_team_name_raises(handler, params):
    # A team name that slugifies to empty cannot derive a path -> ValueError.
    params["team_name"] = "///"
    with (
        patch("operations.handlers.firewall.run_command", return_value=Mock(returncode=0)),
        patch("operations.handlers.firewall.run_sudo"),
        patch("operations.handlers.firewall.run_sudo_with_content"),
    ):
        with pytest.raises(ValueError):
            handler.execute(params, sudo_password="pw")


def test_dir_created_with_group_ownership(handler, params):
    group = team_group_name("PA1", "2026/2027", "Alpha Team")
    with (
        patch("operations.handlers.firewall.run_command", return_value=Mock(returncode=0)),
        patch("operations.handlers.firewall.run_sudo") as mock_run_sudo,
        patch("operations.handlers.firewall.run_sudo_with_content"),
    ):
        handler.execute(params, sudo_password="pw")

    commands = [call.args[0] for call in mock_run_sudo.call_args_list]
    assert any(c[0].endswith("mkdir") and "-p" in c for c in commands)
    assert any(c[0].endswith("chown") and f"root:{group}" in c for c in commands)
    assert any(
        c[0].endswith("chmod") and FILE_PERMISSION["FIREWALL_DIR"] in c for c in commands
    )
    assert any(
        c[0].endswith("chmod") and FILE_PERMISSION["FIREWALL_FILE"] in c for c in commands
    )
