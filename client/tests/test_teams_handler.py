"""Tests for the IMPORT_TEAMS client handler and team group-name derivation."""

from __future__ import annotations

from unittest.mock import Mock, patch

import pytest

from operations.handlers.groups import team_group_name


def test_team_group_name_derives_within_budget():
    g = team_group_name("Operating Systems", "2025/26", "Alpha Team")
    assert g.startswith("c-")
    assert "alpha" in g
    assert len(g) <= 32
    # validates against the Linux group pattern
    from config import LINUX_GROUP_NAME_PATTERN

    assert LINUX_GROUP_NAME_PATTERN.fullmatch(g)


def test_team_group_name_rejects_empty_team():
    with pytest.raises(ValueError):
        team_group_name("OS", "2025", "")


def test_team_group_name_long_course_keeps_full_team_slug():
    # Pins the core budget guarantee: the course slug truncates, but the
    # team slug survives intact so teams stay distinguishable.
    from config import LINUX_GROUP_NAME_PATTERN

    g = team_group_name(
        "A Very Long Course Name That Exceeds Everything", "2025", "Beta Squad Nine"
    )
    assert g.endswith("-beta-squad-nine")
    assert len(g) <= 32
    assert g.startswith("c-")
    assert LINUX_GROUP_NAME_PATTERN.fullmatch(g)


def test_team_group_name_rejects_unresolvable_overflow():
    # Team slug + prefix alone exceeds the 32-char budget: no course room
    # left, so the overflow is unresolvable and must raise.
    with pytest.raises(ValueError):
        team_group_name(
            "OS", "2025", "Supercalifragilistic Expialidocious Team Alpha"
        )


# ── TeamImportHandler (IMPORT_TEAMS client handler) ───────────────────

from operations.handlers.teams import TeamImportHandler  # noqa: E402
from operations.shell import ShellCommandError, SudoAuthenticationError  # noqa: E402


@pytest.fixture
def team_handler() -> "TeamImportHandler":
    return TeamImportHandler()


@pytest.fixture
def team_params() -> dict:
    return {
        "provisioning": {
            "course_name": "Operating Systems",
            "academic_year": "2025",
            "teams": [
                {
                    "team_name": "Alpha",
                    "members": [{"login": "ann"}, {"login": "bob"}],
                },
            ],
        },
    }


def test_team_import_creates_group_and_adds_members(
    team_handler: "TeamImportHandler", team_params: dict
) -> None:
    """Group does not exist → groupadd, then usermod -aG for each member."""
    group = team_group_name("Operating Systems", "2025", "Alpha")

    with (
        # getent group → not found (non-zero) → groupadd runs
        patch(
            "operations.handlers.teams.run_command",
            return_value=Mock(returncode=1),
        ),
        patch("operations.handlers.teams.run_sudo") as mock_run_sudo,
    ):
        result = team_handler.execute(team_params, sudo_password="pw")

    assert result["operation"] == "IMPORT_TEAMS"
    assert result["provisioned_logins"] == ["ann", "bob"]
    assert result["failed"] == []

    commands = [call.args[0] for call in mock_run_sudo.call_args_list]
    # groupadd <group>, usermod -aG <group> ann, usermod -aG <group> bob
    assert commands[0][1:] == [group]
    assert "groupadd" in commands[0][0]
    assert commands[1][1:] == ["-aG", group, "ann"]
    assert "usermod" in commands[1][0]
    assert commands[2][1:] == ["-aG", group, "bob"]


def test_team_import_group_idempotent_when_group_exists(
    team_handler: "TeamImportHandler", team_params: dict
) -> None:
    """getent group returns 0 → skip groupadd, still usermod members."""
    with (
        # getent group → found (0) → no groupadd
        patch(
            "operations.handlers.teams.run_command",
            return_value=Mock(returncode=0),
        ),
        patch("operations.handlers.teams.run_sudo") as mock_run_sudo,
    ):
        result = team_handler.execute(team_params, sudo_password="pw")

    assert result["provisioned_logins"] == ["ann", "bob"]
    assert result["failed"] == []
    # Only the two usermod calls (no groupadd).
    assert mock_run_sudo.call_count == 2
    for call in mock_run_sudo.call_args_list:
        assert "usermod" in call.args[0][0]


def test_team_import_isolates_one_failing_member(
    team_handler: "TeamImportHandler", team_params: dict
) -> None:
    """usermod for bob raises ShellCommandError → bob failed, ann provisioned."""

    def run_sudo_side_effect(command: list[str], password: str) -> None:
        if "bob" in command:
            raise ShellCommandError(command=command, returncode=1, stderr="usermod: fail")
        return None

    with (
        patch(
            "operations.handlers.teams.run_command",
            return_value=Mock(returncode=1),
        ),
        patch(
            "operations.handlers.teams.run_sudo",
            side_effect=run_sudo_side_effect,
        ),
    ):
        result = team_handler.execute(team_params, sudo_password="pw")

    assert result["provisioned_logins"] == ["ann"]
    assert len(result["failed"]) == 1
    assert result["failed"][0]["login"] == "bob"
    assert "error" in result["failed"][0]


def test_team_import_sudo_auth_error_propagates(
    team_handler: "TeamImportHandler", team_params: dict
) -> None:
    """SudoAuthenticationError aborts the batch (systemic, not per-member)."""
    with (
        patch(
            "operations.handlers.teams.run_command",
            return_value=Mock(returncode=1),
        ),
        patch(
            "operations.handlers.teams.run_sudo",
            side_effect=SudoAuthenticationError("incorrect sudo password"),
        ),
    ):
        with pytest.raises(SudoAuthenticationError, match="incorrect sudo password"):
            team_handler.execute(team_params, sudo_password="wrong")


def test_team_import_isolates_one_failing_team_groupadd(
    team_handler: "TeamImportHandler",
) -> None:
    """groupadd fails for Alpha → Alpha recorded failed, Beta still provisions."""
    params = {
        "provisioning": {
            "course_name": "Operating Systems",
            "academic_year": "2025",
            "teams": [
                {"team_name": "Alpha", "members": [{"login": "ann"}]},
                {"team_name": "Beta", "members": [{"login": "bob"}]},
            ],
        },
    }
    group_alpha = team_group_name("Operating Systems", "2025", "Alpha")

    def run_sudo_side_effect(command: list[str], password: str) -> None:
        # groupadd for Alpha's derived group fails; everything else succeeds.
        if "groupadd" in command[0] and group_alpha in command:
            raise ShellCommandError(
                command=command, returncode=1, stderr="groupadd: failure"
            )
        return None

    with (
        # Both groups absent → groupadd attempted for each team.
        patch(
            "operations.handlers.teams.run_command",
            return_value=Mock(returncode=1),
        ),
        patch(
            "operations.handlers.teams.run_sudo",
            side_effect=run_sudo_side_effect,
        ) as mock_run_sudo,
    ):
        # Returns normally — no exception leaks across teams.
        result = team_handler.execute(params, sudo_password="pw")

    # Alpha's member never provisioned; a team-level failure was recorded.
    assert "ann" not in result["provisioned_logins"]
    assert any(f.get("team") == "Alpha" for f in result["failed"])
    # Beta unaffected — still provisioned.
    assert "bob" in result["provisioned_logins"]
    # No usermod ever ran for Alpha's failed group.
    for call in mock_run_sudo.call_args_list:
        command = call.args[0]
        if "usermod" in command[0]:
            assert "ann" not in command


def test_team_import_revalidates_login_at_execute(
    team_handler: "TeamImportHandler",
) -> None:
    """An execute-time invalid login is failed and never reaches a usermod argv."""
    params = {
        "provisioning": {
            "course_name": "Operating Systems",
            "academic_year": "2025",
            "teams": [
                {
                    "team_name": "Alpha",
                    # First member is valid; second is invalid at execute time.
                    "members": [{"login": "ann"}, {"login": "BAD LOGIN"}],
                },
            ],
        },
    }

    with (
        patch(
            "operations.handlers.teams.run_command",
            return_value=Mock(returncode=1),
        ),
        patch("operations.handlers.teams.run_sudo") as mock_run_sudo,
    ):
        result = team_handler.execute(params, sudo_password="pw")

    # Valid sibling still provisions.
    assert result["provisioned_logins"] == ["ann"]
    # Invalid login recorded, not provisioned.
    assert any(f.get("login") == "BAD LOGIN" for f in result["failed"])
    # The invalid login never reaches a usermod argv.
    for call in mock_run_sudo.call_args_list:
        command = call.args[0]
        if "usermod" in command[0]:
            assert "BAD LOGIN" not in command


def test_validate_rejects_bad_login():
    with pytest.raises(ValueError):
        TeamImportHandler().validate(
            {
                "provisioning": {
                    "course_name": "OS",
                    "academic_year": "2025",
                    "teams": [
                        {"team_name": "Alpha", "members": [{"login": "BAD LOGIN"}]}
                    ],
                }
            }
        )
