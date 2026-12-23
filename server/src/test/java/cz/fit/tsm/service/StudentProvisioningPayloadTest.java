package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import cz.fit.tsm.service.StudentProvisioningPayload.Target;

class StudentProvisioningPayloadTest {

	private static final UUID STUDENT_A = UUID.fromString("11111111-1111-1111-1111-111111111111");
	private static final UUID STUDENT_B = UUID.fromString("22222222-2222-2222-2222-222222222222");
	private static final UUID REGISTRATION = UUID.fromString("33333333-3333-3333-3333-333333333333");

	@Test
	void roundTripsVersionedTargetsAndSourceRegistration() {
		Map<String, Object> encoded = StudentProvisioningPayload.encode(REGISTRATION,
				List.of(new Target(STUDENT_A, "student_a"), new Target(STUDENT_B, "student_b")));

		assertEquals(1, encoded.get("version"));
		assertEquals(REGISTRATION.toString(), encoded.get("source_registration_id"));
		assertFalse(encoded.toString().contains("password"));
		assertFalse(encoded.toString().contains("email"));
		assertFalse(encoded.toString().contains("admission"));

		assertEquals(List.of(new Target(STUDENT_A, "student_a"), new Target(STUDENT_B, "student_b")),
				StudentProvisioningPayload.decode(encoded));
		assertEquals(REGISTRATION, StudentProvisioningPayload.sourceRegistrationId(encoded));
	}

	@Test
	void recoveryPayloadOmitsSourceRegistration() {
		Map<String, Object> encoded = StudentProvisioningPayload.encode(null,
				List.of(new Target(STUDENT_A, "student_a")));
		assertFalse(encoded.containsKey("source_registration_id"));
		assertNull(StudentProvisioningPayload.sourceRegistrationId(encoded));
		assertEquals(List.of(new Target(STUDENT_A, "student_a")), StudentProvisioningPayload.decode(encoded));
	}

	@Test
	void encodeRejectsInvalidTargetLists() {
		assertThrows(IllegalArgumentException.class,
				() -> StudentProvisioningPayload.encode(null, List.of()));
		assertThrows(IllegalArgumentException.class,
				() -> StudentProvisioningPayload.encode(null, null));
		assertThrows(IllegalArgumentException.class,
				() -> StudentProvisioningPayload.encode(null, List.of(new Target(null, "student_a"))));
		assertThrows(IllegalArgumentException.class,
				() -> StudentProvisioningPayload.encode(null, List.of(new Target(STUDENT_A, "Bad Login"))));
		assertThrows(IllegalArgumentException.class,
				() -> StudentProvisioningPayload.encode(null, List.of(new Target(STUDENT_A, "student_a"),
						new Target(STUDENT_A, "student_b"))));
		assertThrows(IllegalArgumentException.class,
				() -> StudentProvisioningPayload.encode(null, List.of(new Target(STUDENT_A, "student_a"),
						new Target(STUDENT_B, "student_a"))));
	}

	@Test
	void decodeRejectsMalformedVersionShapeAndEntries() {
		assertThrows(IllegalArgumentException.class, () -> StudentProvisioningPayload.decode(null));
		assertThrows(IllegalArgumentException.class, () -> StudentProvisioningPayload.decode(Map.of()));

		Map<String, Object> wrongVersion = validPayload();
		wrongVersion.put("version", 2);
		assertThrows(IllegalArgumentException.class, () -> StudentProvisioningPayload.decode(wrongVersion));

		Map<String, Object> stringVersion = validPayload();
		stringVersion.put("version", "1");
		assertThrows(IllegalArgumentException.class, () -> StudentProvisioningPayload.decode(stringVersion));

		Map<String, Object> emptyTargets = validPayload();
		emptyTargets.put("targets", List.of());
		assertThrows(IllegalArgumentException.class, () -> StudentProvisioningPayload.decode(emptyTargets));

		Map<String, Object> notListTargets = validPayload();
		notListTargets.put("targets", "student_a");
		assertThrows(IllegalArgumentException.class, () -> StudentProvisioningPayload.decode(notListTargets));

		Map<String, Object> badSource = validPayload();
		badSource.put("source_registration_id", "not-a-uuid");
		assertThrows(IllegalArgumentException.class, () -> StudentProvisioningPayload.decode(badSource));

		Map<String, Object> nullSource = validPayload();
		nullSource.put("source_registration_id", null);
		assertThrows(IllegalArgumentException.class, () -> StudentProvisioningPayload.decode(nullSource));
	}

	@Test
	void decodeRejectsMalformedTargetEntries() {
		assertBadTarget(Map.of("student_id", STUDENT_A.toString()));
		assertBadTarget(Map.of("student_id", STUDENT_A.toString(), "login", "student_a", "email", "a@x.com"));
		assertBadTarget(Map.of("student_id", "not-a-uuid", "login", "student_a"));
		assertBadTarget(Map.of("student_id", STUDENT_A.toString(), "login", "Bad Login"));
		assertBadTarget(Map.of("student_id", STUDENT_A, "login", "student_a"));
		assertBadTarget(Map.of("student_id", STUDENT_A.toString(), "login", 42));

		Map<String, Object> duplicateStudent = validPayload();
		duplicateStudent.put("targets", List.of(entry(STUDENT_A, "student_a"), entry(STUDENT_A, "student_b")));
		assertThrows(IllegalArgumentException.class, () -> StudentProvisioningPayload.decode(duplicateStudent));

		Map<String, Object> duplicateLogin = validPayload();
		duplicateLogin.put("targets", List.of(entry(STUDENT_A, "student_a"), entry(STUDENT_B, "student_a")));
		assertThrows(IllegalArgumentException.class, () -> StudentProvisioningPayload.decode(duplicateLogin));
	}

	private static void assertBadTarget(Object targetEntry) {
		Map<String, Object> payload = validPayload();
		List<Object> targets = new ArrayList<>();
		targets.add(targetEntry);
		payload.put("targets", targets);
		assertThrows(IllegalArgumentException.class, () -> StudentProvisioningPayload.decode(payload));
	}

	private static Map<String, Object> validPayload() {
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("version", 1);
		payload.put("targets", new ArrayList<>(List.of(entry(STUDENT_A, "student_a"))));
		return payload;
	}

	private static Map<String, Object> entry(UUID studentId, String login) {
		Map<String, Object> entry = new LinkedHashMap<>();
		entry.put("student_id", studentId.toString());
		entry.put("login", login);
		return entry;
	}

	@Test
	void decodeOutputIsImmutableAndIndependent() {
		Map<String, Object> payload = validPayload();
		List<Target> decoded = StudentProvisioningPayload.decode(payload);
		assertEquals(1, decoded.size());
		assertTrue(decoded.getFirst() instanceof Target);
	}
}
