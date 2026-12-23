package cz.fit.tsm.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import cz.fit.tsm.service.StudentProvisioningPayload.Target;
import cz.fit.tsm.service.StudentProvisioningView.Snapshot;

/**
 * Pure evaluation and versioned JSON encoding of execution feedback for
 * {@code PROVISION_STUDENTS}. It never issues credentials and never contains
 * credential links or personal data beyond the fixed target logins.
 */
public final class StudentProvisioningResult {

	public static final String KIND = "student_provisioning";
	public static final int VERSION = 1;
	public static final int SUMMARY_LIMIT = 1000;

	private static final ObjectMapper JSON = new ObjectMapper();

	public record Outcome(boolean completed, String executionResult) {
	}

	private StudentProvisioningResult() {
	}

	public static Outcome evaluate(Snapshot snapshot, boolean success, String summary, List<String> confirmations) {
		String boundedSummary = bound(summary);
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("kind", KIND);
		result.put("version", VERSION);
		result.put("summary", boundedSummary);
		result.put("client_success", success);

		if (snapshot == null) {
			return blocked(result, "invalid_target_configuration", List.of(), Map.of(), true);
		}
		if (snapshot.blockedReason() != null) {
			List<String> requestedLogins = snapshot.requested().stream().map(Target::login).toList();
			return blocked(result, snapshot.blockedReason(), requestedLogins, snapshot.excludedReasons(),
					"invalid_target_configuration".equals(snapshot.blockedReason()));
		}

		Set<String> requestedLogins = new LinkedHashSet<>();
		for (Target target : snapshot.requested()) {
			requestedLogins.add(target.login());
		}
		Set<String> eligibleLogins = new LinkedHashSet<>();
		for (Target target : snapshot.eligible()) {
			eligibleLogins.add(target.login());
		}

		boolean validationError = false;
		Set<String> confirmedSet = new LinkedHashSet<>();
		List<String> ineligibleConfirmed = new ArrayList<>();
		if (confirmations != null) {
			for (Object raw : (List<?>) confirmations) {
				if (!(raw instanceof String confirmation) || confirmation.isBlank()
						|| !requestedLogins.contains(confirmation) || !confirmedSet.add(confirmation)) {
					validationError = true;
					break;
				}
				if (!eligibleLogins.contains(confirmation)) {
					ineligibleConfirmed.add(confirmation);
				}
			}
		}

		List<String> confirmed = new ArrayList<>();
		List<String> unconfirmed = new ArrayList<>();
		if (validationError) {
			confirmedSet.clear();
			ineligibleConfirmed.clear();
			for (Target target : snapshot.eligible()) {
				unconfirmed.add(target.login());
			}
		}
		else {
			for (Target target : snapshot.eligible()) {
				if (confirmedSet.contains(target.login())) {
					confirmed.add(target.login());
				}
				else {
					unconfirmed.add(target.login());
				}
			}
		}
		List<String> excluded = new ArrayList<>();
		for (Target target : snapshot.requested()) {
			if (snapshot.excludedReasons().containsKey(target.login())) {
				excluded.add(target.login());
			}
		}

		boolean completed = !validationError && success && unconfirmed.isEmpty();
		String reason = null;
		if (!completed) {
			if (validationError) {
				reason = "invalid_confirmations";
			}
			else if (!success) {
				reason = "reported_failure";
			}
			else {
				reason = "incomplete_confirmations";
			}
		}

		putLists(result, snapshot, completed, reason, validationError, confirmed, unconfirmed, excluded,
				ineligibleConfirmed);
		return new Outcome(completed, encode(result));
	}

	private static Outcome blocked(Map<String, Object> result, String reason, List<String> requestedLogins,
			Map<String, String> excludedReasons, boolean validationError) {
		result.put("completed", false);
		result.put("reason", reason);
		result.put("validation_error", validationError);
		result.put("no_work", false);
		result.put("requested_count", requestedLogins.size());
		result.put("eligible_count", 0);
		result.put("confirmed_count", 0);
		result.put("unconfirmed_count", 0);
		result.put("excluded_count", requestedLogins.size());
		result.put("confirmed", List.of());
		result.put("unconfirmed", List.of());
		result.put("excluded", List.copyOf(requestedLogins));
		result.put("excluded_reasons", new LinkedHashMap<>(excludedReasons));
		result.put("ineligible_confirmed", List.of());
		return new Outcome(false, encode(result));
	}

	private static void putLists(Map<String, Object> result, Snapshot snapshot, boolean completed, String reason,
			boolean validationError, List<String> confirmed, List<String> unconfirmed, List<String> excluded,
			List<String> ineligibleConfirmed) {
		result.put("completed", completed);
		if (reason != null) {
			result.put("reason", reason);
		}
		result.put("validation_error", validationError);
		result.put("no_work", snapshot.noWork());
		result.put("requested_count", snapshot.requested().size());
		result.put("eligible_count", snapshot.eligible().size());
		result.put("confirmed_count", confirmed.size());
		result.put("unconfirmed_count", unconfirmed.size());
		result.put("excluded_count", excluded.size());
		result.put("ineligible_confirmed_count", ineligibleConfirmed.size());
		result.put("confirmed", List.copyOf(confirmed));
		result.put("unconfirmed", List.copyOf(unconfirmed));
		result.put("excluded", List.copyOf(excluded));
		result.put("excluded_reasons", new LinkedHashMap<>(snapshot.excludedReasons()));
		result.put("ineligible_confirmed", List.copyOf(ineligibleConfirmed));
	}

	private static String bound(String summary) {
		if (summary == null) {
			return "";
		}
		String trimmed = summary.strip();
		return trimmed.length() > SUMMARY_LIMIT ? trimmed.substring(0, SUMMARY_LIMIT) : trimmed;
	}

	private static String encode(Map<String, Object> result) {
		try {
			return JSON.writeValueAsString(result);
		}
		catch (JacksonException ex) {
			throw new IllegalStateException("Unable to encode student provisioning execution result", ex);
		}
	}

	public static boolean isProvisioningResult(String executionResult) {
		if (executionResult == null || executionResult.isBlank()) {
			return false;
		}
		try {
			var node = JSON.readTree(executionResult);
			return node.isObject() && KIND.equals(node.path("kind").asText());
		}
		catch (JacksonException ex) {
			return false;
		}
	}
}
