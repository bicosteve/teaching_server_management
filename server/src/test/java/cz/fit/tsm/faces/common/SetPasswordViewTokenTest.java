package cz.fit.tsm.faces.common;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

/**
 * Structural regression guard for review finding B1: the public set-password
 * page submits with a full (non-AJAX) POST, which creates a fresh request-scoped
 * bean and does NOT resend the {@code token} query parameter bound on the GET via
 * {@code <f:viewParam>}. Without a hidden field carrying the token through the
 * POST, {@code SetPasswordBean.token} is null on submit and every attempt is
 * rejected — the feature is non-functional in a browser.
 *
 * <p>This asserts the token is carried across the postback. A full JSF GET→POST
 * lifecycle test needs a servlet container; this cheap check pins the one line
 * that makes the happy path reachable.
 */
class SetPasswordViewTokenTest {

	@Test
	void form_carriesTokenAcrossPost() throws IOException {
		String xhtml = readResource("/META-INF/resources/set-password.xhtml");

		// The token must be bound on GET via a viewParam …
		assertTrue(xhtml.contains("<f:viewParam name=\"token\" value=\"#{setPasswordBean.token}\"/>"),
				"GET must bind the token via <f:viewParam>");

		// … AND survive the non-AJAX POST, either through a hidden input or an
		// includeViewParams navigation. A hidden input is the implementation here.
		boolean hasHiddenToken = xhtml.contains("h:inputHidden")
				&& xhtml.contains("value=\"#{setPasswordBean.token}\"")
				&& xhtml.replaceFirst("<f:viewParam[^>]*>", "")
						.contains("value=\"#{setPasswordBean.token}\"");
		boolean includesViewParams = xhtml.contains("includeViewParams=\"true\"");
		assertTrue(hasHiddenToken || includesViewParams,
				"set-password form must carry the token across the non-AJAX POST "
						+ "(hidden input or includeViewParams); otherwise the token is null "
						+ "on submit and every set-password attempt fails (review B1)");
	}

	private static String readResource(String path) throws IOException {
		try (InputStream in = SetPasswordViewTokenTest.class.getResourceAsStream(path)) {
			if (in == null) {
				throw new IOException("Resource not found on classpath: " + path);
			}
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
	}
}
