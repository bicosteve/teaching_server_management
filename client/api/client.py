"""Minimal http client for Teaching Server Management API."""

from __future__ import annotations

from typing import Any
from uuid import UUID

import httpx

from config import API_TIMEOUT_SECONDS, APPROVED_OPERATION_STATUS, EXECUTION_RESULT_MAX_LEN


class TsmClient:
	"""httpx client that logs in, stores JWTs, and calls the TSM API with Bearer auth."""

	def __init__(self, base_url: str, timeout: float = API_TIMEOUT_SECONDS) -> None:
		self.base_url = base_url.rstrip("/")
		self.http = httpx.Client(base_url=self.base_url, timeout=timeout)
		self.access_token: str | None = None
		self.refresh_token: str | None = None
		self.user: dict[str, Any] | None = None

	def close(self) -> None:
		self.http.close()

	def __enter__(self) -> TsmClient:
		return self

	def __exit__(self, *args: object) -> None:
		self.close()

	def login(self, username_or_email: str, password: str) -> dict[str, Any]:
		response = self.http.post(
			"/api/auth/login",
			json={"usernameOrEmail": username_or_email, "password": password},
		)
		response.raise_for_status()
		payload = response.json()
		self.store_tokens(payload)
		return payload

	def refresh(self) -> dict[str, Any]:
		if not self.refresh_token:
			raise RuntimeError("No refresh token; call login() first")
		response = self.http.post(
			"/api/auth/refresh",
			json={"refreshToken": self.refresh_token},
		)
		response.raise_for_status()
		payload = response.json()
		self.store_tokens(payload)
		return payload

	def me(self) -> dict[str, Any]:
		return self.get("/api/auth/me")

	def list_operations(self, status: str | None = None) -> list[dict[str, Any]]:
		params = {"status": status} if status else None
		result = self.get("/api/admin/operations", params=params)
		if result is None:
			return []
		if not isinstance(result, list):
			raise TypeError("Expected a list of server operations")
		return result

	def list_approved_operations(self) -> list[dict[str, Any]]:
		return self.list_operations(status=APPROVED_OPERATION_STATUS)

	def report_execution_feedback(
		self,
		operation_id: str | UUID,
		*,
		success: bool,
		execution_result: str | None = None,
		provisioned_logins: list[str] | None = None,
	) -> dict[str, Any]:
		body: dict[str, Any] = {"success": success}
		if execution_result is not None:
			body["executionResult"] = truncate_execution_result(execution_result)
		if provisioned_logins is not None:
			body["provisionedLogins"] = provisioned_logins
		result = self.post(f"/api/admin/operations/{operation_id}/feedback", json=body)
		if not isinstance(result, dict):
			raise TypeError("Expected a server operation response")
		return result

	def report_ssh_lockout(self, login: str) -> dict[str, Any]:
		"""F18: report a locked-out student to the AGENT endpoint.

		Returns the server's ``{"status": ...}`` body. A suppressed report
		(cooldown / in-progress) is still a 200 and returns normally; only a
		real error (e.g. 400 invalid login) raises via ``raise_for_status``.
		"""
		result = self.post("/api/agent/ssh-lockouts", json={"login": login})
		if not isinstance(result, dict):
			raise TypeError("Expected a lockout-report status response")
		return result

	def list_ssh_recoveries(self) -> list[dict[str, Any]]:
		"""F18: list APPROVED recoveries to drain, as ``[{id, login}, ...]``."""
		result = self.get("/api/agent/recoveries")
		if result is None:
			return []
		if not isinstance(result, list):
			raise TypeError("Expected a list of ssh recoveries")
		return result

	def report_recovery_feedback(
		self,
		operation_id: str | UUID,
		*,
		success: bool,
		execution_result: str | None = None,
	) -> dict[str, Any] | None:
		"""F18: post unlock feedback for one recovery to the AGENT endpoint."""
		body: dict[str, Any] = {"success": success}
		if execution_result is not None:
			body["executionResult"] = truncate_execution_result(execution_result)
		return self.post(f"/api/agent/recoveries/{operation_id}/feedback", json=body)

	def report_scan_result(
		self,
		operation_id: str | UUID,
		*,
		results: list[dict[str, Any]],
	) -> None:
		"""POST a SCAN_SUBMISSIONS scan result (F11). Separate from feedback.

		The handler emits snake_case keys; the server DTO uses camelCase (no
		snake_case Jackson strategy is configured). Translate here — same hand
		mapping the feedback path uses for ``provisionedLogins`` — so the wire
		fields bind to ``SubmissionScanResultRequest.Entry``.
		"""
		body = {"results": [_scan_entry_to_wire(entry) for entry in results]}
		self.post(f"/api/admin/operations/{operation_id}/scan-result", json=body)

	def get(self, path: str, **kwargs: Any) -> Any:
		return self.request("GET", path, **kwargs)

	def post(self, path: str, **kwargs: Any) -> Any:
		return self.request("POST", path, **kwargs)

	def request(self, method: str, path: str, **kwargs: Any) -> Any:
		response = self._send(method, path, **kwargs)
		if response.status_code == 401 and self.refresh_token:
			self.refresh()
			response = self._send(method, path, **kwargs)
		response.raise_for_status()
		if response.status_code == 204 or not response.content:
			return None
		return response.json()

	def _send(self, method: str, path: str, **kwargs: Any) -> httpx.Response:
		headers = dict(kwargs.get("headers") or {})
		if self.access_token:
			headers["Authorization"] = f"Bearer {self.access_token}"
		return self.http.request(method, path, **{**kwargs, "headers": headers})

	def store_tokens(self, payload: dict[str, Any]) -> None:
		self.access_token = payload["accessToken"]
		self.refresh_token = payload["refreshToken"]
		self.user = payload.get("user")


def truncate_execution_result(value: str) -> str:
	if len(value) <= EXECUTION_RESULT_MAX_LEN:
		return value
	suffix = "\n...[truncated]"
	return value[: EXECUTION_RESULT_MAX_LEN - len(suffix)].rstrip() + suffix


_SCAN_WIRE_KEYS = {
	"track": "track",
	"assignment_id": "assignmentId",
	"student_login": "studentLogin",
	"project_id": "projectId",
	"team_id": "teamId",
	"submitted": "submitted",
	"submitted_at": "submittedAt",
	"storage_path": "storagePath",
}


def _scan_entry_to_wire(entry: dict[str, Any]) -> dict[str, Any]:
	"""Map a scan handler's snake_case entry to the camelCase server DTO.

	Only known keys are forwarded; ``submitted`` always travels (the DTO
	component is a primitive boolean, so a missing key would silently bind
	``false`` and cause ingest to delete the row).
	"""
	wire: dict[str, Any] = {}
	for snake, camel in _SCAN_WIRE_KEYS.items():
		if snake in entry:
			wire[camel] = entry[snake]
	wire.setdefault("submitted", bool(entry.get("submitted", False)))
	return wire
