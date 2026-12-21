"""Reconcile named teams' dedicated local supplementary groups.

Collision attestations and all local preflight reads precede every mutation.
OS commands cannot be rolled back with the server transaction: any failure
must be reported as success=False, never as a partially successful DB import.
"""
from __future__ import annotations

import subprocess
from typing import Any
from uuid import UUID

from config import GETENT, GPASSWD, GROUP_LOOKUP_TIMEOUT, GROUPADD, STUDENT_LOGIN_PATTERN, USERMOD
from operations.base import OperationHandler
from operations.handlers.courses import require_str
from operations.handlers.groups import team_group_name
from operations.shell import ShellCommandError, SudoAuthenticationError, run_command, run_sudo


class TeamImportHandler(OperationHandler):
    """Reconcile only target groups; never replace a user's entire group list."""

    def validate(self, params: dict[str, Any]) -> None:
        provisioning = params.get('provisioning')
        if not isinstance(provisioning, dict):
            raise ValueError('Missing or invalid provisioning block')
        course = require_str(provisioning, 'course_name')
        year = require_str(provisioning, 'academic_year')
        teams = provisioning.get('teams')
        if not isinstance(teams, list) or not teams:
            raise ValueError('provisioning.teams must be a non-empty list')
        names: dict[str, str] = {}
        groups: set[str] = set()
        member_teams: dict[str, str] = {}
        for team in teams:
            if not isinstance(team, dict):
                raise ValueError('Invalid team')
            name = require_str(team, 'team_name')
            group = team_group_name(course, year, name)
            if name in names or group in groups:
                raise ValueError('Duplicate or ambiguous target team group')
            names[name] = group
            groups.add(group)
            members = team.get('members')
            if not isinstance(members, list):
                raise ValueError('Invalid members list')
            for member in members:
                login = member.get('login') if isinstance(member, dict) else None
                if not isinstance(login, str) or not STUDENT_LOGIN_PATTERN.fullmatch(login):
                    raise ValueError('Invalid team member login')
                if login in member_teams and member_teams[login] != name:
                    raise ValueError('A login cannot belong to multiple target teams')
                member_teams[login] = name

        scope = provisioning.get('group_scope')
        if (not isinstance(scope, dict) or type(scope.get('version')) is not int
                or scope['version'] != 1 or scope.get('complete') is not True):
            raise ValueError('Missing or incomplete group scope; update backend and refetch operation')
        try:
            UUID(scope['target_project_id'])
        except (KeyError, ValueError, TypeError, AttributeError) as exc:
            raise ValueError('Invalid target project identity') from exc
        targets = scope.get('targets')
        if not isinstance(targets, list) or len(targets) != len(names):
            raise ValueError('Group scope does not cover every target')
        seen = set()
        for target in targets:
            if not isinstance(target, dict):
                raise ValueError('Invalid group attestation')
            name = target.get('team_name')
            if (not isinstance(name, str) or name not in names or name in seen
                    or target.get('group_name') != names[name] or target.get('exclusive') is not True):
                raise ValueError('Ambiguous or mismatched team group; operator ownership review required')
            seen.add(name)

    def execute(self, params: dict[str, Any], *, sudo_password: str) -> dict:
        # Direct callers cannot bypass validation or batch-wide collision checks.
        self.validate(params)
        provisioning = params['provisioning']
        teams = provisioning['teams']
        failed: list[dict[str, str]] = []
        confirmed: list[str] = []
        try:
            primary_gids = self._primary_gids()
            gid_owners = self._gid_owners()
            snapshots = {}
            for team in teams:
                group = team_group_name(provisioning['course_name'], provisioning['academic_year'], team['team_name'])
                entry = self._group(group)
                if entry is not None and gid_owners.get(entry[0]) != {group}:
                    raise ValueError(f'Team group {group} has an ambiguous local GID')
                if entry is not None and entry[0] in primary_gids:
                    raise ValueError(f'Team group {group} is used as a primary group; refusing reconciliation')
                snapshots[group] = entry
        except (ValueError, ShellCommandError, OSError, subprocess.TimeoutExpired) as exc:
            return self._result([], [{'error': str(exc)}])

        for team in teams:
            name = team['team_name']
            group = team_group_name(provisioning['course_name'], provisioning['academic_year'], name)
            desired = list(dict.fromkeys(member['login'] for member in team['members']))
            entry = snapshots[group]
            try:
                if entry is None:
                    run_sudo([GROUPADD, group], sudo_password)
                    entry = self._group(group)
                    if entry is None or entry[0] in primary_gids:
                        raise ValueError(f'Created group {group} failed ownership preflight')
                for login in sorted(entry[1] - set(desired)):
                    run_sudo([GPASSWD, '-d', login, group], sudo_password)
                for login in desired:
                    run_sudo([USERMOD, '-aG', group, login], sudo_password)
                final = self._group(group)
                if final is None or final[0] != entry[0] or final[1] != set(desired):
                    raise ValueError(f'Group {group} membership verification failed; inspect OS/DB drift')
            except SudoAuthenticationError:
                raise
            except (ValueError, ShellCommandError, OSError, subprocess.TimeoutExpired) as exc:
                failed.append({'team': name, 'error': str(exc)})
                continue
            confirmed.extend(login for login in desired if login not in confirmed)
        return self._result(confirmed, failed)

    @staticmethod
    def _result(confirmed: list[str], failed: list[dict[str, str]]) -> dict:
        return {'operation': 'IMPORT_TEAMS', 'success': not failed,
                'provisioned_logins': confirmed, 'failed': failed}

    @staticmethod
    def _primary_gids() -> set[int]:
        command = [GETENT, '-s', 'files', 'passwd']
        result = run_command(command, timeout=GROUP_LOOKUP_TIMEOUT)
        if result.returncode != 0:
            raise ShellCommandError(command, result.returncode, result.stdout, result.stderr)
        gids = set()
        for line in result.stdout.splitlines():
            fields = line.split(':')
            if (len(fields) != 7 or not fields[0] or not fields[2].isascii()
                    or not fields[2].isdigit() or not fields[3].isascii() or not fields[3].isdigit()):
                raise ValueError('Malformed local passwd enumeration')
            gids.add(int(fields[3]))
        if not gids:
            raise ValueError('Empty local passwd enumeration')
        return gids

    @staticmethod
    def _group(group: str) -> tuple[int, set[str]] | None:
        command = [GETENT, '-s', 'files', 'group', group]
        result = run_command(command, timeout=GROUP_LOOKUP_TIMEOUT)
        if result.returncode == 2 and not result.stdout:
            return None
        if result.returncode != 0:
            raise ShellCommandError(command, result.returncode, result.stdout, result.stderr)
        lines = result.stdout.splitlines()
        if len(lines) != 1:
            raise ValueError(f'Ambiguous or malformed local group {group}')
        name, gid, raw_members = TeamImportHandler._group_fields(lines[0])
        if name != group:
            raise ValueError(f'Malformed local group {group}')
        members = raw_members.split(',') if raw_members else []
        if len(members) != len(set(members)) or any(not STUDENT_LOGIN_PATTERN.fullmatch(x) for x in members):
            raise ValueError(f'Malformed local group members for {group}')
        return gid, set(members)


    @staticmethod
    def _group_fields(line: str) -> tuple[str, int, str]:
        fields = line.split(':')
        if (len(fields) != 4 or not fields[0] or not fields[2].isascii()
                or not fields[2].isdigit()):
            raise ValueError('Malformed local group enumeration')
        return fields[0], int(fields[2]), fields[3]

    @staticmethod
    def _gid_owners() -> dict[int, set[str]]:
        command = [GETENT, '-s', 'files', 'group']
        result = run_command(command, timeout=GROUP_LOOKUP_TIMEOUT)
        if result.returncode != 0:
            raise ShellCommandError(command, result.returncode, result.stdout, result.stderr)
        owners: dict[int, set[str]] = {}
        names: set[str] = set()
        for line in result.stdout.splitlines():
            name, gid, _ = TeamImportHandler._group_fields(line)
            if name in names:
                raise ValueError('Duplicate or split local group entry')
            names.add(name)
            owners.setdefault(gid, set()).add(name)
        return owners
