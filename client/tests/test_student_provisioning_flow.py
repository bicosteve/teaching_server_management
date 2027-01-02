"""Regression tests for student provisioning flow and truthful failure reporting."""

from __future__ import annotations

import subprocess
from unittest.mock import Mock, patch

import pytest

from config import STUDENT_LOGIN_GROUP
from operations.handlers.students import StudentImportHandler
from operations.shell import ShellCommandError
from ui.app import App


@pytest.fixture(autouse=True)
def no_subprocess():
    with patch("subprocess.run", side_effect=AssertionError("Real subprocess forbidden")):
        yield


@pytest.fixture
def import_handler() -> StudentImportHandler:
    return StudentImportHandler()


@pytest.fixture
def import_params() -> dict:
    return {
        "provisioning": {
            "name": "Intro to Python",
            "academic_year": "2025-2026",
            "students": [
                {"login": "student_a", "first_name": "Alice", "last_name": "Smith"},
                {"login": "student_b", "first_name": "Bob", "last_name": "Jones"},
            ],
        },
    }


def test_useradd_failure_reports_unsuccessful_zero_provisioned(import_handler: StudentImportHandler) -> None:
    """When useradd fails for student_a, result has success=False and provisioned_logins=[]."""
    params = {
        "provisioning": {
            "name": "Intro to Python",
            "academic_year": "2025-2026",
            "students": [{"login": "student_a", "first_name": "Alice", "last_name": "Smith"}],
        }
    }
    with (
        patch("operations.handlers.students.run_command", side_effect=[Mock(returncode=0), Mock(returncode=2)]),
        patch("operations.handlers.students.run_sudo", side_effect=ShellCommandError(["useradd"], 1, stderr="useradd error")),
    ):
        result = import_handler.execute(params, sudo_password="pw")

    assert result["success"] is False
    assert result["provisioned_logins"] == []
    assert len(result["failed"]) == 1
    assert result["failed"][0]["login"] == "student_a"


def test_usermod_failure_is_not_confirmed(import_handler: StudentImportHandler) -> None:
    """When usermod fails after successful useradd, student is not in provisioned_logins and success=False."""
    params = {
        "provisioning": {
            "name": "Intro to Python",
            "academic_year": "2025-2026",
            "students": [{"login": "student_a", "first_name": "Alice", "last_name": "Smith"}],
        }
    }

    def run_sudo_side_effect(cmd: list[str], sudo_password: str) -> None:
        if "usermod" in cmd[0] or (len(cmd) > 1 and "usermod" in cmd[1]):
            raise ShellCommandError(cmd, 1, stderr="usermod error")

    with (
        patch("operations.handlers.students.run_command", side_effect=[Mock(returncode=0), Mock(returncode=2)]),
        patch("operations.handlers.students.run_sudo", side_effect=run_sudo_side_effect),
    ):
        result = import_handler.execute(params, sudo_password="pw")

    assert result["success"] is False
    assert result["provisioned_logins"] == []
    assert len(result["failed"]) == 1
    assert result["failed"][0]["login"] == "student_a"


def test_partial_import_posts_false_with_successful_logins(import_handler: StudentImportHandler, import_params: dict) -> None:
    """When student_a succeeds but student_b fails, success=False and provisioned_logins=['student_a']."""

    def run_sudo_side_effect(cmd: list[str], sudo_password: str) -> None:
        if "student_b" in cmd:
            raise ShellCommandError(cmd, 1, stderr="student_b failed")

    with (
        patch(
            "operations.handlers.students.run_command",
            side_effect=[
                Mock(returncode=0),  # course group exists
                Mock(returncode=2),  # student_a absent
                Mock(returncode=2),  # student_b absent
            ],
        ),
        patch("operations.handlers.students.run_sudo", side_effect=run_sudo_side_effect),
    ):
        result = import_handler.execute(import_params, sudo_password="pw")

    assert result["success"] is False
    assert result["provisioned_logins"] == ["student_a"]
    assert len(result["failed"]) == 1
    assert result["failed"][0]["login"] == "student_b"


def test_lookup_infrastructure_error_never_creates_account(import_handler: StudentImportHandler) -> None:
    """When getent passwd returns exit code other than 0 or 2, treat as infrastructure error without running useradd."""
    params = {
        "provisioning": {
            "name": "Intro to Python",
            "academic_year": "2025-2026",
            "students": [{"login": "student_a", "first_name": "Alice", "last_name": "Smith"}],
        }
    }
    with (
        patch(
            "operations.handlers.students.run_command",
            side_effect=[
                Mock(returncode=0),  # group check ok
                Mock(returncode=1, stderr="SSSD connection error"),  # getent passwd rc=1
            ],
        ),
        patch("operations.handlers.students.run_sudo") as mock_sudo,
    ):
        result = import_handler.execute(params, sudo_password="pw")

    assert result["success"] is False
    assert result["provisioned_logins"] == []
    assert len(result["failed"]) == 1
    assert result["failed"][0]["login"] == "student_a"
    mock_sudo.assert_not_called()


def test_timeout_retains_prior_confirmations(import_handler: StudentImportHandler, import_params: dict) -> None:
    """When student_a succeeds and student_b times out, student_a is retained in provisioned_logins."""

    def run_cmd_side_effect(cmd: list[str], timeout: int = 10) -> Mock:
        if cmd[1] == "group":
            return Mock(returncode=0)
        if cmd[2] == "student_a":
            return Mock(returncode=2)
        if cmd[2] == "student_b":
            raise subprocess.TimeoutExpired(cmd, timeout)
        return Mock(returncode=0)

    with (
        patch("operations.handlers.students.run_command", side_effect=run_cmd_side_effect),
        patch("operations.handlers.students.run_sudo"),
    ):
        result = import_handler.execute(import_params, sudo_password="pw")

    assert result["success"] is False
    assert result["provisioned_logins"] == ["student_a"]
    assert len(result["failed"]) == 1
    assert result["failed"][0]["login"] == "student_b"


def test_ui_run_checked_posts_handler_success_flag() -> None:
    """App.run_checked forwards handler's explicit success=False to report_execution_feedback."""
    app = App("http://localhost:8080")
    op = {
        "id": "op-1",
        "type": "IMPORT_STUDENTS",
        "target": "Intro to Python",
        "payload": {
            "provisioning": {
                "name": "Intro to Python",
                "academic_year": "2025-2026",
                "students": [{"login": "student_a", "first_name": "Alice", "last_name": "Smith"}],
            }
        },
    }
    app.state.operations = [op]
    app.state.checked = {"op-1"}

    client = Mock()
    client.list_approved_operations.return_value = []
    client.report_execution_feedback.return_value = {"status": "FAILED"}

    def run_sudo_fail(cmd: list[str], sudo_password: str) -> None:
        raise ShellCommandError(cmd, 1, stderr="useradd error")

    with (
        patch("ui.app.ask_password", return_value="pw"),
        patch("operations.handlers.students.run_command", side_effect=[Mock(returncode=0), Mock(returncode=2)]),
        patch("operations.handlers.students.run_sudo", side_effect=run_sudo_fail),
    ):
        app.run_checked(client)

    assert client.report_execution_feedback.call_args.kwargs["success"] is False
    assert client.report_execution_feedback.call_args.kwargs["provisioned_logins"] == []
    assert "Error:" in app.state.status


def test_failure_details_are_bounded(import_handler, import_params):
    with (patch('operations.handlers.students.run_command', return_value=Mock(returncode=0)),
          patch('operations.handlers.students.run_sudo', side_effect=ShellCommandError(['usermod'], 1, stderr='x' * 4000))):
        result = import_handler.execute(import_params, sudo_password='pw')
    assert all(len(item['error']) <= 300 for item in result['failed'])
    assert 'failed' in result['message'].lower()


# ── Task 2/3: separate OS-only PROVISION_STUDENTS client handler ──────────


def _provision_params(
    students: list[dict] | None = None,
    *,
    no_work: object = False,
    blocked_reason: object = None,
    name: str = "Intro to Python",
    academic_year: str = "2025-2026",
) -> dict:
    provisioning: dict = {
        "name": name,
        "academic_year": academic_year,
        "students": [] if students is None else students,
        "no_work": no_work,
    }
    if blocked_reason is not None:
        provisioning["blocked_reason"] = blocked_reason
    return {"provisioning": provisioning}


def _provision_operation(params: dict) -> dict:
    return {"id": "op-prov", "type": "PROVISION_STUDENTS", "payload": params}


def _run_via_dispatcher(operation: dict, *, run_command=None, run_sudo=None) -> dict:
    from operations.dispatcher import OperationDispatcher

    dispatcher = OperationDispatcher()
    if run_command is not None and run_sudo is not None:
        with (
            patch("operations.handlers.students.run_command", side_effect=run_command),
            patch("operations.handlers.students.run_sudo", side_effect=run_sudo),
        ):
            return dispatcher.execute(operation, sudo_password="pw")
    return dispatcher.execute(operation, sudo_password="pw")


def _command_fake(passwd_by_login: dict[str, int], *, group_rc: int = 0):
    def fake(cmd: list[str], timeout: int = 10) -> Mock:
        if cmd[1] == "group":
            return Mock(returncode=group_rc, stdout="", stderr="")
        login = cmd[2]
        return Mock(returncode=passwd_by_login.get(login, 2), stdout="", stderr="")

    return fake


def test_dispatcher_routes_provision_students_success() -> None:
    params = _provision_params([{"login": "student_a"}])
    result = _run_via_dispatcher(
        _provision_operation(params),
        run_command=_command_fake({"student_a": 2}),
        run_sudo=Mock(return_value=None),
    )

    assert result["action"] == "PROVISION_STUDENTS"
    assert result["operation"] == "PROVISION_STUDENTS"
    assert result["success"] is True
    assert result["provisioned_logins"] == ["student_a"]
    assert result["failed"] == []


def test_provision_students_zero_and_partial_failures_report_false() -> None:
    params = _provision_params(
        [{"login": "student_a"}, {"login": "student_b"}]
    )

    def partial_sudo(cmd: list[str], sudo_password: str) -> None:
        if cmd[-1] == "student_b":
            raise ShellCommandError(cmd, 1, stderr="usermod failed")

    partial = _run_via_dispatcher(
        _provision_operation(params),
        run_command=_command_fake({"student_a": 2, "student_b": 2}),
        run_sudo=partial_sudo,
    )
    assert partial["success"] is False
    assert partial["provisioned_logins"] == ["student_a"]
    assert partial["failed"][0]["login"] == "student_b"

    zero = _run_via_dispatcher(
        _provision_operation(_provision_params([{"login": "student_a"}])),
        run_command=_command_fake({"student_a": 2}),
        run_sudo=Mock(side_effect=ShellCommandError(["useradd"], 1, stderr="useradd failed")),
    )
    assert zero["success"] is False
    assert zero["provisioned_logins"] == []
    assert zero["failed"][0]["login"] == "student_a"


def test_valid_no_work_provision_students_runs_no_commands() -> None:
    params = _provision_params([], no_work=True)
    with (
        patch("operations.handlers.students.run_command") as mock_cmd,
        patch("operations.handlers.students.run_sudo") as mock_sudo,
    ):
        result = _run_via_dispatcher(_provision_operation(params))

    assert result["success"] is True
    assert result["provisioned_logins"] == []
    assert result["failed"] == []
    assert "no eligible" in result["message"].lower() or "0/0" in result["message"]
    mock_cmd.assert_not_called()
    mock_sudo.assert_not_called()


def test_blocked_provision_students_fails_without_commands() -> None:
    params = _provision_params([], no_work=False, blocked_reason="course_archived")
    with (
        patch("operations.handlers.students.run_command") as mock_cmd,
        patch("operations.handlers.students.run_sudo") as mock_sudo,
    ):
        result = _run_via_dispatcher(_provision_operation(params))

    assert result["success"] is False
    assert result["provisioned_logins"] == []
    assert "course_archived" in result["message"]
    mock_cmd.assert_not_called()
    mock_sudo.assert_not_called()


def test_provision_students_rejects_malformed_configuration_without_commands() -> None:
    valid_student = {"login": "student_a"}
    malformed = [
        {"provisioning": {"name": "Intro to Python", "academic_year": "2025-2026", "no_work": False}},
        _provision_params([], no_work=False),
        _provision_params([], no_work="true"),
        _provision_params([], no_work=1),
        _provision_params([valid_student], no_work=True),
        _provision_params([valid_student], no_work="false"),
        _provision_params([valid_student, valid_student], no_work=False),
        _provision_params([{"login": "Bad Login"}], no_work=False),
        _provision_params([{"first_name": "No Login"}], no_work=False),
        _provision_params([], no_work=False, blocked_reason=""),
        _provision_params([valid_student], no_work=False, blocked_reason="course_archived"),
        _provision_params([], no_work=True, blocked_reason="course_archived"),
        _provision_params([], no_work=False, blocked_reason=123),
    ]
    for params in malformed:
        with (
            patch("operations.handlers.students.run_command") as mock_cmd,
            patch("operations.handlers.students.run_sudo") as mock_sudo,
        ):
            with pytest.raises(ValueError) as exc_info:
                _run_via_dispatcher(_provision_operation(params))
        assert "Unsupported operation" not in str(exc_info.value)
        mock_cmd.assert_not_called()
        mock_sudo.assert_not_called()


def test_retry_after_useradd_success_and_usermod_failure_reuses_account() -> None:
    from operations.handlers.groups import course_group_name

    group = course_group_name("Intro to Python", "2025-2026")
    params = _provision_params([{"login": "student_a"}])
    first_sudo = Mock(
        side_effect=[None, ShellCommandError(["usermod"], 1, stderr="usermod failed")]
    )

    first = _run_via_dispatcher(
        _provision_operation(params),
        run_command=_command_fake({"student_a": 2}),
        run_sudo=first_sudo,
    )
    assert first["success"] is False
    assert first["provisioned_logins"] == []
    assert [c.args[0][0].rsplit("/", 1)[-1] for c in first_sudo.call_args_list] == ["useradd", "usermod"]

    second_sudo = Mock(return_value=None)
    second = _run_via_dispatcher(
        _provision_operation(params),
        run_command=_command_fake({"student_a": 0}),
        run_sudo=second_sudo,
    )
    assert second["success"] is True
    assert second["provisioned_logins"] == ["student_a"]
    assert second_sudo.call_count == 1
    called = second_sudo.call_args.args[0]
    assert called[1:] == ["-aG", f"{group},{STUDENT_LOGIN_GROUP}", "student_a"]
    assert called[0].endswith("usermod")
    assert "useradd" not in called[0]
    assert "userdel" not in called[0]


def test_provision_students_missing_course_group_fails_closed() -> None:
    params = _provision_params([{"login": "student_a"}])
    with pytest.raises(RuntimeError, match="Course group"):
        _run_via_dispatcher(
            _provision_operation(params),
            run_command=_command_fake({"student_a": 2}, group_rc=1),
            run_sudo=Mock(return_value=None),
        )


def test_ui_run_checked_posts_provision_students_feedback() -> None:
    """Cross-layer check: App.run_checked executes PROVISION_STUDENTS via dispatcher and posts feedback."""
    app = App("http://localhost:8080")
    op = {
        "id": "op-prov-1",
        "type": "PROVISION_STUDENTS",
        "target": "Intro to Python",
        "payload": _provision_params([{"login": "student_a"}]),
    }
    app.state.operations = [op]
    app.state.checked = {"op-prov-1"}

    client = Mock()
    client.list_approved_operations.return_value = []
    client.report_execution_feedback.return_value = {"status": "COMPLETED"}

    with (
        patch("ui.app.ask_password", return_value="pw"),
        patch("operations.handlers.students.run_command", side_effect=_command_fake({"student_a": 2})),
        patch("operations.handlers.students.run_sudo", return_value=None),
    ):
        app.run_checked(client)

    assert client.report_execution_feedback.call_args.kwargs["success"] is True
    assert client.report_execution_feedback.call_args.kwargs["provisioned_logins"] == ["student_a"]
    assert "Ran 1 operation(s) successfully" in app.state.status
    assert app.state.results_visible is True
    assert app.state.results[0].status == "COMPLETED"
