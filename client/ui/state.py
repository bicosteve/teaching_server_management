"""Mutable UI state for the approved-operations console."""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any

from ui.run_results import RunResult


@dataclass
class UiState:
	operations: list[dict[str, Any]] = field(default_factory=list)
	cursor: int = 0
	checked: set[str] = field(default_factory=set)
	detail: dict[str, Any] | None = None
	detail_scroll: int = 0
	status: str | None = None
	results: list[RunResult] = field(default_factory=list)
	results_visible: bool = False
	results_scroll: int = 0

	def open_results(self) -> None:
		if not self.results:
			self.status = "No run results yet."
			return
		self.results_visible = True
		self.results_scroll = 0
		self.detail = None
		self.detail_scroll = 0
		self.status = None

	def close_results(self) -> None:
		self.results_visible = False
		self.results_scroll = 0
		self.status = None

	def scroll_results(self, delta: int) -> None:
		self.results_scroll = max(0, self.results_scroll + delta)

	def clamp_cursor(self) -> None:
		self.cursor = min(self.cursor, max(0, len(self.operations) - 1))

	def prune_checked(self) -> None:
		self.checked &= self.all_ids()

	def move(self, delta: int) -> None:
		if not self.operations:
			return
		self.cursor = (self.cursor + delta) % len(self.operations)
		self.status = None

	def open_detail(self) -> None:
		if not self.operations:
			self.status = "No approved operations to open."
			return
		self.detail = self.operations[self.cursor]
		self.detail_scroll = 0
		self.status = None

	def close_detail(self) -> None:
		self.detail = None
		self.detail_scroll = 0
		self.status = None

	def scroll_detail(self, delta: int) -> None:
		if self.detail is None:
			return
		self.detail_scroll = max(0, self.detail_scroll + delta)

	def toggle_check(self) -> None:
		if not self.operations:
			self.status = "No approved operations to check."
			return
		oid = op_id(self.operations[self.cursor], self.cursor)
		self.checked.symmetric_difference_update({oid})
		label = "Checked" if oid in self.checked else "Unchecked"
		self.status = f"{label} | {len(self.checked)} selected."

	def toggle_all(self) -> None:
		if not self.operations:
			self.status = "No approved operations to select."
			return
		ids = self.all_ids()
		if self.checked >= ids:
			self.checked.clear()
			self.status = "Unchecked all."
		else:
			self.checked |= ids
			self.status = f"Checked all ({len(self.checked)})."

	def checked_operations(self) -> list[dict[str, Any]]:
		return [op for i, op in enumerate(self.operations) if op_id(op, i) in self.checked]

	def all_ids(self) -> set[str]:
		return {op_id(op, i) for i, op in enumerate(self.operations)}


def op_id(operation: dict[str, Any], index: int) -> str:
	raw = operation.get("id")
	return str(raw) if raw is not None else f"index:{index}"
