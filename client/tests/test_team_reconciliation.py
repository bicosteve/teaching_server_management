"""Catch stale access, namespace ambiguity and falsely successful feedback."""
from copy import deepcopy
from subprocess import CompletedProcess, TimeoutExpired

import pytest

from operations.shell import ShellCommandError, SudoAuthenticationError
from tests.team_host import Host, params_for


def test_roster_replacement_revokes_only_named_group_and_repeats_safely():
    host = Host()
    result = host.run()
    assert host.groups == {'c-os-alpha': (2300, {'ann'}),
                           'c-os-beta': (2301, {'bob'}), 'staff': (50, {'bob'})}
    assert result['success'] is True
    assert result['provisioned_logins'] == ['ann']
    assert result['failed'] == []
    assert ['/usr/bin/gpasswd', '-d', 'bob', 'c-os-alpha'] in host.commands
    assert all(args[1:3] == ['-s', 'files'] for args in host.reads)
    host.commands.clear()
    assert host.run()['success'] is True
    assert not any('/gpasswd' in args[0] for args in host.commands)


def test_empty_roster_clears_only_its_group():
    host = Host()
    result = host.run(params_for([('Alpha', [])]))
    assert host.groups['c-os-alpha'][1] == set()
    assert host.groups['c-os-beta'][1] == {'bob'}
    assert result['success'] is True and result['provisioned_logins'] == []


def test_moves_between_named_teams_and_duplicate_logins():
    host = Host()
    result = host.run(params_for([('Alpha', ['bob', 'bob']), ('Beta', ['ann'])]))
    assert host.groups['c-os-alpha'][1] == {'bob'}
    assert host.groups['c-os-beta'][1] == {'ann'}
    assert host.groups['staff'][1] == {'bob'}
    assert result['success'] is True
    assert result['provisioned_logins'] == ['bob', 'ann']


@pytest.mark.parametrize('mutation', [
    lambda p: p['provisioning'].pop('group_scope'),
    lambda p: p['provisioning']['group_scope'].update(version=2),
    lambda p: p['provisioning']['group_scope'].update(version=True),
    lambda p: p['provisioning']['group_scope'].update(complete=False),
    lambda p: p['provisioning']['group_scope'].update(complete='true'),
    lambda p: p['provisioning']['group_scope'].update(target_project_id='bad'),
    lambda p: p['provisioning']['group_scope'].update(targets=[]),
    lambda p: p['provisioning']['group_scope']['targets'][0].update(exclusive=False),
    lambda p: p['provisioning']['group_scope']['targets'][0].update(exclusive='true'),
    lambda p: p['provisioning']['group_scope']['targets'][0].update(group_name='staff'),
    lambda p: p['provisioning']['group_scope']['targets'][0].update(team_name='Other'),
    lambda p: p['provisioning']['group_scope']['targets'].append(deepcopy(p['provisioning']['group_scope']['targets'][0])),
    lambda p: p['provisioning']['teams'][0]['members'].append({'login': 'BAD LOGIN'}),
])
def test_invalid_scope_or_login_rejects_before_any_mutation(mutation):
    host = Host()
    params = params_for()
    mutation(params)
    before = deepcopy(host.groups)
    with pytest.raises(ValueError):
        host.run(params)
    assert host.groups == before and host.commands == []


def test_collision_in_later_target_prevents_earlier_creation():
    host = Host({})
    params = params_for([('Alpha', ['ann']), ('Beta', ['bob'])])
    params['provisioning']['group_scope']['targets'][1]['exclusive'] = False
    with pytest.raises(ValueError):
        host.run(params)
    assert host.commands == []


def test_duplicate_derived_targets_reject_even_with_exclusive_attestations():
    host = Host()
    with pytest.raises(ValueError):
        host.run(params_for([('Alpha Squad', ['ann']), ('Alpha_Squad', ['bob'])]))
    assert host.commands == []


def test_primary_gid_use_on_later_team_prevents_all_mutations():
    host = Host()
    host.passwd += 'other:x:2000:2301::/home/other:/bin/sh\n'
    result = host.run(params_for([('Alpha', ['ann']), ('Beta', [])]))
    assert result['success'] is False
    assert host.commands == []
    assert host.groups['c-os-alpha'][1] == {'ann', 'bob'}


@pytest.mark.parametrize('text', [
    '', 'bad\n', 'c-os-alpha:x:not-a-gid:ann,bob\n',
    'other:x:2300:ann,bob\n', 'c-os-alpha:x:2300:ann,bob\nc-os-alpha:x:2300:ann\n',
    'c-os-alpha:x:2300:ann,BAD LOGIN\n',
])
def test_malformed_group_preflight_fails_without_mutation(text):
    host = Host()
    host.on_read = lambda args, n: CompletedProcess(args, 0, text, '') if args[-1] == 'c-os-alpha' else None
    result = host.run()
    assert result['success'] is False and result['failed']
    assert host.commands == []


@pytest.mark.parametrize('text', ['', 'bad\n', 'ann:x:1001:no-gid::/home/ann:/bin/sh\n'])
def test_bad_passwd_enumeration_cannot_attest_primary_group_safety(text):
    host = Host()
    host.passwd = text
    assert host.run()['success'] is False
    assert host.commands == []


@pytest.mark.parametrize('failure', [1, 3, TimeoutExpired('getent', 10), OSError('missing getent')])
def test_lookup_errors_do_not_mean_absent_group(failure):
    host = Host()
    def read(args, n):
        if args[-1] == 'c-os-alpha':
            if isinstance(failure, Exception):
                raise failure
            return CompletedProcess(args, failure, '', 'lookup failed')
    host.on_read = read
    assert host.run()['success'] is False
    assert host.commands == []


def test_absent_group_is_created_then_verified():
    host = Host({})
    result = host.run()
    assert result['success'] is True
    assert host.groups['c-os-alpha'][1] == {'ann'}
    assert host.commands[0] == ['/usr/sbin/groupadd', 'c-os-alpha']


@pytest.mark.parametrize('command_name', ['gpasswd', 'usermod', 'groupadd'])
def test_mutation_failure_never_reports_batch_success(command_name):
    host = Host({} if command_name == 'groupadd' else None)
    def fail(args):
        if args[0].endswith('/' + command_name):
            raise ShellCommandError(args, 1, stderr='denied')
    host.on_change = fail
    result = host.run()
    assert result['success'] is False and result['failed']
    assert result['provisioned_logins'] == []


def test_failure_isolated_for_diagnostics_but_batch_still_failed():
    host = Host()
    def fail(args):
        if args[0].endswith('/gpasswd') and args[-1] == 'c-os-alpha':
            raise ShellCommandError(args, 1, stderr='denied')
    host.on_change = fail
    result = host.run(params_for([('Alpha', ['ann']), ('Beta', [])]))
    assert result['success'] is False
    assert host.groups['c-os-beta'][1] == set()
    assert result['provisioned_logins'] == []


def test_sudo_authentication_failure_propagates():
    host = Host()
    def fail(args):
        raise SudoAuthenticationError('wrong password')
    host.on_change = fail
    with pytest.raises(SudoAuthenticationError):
        host.run()


@pytest.mark.parametrize('failure', ['mismatch', 'lookup', 'timeout'])
def test_post_read_must_prove_exact_membership(failure):
    host = Host()
    count = 0
    def read(args, n):
        nonlocal count
        if args[-1] == 'c-os-alpha':
            count += 1
            if count >= 2:
                if failure == 'timeout':
                    raise TimeoutExpired('getent', 10)
                return CompletedProcess(args, 1 if failure == 'lookup' else 0,
                    'c-os-alpha:x:2300:ann,bob\n', '')
    host.on_read = read
    result = host.run()
    assert result['success'] is False
    assert result['provisioned_logins'] == []


def test_ui_posts_failed_handler_result_as_failed_feedback():
    from unittest.mock import Mock, patch
    from ui.app import App
    host = Host()
    host.on_change = lambda args: (_ for _ in ()).throw(ShellCommandError(args, 1))
    app = App('http://localhost:8080')
    operation = {'id': 'op-1', 'type': 'IMPORT_TEAMS', 'payload': params_for()}
    app.state.operations = [operation]
    app.state.checked = {'op-1'}
    client = Mock()
    client.list_approved_operations.return_value = []
    client.report_execution_feedback.return_value = {'status': 'FAILED'}
    with (patch('ui.app.ask_password', return_value='fake-test-password'),
          patch('operations.handlers.teams.run_command', side_effect=host.read),
          patch('operations.handlers.teams.run_sudo', side_effect=host.change),
          patch('subprocess.run', side_effect=AssertionError('Real subprocess forbidden'))):
        app.run_checked(client)
    assert client.report_execution_feedback.call_args.kwargs['success'] is False
    assert 'Error:' in app.state.status


def test_same_login_in_multiple_targets_rejects_before_mutation():
    host = Host()
    with pytest.raises(ValueError):
        host.run(params_for([('Alpha', ['ann']), ('Beta', ['ann'])]))
    assert host.commands == []


def test_local_gid_alias_rejects_before_any_mutation():
    host = Host()
    host.groups['unrelated-alias'] = (2300, {'bob'})
    result = host.run()
    assert result['success'] is False
    assert host.commands == []


@pytest.mark.parametrize('failure', ['duplicate', 'bad-gid', 'lookup-error'])
def test_group_enumeration_cannot_hide_ambiguous_gid_ownership(failure):
    host = Host()
    def read(args, n):
        if args[-1] == 'group':
            text = ('c-os-alpha:x:2300:ann,bob\nc-os-alpha:x:2300:bob\n'
                    if failure == 'duplicate' else 'other:x:-5:ann\n')
            return CompletedProcess(args, 1 if failure == 'lookup-error' else 0, text, '')
    host.on_read = read
    result = host.run()
    assert result['success'] is False
    assert host.commands == []


def test_preflight_timeout_in_later_group_prevents_earlier_mutation():
    host = Host()
    def read(args, n):
        if args[-1] == 'c-os-beta':
            raise TimeoutExpired('getent', 10)
    host.on_read = read
    assert host.run(params_for([('Alpha', ['ann']), ('Beta', [])]))['success'] is False
    assert host.commands == []
