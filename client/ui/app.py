"""Fullscreen Rich console for approved server operations."""

from __future__ import annotations

import json
from typing import Any

import httpx
from rich.console import Console

from api.client import TsmClient
from operations.dispatcher import OperationDispatcher
from operations.shell import SudoAuthenticationError
from ui.keys import mouse_tracking, read_key
from ui.prompts import ask_login, ask_password
from ui.render import build_screen
from ui.run_results import (
	RunResult,
	feedback_result,
	local_result_detail,
	scan_result,
	summarize_results,
)
from ui.state import UiState

_TERMINAL_STATUSES = {"COMPLETED", "FAILED", "REJECTED"}


def run_ui(base_url: str, username: str | None = None) -> int:
	return App(base_url, username).run()


class App:
	def __init__(self, base_url: str, username: str | None = None) -> None:
		self.base_url = base_url
		self.username = username
		self.console = Console()
		self.state = UiState()
		self.user: dict[str, Any] | None = None

	def run(self) -> int:
		try:
			username, password = ask_login(self.username)
		except KeyboardInterrupt:
			self.console.print("\n[dim]Cancelled.[/dim]")
			return 130
		if not username or not password:
			self.console.print("[red]Username and password are required.[/red]")
			return 1

		with TsmClient(self.base_url) as client:
			try:
				client.login(username, password)
				self.user = client.me() or client.user
			except httpx.HTTPError as exc:
				self.console.print(f"[red]Login failed:[/red] {http_error(exc)}")
				return 1

			role = (self.user or {}).get("role")
			if role and role != "ADMIN":
				self.state.status = (
					f"Warning: signed in as {role}; /api/admin/operations requires ADMIN."
				)
			self.reload(client, keep_status=True)

			while True:
				if self.browse(client) == "quit":
					return 0
				self.run_checked(client)

	def browse(self, client: TsmClient) -> str:
		with self.console.screen() as screen, mouse_tracking():
			self.redraw(screen, client)
			while True:
				key = read_key()
				if key == "ignore":
					continue
				if key in ("q", "ctrl-c"):
					return "quit"

				if self.state.results_visible:
					if key in ("esc", "backspace", "left"):
						self.state.close_results()
					elif key in ("up", "k"):
						self.state.scroll_results(-1)
					elif key in ("down", "j"):
						self.state.scroll_results(1)
					else:
						continue
					self.redraw(screen, client)
					continue

				if self.state.detail is not None:
					if key in ("esc", "backspace", "left"):
						self.state.close_detail()
					elif key in ("up", "k"):
						self.state.scroll_detail(-1)
					elif key in ("down", "j"):
						self.state.scroll_detail(1)
					else:
						continue
					self.redraw(screen, client)
					continue

				if key in ("r", "R"):
					self.reload(client)
				elif key in ("up", "k"):
					self.state.move(-1)
				elif key in ("down", "j"):
					self.state.move(1)
				elif key == " ":
					self.state.toggle_check()
				elif key in ("a", "A"):
					self.state.toggle_all()
				elif key in ("enter", "v", "l", "right"):
					self.state.open_detail()
				elif key in ("s", "S"):
					self.state.open_results()
				elif key in ("x", "X"):
					return "run"
				else:
					continue
				self.redraw(screen, client)

	def redraw(self, screen: Any, client: TsmClient) -> None:
		size = self.console.size
		screen.update(
			build_screen(
				base_url=client.base_url,
				user=self.user,
				state=self.state,
				height=size.height,
				width=size.width,
			)
		)

	def reload(self, client: TsmClient, *, keep_status: bool = False) -> None:
		preserve = self.state.status if keep_status else None
		try:
			self.state.operations = client.list_approved_operations()
			self.state.status = preserve or (
				f"Loaded {len(self.state.operations)} approved operation(s)."
			)
		except httpx.HTTPError as exc:
			self.state.operations = []
			self.state.status = f"Error: {http_error(exc)}"
		self.state.prune_checked()
		self.state.clamp_cursor()
		self.state.detail = None
		self.state.detail_scroll = 0

	def run_checked(self, client: TsmClient) -> None:
		selected = self.state.checked_operations()
		if not selected:
			self.state.status = "Error: nothing checked - Space to check, then x to run."
			return

		self.console.print()
		self.console.print(
			f"[bold]Run {len(selected)} checked operation(s).[/bold] "
			"Sudo is required for group changes."
		)
		sudo_password = ask_password("Sudo password:")
		if sudo_password is None:
			self.state.status = "Run cancelled."
			return

		dispatcher = OperationDispatcher()
		run_results: list[RunResult] = []
		for op in selected:
			op_id = op.get("id")
			try:
				result = dispatcher.execute(op, sudo_password=sudo_password)
			except SudoAuthenticationError as exc:
				# Wrong sudo password is local-only; do not report failure to the server.
				self.state.status = f"Error: sudo authentication failed - {exc}"
				return
			except Exception as exc:  # noqa: BLE001
				local_detail = str(exc)
				response, feedback_error = self.try_report_feedback(
					client, op_id, success=False, execution_result=local_detail
				)
				entry = feedback_result(
					op,
					status=_response_field(response, "status"),
					execution_result=_response_field(response, "executionResult"),
					local_detail=local_detail,
					local_failed=True,
					feedback_error=feedback_error,
				)
				run_results.append(entry)
				if (
					feedback_error is None
					and entry.status in _TERMINAL_STATUSES
					and op_id is not None
				):
					self.state.checked.discard(str(op_id))
				continue

			# SCAN_SUBMISSIONS is a read-only scan: its structured result goes to
			# the dedicated scan-result endpoint, not the feedback endpoint.
			if result.get("operation") == "SCAN_SUBMISSIONS":
				scan_rows = result.get("results") or []
				unreadable = result.get("unreadable") or []
				nothing_readable = bool(unreadable) and not scan_rows
				# With nothing readable there is nothing to upload: skip the call, keep the stored data.
				scan_error = None if nothing_readable else self.try_report_scan(client, op_id, scan_rows)
				run_results.append(
					scan_result(op, error=scan_error, unreadable=unreadable, uploaded=len(scan_rows))
				)
				# stay checked on errors and when nothing could be read, so a re-run is one keypress
				if scan_error is None and not nothing_readable and op_id is not None:
					self.state.checked.discard(str(op_id))
				continue

			# A handler may report partial success via an explicit `success`
			# flag (e.g. PROVISION_FOLDERS flips to False on hard mkdir/chown
			# failures while still forwarding the folders it did provision).
			# Default True preserves the contract for handlers without the flag.
			handler_ok = bool(result.get("success", True))
			response, feedback_error = self.try_report_feedback(
				client,
				op_id,
				success=handler_ok,
				execution_result=success_result(result),
				provisioned_logins=result.get("provisioned_logins"),
			)
			entry = feedback_result(
				op,
				status=_response_field(response, "status"),
				execution_result=_response_field(response, "executionResult"),
				local_detail=local_result_detail(result),
				local_failed=not handler_ok,
				feedback_error=feedback_error,
			)
			run_results.append(entry)
			if (
				feedback_error is None
				and entry.status in _TERMINAL_STATUSES
				and op_id is not None
			):
				self.state.checked.discard(str(op_id))

		self.state.results = run_results
		self.state.results_visible = True
		self.state.results_scroll = 0
		self.state.status = summarize_results(run_results)
		self.reload(client, keep_status=True)

	def try_report_feedback(
		self,
		client: TsmClient,
		operation_id: Any,
		*,
		success: bool,
		execution_result: str,
		provisioned_logins: list[str] | None = None,
	) -> tuple[dict[str, Any] | None, str | None]:
		if operation_id is None:
			return None, "missing operation id"
		try:
			response = client.report_execution_feedback(
				operation_id,
				success=success,
				execution_result=execution_result,
				provisioned_logins=provisioned_logins,
			)
		except Exception as exc:  # noqa: BLE001
			return None, str(exc)
		if not isinstance(response, dict):
			return None, "invalid server response"
		return response, None

	def try_report_scan(
		self,
		client: TsmClient,
		operation_id: Any,
		results: list[dict[str, Any]],
	) -> str | None:
		if operation_id is None:
			return "missing operation id"
		try:
			client.report_scan_result(operation_id, results=results)
		except Exception as exc:  # noqa: BLE001
			return str(exc)
		return None

def _response_field(response: dict[str, Any] | None, field: str) -> Any:
	if not isinstance(response, dict):
		return None
	return response.get(field)


def success_result(result: dict[str, Any]) -> str:
	message = result.get("message")
	if isinstance(message, str) and message.strip():
		return message.strip()
	return json.dumps(result, ensure_ascii=False, sort_keys=True)


def http_error(exc: httpx.HTTPError) -> str:
	if isinstance(exc, httpx.HTTPStatusError):
		body = (exc.response.text or "").strip()
		msg = f"HTTP {exc.response.status_code}"
		return f"{msg} - {body[:120]}" if body else msg
	return str(exc)
