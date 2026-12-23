package cz.fit.tsm.service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import cz.fit.tsm.validation.StudentLogin;

/**
 * Versioned codec for the fixed identity targets of a {@code PROVISION_STUDENTS}
 * operation. The payload carries only student IDs and their expected logins —
 * never names, email, admission numbers, passwords or credential links.
 *
 * <p>Decoding is strict and fail-closed: a malformed, empty, duplicated or
 * wrong-version payload is rejected rather than being treated as no work.
 */
public final class StudentProvisioningPayload {

	public static final int VERSION = 1;

	private static final String VERSION_KEY = "version";
	private static final String SOURCE_REGISTRATION_KEY = "source_registration_id";
	private static final String TARGETS_KEY = "targets";
	private static final String STUDENT_ID_KEY = "student_id";
	private static final String LOGIN_KEY = "login";

	public record Target(UUID studentId, String login) {
	}

	private StudentProvisioningPayload() {
	}

	public static Map<String, Object> encode(UUID sourceRegistrationId, List<Target> targets) {
		validateTargets(targets);
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put(VERSION_KEY, VERSION);
		if (sourceRegistrationId != null) {
			payload.put(SOURCE_REGISTRATION_KEY, sourceRegistrationId.toString());
		}
		List<Map<String, Object>> encoded = new ArrayList<>();
		for (Target target : targets) {
			Map<String, Object> entry = new LinkedHashMap<>();
			entry.put(STUDENT_ID_KEY, target.studentId().toString());
			entry.put(LOGIN_KEY, target.login());
			encoded.add(entry);
		}
		payload.put(TARGETS_KEY, encoded);
		return payload;
	}

	public static List<Target> decode(Map<String, Object> payload) {
		if (payload == null) {
			throw new IllegalArgumentException("Student provisioning payload is missing");
		}
		Object version = payload.get(VERSION_KEY);
		if (!(version instanceof Number number) || !isVersionOne(number)) {
			throw new IllegalArgumentException("Unsupported student provisioning payload version");
		}
		if (payload.containsKey(SOURCE_REGISTRATION_KEY)) {
			parseUuid(payload.get(SOURCE_REGISTRATION_KEY), SOURCE_REGISTRATION_KEY);
		}
		Object rawTargets = payload.get(TARGETS_KEY);
		if (!(rawTargets instanceof List<?> entries) || entries.isEmpty()) {
			throw new IllegalArgumentException("Student provisioning targets must be a nonempty list");
		}
		List<Target> targets = new ArrayList<>();
		Set<UUID> studentIds = new HashSet<>();
		Set<String> logins = new HashSet<>();
		for (Object rawEntry : entries) {
			if (!(rawEntry instanceof Map<?, ?> entry)) {
				throw new IllegalArgumentException("Student provisioning target must be an object");
			}
			if (entry.size() != 2 || !entry.containsKey(STUDENT_ID_KEY) || !entry.containsKey(LOGIN_KEY)) {
				throw new IllegalArgumentException("Student provisioning target has an unexpected shape");
			}
			UUID studentId = parseUuid(entry.get(STUDENT_ID_KEY), STUDENT_ID_KEY);
			Object rawLogin = entry.get(LOGIN_KEY);
			if (!(rawLogin instanceof String login) || !StudentLogin.matches(login)) {
				throw new IllegalArgumentException("Student provisioning target login is invalid");
			}
			if (!studentIds.add(studentId)) {
				throw new IllegalArgumentException("Duplicate student target");
			}
			if (!logins.add(login)) {
				throw new IllegalArgumentException("Duplicate login target");
			}
			targets.add(new Target(studentId, login));
		}
		return List.copyOf(targets);
	}

	public static UUID sourceRegistrationId(Map<String, Object> payload) {
		if (payload == null) {
			throw new IllegalArgumentException("Student provisioning payload is missing");
		}
		if (!payload.containsKey(SOURCE_REGISTRATION_KEY)) {
			return null;
		}
		return parseUuid(payload.get(SOURCE_REGISTRATION_KEY), SOURCE_REGISTRATION_KEY);
	}

	public static boolean isValidShape(Map<String, Object> payload) {
		try {
			decode(payload);
			return true;
		}
		catch (IllegalArgumentException ex) {
			return false;
		}
	}

	private static void validateTargets(List<Target> targets) {
		if (targets == null || targets.isEmpty()) {
			throw new IllegalArgumentException("Student provisioning requires at least one target");
		}
		Set<UUID> studentIds = new HashSet<>();
		Set<String> logins = new HashSet<>();
		for (Target target : targets) {
			if (target == null || target.studentId() == null) {
				throw new IllegalArgumentException("Student provisioning target is incomplete");
			}
			if (!StudentLogin.matches(target.login())) {
				throw new IllegalArgumentException("Student provisioning target login is invalid");
			}
			if (!studentIds.add(target.studentId())) {
				throw new IllegalArgumentException("Duplicate student target");
			}
			if (!logins.add(target.login())) {
				throw new IllegalArgumentException("Duplicate login target");
			}
		}
	}

	private static boolean isVersionOne(Number number) {
		double value = number.doubleValue();
		return value == 1.0d && number.longValue() == 1L;
	}

	private static UUID parseUuid(Object raw, String field) {
		if (!(raw instanceof String text)) {
			throw new IllegalArgumentException("Student provisioning " + field + " must be a UUID string");
		}
		try {
			return UUID.fromString(text);
		}
		catch (IllegalArgumentException ex) {
			throw new IllegalArgumentException("Student provisioning " + field + " is not a UUID");
		}
	}
}
