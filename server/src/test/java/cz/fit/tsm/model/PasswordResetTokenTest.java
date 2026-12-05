package cz.fit.tsm.model;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class PasswordResetTokenTest {

    @Test
    void isUsable_trueWhenUnusedAndNotExpired() {
        Instant now = Instant.now();
        PasswordResetToken token = new PasswordResetToken(UUID.randomUUID(), "tok", now.plus(1, ChronoUnit.HOURS));

        assertTrue(token.isUsable(now));
    }

    @Test
    void isUsable_falseWhenExpired() {
        Instant now = Instant.now();
        PasswordResetToken token = new PasswordResetToken(UUID.randomUUID(), "tok", now.minusSeconds(1));

        assertFalse(token.isUsable(now));
    }

    @Test
    void markUsed_thenNotUsable() {
        Instant now = Instant.now();
        PasswordResetToken token = new PasswordResetToken(UUID.randomUUID(), "tok", now.plus(1, ChronoUnit.HOURS));

        token.markUsed();

        assertNotNull(token.getUsedAt());
        assertFalse(token.isUsable(now));
    }
}
