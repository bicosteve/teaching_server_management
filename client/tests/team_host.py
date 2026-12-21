"""Stateful shadow-utils double. No real account command may escape these tests."""
from copy import deepcopy
from subprocess import CompletedProcess
from uuid import UUID
from unittest.mock import patch

from operations.handlers.groups import team_group_name
from operations.handlers.teams import TeamImportHandler

PROJECT = str(UUID(int=1))


def params_for(teams=None):
    teams = teams if teams is not None else [('Alpha', ['ann'])]
    return {'provisioning': {
        'course_name': 'OS', 'academic_year': '2025',
        'teams': [{'team_name': name, 'members': [{'login': x} for x in logins]} for name, logins in teams],
        'group_scope': {'version': 1, 'complete': True, 'target_project_id': PROJECT,
            'targets': [{'team_name': name, 'group_name': team_group_name('OS', '2025', name),
                         'exclusive': True} for name, _ in teams]},
    }}


class Host:
    def __init__(self, groups=None):
        self.groups = deepcopy(groups if groups is not None else {
            'c-os-alpha': (2300, {'ann', 'bob'}),
            'c-os-beta': (2301, {'bob'}), 'staff': (50, {'bob'}),
        })
        self.passwd = 'root:x:0:0:root:/root:/bin/sh\nann:x:1001:1001::/home/ann:/bin/sh\nbob:x:1002:1002::/home/bob:/bin/sh\n'
        self.commands = []
        self.reads = []
        self.on_read = None
        self.on_change = None
        self.handler = TeamImportHandler()

    def read(self, args, **kwargs):
        self.reads.append(args)
        if self.on_read:
            override = self.on_read(args, len(self.reads))
            if override is not None:
                return override
        # Accept the old lookup for baseline regression; assertions below require files-only after fix.
        database = args[-1] if args[-1] in ('passwd', 'group') else args[-2]
        if database == 'passwd':
            return CompletedProcess(args, 0, self.passwd, '')
        if args[-1] == 'group':
            text = ''.join(f'{name}:x:{gid}:{",".join(sorted(members))}\n'
                for name, (gid, members) in self.groups.items())
            return CompletedProcess(args, 0, text, '')
        name = args[-1]
        if name not in self.groups:
            return CompletedProcess(args, 2, '', '')
        gid, members = self.groups[name]
        return CompletedProcess(args, 0, f'{name}:x:{gid}:{",".join(sorted(members))}\n', '')

    def change(self, args, password):
        assert password == 'fake-test-password'
        self.commands.append(args)
        if self.on_change:
            self.on_change(args)
        if args[0].endswith('/groupadd'):
            assert len(args) == 2
            self.groups[args[1]] = (3000 + len(self.groups), set())
        elif args[0].endswith('/usermod'):
            assert args[1] == '-aG', 'Must never replace unrelated supplementary groups'
            self.groups[args[2]][1].add(args[3])
        elif args[0].endswith('/gpasswd'):
            assert args[1] == '-d' and len(args) == 4
            self.groups[args[3]][1].remove(args[2])
        else:
            raise AssertionError(f'Unexpected command: {args}')

    def run(self, params=None):
        with (patch('operations.handlers.teams.run_command', side_effect=self.read),
              patch('operations.handlers.teams.run_sudo', side_effect=self.change),
              patch('subprocess.run', side_effect=AssertionError('Real subprocess forbidden'))):
            return self.handler.execute(params or params_for(), sudo_password='fake-test-password')
