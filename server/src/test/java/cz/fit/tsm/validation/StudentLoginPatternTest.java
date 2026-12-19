package cz.fit.tsm.validation;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * F18 Task 2: the Linux-login validation regex ({@code ^[a-z_][a-z0-9_-]{0,31}$})
 * is promoted out of {@code StudentCsvParser} into a shared {@link StudentLogin}
 * so the F18 lockout-report endpoint can reuse it (DRY — the design forbids
 * duplicating the pattern). This is the N3 injection gate: a login that fails
 * here never becomes an argv or an API payload.
 */
class StudentLoginPatternTest {

    @Test
    void acceptsValidLinuxLogins() {
        assertTrue(StudentLogin.matches("xnovak01"));
        assertTrue(StudentLogin.matches("a"));
        assertTrue(StudentLogin.matches("_svc"));
        assertTrue(StudentLogin.matches("a1_b-c"));
    }

    @Test
    void rejectsInvalidOrDangerousLogins() {
        assertFalse(StudentLogin.matches(""), "empty");
        assertFalse(StudentLogin.matches("Ab"), "uppercase not allowed");
        assertFalse(StudentLogin.matches("1abc"), "may not start with a digit");
        assertFalse(StudentLogin.matches("a b"), "no spaces");
        assertFalse(StudentLogin.matches("a;rm -rf /"), "no shell metacharacters");
        assertFalse(StudentLogin.matches("a".repeat(33)), "too long (>32)");
        assertFalse(StudentLogin.matches(null), "null is not a valid login");
    }
}
