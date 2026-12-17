package cz.fit.tsm.service;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import cz.fit.tsm.model.PasswordResetToken;
import cz.fit.tsm.model.User;
import cz.fit.tsm.repository.PasswordResetTokenRepository;
import cz.fit.tsm.repository.UserRepository;

/**
 * Issues and consumes one-time set-password tokens (PR #18 C3). A newly
 * imported student never receives a plaintext password; instead a token is
 * issued and distributed as a set-password link. Consuming a valid, unexpired,
 * unused token lets the student set their own password; the token is then
 * marked used and can never be reused.
 */
@Service
public class PasswordResetTokenService {

    private static final Logger log = LoggerFactory.getLogger(PasswordResetTokenService.class);

    /** The outcome of attempting to consume a token with a new password. */
    public enum ConsumeResult {
        OK,
        INVALID,
        EXPIRED,
        USED
    }

    private final PasswordResetTokenRepository tokenRepository;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final Duration tokenTtl;
    private final String baseUrl;
    private final SecureRandom random = new SecureRandom();

    public PasswordResetTokenService(PasswordResetTokenRepository tokenRepository,
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            @Value("${app.set-password.token-ttl:P7D}") Duration tokenTtl,
            @Value("${app.base-url:http://localhost:8080}") String baseUrl) {
        this.tokenRepository = tokenRepository;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.tokenTtl = tokenTtl;
        this.baseUrl = stripTrailingSlash(baseUrl);
    }

    /** Issues a fresh single-use token for the user, expiring after the TTL. */
    @Transactional
    public PasswordResetToken issueFor(UUID userId) {
        PasswordResetToken token = new PasswordResetToken(userId, randomToken(), Instant.now().plus(tokenTtl));
        PasswordResetToken saved = tokenRepository.save(token);
        log.info("issueFor: issued set-password token for user={}", userId);
        return saved;
    }

    /**
     * Consumes a token: sets the linked user's password (already encoded here)
     * and marks the token used. Returns why it failed when it does not apply —
     * the caller must surface the same generic error for INVALID/EXPIRED/USED
     * (no user enumeration).
     */
    @Transactional
    public ConsumeResult consume(String token, String newPassword) {
        Optional<PasswordResetToken> found = tokenRepository.findByToken(token);
        if (found.isEmpty()) {
            return ConsumeResult.INVALID;
        }
        PasswordResetToken prt = found.get();
        if (prt.getUsedAt() != null) {
            return ConsumeResult.USED;
        }
        if (!prt.isUsable(Instant.now())) {
            return ConsumeResult.EXPIRED;
        }
        Optional<User> user = userRepository.findById(prt.getUserId());
        if (user.isEmpty()) {
            log.warn("consume: token references missing user={}", prt.getUserId());
            return ConsumeResult.INVALID;
        }
        user.get().setPasswordHash(passwordEncoder.encode(newPassword));
        userRepository.save(user.get());
        prt.markUsed();
        tokenRepository.save(prt);
        log.info("consume: password set for user={}", prt.getUserId());
        return ConsumeResult.OK;
    }

    /** Builds the absolute set-password URL a teacher distributes to a student. */
    public String setPasswordUrl(String token) {
        return baseUrl + "/set-password?token=" + token;
    }

    private String randomToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String stripTrailingSlash(String url) {
        if (url != null && url.endsWith("/")) {
            return url.substring(0, url.length() - 1);
        }
        return url;
    }
}
