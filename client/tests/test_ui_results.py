"""PROV-03 UI state, results rendering, and App integration tests."""

from __future__ import annotations

import io
import re

from rich.console import Console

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
