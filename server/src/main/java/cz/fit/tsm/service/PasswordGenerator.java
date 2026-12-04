package cz.fit.tsm.service;

import java.security.SecureRandom;

import org.springframework.stereotype.Component;

/**
 * Generates random initial passwords for students created during CSV import.
 * The plaintext is returned once (for the teacher's one-time credentials file)
 * and never persisted; only its BCrypt hash is stored.
 */
@Component
public class PasswordGenerator {

    /**
     * Unambiguous alphanumeric alphabet: digits and letters with the visually
     * confusable characters removed (0/O, 1/l/I) so generated passwords are
     * easy to transcribe from the credentials file.
     */
    public static final String ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz";

    private static final int LENGTH = 16;

    private final SecureRandom random = new SecureRandom();

    public String generate() {
        StringBuilder sb = new StringBuilder(LENGTH);
        for (int i = 0; i < LENGTH; i++) {
            sb.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return sb.toString();
    }
}
