"""PROV-05: students are created for SFTP-only access (explicit private group, policy group)."""

from __future__ import annotations

from unittest.mock import Mock, patch

import pytest

from config import (
    GETENT,
    LINUX_GROUP_NAME_PATTERN,
    STUDENT_LOGIN_GROUP,
    STUDENT_SHELL,
    USERADD,
    USERMOD,
)
from operations.handlers.groups import course_group_name
from operations.handlers.students import StudentImportHandler, _provision_accounts
from operations.shell import ShellCommandError

COURSE_GROUP = "c-intro-2026"
IMPORT = {
    "provisioning": {
        "name": "Intro",
        "academic_year": "2026/2027",
        "students": [{"login": "ann", "first_name": "Ann", "last_name": "A"}],
    }
}


@pytest.fixture(autouse=True)
def no_subprocess():
    with patch("subprocess.run", side_effect=AssertionError("Real subprocess forbidden")):
        yield


def _provision(logins, *, existing=(), run_sudo=None):
    """Runs _provision_accounts with fake getent/sudo; returns (result, sudo mock)."""

    def fake_command(argv, **_):
        if argv[:2] == [GETENT, "passwd"]:
            return Mock(returncode=0 if argv[2] in existing else 2, stdout="", stderr="")
        raise AssertionError(f"unexpected command {argv}")

    sudo = run_sudo or Mock(return_value=None)
    with (
        patch("operations.handlers.students.run_command", side_effect=fake_command),
        patch("operations.handlers.students.run_sudo", sudo),
    ):
        result = _provision_accounts(COURSE_GROUP, [{"login": login} for login in logins], "pw")
    return result, sudo


def test_new_student_gets_private_group_nologin_shell_and_no_home() -> None:
    (provisioned, failed), sudo = _provision(["student_a"])

    assert failed == []
    assert provisioned == ["student_a"]
    useradd = sudo.call_args_list[0].args[0]
    assert useradd == [USERADD, "-M", "-U", "-s", STUDENT_SHELL, "student_a"]


def test_student_joins_course_group_and_sftp_policy_group_in_one_call() -> None:
    _, sudo = _provision(["student_a"])

    usermod = sudo.call_args_list[1].args[0]
    assert usermod == [USERMOD, "-aG", f"{COURSE_GROUP},{STUDENT_LOGIN_GROUP}", "student_a"]


def test_existing_account_is_not_recreated_but_still_gets_the_policy_group() -> None:
    (provisioned, failed), sudo = _provision(["student_a"], existing={"student_a"})

    assert (provisioned, failed) == (["student_a"], [])
    assert sudo.call_count == 1
    assert sudo.call_args.args[0] == [USERMOD, "-aG", f"{COURSE_GROUP},{STUDENT_LOGIN_GROUP}", "student_a"]


def test_missing_policy_group_is_reported_per_student_not_hidden() -> None:
    def sudo(argv, password):
        if argv[0] == USERMOD:
            raise ShellCommandError(argv, 6, stderr=f"usermod: group '{STUDENT_LOGIN_GROUP}' does not exist")

    (provisioned, failed), _ = _provision(["student_a"], run_sudo=Mock(side_effect=sudo))

    assert provisioned == []
    assert failed[0]["login"] == "student_a"
    assert STUDENT_LOGIN_GROUP in failed[0]["error"]


def test_policy_constants_are_sane() -> None:
    assert LINUX_GROUP_NAME_PATTERN.fullmatch(STUDENT_LOGIN_GROUP)
    assert not STUDENT_LOGIN_GROUP.startswith("c-")  # never collides with a course group
    assert STUDENT_SHELL.endswith("/nologin")


# --- the group precheck: fail before the first useradd, and say which group is missing -----


def _execute_import(group_lookup: Mock):
    with (
        patch("operations.handlers.students.run_command", return_value=group_lookup) as run_command,
        patch("operations.handlers.students.run_sudo") as sudo,
    ):
        try:
            StudentImportHandler().execute(IMPORT, sudo_password="pw")
            error = None
        except RuntimeError as exc:
            error = str(exc)
    return error, run_command, sudo


def test_missing_policy_group_stops_everything_before_any_account_is_created() -> None:
    course_group = course_group_name("Intro", "2026/2027")
    lookup = Mock(returncode=2, stdout=f"{course_group}:x:1001:\n")  # getent found only the course group

    error, run_command, sudo = _execute_import(lookup)

    assert error is not None and STUDENT_LOGIN_GROUP in error and "setup-student-sftp.sh" in error
    sudo.assert_not_called()
    # one lookup asks for both groups, so the existing call sequence of the handler is unchanged
    assert run_command.call_args_list[0].args[0] == [GETENT, "group", course_group, STUDENT_LOGIN_GROUP]


def test_missing_course_group_is_still_reported_as_the_course_group() -> None:
    error, _, sudo = _execute_import(Mock(returncode=2, stdout=""))

    assert error is not None and "Course group" in error
    sudo.assert_not_called()
