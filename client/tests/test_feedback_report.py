"""Tests for feedback reporting — provisioned logins in the POST body."""

from __future__ import annotations

import json
from uuid import uuid4

import httpx
import pytest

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
