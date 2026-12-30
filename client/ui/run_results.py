"""Safe interpretation and presentation of backend operation results (PROV-03)."""

from __future__ import annotations

import json
import re
from dataclasses import dataclass
from typing import Any

DETAIL_LIMIT = 1000

_ANSI_CSI = re.compile(r"\x1b\[[0-?]*[ -/]*[@-~]")
_CONTROL_CHARS = re.compile(r"[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]")

_SERVER_MESSAGES = {
	"operation.skipped.courseArchived": "Skipped: the linked course is archived.",
	"operation.skipped.memberAlreadyTeamed": (
		"Skipped: a team member is already assigned to another team in this course."
	),
}

_PROVISIONING_REASONS = {
	"invalid_confirmations": "Server rejected the confirmation list as invalid",
	"reported_failure": "Client reported one or more provisioning failures",
	"incomplete_confirmations": "Server did not receive confirmation for all eligible students",
	"invalid_target_configuration": "Target roster configuration is invalid",
	"course_not_found": "Linked course no longer exists",
}

_IMPORT_REASONS = {
	"row_errors": "one or more web rows were rejected",
	"reconciliation_failed": "roster reconciliation failed",
}


@dataclass(frozen=True)
class RunResult:
	operation_id: str
	operation_type: str
	target: str
	status: str
	detail: str
	outcome: str


def _clean_text(value: Any) -> str:
	if value is None:
		return ""
	text = str(value).replace("\r\n", "\n").replace("\r", "\n")
	text = _ANSI_CSI.sub("", text)
	text = _CONTROL_CHARS.sub("", text)
	return text.strip()


def safe_text(value: Any, limit: int = DETAIL_LIMIT) -> str:
	"""Strip terminal controls, normalize newlines, and bound text safely."""
	text = _clean_text(value)
	if limit <= 0:
		return ""
	if len(text) <= limit:
		return text
	if limit <= 3:
		return text[:limit]
	return text[: limit - 3].rstrip() + "..."


def _operation_fields(operation: dict[str, Any]) -> tuple[str, str, str]:
	operation_id = safe_text(operation.get("id")) or "-"
	operation_type = safe_text(operation.get("type")) or "?"
	target = safe_text(operation.get("target") or operation.get("id")) or "?"
	return operation_id, operation_type, target


def _normalize_status(status: Any) -> str | None:
	if not isinstance(status, str):
		return None
	cleaned = safe_text(status, limit=40).upper()
	return cleaned or None


def _int_field(mapping: dict[str, Any], key: str) -> int | None:
	value = mapping.get(key)
	if isinstance(value, bool) or not isinstance(value, int):
		return None
	return value


def _format_provisioning_result(parsed: dict[str, Any]) -> str:
	parts: list[str] = []
	summary = parsed.get("summary")
	if isinstance(summary, str) and safe_text(summary):
		parts.append(safe_text(summary))

	reason = parsed.get("reason")
	if isinstance(reason, str) and safe_text(reason):
		reason_text = _PROVISIONING_REASONS.get(reason, safe_text(reason))
		parts.append(safe_text(reason_text))

	counts: list[str] = []
	for key, label in (
		("confirmed_count", "confirmed"),
		("unconfirmed_count", "unconfirmed"),
		("excluded_count", "excluded"),
	):
		count = _int_field(parsed, key)
		if count is not None:
			counts.append(f"{count} {label}")
	if counts:
		parts.append(", ".join(counts))

	return " - ".join(parts)


def _format_import_result(parsed: dict[str, Any]) -> str:
	reason = parsed.get("reason")
	if isinstance(reason, str) and safe_text(reason):
		reason_text = _IMPORT_REASONS.get(reason, safe_text(reason))
	else:
		reason_text = "legacy import failed"
	head = f"Legacy student import failed: {safe_text(reason_text)}."

	summary = parsed.get("row_summary")
	counts: list[str] = []
	if isinstance(summary, dict):
		for key, label in (
			("created", "created"),
			("updated", "updated"),
			("already_enrolled", "already enrolled"),
			("pending", "pending"),
			("errors", "errors"),
			("rows", "rows"),
		):
			count = _int_field(summary, key)
			if count is not None:
				counts.append(f"{label} {count}")

	parts = [head]
	if counts:
		parts.append(", ".join(counts) + ".")
	recovery = parsed.get("recovery")
	if isinstance(recovery, str) and safe_text(recovery):
		parts.append(safe_text(recovery))
	return " ".join(parts)


def _format_structured_result(parsed: dict[str, Any]) -> str:
	if _int_field(parsed, "version") != 1:
		return ""
	kind = parsed.get("kind")
	if kind == "student_provisioning":
		return _format_provisioning_result(parsed)
	if kind == "student_import":
		return _format_import_result(parsed)
	return ""


def format_execution_result(status: str, execution_result: Any, fallback: str) -> str:
	"""Format server result detail without echoing raw credential payloads."""
	fallback_text = safe_text(fallback)
	if status == "COMPLETED":
		return fallback_text or "Operation completed."
	if status not in {"FAILED", "REJECTED"}:
		return fallback_text or f"Server status is {status}; operation is not confirmed complete."

	raw = _clean_text(execution_result) if isinstance(execution_result, str) else ""
	if not raw:
		return fallback_text or f"Server reported status {status}."

	if raw.startswith(("{", "[")):
		try:
			parsed = json.loads(raw)
		except (ValueError, TypeError):
			parsed = None
		if isinstance(parsed, dict):
			formatted = _format_structured_result(parsed)
			if formatted:
				return safe_text(formatted)
		if fallback_text:
			return fallback_text
		return "Server reported a structured failure; details were not displayed."

	mapped = _SERVER_MESSAGES.get(raw, raw)
	return safe_text(mapped)


def local_result_detail(result: dict[str, Any]) -> str:
	"""Human-readable local handler summary for UI display."""
	message = result.get("message")
	if isinstance(message, str) and safe_text(message):
		return safe_text(message)

	failed = result.get("failed")
	if isinstance(failed, list) and failed:
		entries: list[str] = []
		for item in failed:
			if isinstance(item, dict):
				identifier = (
					item.get("login")
					or item.get("team")
					or item.get("name")
					or item.get("id")
					or "?"
				)
				error = item.get("error") or item.get("message") or ""
				if safe_text(error):
					entries.append(safe_text(f"{identifier}: {error}"))
				else:
					entries.append(safe_text(identifier))
			else:
				entries.append(safe_text(item))
		operation = safe_text(result.get("operation") or result.get("action") or "Operation", 60)
		return safe_text(
			f"{operation} failed for {len(failed)} item(s): " + "; ".join(entries)
		)

	provisioned = result.get("provisioned_logins")
	if isinstance(provisioned, list):
		operation = safe_text(result.get("operation") or result.get("action") or "Operation", 60)
		return safe_text(f"{operation} confirmed {len(provisioned)} login(s).")

	return safe_text(json.dumps(result, ensure_ascii=False, sort_keys=True))


def feedback_result(
	operation: dict[str, Any],
	*,
	status: Any,
	execution_result: Any,
	local_detail: str,
	local_failed: bool,
	feedback_error: str | None = None,
) -> RunResult:
	operation_id, operation_type, target = _operation_fields(operation)
	local_text = safe_text(local_detail)

	if feedback_error is not None:
		parts = [part for part in (local_text, f"feedback failed: {safe_text(feedback_error)}") if part]
		return RunResult(
			operation_id=operation_id,
			operation_type=operation_type,
			target=target,
			status="UNCONFIRMED",
			detail=safe_text("; ".join(parts)),
			outcome="failure" if local_failed else "uncertain",
		)

	normalized = _normalize_status(status)
	if normalized is None:
		parts = [
			part
			for part in (local_text, "Server response did not include a valid operation status.")
			if part
		]
		return RunResult(
			operation_id=operation_id,
			operation_type=operation_type,
			target=target,
			status="UNKNOWN",
			detail=safe_text("; ".join(parts)),
			outcome="failure" if local_failed else "uncertain",
		)

	detail = format_execution_result(normalized, execution_result, local_text)
	if local_failed and normalized == "COMPLETED":
		detail = safe_text(
			f"{detail} Local handler reported failure despite server status COMPLETED."
		)

	if local_failed or normalized in {"FAILED", "REJECTED"}:
		outcome = "failure"
	elif normalized == "COMPLETED":
		outcome = "success"
	else:
		outcome = "uncertain"

	return RunResult(
		operation_id=operation_id,
		operation_type=operation_type,
		target=target,
		status=normalized,
		detail=detail,
		outcome=outcome,
	)


def scan_result(
	operation: dict[str, Any],
	*,
	error: str | None = None,
	unreadable: list[str] | None = None,
	uploaded: int = 0,
) -> RunResult:
	operation_id, operation_type, target = _operation_fields(operation)
	if error is not None:
		return RunResult(
			operation_id=operation_id,
			operation_type=operation_type,
			target=target,
			status="UNCONFIRMED",
			detail=safe_text(f"Scan result upload failed: {safe_text(error)}"),
			outcome="failure",
		)
	unreadable = unreadable or []
	if unreadable and uploaded == 0:
		# nothing was readable, so nothing was uploaded and the server still has its old data
		return RunResult(
			operation_id=operation_id,
			operation_type=operation_type,
			target=target,
			status="UNREADABLE",
			detail=safe_text(
				f"None of the {len(unreadable)} submission folder(s) could be read (for example "
				f"{unreadable[0]}). Nothing was uploaded and the stored submissions are unchanged. "
				"Run the scan from an account that can read the folders, such as root."
			),
			outcome="failure",
		)
	if unreadable:
		return RunResult(
			operation_id=operation_id,
			operation_type=operation_type,
			target=target,
			status="PARTIAL",
			detail=safe_text(
				f"Scan result uploaded for {uploaded} folder(s); {len(unreadable)} folder(s) could not be "
				f"read and were left unchanged (for example {unreadable[0]})."
			),
			outcome="uncertain",
		)
	return RunResult(
		operation_id=operation_id,
		operation_type=operation_type,
		target=target,
		status="UPLOADED",
		detail="Scan result uploaded; no server operation status was returned.",
		outcome="reported",
	)


def result_counts(results: list[RunResult]) -> dict[str, int]:
	counts = {"success": 0, "failure": 0, "uncertain": 0, "reported": 0}
	for result in results:
		if result.outcome in counts:
			counts[result.outcome] += 1
	return counts


def summarize_results(results: list[RunResult]) -> str:
	counts = result_counts(results)
	total = len(results)
	if total == 0:
		return "No operations were run."
	if (
		counts["success"] == total
		and counts["failure"] == 0
		and counts["uncertain"] == 0
		and counts["reported"] == 0
	):
		return f"Ran {counts['success']} operation(s) successfully."

	parts: list[str] = []
	if counts["success"]:
		parts.append(f"{counts['success']} completed")
	if counts["failure"]:
		parts.append(f"{counts['failure']} failed")
	if counts["reported"]:
		parts.append(f"{counts['reported']} uploaded")
	if counts["uncertain"]:
		parts.append(f"{counts['uncertain']} unconfirmed")

	summary = "Run finished - " + ", ".join(parts) + "."
	if counts["failure"] or counts["uncertain"]:
		return "Error: " + summary
	return summary
