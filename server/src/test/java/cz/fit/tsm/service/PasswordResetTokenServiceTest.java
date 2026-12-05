package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.security.crypto.password.PasswordEncoder;

import cz.fit.tsm.model.PasswordResetToken;
import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.PasswordResetTokenRepository;
import cz.fit.tsm.repository.UserRepository;
import cz.fit.tsm.service.PasswordResetTokenService.ConsumeResult;

class PasswordResetTokenServiceTest {

    private static final UUID USER_ID = UUID.randomUUID();

    private PasswordResetTokenRepository tokenRepository;
    private UserRepository userRepository;
    private PasswordEncoder passwordEncoder;
    private PasswordResetTokenService service;

    @BeforeEach
    void setUp() {
        tokenRepository = Mockito.mock(PasswordResetTokenRepository.class);
        userRepository = Mockito.mock(UserRepository.class);
        passwordEncoder = Mockito.mock(PasswordEncoder.class);
        service = new PasswordResetTokenService(tokenRepository, userRepository, passwordEncoder,
                Duration.ofDays(7), "http://localhost:8080");
        when(tokenRepository.save(any(PasswordResetToken.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private User student() {
        return new User("Sam", "Lee", "sam@x.com", "oldhash", UserRole.STUDENT, "sam", UserStatus.ACTIVE);
    }

    @Test
    void issueFor_savesTokenWithFutureExpiry() {
        Instant before = Instant.now();

        PasswordResetToken issued = service.issueFor(USER_ID);

        ArgumentCaptor<PasswordResetToken> captor = ArgumentCaptor.forClass(PasswordResetToken.class);
        verify(tokenRepository).save(captor.capture());
        PasswordResetToken saved = captor.getValue();
        assertEquals(USER_ID, saved.getUserId());
        assertNotNull(saved.getToken());
        assertFalse(saved.getToken().isBlank());
        assertTrue(saved.getExpiresAt().isAfter(before));
        assertEquals(saved.getToken(), issued.getToken());
    }

    @Test
    void consume_unknownToken_returnsInvalid() {
        when(tokenRepository.findByToken("nope")).thenReturn(Optional.empty());

        assertEquals(ConsumeResult.INVALID, service.consume("nope", "NewPassword1"));

        verify(userRepository, never()).save(any());
    }

    @Test
    void consume_expiredToken_returnsExpired() {
        PasswordResetToken token = new PasswordResetToken(USER_ID, "tok", Instant.now().minusSeconds(1));
        when(tokenRepository.findByToken("tok")).thenReturn(Optional.of(token));

        assertEquals(ConsumeResult.EXPIRED, service.consume("tok", "NewPassword1"));

        verify(userRepository, never()).save(any());
    }

    @Test
    void consume_usedToken_returnsUsed() {
        PasswordResetToken token = new PasswordResetToken(USER_ID, "tok", Instant.now().plusSeconds(3600));
        token.markUsed();
        when(tokenRepository.findByToken("tok")).thenReturn(Optional.of(token));

        assertEquals(ConsumeResult.USED, service.consume("tok", "NewPassword1"));

        verify(userRepository, never()).save(any());
    }

    @Test
    void consume_valid_setsPasswordAndMarksUsed() {
        PasswordResetToken token = new PasswordResetToken(USER_ID, "tok", Instant.now().plusSeconds(3600));
        User user = student();
        when(tokenRepository.findByToken("tok")).thenReturn(Optional.of(token));
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
        when(passwordEncoder.encode("NewPassword1")).thenReturn("newhash");

        assertEquals(ConsumeResult.OK, service.consume("tok", "NewPassword1"));

        verify(passwordEncoder).encode("NewPassword1");
        assertEquals("newhash", user.getPasswordHash());
        verify(userRepository).save(user);
        assertNotNull(token.getUsedAt());
    }

    @Test
    void setPasswordUrl_buildsAbsoluteUrl() {
        assertEquals("http://localhost:8080/set-password?token=abc", service.setPasswordUrl("abc"));
    }
}
