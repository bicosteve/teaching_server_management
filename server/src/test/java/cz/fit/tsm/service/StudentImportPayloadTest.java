package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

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
}
