package cz.fit.tsm.i18n;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import cz.fit.tsm.model.ServerOperationType;

/**
 * Guards against operation-type label drift: the UI renders each server
 * operation's type via the i18n key {@code operation.type.<NAME>}. If an enum
 * constant has no key, the raw key leaks into the UI. This test fails the moment
 * a new {@link ServerOperationType} is added without a matching label.
 */
class OperationTypeLabelsTest {

	private static Properties messages;

	@BeforeAll
	static void loadBundle() throws IOException {
		messages = new Properties();
		try (InputStream in = OperationTypeLabelsTest.class.getClassLoader()
				.getResourceAsStream("i18n/messages.properties")) {
			assertTrue(in != null, "i18n/messages.properties must be on the classpath");
			messages.load(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
		}
	}

	@Test
	void everyOperationTypeHasANonBlankLabel() {
		for (ServerOperationType type : ServerOperationType.values()) {
			String key = "operation.type." + type.name();
			String label = messages.getProperty(key);
			assertTrue(label != null, "Missing i18n key: " + key);
			assertFalse(label.isBlank(), "Blank i18n label for: " + key);
		}
	}
}
