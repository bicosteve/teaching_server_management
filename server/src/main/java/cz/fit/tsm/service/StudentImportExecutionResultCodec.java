package cz.fit.tsm.service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import cz.fit.tsm.dto.IssuedCredential;
import cz.fit.tsm.dto.StudentImportResultResponse;
import cz.fit.tsm.validation.StudentLogin;

/**
 * Versioned result envelope for FAILED legacy student imports that may have
 * issued credentials before encountering web-row errors or a late roster
 * reconciliation failure. Reads that envelope as well as the existing
 * line-format completed credentials.
 *
 * <p>Malformed envelopes fail closed: decoding returns an empty credential list
 * and never logs or otherwise exposes reset URLs.
 */
public final class StudentImportExecutionResultCodec {

	public static final String KIND = "student_import";
	public static final int VERSION = 1;

	private static final ObjectMapper JSON = new ObjectMapper();

	private StudentImportExecutionResultCodec() {
	}

	public static String encode(StudentImportService.ImportExecutionResult result) {
		if (result == null) {
			throw new IllegalArgumentException("Student import execution result is missing");
		}
		StudentImportResultResponse response = result.response() != null
				? result.response()
				: new StudentImportResultResponse(0, 0, 0, 0, 0, List.of(), null);
		Map<String, Object> envelope = new LinkedHashMap<>();
		envelope.put("kind", KIND);
		envelope.put("version", VERSION);
		envelope.put("status", "FAILED");
		envelope.put("reason", result.reconciliationError() != null ? "reconciliation_failed" : "row_errors");
		Map<String, Object> summary = new LinkedHashMap<>();
		summary.put("created", response.created());
		summary.put("updated", response.updated());
		summary.put("already_enrolled", response.alreadyEnrolled());
		summary.put("pending", response.pending());
		summary.put("errors", response.errors());
		summary.put("rows", response.rows() != null ? response.rows().size() : 0);
		envelope.put("row_summary", summary);
		envelope.put("recovery", "Inspect partial host changes, register the intended current roster in the web app, "
				+ "then approve/run separate Linux student provisioning; do not replay a partial CSV import.");
		List<Map<String, String>> credentials = new ArrayList<>();
		if (result.credentials() != null) {
			for (IssuedCredential credential : result.credentials()) {
				if (credential == null) {
					continue;
				}
				Map<String, String> entry = new LinkedHashMap<>();
				entry.put("login", credential.login());
				entry.put("set_password_url", credential.setPasswordUrl());
				credentials.add(entry);
			}
		}
		envelope.put("credentials", credentials);
		try {
			return JSON.writeValueAsString(envelope);
		}
		catch (JacksonException ex) {
			throw new IllegalStateException("Unable to encode failed student import execution result", ex);
		}
	}

	public static List<IssuedCredential> credentials(String executionResult) {
		if (executionResult == null || executionResult.isBlank()) {
			return List.of();
		}
		String trimmed = executionResult.stripLeading();
		if (!trimmed.startsWith("{")) {
			try {
				return IssuedCredentialCodec.decode(executionResult);
			}
			catch (RuntimeException ex) {
				return List.of();
			}
		}
		try {
			JsonNode root = JSON.readTree(executionResult);
			if (root == null || !root.isObject()) {
				return List.of();
			}
			JsonNode kind = root.get("kind");
			JsonNode version = root.get("version");
			JsonNode status = root.get("status");
			JsonNode summary = root.get("row_summary");
			JsonNode rawCredentials = root.get("credentials");
			if (kind == null || !kind.isString() || !KIND.equals(kind.stringValue())
					|| version == null || !version.isIntegralNumber() || version.asInt() != VERSION
					|| status == null || !status.isString() || !"FAILED".equals(status.stringValue())
					|| summary == null || !summary.isObject()
					|| rawCredentials == null || !rawCredentials.isArray()) {
				return List.of();
			}
			List<IssuedCredential> result = new ArrayList<>();
			Set<String> logins = new HashSet<>();
			for (JsonNode node : rawCredentials) {
				if (!node.isObject()) {
					return List.of();
				}
				JsonNode loginNode = node.get("login");
				JsonNode urlNode = node.get("set_password_url");
				if (loginNode == null || !loginNode.isString()
						|| urlNode == null || !urlNode.isString()) {
					return List.of();
				}
				String login = loginNode.stringValue();
				String url = urlNode.stringValue();
				if (!StudentLogin.matches(login) || url.isBlank() || !logins.add(login)) {
					return List.of();
				}
				result.add(new IssuedCredential(login, url));
			}
			return List.copyOf(result);
		}
		catch (RuntimeException ex) {
			return List.of();
		}
	}
}
