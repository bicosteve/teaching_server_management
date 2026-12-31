"""PROV-03 UI state, results rendering, and App integration tests."""

from __future__ import annotations

import io
import re
from contextlib import nullcontext
from unittest.mock import Mock, patch

import httpx
from rich.console import Console

from ui.app import App
from ui.render import RESULTS_HOTKEYS, build_screen, results_body, results_lines
from ui.run_results import RunResult
from ui.state import UiState


def _result(
	*,
	status: str = "FAILED",
	outcome: str = "failure",
	detail: str = "server rejected the operation",
	operation_id: str = "op-1",
	operation_type: str = "IMPORT_STUDENTS",
	target: str = "Intro to Python",
) -> RunResult:
	return RunResult(
		operation_id=operation_id,
		operation_type=operation_type,
		target=target,
		status=status,
		detail=detail,
		outcome=outcome,
	)


def _render_text(renderable: object, *, width: int = 100, height: int = 30) -> str:
	output = io.StringIO()
	console = Console(
		file=output,
		width=width,
		height=height,
		color_system=None,
		force_terminal=False,
	)
	console.print(renderable)
	return output.getvalue()


def test_state_opens_and_closes_results_while_retaining_them() -> None:
	state = UiState()
	state.open_results()
	assert state.results_visible is False
	assert "No run results" in (state.status or "")

	result = _result()
	state.results = [result]
	state.open_results()
	assert state.results_visible is True
	state.scroll_results(3)
	assert state.results_scroll == 3
	state.scroll_results(-10)
	assert state.results_scroll == 0

	state.close_results()
	assert state.results_visible is False
	assert state.results == [result]

	state.open_results()
	assert state.results_visible is True


def test_results_lines_show_backend_status_and_wrap_detail() -> None:
	detail = "[red]literal[/red] " + "word " * 20
	result = _result(detail=detail, status="FAILED")

	lines = results_lines([result], 40)

	assert all(len(line.plain) <= 40 for line in lines)
	rendered = "\n".join(line.plain for line in lines)
	assert "FAILED" in rendered
	assert "Status" in rendered
	assert "op-1" in rendered
	assert "IMPORT_STUDENTS" in rendered
	assert "[red]literal[/red]" in rendered
	assert "word" in rendered


def test_results_lines_render_rich_markup_literally() -> None:
	result = _result(detail="[bold red]not markup[/bold red]")

	lines = results_lines([result], 70)
	output = _render_text(_group(lines), width=70)

	assert "[bold red]not markup[/bold red]" in output


def _group(lines):
	from rich.console import Group

	return Group(*lines)


def test_results_body_clamps_scroll_and_shows_range_title() -> None:
	state = UiState()
	state.results = [_result(detail="long detail " * 80)]
	state.results_visible = True
	state.results_scroll = 9999

	panel = results_body(state, body_height=8, width=40)

	title = str(panel.title)
	assert "Run results" in title
	assert re.search(r"\(\d+-\d+/\d+\)", title)
	assert 0 <= state.results_scroll < 9999


def test_build_screen_uses_results_view_and_footer() -> None:
	state = UiState()
	state.results = [_result(detail="failure detail")]
	state.results_visible = True

	output = _render_text(
		build_screen(
			base_url="http://localhost:8080",
			user={"username": "admin", "role": "ADMIN"},
			state=state,
			height=20,
			width=120,
		),
		width=120,
		height=20,
	)

	assert "Run results" in output
	assert "Up/Down Scroll" in output
	assert "Esc Back" in output
	assert RESULTS_HOTKEYS in output


def test_build_screen_list_footer_exposes_results_hotkey() -> None:
	output = _render_text(
		build_screen(
			base_url="http://localhost:8080",
			user={"username": "admin", "role": "ADMIN"},
			state=UiState(),
			height=20,
			width=140,
		),
		width=140,
		height=20,
	)

	assert "s Results" in output
	assert "Enter Detail" in output


def _operation(
	operation_id: str = "op-1",
	operation_type: str = "PROVISION_FOLDERS",
	target: str = "Intro to Python",
) -> dict[str, object]:
	return {
		"id": operation_id,
		"type": operation_type,
		"target": target,
		"payload": {},
	}


def _run_app(
	app: App,
	client: Mock,
	results: list[dict[str, object]] | Exception,
) -> None:
	dispatcher = Mock()
	dispatcher.execute.side_effect = results
	with (
		patch("ui.app.ask_password", return_value="pw"),
		patch("ui.app.OperationDispatcher", return_value=dispatcher),
	):
		app.run_checked(client)


def test_app_records_backend_failure_and_opens_results() -> None:
	app = App("http://localhost:8080")
	operation = _operation()
	app.state.operations = [operation]
	app.state.checked = {"op-1"}
	client = Mock()
	client.list_approved_operations.return_value = []
	client.report_execution_feedback.return_value = {
		"status": "FAILED",
		"executionResult": "operation.skipped.courseArchived",
	}

	_run_app(app, client, [{"message": "locally applied", "success": True}])

	assert app.state.results_visible is True
	assert len(app.state.results) == 1
	result = app.state.results[0]
	assert result.status == "FAILED"
	assert result.outcome == "failure"
	assert "archived" in result.detail.lower()
	assert app.state.status.startswith("Error:")
	assert "successfully" not in app.state.status
	assert "1 failed" in app.state.status


def test_app_records_local_failure_and_server_failed_status() -> None:
	app = App("http://localhost:8080")
	operation = _operation()
	app.state.operations = [operation]
	app.state.checked = {"op-1"}
	client = Mock()
	client.list_approved_operations.return_value = []
	client.report_execution_feedback.return_value = {
		"status": "FAILED",
		"executionResult": "PROVISION_FOLDERS created 1/2; failed 1",
	}

	_run_app(
		app,
		client,
		[{"success": False, "message": "PROVISION_FOLDERS created 1/2; failed 1"}],
	)

	assert len(app.state.results) == 1
	result = app.state.results[0]
	assert result.status == "FAILED"
	assert result.outcome == "failure"
	assert "failed 1" in result.detail
	assert app.state.checked == set()
	assert app.state.status.startswith("Error:")


def test_app_mixed_run_summary_and_results_match_backend_statuses() -> None:
	app = App("http://localhost:8080")
	first = _operation("op-1", "PROVISION_FOLDERS", "Alpha")
	second = _operation("op-2", "IMPORT_TEAMS", "Beta")
	app.state.operations = [first, second]
	app.state.checked = {"op-1", "op-2"}
	client = Mock()
	client.list_approved_operations.return_value = []
	client.report_execution_feedback.side_effect = [
		{"status": "COMPLETED", "executionResult": "secret credential blob"},
		{"status": "FAILED", "executionResult": "operation.skipped.memberAlreadyTeamed"},
	]

	_run_app(
		app,
		client,
		[
			{"message": "folders done", "success": True},
			{"message": "teams locally applied", "success": True},
		],
	)

	assert app.state.status == "Error: Run finished - 1 completed, 1 failed."
	assert [(r.operation_id, r.status) for r in app.state.results] == [
		("op-1", "COMPLETED"),
		("op-2", "FAILED"),
	]
	assert app.state.results[0].detail == "folders done"
	assert "already" in app.state.results[1].detail.lower()
	assert "secret credential blob" not in app.state.results[0].detail


def test_app_feedback_error_is_unconfirmed_and_keeps_checked() -> None:
	app = App("http://localhost:8080")
	operation = _operation()
	app.state.operations = [operation]
	app.state.checked = {"op-1"}
	client = Mock()
	client.list_approved_operations.return_value = [operation]
	client.report_execution_feedback.side_effect = RuntimeError("network down")

	_run_app(app, client, [{"message": "local ok", "success": True}])

	result = app.state.results[0]
	assert result.status == "UNCONFIRMED"
	assert result.outcome == "uncertain"
	assert "network down" in result.detail
	assert app.state.checked == {"op-1"}
	assert app.state.status.startswith("Error:")


def test_app_feedback_response_without_status_is_unknown_and_keeps_checked() -> None:
	app = App("http://localhost:8080")
	operation = _operation()
	app.state.operations = [operation]
	app.state.checked = {"op-1"}
	client = Mock()
	client.list_approved_operations.return_value = [operation]
	client.report_execution_feedback.return_value = {}

	_run_app(app, client, [{"message": "local ok", "success": True}])

	result = app.state.results[0]
	assert result.status == "UNKNOWN"
	assert result.outcome == "uncertain"
	assert "status" in result.detail.lower()
	assert app.state.checked == {"op-1"}
	assert "successfully" not in app.state.status


def test_app_scan_upload_is_uploaded_not_completed() -> None:
	app = App("http://localhost:8080")
	operation = _operation("op-scan", "SCAN_SUBMISSIONS", "Intro to Python")
	app.state.operations = [operation]
	app.state.checked = {"op-scan"}
	client = Mock()
	client.list_approved_operations.return_value = [operation]
	client.report_scan_result.return_value = None

	_run_app(
		app,
		client,
		[{"operation": "SCAN_SUBMISSIONS", "results": [], "message": "scanned 1 item"}],
	)

	result = app.state.results[0]
	assert result.status == "UPLOADED"
	assert result.outcome == "reported"
	assert "no server operation status" in result.detail.lower()
	assert app.state.checked == set()
	assert app.state.status == "Run finished - 1 uploaded."
	assert "successfully" not in app.state.status


def test_app_scan_with_nothing_readable_uploads_nothing_and_keeps_checked() -> None:
	app = App("http://localhost:8080")
	operation = _operation("op-scan", "SCAN_SUBMISSIONS", "Intro to Python")
	app.state.operations = [operation]
	app.state.checked = {"op-scan"}
	client = Mock()
	client.list_approved_operations.return_value = [operation]

	_run_app(
		app,
		client,
		[{
			"operation": "SCAN_SUBMISSIONS",
			"results": [],
			"unreadable": ["/srv/x/assignments/lab-1/ann", "/srv/x/assignments/lab-1/bob"],
			"message": "Scanned 0 folder(s); 0 submitted. 2 folder(s) could not be read and were left unchanged.",
		}],
	)

	client.report_scan_result.assert_not_called()  # the server keeps what it had
	client.report_execution_feedback.assert_not_called()  # and no FAILED feedback is recorded
	result = app.state.results[0]
	assert result.status == "UNREADABLE"
	assert result.outcome == "failure"
	assert "None of the 2" in result.detail and "/lab-1/ann" in result.detail
	assert app.state.checked == {"op-scan"}


def test_app_scan_partial_unreadable_is_visible_to_the_operator() -> None:
	app = App("http://localhost:8080")
	operation = _operation("op-scan", "SCAN_SUBMISSIONS", "Intro to Python")
	app.state.operations = [operation]
	app.state.checked = {"op-scan"}
	client = Mock()
	client.list_approved_operations.return_value = [operation]
	client.report_scan_result.return_value = None

	_run_app(
		app,
		client,
		[{
			"operation": "SCAN_SUBMISSIONS",
			"results": [{"track": "assignment", "assignment_id": "a", "student_login": "bob", "submitted": True}],
			"unreadable": ["/srv/x/assignments/lab-1/ann"],
			"message": "Scanned 1 folder(s); 1 submitted. 1 folder(s) could not be read and were left unchanged.",
		}],
	)

	client.report_scan_result.assert_called_once()
	result = app.state.results[0]
	assert result.status == "PARTIAL"
	assert result.outcome == "uncertain"
	assert "1 folder(s)" in result.detail and "/lab-1/ann" in result.detail
	assert app.state.checked == set()


def test_app_scan_report_failure_keeps_checked_and_reports_error() -> None:
	app = App("http://localhost:8080")
	operation = _operation("op-scan", "SCAN_SUBMISSIONS", "Intro to Python")
	app.state.operations = [operation]
	app.state.checked = {"op-scan"}
	client = Mock()
	client.list_approved_operations.return_value = [operation]
	client.report_scan_result.side_effect = RuntimeError("HTTP 500")

	_run_app(
		app,
		client,
		[{"operation": "SCAN_SUBMISSIONS", "results": [], "message": "scanned 1 item"}],
	)

	result = app.state.results[0]
	assert result.status == "UNCONFIRMED"
	assert result.outcome == "failure"
	assert "HTTP 500" in result.detail
	assert app.state.checked == {"op-scan"}
	assert app.state.status.startswith("Error:")


def test_app_reload_failure_surfaces_while_results_remain_visible() -> None:
	app = App("http://localhost:8080")
	operation = _operation()
	app.state.operations = [operation]
	app.state.checked = {"op-1"}
	client = Mock()
	client.list_approved_operations.side_effect = httpx.ConnectError("reload down")
	client.report_execution_feedback.return_value = {"status": "COMPLETED"}

	_run_app(app, client, [{"message": "done", "success": True}])

	assert app.state.results_visible is True
	assert app.state.results[0].status == "COMPLETED"
	assert "reload down" in app.state.status
	assert app.state.status.startswith("Error:")


def test_app_nonterminal_status_stays_checked_and_uncertain() -> None:
	app = App("http://localhost:8080")
	operation = _operation()
	app.state.operations = [operation]
	app.state.checked = {"op-1"}
	client = Mock()
	client.list_approved_operations.return_value = [operation]
	client.report_execution_feedback.return_value = {
		"status": "APPROVED",
		"executionResult": "server raw secret",
	}

	_run_app(app, client, [{"message": "local ok", "success": True}])

	result = app.state.results[0]
	assert result.status == "APPROVED"
	assert result.outcome == "uncertain"
	assert "server raw secret" not in result.detail
	assert app.state.checked == {"op-1"}
	assert app.state.status == "Error: Run finished - 1 unconfirmed."


def test_app_local_exception_reports_terminal_failed_status() -> None:
	app = App("http://localhost:8080")
	operation = _operation()
	app.state.operations = [operation]
	app.state.checked = {"op-1"}
	client = Mock()
	client.list_approved_operations.return_value = []
	client.report_execution_feedback.return_value = {
		"status": "FAILED",
		"executionResult": "mkdir failed",
	}

	_run_app(app, client, RuntimeError("mkdir failed"))

	result = app.state.results[0]
	assert result.status == "FAILED"
	assert result.outcome == "failure"
	assert result.detail == "mkdir failed"
	assert client.report_execution_feedback.call_args.kwargs["success"] is False
	assert app.state.checked == set()
	assert app.state.status.startswith("Error:")


def _browse(app: App, keys: list[str]) -> str:
	client = Mock()
	client.base_url = "http://localhost:8080"
	with (
		patch("ui.app.read_key", side_effect=list(keys)),
		patch("ui.app.mouse_tracking", return_value=nullcontext()),
		patch.object(app.console, "screen", return_value=nullcontext(object())),
		patch.object(app, "redraw"),
	):
		return app.browse(client)


def test_browse_s_opens_results_and_scrolls_then_esc_closes() -> None:
	app = App("http://localhost:8080")
	app.state.results = [_result(detail="long detail " * 100)]

	assert _browse(app, ["s", "down", "q"]) == "quit"
	assert app.state.results_visible is True
	assert app.state.results_scroll == 1

	closed = App("http://localhost:8080")
	closed.state.results = [_result()]
	assert _browse(closed, ["s", "esc", "q"]) == "quit"
	assert closed.state.results_visible is False
	assert len(closed.state.results) == 1
