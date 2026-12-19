package cz.fit.tsm.model;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Pins the F6 {@code EmailSendLog} entity shape: the per-recipient send record the
 * {@code email_send_log} table stores and the teacher's send-status window reads back.
 */
class EmailSendLogTest {

	@Test
	void constructorExposesFieldsAndStampsSentAt() {
		UUID opId = UUID.randomUUID();

		EmailSendLog log = new EmailSendLog(opId, "login01", "a@x.com", "SENT", null);

		assertEquals(opId, log.getOperationId());
		assertEquals("login01", log.getLogin());
		assertEquals("a@x.com", log.getEmail());
		assertEquals("SENT", log.getStatus());
		assertNull(log.getError());
		assertNotNull(log.getSentAt(), "sentAt must be stamped at construction");
	}

	@Test
	void failedRowCarriesReasonAndMayHaveNoEmail() {
		EmailSendLog log = new EmailSendLog(UUID.randomUUID(), "login02", null, "FAILED", "noEmail");

		assertNull(log.getEmail());
		assertEquals("FAILED", log.getStatus());
		assertEquals("noEmail", log.getError());
	}
}
