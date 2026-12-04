package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

class PasswordGeneratorTest {

    private final PasswordGenerator generator = new PasswordGenerator();

    @Test
    void generatesRequestedLengthFromAllowedAlphabet() {
        String password = generator.generate();

        assertEquals(16, password.length());
        for (char c : password.toCharArray()) {
            assertTrue(PasswordGenerator.ALPHABET.indexOf(c) >= 0,
                    "character '" + c + "' is not in the allowed alphabet");
        }
    }

    @Test
    void successiveCallsDiffer() {
        Set<String> generated = new HashSet<>();
        for (int i = 0; i < 100; i++) {
            generated.add(generator.generate());
        }

        assertEquals(100, generated.size(), "expected 100 distinct passwords");
    }
}
