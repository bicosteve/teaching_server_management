package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import cz.fit.tsm.service.StudentProvisioningPayload.Target;
import cz.fit.tsm.service.StudentProvisioningResult.Outcome;
import cz.fit.tsm.service.StudentProvisioningView.Snapshot;

class StudentProvisioningResultTest {

	private static final ObjectMapper JSON = new ObjectMapper();
	private static final UUID COURSE_ID = UUID.randomUUID();
	private static final Target ALICE = new Target(UUID.randomUUID(), "alice");
	private static final Target BOB = new Target(UUID.randomUUID(), "bob");
	private static final Target CAROL = new Target(UUID.randomUUID(), "carol");

	private static Snapshot snapshot(List<Target> requested, List<Target> eligible,
			Map<String, String> excluded) {
		return new Snapshot(COURSE_ID, "Course", "2025-2026", requested, eligible, excluded, null);
	}

	private static JsonNode parse(Outcome outcome) throws Exception {
		return JSON.readTree(outcome.executionResult());
	}

	private static Map<String, String> excluded(Target... targets) {
		Map<String, String> result = new LinkedHashMap<>();
		for (Target target : targets) {
			result.put(target.login(), "withdrawn");
		}
		return result;
	}

	@Test
	void fullyConfirmedEligibleSetCompletesWithStructuredResult() throws Exception {
		Snapshot snapshot = snapshot(List.of(ALICE, BOB), List.of(ALICE, BOB), Map.of());

		Outcome outcome = StudentProvisioningResult.evaluate(snapshot, true, "Provisioned 2/2", List.of("alice", "bob"));

		assertTrue(outcome.completed());
		JsonNode json = parse(outcome);
		assertEquals("student_provisioning", json.get("kind").asText());
		assertEquals(1, json.get("version").asInt());
		assertTrue(json.get("completed").asBoolean());
		assertEquals(2, json.get("confirmed_count").asInt());
		assertEquals(0, json.get("unconfirmed_count").asInt());
		assertEquals(0, json.get("excluded_count").asInt());
		assertEquals("[\"alice\",\"bob\"]", json.get("confirmed").toString());
		assertEquals("[]", json.get("unconfirmed").toString());
		assertEquals("[]", json.get("excluded").toString());
		assertEquals("Provisioned 2/2", json.get("summary").asText());
		assertFalse(json.has("password"));
		assertFalse(json.has("set_password_url"));
		assertFalse(json.toString().contains("http"));
	}

	@Test
	void explicitFalseNeverCompletesAndRetainsPartialConfirmations() throws Exception {
		Snapshot snapshot = snapshot(List.of(ALICE, BOB), List.of(ALICE, BOB), Map.of());

		Outcome outcome = StudentProvisioningResult.evaluate(snapshot, false, "usermod failed", List.of("alice"));

		assertFalse(outcome.completed());
		JsonNode json = parse(outcome);
		assertFalse(json.get("completed").asBoolean());
		assertEquals("[\"alice\"]", json.get("confirmed").toString());
		assertEquals("[\"bob\"]", json.get("unconfirmed").toString());
		assertEquals("reported_failure", json.get("reason").asText());
	}

	@Test
	void successWithoutCompleteConfirmationsCannotComplete() throws Exception {
		Snapshot snapshot = snapshot(List.of(ALICE, BOB), List.of(ALICE, BOB), Map.of());

		Outcome missingBob = StudentProvisioningResult.evaluate(snapshot, true, "ok", List.of("alice"));
		Outcome nullConfirmations = StudentProvisioningResult.evaluate(snapshot, true, "ok", null);

		assertFalse(missingBob.completed());
		assertEquals("incomplete_confirmations", parse(missingBob).get("reason").asText());
		assertEquals("[\"bob\"]", parse(missingBob).get("unconfirmed").toString());
		assertFalse(nullConfirmations.completed());
		assertEquals("incomplete_confirmations", parse(nullConfirmations).get("reason").asText());
	}

	@Test
	void validNoWorkConfigurationCompletesWithoutConfirmations() throws Exception {
		Snapshot snapshot = snapshot(List.of(ALICE), List.of(), excluded(ALICE));

		Outcome outcome = StudentProvisioningResult.evaluate(snapshot, true, "No eligible students", List.of());

		assertTrue(outcome.completed());
		JsonNode json = parse(outcome);
		assertTrue(json.get("no_work").asBoolean());
		assertEquals("[\"alice\"]", json.get("excluded").toString());
		assertEquals("[]", json.get("confirmed").toString());
	}

	@Test
	void blockedSnapshotCannotCompleteEvenWithMatchingConfirmations() throws Exception {
		Snapshot blocked = new Snapshot(COURSE_ID, "Course", "2025-2026", List.of(ALICE), List.of(), Map.of(),
				"course_archived");

		Outcome outcome = StudentProvisioningResult.evaluate(blocked, true, "ok", List.of("alice"));

		assertFalse(outcome.completed());
		JsonNode json = parse(outcome);
		assertEquals("course_archived", json.get("reason").asText());
		assertEquals("[]", json.get("confirmed").toString());
		assertEquals("[\"alice\"]", json.get("excluded").toString());
	}

	@Test
	void ineligibleOriginalConfirmationIsRecordedButNotReassigned() throws Exception {
		Snapshot snapshot = snapshot(List.of(ALICE, BOB), List.of(ALICE), excluded(BOB));

		Outcome outcome = StudentProvisioningResult.evaluate(snapshot, true, "ok", List.of("alice", "bob"));

		assertTrue(outcome.completed());
		JsonNode json = parse(outcome);
		assertEquals("[\"alice\"]", json.get("confirmed").toString());
		assertEquals("[\"bob\"]", json.get("ineligible_confirmed").toString());
		assertEquals("[\"bob\"]", json.get("excluded").toString());
		assertEquals("[]", json.get("unconfirmed").toString());
	}

	@Test
	void unknownDuplicateBlankAndNonStringConfirmationsFailWithGenericReasonWithoutLeakingUntrustedLogin()
			throws Exception {
		Snapshot snapshot = snapshot(List.of(ALICE, BOB), List.of(ALICE, BOB), Map.of());
		List<String> duplicate = new ArrayList<>(List.of("alice", "alice"));
		@SuppressWarnings({ "unchecked", "rawtypes" })
		List<String> nonString = (List) List.of(123);

		for (List<String> bad : List.of(List.of("mallory"), duplicate, java.util.Arrays.asList("alice", null),
				List.of("alice", " "), nonString, List.of("ALICE"))) {
			Outcome outcome = StudentProvisioningResult.evaluate(snapshot, true, "ok", bad);

			assertFalse(outcome.completed(), "must fail closed for " + bad);
			JsonNode json = parse(outcome);
			assertEquals("invalid_confirmations", json.get("reason").asText());
			assertTrue(json.get("validation_error").asBoolean());
			assertEquals("[]", json.get("confirmed").toString());
			assertEquals("[\"alice\",\"bob\"]", json.get("unconfirmed").toString());
			assertFalse(json.toString().contains("mallory"));
			assertFalse(json.toString().contains("123"));
		}
	}

	@Test
	void summaryIsBounded() throws Exception {
		Snapshot snapshot = snapshot(List.of(ALICE), List.of(ALICE), Map.of());

		Outcome outcome = StudentProvisioningResult.evaluate(snapshot, true, "x".repeat(5000), List.of("alice"));

		JsonNode json = parse(outcome);
		assertTrue(json.get("summary").asText().length() <= 1000);
	}
}
