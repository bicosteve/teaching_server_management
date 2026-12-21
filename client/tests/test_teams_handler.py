"""Tests for the IMPORT_TEAMS client handler and team group-name derivation."""

from __future__ import annotations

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


# ── TeamImportHandler (stateful, mocked Linux boundary) ──────────────

from tests.team_host import Host, params_for  # noqa: E402
from operations.shell import ShellCommandError, SudoAuthenticationError  # noqa: E402


def test_team_import_creates_group_and_adds_members():
    host = Host({})
    result = host.run(params_for([('Alpha', ['ann', 'bob'])]))
    assert result['success'] is True
    assert result['provisioned_logins'] == ['ann', 'bob']
    assert host.groups['c-os-alpha'][1] == {'ann', 'bob'}
    assert host.commands[0] == ['/usr/sbin/groupadd', 'c-os-alpha']


def test_team_import_group_idempotent_when_group_exists():
    host = Host()
    result = host.run(params_for([('Alpha', ['ann', 'bob'])]))
    assert result['success'] is True
    assert not any(args[0].endswith('/groupadd') for args in host.commands)


def test_team_import_failed_member_is_not_confirmed_and_batch_is_failed():
    host = Host({})
    def fail(args):
        if args[-1] == 'bob':
            raise ShellCommandError(args, 1, stderr='usermod failed')
    host.on_change = fail
    result = host.run(params_for([('Alpha', ['ann', 'bob'])]))
    assert result['success'] is False
    assert result['provisioned_logins'] == []
    assert result['failed'][0]['team'] == 'Alpha'
    assert host.groups['c-os-alpha'][1] == {'ann'}  # truthful partial OS drift


def test_team_import_sudo_auth_error_propagates():
    host = Host({})
    def fail(args):
        raise SudoAuthenticationError('incorrect sudo password')
    host.on_change = fail
    with pytest.raises(SudoAuthenticationError):
        host.run()


def test_team_import_isolates_one_failing_team_groupadd():
    host = Host({})
    def fail(args):
        if args == ['/usr/sbin/groupadd', 'c-os-alpha']:
            raise ShellCommandError(args, 1, stderr='groupadd failed')
    host.on_change = fail
    result = host.run(params_for([('Alpha', ['ann']), ('Beta', ['bob'])]))
    assert result['success'] is False
    assert result['provisioned_logins'] == ['bob']
    assert 'c-os-alpha' not in host.groups
    assert host.groups['c-os-beta'][1] == {'bob'}


def test_team_import_revalidates_login_at_execute():
    host = Host({})
    with pytest.raises(ValueError):
        host.run(params_for([('Alpha', ['ann', 'BAD LOGIN'])]))
    assert host.commands == []


def test_validate_rejects_bad_login():
    with pytest.raises(ValueError):
        Host().handler.validate(params_for([('Alpha', ['BAD LOGIN'])]))
