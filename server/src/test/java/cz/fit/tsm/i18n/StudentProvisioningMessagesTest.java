package cz.fit.tsm.i18n;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Guards the PROV-01 teacher-facing copy: Linux provisioning is separate from
 * web registration, the recovery action uses the agreed label, and operation
 * history labels distinguish CSV import from Linux account provisioning.
 */
class StudentProvisioningMessagesTest {

	private static Properties messages;

	@BeforeAll
	static void loadBundle() throws IOException {
		messages = new Properties();
		try (InputStream in = StudentProvisioningMessagesTest.class.getClassLoader()
				.getResourceAsStream("i18n/messages.properties")) {
			assertNotNull(in, "i18n/messages.properties must be on the classpath");
			messages.load(new InputStreamReader(in, StandardCharsets.UTF_8));
		}
	}

	@Test
	void provisioningRecoveryButtonUsesExactLabel() {
		assertEquals("Request Linux provisioning", messages.getProperty("f1.provision.request"));
	}

	@Test
	void registrationConfirmationDistinguishesQueuedFromNoEligibleRows() {
		String queued = messages.getProperty("f1.import.enrolledProvisioningQueued");
		String none = messages.getProperty("f1.import.enrolledWithoutProvisioning");

		assertNotNull(queued);
		assertNotNull(none);
		assertNotEquals(queued, none);
		assertTrue(queued.contains("Web registration completed independently of Linux approval and execution."),
				queued);
		assertTrue(queued.contains("Linux provisioning requested; awaiting administrator approval."), queued);
		assertTrue(none.contains("Web registration completed independently of Linux approval and execution."), none);
		assertTrue(none.contains("No eligible rows were queued for Linux provisioning."), none);
	}

	@Test
	void recoveryMessagesAndOperationLabelsAreDistinctAndNonblank() {
		String importLabel = messages.getProperty("operation.type.IMPORT_STUDENTS");
		String provisionLabel = messages.getProperty("operation.type.PROVISION_STUDENTS");
		assertNotNull(importLabel);
		assertNotNull(provisionLabel);
		assertNotEquals(importLabel, provisionLabel);
		for (String key : new String[] {
				"f1.provision.requested",
				"f1.provision.noCourse",
				"f1.provision.failed" }) {
			String value = messages.getProperty(key);
			assertNotNull(value, "Missing i18n key: " + key);
			assertFalse(value.isBlank(), "Blank i18n value for: " + key);
		}
	}
}
