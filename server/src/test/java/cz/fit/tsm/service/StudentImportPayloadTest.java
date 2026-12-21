package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import cz.fit.tsm.dto.ServerOperationResponse;
import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;
import cz.fit.tsm.service.csv.ParsedStudentCsv;
import cz.fit.tsm.service.csv.ParsedStudentRow;
import cz.fit.tsm.service.csv.RowError;

class StudentImportPayloadTest {

	@Test
	void encodeThenDecode_roundTripsRows() {
		// admission_number and since_when must survive the jsonb round-trip, or an
		// approved continuing-student import would lose its identity/year data.
		ParsedStudentCsv csv = new ParsedStudentCsv(
				List.of(
						new ParsedStudentRow(1, "Ann", "Lee", "A100", "ann@x.com", "ann", "2024"),
						new ParsedStudentRow(2, "Bo", "Ng", "A101", "bo@x.com", "bo", "2023")),
				List.of(new RowError(3, "f1.import.row.invalidEmail")));

		Map<String, Object> payload = StudentImportPayload.encode(csv);

		assertEquals(csv.validRows(), StudentImportPayload.decodeRows(payload));
		assertEquals(csv.errors(), StudentImportPayload.decodeErrors(payload));
	}

	@Test
	void decodeRows_emptyPayload_returnsEmpty() {
		assertTrue(StudentImportPayload.decodeRows(Map.of()).isEmpty());
		assertTrue(StudentImportPayload.decodeErrors(Map.of()).isEmpty());
	}

	@Test
	void decode_toleratesLongNumbersFromJson() {
		// jsonb round-trips row numbers as Long/Integer; decode must coerce.
		Map<String, Object> payload = Map.of(
				"rows", List.of(List.of(1L, "Ann", "Lee", "A100", "ann@x.com", "ann", "2024")),
				"errors", List.of(List.of(2L, "f1.import.row.invalidEmail")));

		assertEquals(
				List.of(new ParsedStudentRow(1, "Ann", "Lee", "A100", "ann@x.com", "ann", "2024")),
				StudentImportPayload.decodeRows(payload));
		assertEquals(
				List.of(new RowError(2, "f1.import.row.invalidEmail")),
				StudentImportPayload.decodeErrors(payload));
	}

	@Test
	void provisioningBlock_containsLoginAndNameOnly_forImportStudents() {
		ParsedStudentCsv csv = new ParsedStudentCsv(
				List.of(
						new ParsedStudentRow(1, "Ann", "Lee", "A100", "ann@x.com", "ann", "2024"),
						new ParsedStudentRow(2, "Bo", "Ng", "A101", "bo@x.com", "bo", "2023")),
				List.of());

		Map<String, Object> payload = StudentImportPayload.encode(csv);

		ServerOperation op = new ServerOperation(
				ServerOperationType.IMPORT_STUDENTS,
				payload,
				ServerOperationStatus.PENDING,
				UUID.randomUUID());

		ServerOperationResponse response = ServerOperationResponse.from(
				op, "Requester Name", "Approver Name", "Software Engineering", "2024/2025", null, null, null, null, null,
				null);

		Object provisioning = response.payload().get("provisioning");
		assertNotNull(provisioning, "provisioning key must be present for IMPORT_STUDENTS");
		@SuppressWarnings("unchecked")
		Map<String, Object> prov = (Map<String, Object>) provisioning;

		assertEquals("Software Engineering", prov.get("name"));
		assertEquals("2024/2025", prov.get("academic_year"));

		@SuppressWarnings("unchecked")
		List<Map<String, Object>> students = (List<Map<String, Object>>) prov.get("students");
		assertNotNull(students);
		assertEquals(2, students.size());

		Map<String, Object> s1 = students.get(0);
		assertEquals("ann", s1.get("login"));
		assertEquals("Ann", s1.get("first_name"));
		assertEquals("Lee", s1.get("last_name"));
		assertFalse(s1.containsKey("admission_number"), "admission_number must NOT be in provisioning");
		assertFalse(s1.containsKey("email"), "email must NOT be in provisioning");

		Map<String, Object> s2 = students.get(1);
		assertEquals("bo", s2.get("login"));
		assertEquals("Bo", s2.get("first_name"));
		assertEquals("Ng", s2.get("last_name"));
		assertFalse(s2.containsKey("admission_number"));
		assertFalse(s2.containsKey("email"));
	}

 @Test
 void from_deleteStudents_serializesLoginsProvisioningBlock() {
  // An approved DELETE_STUDENTS op must serialize {"provisioning": {"logins": [...]}}
  // with no PII keys (admission_number, email, first_name, last_name).
  Map<String, Object> payload = Map.of("logins", List.of("user1", "user2"));
  ServerOperation deleteOp = new ServerOperation(
   ServerOperationType.DELETE_STUDENTS,
   payload,
   ServerOperationStatus.APPROVED,
   UUID.randomUUID());

  ServerOperationResponse response = ServerOperationResponse.from(
   deleteOp, "Requester", "Approver", "Course", "2024/2025", null,
   Map.of("logins", List.of("l1", "l2")), null, null, null, null);

  Object provisioning = response.payload().get("provisioning");
  assertNotNull(provisioning, "provisioning key must be present for DELETE_STUDENTS");
  @SuppressWarnings("unchecked")
  Map<String, Object> prov = (Map<String, Object>) provisioning;

  assertEquals(List.of("l1", "l2"), prov.get("logins"));

  // PII-free: only "logins" key, no admission_number/email/first_name/last_name
  assertFalse(prov.containsKey("admission_number"), "admission_number must NOT be in provisioning");
  assertFalse(prov.containsKey("email"), "email must NOT be in provisioning");
  assertFalse(prov.containsKey("first_name"), "first_name must NOT be in provisioning");
  assertFalse(prov.containsKey("last_name"), "last_name must NOT be in provisioning");
  assertEquals(1, prov.size(), "provisioning block must only contain logins");
 }
}
