package cz.fit.tsm.service;

import org.springframework.stereotype.Service;

/**
 * Light-syntactic validation of submitted firewall rules (F10). This is
 * <em>not</em> a grammar parser: it checks each non-comment line "looks like"
 * the right kind of text and contains no shell-injection characters. Empty
 * input is valid (a team may clear its rules). Error keys are i18n message
 * keys for the UI.
 *
 * <p>Injection rejection is defense-in-depth only; the client never
 * interpolates rule text into a shell command (it writes via stdin), so file
 * safety does not depend on this validator.
 */
@Service
public class FirewallRuleValidator {

	private static final int MAX_LINE_LENGTH = 512;
	private static final int MAX_TOTAL_BYTES = 64 * 1024;

	/** Shell-dangerous / control sequences rejected on any non-comment line. */
	private static final String[] INJECTION_TOKENS = {
			"`", "$(", ";", "|", "&", "<", ">", "\u0000", "\r" };

	public record ValidationResult(boolean valid, String errorKey, Integer lineNumber) {

		static ValidationResult ok() {
			return new ValidationResult(true, null, null);
		}

		static ValidationResult fail(String errorKey, Integer lineNumber) {
			return new ValidationResult(false, errorKey, lineNumber);
		}
	}

	public ValidationResult validateIptables(String text) {
		return validate(text, this::isIptablesLineShaped, "teacher.firewall.invalid.iptablesLine");
	}

	public ValidationResult validateHostsAllow(String text) {
		return validate(text, this::isHostsAllowLineShaped, "teacher.firewall.invalid.hostsAllowLine");
	}

	private ValidationResult validate(String text, LineShape shape, String lineErrorKey) {
		if (text == null || text.isEmpty()) {
			return ValidationResult.ok();
		}
		if (text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_TOTAL_BYTES) {
			return ValidationResult.fail("teacher.firewall.invalid.tooLarge", null);
		}
		String[] lines = text.split("\n", -1);
		for (int i = 0; i < lines.length; i++) {
			int lineNumber = i + 1;
			String raw = lines[i];
			for (String token : INJECTION_TOKENS) {
				if (raw.contains(token)) {
					return ValidationResult.fail("teacher.firewall.invalid.injection", lineNumber);
				}
			}
			if (raw.length() > MAX_LINE_LENGTH) {
				return ValidationResult.fail("teacher.firewall.invalid.lineTooLong", lineNumber);
			}
			String trimmed = raw.strip();
			if (trimmed.isEmpty() || trimmed.startsWith("#")) {
				continue;
			}
			if (!shape.matches(trimmed)) {
				return ValidationResult.fail(lineErrorKey, lineNumber);
			}
		}
		return ValidationResult.ok();
	}

	@FunctionalInterface
	private interface LineShape {
		boolean matches(String trimmedLine);
	}

	private boolean isIptablesLineShaped(String line) {
		// iptables-save file form: table header, chain declaration, or COMMIT.
		if (line.startsWith("*") || line.startsWith(":") || line.equals("COMMIT")) {
			return true;
		}
		// Command / rule form: an iptables action flag, optionally prefixed with "iptables".
		String body = line;
		if (body.startsWith("iptables ")) {
			body = body.substring("iptables ".length()).strip();
		}
		for (String flag : new String[] { "-A", "-I", "-D", "-P", "-N", "-F" }) {
			if (body.equals(flag) || body.startsWith(flag + " ")) {
				return true;
			}
		}
		return false;
	}

	private boolean isHostsAllowLineShaped(String line) {
		int colon = line.indexOf(':');
		if (colon < 0) {
			return false;
		}
		String daemons = line.substring(0, colon).strip();
		String clients = line.substring(colon + 1).strip();
		return !daemons.isEmpty() && !clients.isEmpty();
	}
}
