"""Tests for feedback reporting — provisioned logins in the POST body."""

from __future__ import annotations

import json
from uuid import uuid4

import httpx

from api.client import TsmClient


def _make_client(transport: httpx.MockTransport) -> TsmClient:
    """Build a TsmClient backed by a mock transport that captures request bodies."""
    client = TsmClient(base_url="http://localhost:8080")
    client.http = httpx.Client(
        base_url="http://localhost:8080",
        transport=transport,
    )
    client.access_token = "fake-token"
    return client


def test_feedback_body_includes_provisioned_logins() -> None:
    """provisioned_logins=["a","b"] → body contains provisionedLogins key."""
    captured: list[bytes] = []

    def handler(request: httpx.Request) -> httpx.Response:
        captured.append(request.content)
        return httpx.Response(200, json={"id": str(uuid4()), "status": "COMPLETED"})

    client = _make_client(httpx.MockTransport(handler))
    op_id = uuid4()

    result = client.report_execution_feedback(
        op_id,
        success=True,
        execution_result="ok",
        provisioned_logins=["a", "b"],
    )

    assert isinstance(result, dict)
    body = json.loads(captured[0])
    assert body["success"] is True
    assert body["provisionedLogins"] == ["a", "b"]


def test_feedback_body_omits_provisioned_logins_when_none() -> None:
    """provisioned_logins omitted (None default) → key not in body."""
    captured: list[bytes] = []

    def handler(request: httpx.Request) -> httpx.Response:
        captured.append(request.content)
        return httpx.Response(200, json={"id": str(uuid4()), "status": "COMPLETED"})

    client = _make_client(httpx.MockTransport(handler))
    op_id = uuid4()

    result = client.report_execution_feedback(
        op_id,
        success=True,
        execution_result="ok",
    )

    assert isinstance(result, dict)
    body = json.loads(captured[0])
    assert body["success"] is True
    assert "provisionedLogins" not in body


def test_scan_result_body_is_camel_case() -> None:
	"""Handler emits snake_case; the POSTed body must be camelCase for the DTO."""
	captured: list[bytes] = []

	def handler(request: httpx.Request) -> httpx.Response:
		captured.append(request.content)
		assert request.url.path.endswith("/scan-result")
		return httpx.Response(200)

	client = _make_client(httpx.MockTransport(handler))
	op_id = uuid4()

	client.report_scan_result(
		op_id,
		results=[
			{
				"track": "assignment",
				"assignment_id": "a-id",
				"student_login": "ann",
				"submitted": True,
				"submitted_at": "2026-12-18T10:00:00+00:00",
				"storage_path": "/srv/x",
			},
			{
				"track": "project",
				"project_id": "p-id",
				"team_id": "t-id",
				"submitted": False,
				"submitted_at": None,
				"storage_path": None,
			},
		],
	)

	body = json.loads(captured[0])
	rows = body["results"]
	assert rows[0]["assignmentId"] == "a-id"
	assert rows[0]["studentLogin"] == "ann"
	assert rows[0]["submitted"] is True
	assert rows[0]["submittedAt"] == "2026-12-18T10:00:00+00:00"
	assert rows[0]["storagePath"] == "/srv/x"
	# snake_case keys must NOT leak through
	assert "assignment_id" not in rows[0]
	assert "student_login" not in rows[0]
	assert rows[1]["projectId"] == "p-id"
	assert rows[1]["teamId"] == "t-id"
	assert rows[1]["submitted"] is False


def test_scan_result_submitted_always_present() -> None:
	"""A missing 'submitted' must still serialize as False, never be absent.

	The server DTO's 'submitted' is a primitive boolean; an absent key would
	bind false silently and make ingest delete the row — guard against it.
	"""
	captured: list[bytes] = []

	def handler(request: httpx.Request) -> httpx.Response:
		captured.append(request.content)
		return httpx.Response(200)

	client = _make_client(httpx.MockTransport(handler))
	client.report_scan_result(uuid4(), results=[{"track": "assignment", "assignment_id": "a"}])

	row = json.loads(captured[0])["results"][0]
	assert row["submitted"] is False
