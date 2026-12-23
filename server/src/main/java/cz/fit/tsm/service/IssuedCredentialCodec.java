package cz.fit.tsm.service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import cz.fit.tsm.dto.IssuedCredential;

/**
 * Encodes the set-password credentials issued by a clean completed import into
 * the operation's {@code execution_result} column in the compatible line format.
 * Failed legacy imports with credentials use
 * {@link StudentImportExecutionResultCodec}, which also reads this line format.
 * Each credential is a {@code login} + set-password URL;
 * fields are Base64-encoded so a comma or newline in a value never corrupts the
 * line-based format. The encoded blob contains links, never passwords.
 */
public final class IssuedCredentialCodec {

	private IssuedCredentialCodec() {
	}

	public static String encode(List<IssuedCredential> credentials) {
		StringBuilder sb = new StringBuilder();
		for (IssuedCredential credential : credentials) {
			if (sb.length() > 0) {
				sb.append('\n');
			}
			sb.append(b64(credential.login()))
					.append(' ')
					.append(b64(credential.setPasswordUrl()));
		}
		return sb.toString();
	}

	public static List<IssuedCredential> decode(String encoded) {
		List<IssuedCredential> result = new ArrayList<>();
		if (encoded == null || encoded.isBlank()) {
			return result;
		}
		for (String line : encoded.split("\n")) {
			if (line.isBlank()) {
				continue;
			}
			String[] parts = line.split(" ", 2);
			if (parts.length != 2) {
				continue;
			}
			result.add(new IssuedCredential(unb64(parts[0]), unb64(parts[1])));
		}
		return result;
	}

	private static String b64(String value) {
		return Base64.getEncoder().encodeToString(
				(value == null ? "" : value).getBytes(StandardCharsets.UTF_8));
	}

	private static String unb64(String value) {
		return new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
	}
}
