"""Tests for PROV-03 backend-status formatting and safe run results."""

from __future__ import annotations

import json

import pytest

from ui.run_results import (
	feedback_result,
	format_execution_result,
	local_result_detail,
	result_counts,
	safe_text,
	scan_result,
	summarize_results,
)

OP = {"id": "op-1", "type": "PROVISION_FOLDERS", "target": "Intro to Python"}


def test_completed_uses_local_summary_and_never_raw_execution_result() -> None:
	secret_url = "https://host.example/set-password?token=top-secret"
	raw = json.dumps({"credentials": [{"login": "student_a", "set_password_url": secret_url}]})

	result = feedback_result(
		OP,
		status="COMPLETED",
		execution_result=raw,
		local_detail="PROVISION_FOLDERS created 2 folder(s)",
		local_failed=False,
	)

	assert result.status == "COMPLETED"
	assert result.outcome == "success"
	assert result.detail == "PROVISION_FOLDERS created 2 folder(s)"
	assert secret_url not in result.detail
	assert "top-secret" not in result.detail


@pytest.mark.parametrize(
	("raw", "fragment"),
	[
		("operation.skipped.courseArchived", "archived"),
		("operation.skipped.memberAlreadyTeamed", "already"),
	],
)
def test_failed_known_server_reason_is_mapped(raw: str, fragment: str) -> None:
	result = feedback_result(
		OP,
		status="FAILED",
		execution_result=raw,
		local_detail="locally applied",
		local_failed=False,
	)

	assert result.status == "FAILED"
	assert result.outcome == "failure"
	assert fragment in result.detail.lower()
	assert raw not in result.detail


def test_student_provisioning_failure_decodes_reason_and_counts() -> None:
	raw = json.dumps(
		{
			"kind": "student_provisioning",
			"version": 1,
			"summary": "PROVISION_STUDENTS provisioned 1/2 students",
			"reason": "incomplete_confirmations",
			"confirmed_count": 1,
			"unconfirmed_count": 1,
			"excluded_count": 0,
		}
	)

	result = feedback_result(
		OP,
		status="FAILED",
		execution_result=raw,
		local_detail="local summary",
		local_failed=False,
	)

	assert result.outcome == "failure"
	assert "PROVISION_STUDENTS provisioned 1/2 students" in result.detail
	assert "confirmation" in result.detail.lower()
	assert "1 confirmed" in result.detail
	assert "1 unconfirmed" in result.detail
	assert '"kind"' not in result.detail


def test_student_import_failure_redacts_credentials_but_shows_recovery() -> None:
	secret_url = "https://host.example/reset?token=s3cr3t"
	raw = json.dumps(
		{
			"kind": "student_import",
			"version": 1,
			"status": "FAILED",
			"reason": "row_errors",
			"row_summary": {
				"created": 1,
				"updated": 0,
				"already_enrolled": 0,
				"pending": 0,
				"errors": 2,
				"rows": 2,
			},
			"recovery": "Inspect partial host changes; do not replay the CSV.",
			"credentials": [{"login": "student_a", "set_password_url": secret_url}],
		}
	)

	result = feedback_result(
		OP,
		status="FAILED",
		execution_result=raw,
		local_detail="local summary",
		local_failed=False,
	)

	assert result.outcome == "failure"
	assert "row" in result.detail.lower()
	assert "created 1" in result.detail.lower()
	assert "errors 2" in result.detail.lower()
	assert "Inspect partial host changes" in result.detail
	assert secret_url not in result.detail
	assert "set_password_url" not in result.detail
	assert "s3cr3t" not in result.detail


@pytest.mark.parametrize(
	"raw",
	[
		'{"token":"super-secret"}',
		'{"token":"super-secret"',
	],
)
def test_unknown_or_malformed_json_never_echoes_payload(raw: str) -> None:
	result = feedback_result(
		OP,
		status="FAILED",
		execution_result=raw,
		local_detail="safe local failure",
		local_failed=False,
	)

	assert result.detail == "safe local failure"
	assert "super-secret" not in result.detail
	assert "token" not in result.detail


def test_unknown_json_without_fallback_uses_generic_detail() -> None:
	result = feedback_result(
		OP,
		status="FAILED",
		execution_result='{"token":"super-secret"}',
		local_detail="",
		local_failed=False,
	)

	assert result.detail
	assert "super-secret" not in result.detail
	assert "token" not in result.detail


def test_safe_text_strips_ansi_controls_normalizes_newlines_and_bounds() -> None:
	cleaned = safe_text("\x1b[31mred\x1b[0m\r\nline\x07tail")
	assert cleaned == "red\nlinetail"

	bounded = safe_text("x" * 1200)
	assert len(bounded) == 1000
	assert bounded.endswith("...")


def test_missing_or_invalid_status_is_unknown_not_success() -> None:
	for status in (None, "", {"bad": "shape"}):
		result = feedback_result(
			OP,
			status=status,
			execution_result="ignored",
			local_detail="local ok",
			local_failed=False,
		)
		assert result.status == "UNKNOWN"
		assert result.outcome == "uncertain"
		assert "status" in result.detail.lower()


def test_feedback_error_is_unconfirmed_and_distinguishes_local_outcome() -> None:
	uncertain = feedback_result(
		OP,
		status=None,
		execution_result=None,
		local_detail="local ok",
		local_failed=False,
		feedback_error="HTTP 500",
	)
	assert uncertain.status == "UNCONFIRMED"
	assert uncertain.outcome == "uncertain"
	assert "HTTP 500" in uncertain.detail
	assert "local ok" in uncertain.detail

	failed = feedback_result(
		OP,
		status=None,
		execution_result=None,
		local_detail="local failed",
		local_failed=True,
		feedback_error="timeout",
	)
	assert failed.status == "UNCONFIRMED"
	assert failed.outcome == "failure"
	assert "timeout" in failed.detail
	assert "local failed" in failed.detail


def test_completed_status_with_local_failure_is_not_reported_as_success() -> None:
	result = feedback_result(
		OP,
		status="COMPLETED",
		execution_result="server says completed",
		local_detail="partial local failure",
		local_failed=True,
	)

	assert result.status == "COMPLETED"
	assert result.outcome == "failure"
	assert "partial local failure" in result.detail
	assert "failure" in result.detail.lower()


@pytest.mark.parametrize("status", ["APPROVED", "PENDING", "UNEXPECTED"])
def test_nonterminal_server_status_is_uncertain_and_hides_raw_result(status: str) -> None:
	result = feedback_result(
		OP,
		status=status,
		execution_result="server raw secret",
		local_detail="local ok",
		local_failed=False,
	)

	assert result.status == status
	assert result.outcome == "uncertain"
	assert result.detail == "local ok"
	assert "secret" not in result.detail


def test_scan_upload_is_reported_and_scan_error_is_failure() -> None:
	uploaded = scan_result(OP)
	assert uploaded.status == "UPLOADED"
	assert uploaded.outcome == "reported"
	assert "no server operation status" in uploaded.detail.lower()

	failed = scan_result(OP, error="HTTP 503")
	assert failed.status == "UNCONFIRMED"
	assert failed.outcome == "failure"
	assert "HTTP 503" in failed.detail


def test_result_counts_and_summary_are_truthful() -> None:
	success_a = feedback_result(
		OP, status="COMPLETED", execution_result=None, local_detail="ok", local_failed=False
	)
	success_b = feedback_result(
		{**OP, "id": "op-2"}, status="COMPLETED", execution_result=None, local_detail="ok", local_failed=False
	)
	failed = feedback_result(
		OP,
		status="FAILED",
		execution_result="operation.skipped.courseArchived",
		local_detail="local ok",
		local_failed=False,
	)
	uncertain = feedback_result(
		OP, status=None, execution_result=None, local_detail="ok", local_failed=False, feedback_error="timeout"
	)
	uploaded = scan_result(OP)

	assert result_counts([success_a, failed, uncertain, uploaded]) == {
		"success": 1,
		"failure": 1,
		"uncertain": 1,
		"reported": 1,
	}
	assert summarize_results([success_a, success_b]) == "Ran 2 operation(s) successfully."
	mixed = summarize_results([success_a, failed])
	assert mixed == "Error: Run finished - 1 completed, 1 failed."
	assert summarize_results([uploaded]) == "Run finished - 1 uploaded."
	assert summarize_results([uncertain]) == "Error: Run finished - 1 unconfirmed."


def test_local_result_detail_extracts_message_or_failed_entries() -> None:
	assert local_result_detail({"message": "  done  ", "success": True}) == "done"

	detail = local_result_detail(
		{
			"operation": "IMPORT_TEAMS",
			"success": False,
			"provisioned_logins": [],
			"failed": [{"team": "Alpha", "error": "permission denied"}],
		}
	)
	assert "IMPORT_TEAMS" in detail
	assert "Alpha" in detail
	assert "permission denied" in detail
