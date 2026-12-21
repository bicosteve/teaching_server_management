package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import cz.fit.tsm.dto.ImportOutcome;
import cz.fit.tsm.dto.IssuedCredential;
import cz.fit.tsm.dto.StudentImportResultResponse;
import cz.fit.tsm.dto.StudentImportRowOutcome;

/** Versioned FAILED legacy result envelope plus compatibility with line format. */
class StudentImportExecutionResultCodecTest {

	private static final ObjectMapper JSON = new ObjectMapper();

	private static StudentImportResultResponse response(int errors) {
		return new StudentImportResultResponse(1, 0, 0, 0, errors, List.of(
				new StudentImportRowOutcome(1, ImportOutcome.CREATED, "ok", "ann"),
				new StudentImportRowOutcome(2, ImportOutcome.ERROR, "emailTaken", "bob")), null);
	}

	@Test
	void encode_emitsVersionedFailedEnvelopeWithRowSummaryAndCredentials() throws Exception {
		IssuedCredential cred = new IssuedCredential("ann", "https://set.example/reset?token=abc");
		StudentImportService.ImportExecutionResult result = new StudentImportService.ImportExecutionResult(
				response(1), List.of(cred));

		String encoded = StudentImportExecutionResultCodec.encode(result);
		JsonNode root = JSON.readTree(encoded);

		assertEquals("student_import", root.path("kind").asText());
		assertEquals(1, root.path("version").asInt());
		assertEquals("FAILED", root.path("status").asText());
		assertEquals("row_errors", root.path("reason").asText());
		assertEquals(1, root.path("row_summary").path("created").asInt());
		assertEquals(1, root.path("row_summary").path("errors").asInt());
		assertEquals(2, root.path("row_summary").path("rows").asInt());
		assertEquals(0, root.path("row_summary").path("updated").asInt());
		assertEquals(0, root.path("row_summary").path("already_enrolled").asInt());
		assertEquals(0, root.path("row_summary").path("pending").asInt());
		assertEquals(1, root.path("credentials").size());
		assertEquals("ann", root.path("credentials").get(0).path("login").asText());
		assertEquals("https://set.example/reset?token=abc",
				root.path("credentials").get(0).path("set_password_url").asText());
		assertFalse(encoded.contains("password_hash"));
	}

	@Test
	void encode_reconciliationFailure_UsesExplicitReasonAndRetainsCredentials() throws Exception {
		IssuedCredential cred = new IssuedCredential("ann", "https://set.example/reset?token=abc");
		StudentImportService.ImportExecutionResult result = new StudentImportService.ImportExecutionResult(
				response(0), List.of(cred), "Legacy roster reconciliation failed");

		JsonNode root = JSON.readTree(StudentImportExecutionResultCodec.encode(result));

		assertEquals("FAILED", root.path("status").asText());
		assertEquals("reconciliation_failed", root.path("reason").asText());
		assertEquals(1, root.path("credentials").size());
	}

	@Test
	void credentials_roundTripsVersionedEnvelope() {
		IssuedCredential a = new IssuedCredential("ann", "https://set.example/a");
		IssuedCredential b = new IssuedCredential("bob", "https://set.example/b?x=1");
		String encoded = StudentImportExecutionResultCodec.encode(
				new StudentImportService.ImportExecutionResult(response(1), List.of(a, b)));

		assertEquals(List.of(a, b), StudentImportExecutionResultCodec.credentials(encoded));
	}

	@Test
	void credentials_readsExistingCompletedLineFormat() {
		List<IssuedCredential> creds = List.of(
				new IssuedCredential("ann", "https://set.example/a"),
				new IssuedCredential("bob", "https://set.example/b"));
		String legacy = IssuedCredentialCodec.encode(creds);

		assertEquals(creds, StudentImportExecutionResultCodec.credentials(legacy));
		assertTrue(legacy.contains(" ") && !legacy.startsWith("{"));
	}

	@Test
	void credentials_malformedEnvelopeFailsClosedWithoutLeakingUrl() {
		String url = "https://set.example/secret-reset?token=do-not-return";
		List<String> invalid = List.of(
				"{\"kind\":\"student_import\",\"version\":1,\"credentials\":[{\"login\":\"ann\",\"set_password_url\":\""
						+ url + "\"},{\"login\":\"bob\",\"set_password_url\":123}]}",
				"{\"kind\":\"student_import\",\"version\":2,\"credentials\":[{\"login\":\"ann\",\"set_password_url\":\""
						+ url + "\"}]}",
				"{\"kind\":\"other\",\"version\":1,\"credentials\":[{\"login\":\"ann\",\"set_password_url\":\""
						+ url + "\"}]}",
				"{\"kind\":\"student_import\",\"version\":1,\"credentials\":[{\"login\":\"ann\",\"set_password_url\":\""
						+ url + "\"}]",
				"{\"kind\":\"student_import\",\"version\":1,\"credentials\":\"not-a-list\"}",
				"{\"kind\":\"student_import\",\"version\":1}");

		for (String candidate : invalid) {
			List<IssuedCredential> decoded = StudentImportExecutionResultCodec.credentials(candidate);
			assertTrue(decoded.isEmpty(), "invalid envelope must fail closed: " + candidate);
			assertFalse(decoded.stream().anyMatch(c -> c.setPasswordUrl() != null && c.setPasswordUrl().contains(url)));
		}
	}

	@Test
	void credentials_nullBlankOrMalformedLineFormatReturnsEmpty() {
		assertTrue(StudentImportExecutionResultCodec.credentials(null).isEmpty());
		assertTrue(StudentImportExecutionResultCodec.credentials("  \n ").isEmpty());
		assertTrue(StudentImportExecutionResultCodec.credentials("not-base64!!! also-not-base64!!!").isEmpty());
	}
}
