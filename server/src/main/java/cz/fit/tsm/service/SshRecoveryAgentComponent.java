package cz.fit.tsm.service;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.UserRepository;

/**
 * Find-or-seed implementation of {@link SshRecoveryAgent} (F18 Task 4).
 *
 * <p>The "System (SSH recovery)" account is a non-human service user with the
 * narrow {@link UserRole#AGENT} role (reachable only on {@code /api/agent/**},
 * never the broad admin API). The root cron authenticates as this account to
 * report lockouts and drain recoveries; it is also the actor stamped on every
 * recovery operation and audit entry.
 *
 * <p>Seeded idempotently: if the account already exists it is reused, otherwise
 * it is created ACTIVE (the JWT filter requires ACTIVE to authenticate). The
 * password comes from {@code app.ssh-recovery.agent-password}; when that is
 * blank a random one is generated and a one-time warning is logged telling the
 * operator they must set it for the cron to log in. The password itself is never
 * logged.
 */
@Component
public class SshRecoveryAgentComponent implements SshRecoveryAgent {

    private static final Logger log = LoggerFactory.getLogger(SshRecoveryAgentComponent.class);

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final String username;
    private final String configuredPassword;
    private final SecureRandom random = new SecureRandom();

    private volatile UUID cachedId;

    public SshRecoveryAgentComponent(UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            @Value("${app.ssh-recovery.agent-username:svc-ssh-recovery}") String username,
            @Value("${app.ssh-recovery.agent-password:}") String configuredPassword) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.username = username;
        this.configuredPassword = configuredPassword;
    }

    @Override
    public UUID id() {
        UUID id = cachedId;
        if (id == null) {
            id = resolve();
            cachedId = id;
        }
        return id;
    }

    @Transactional
    protected UUID resolve() {
        Optional<User> existing = userRepository.findByUsername(username);
        if (existing.isPresent()) {
            return existing.get().getId();
        }
        String rawPassword = configuredPassword;
        if (rawPassword == null || rawPassword.isBlank()) {
            rawPassword = randomSecret();
            log.warn("SSH-recovery agent '{}' has no app.ssh-recovery.agent-password set — "
                    + "generated a random one. The cron cannot log in until the operator sets it.", username);
        }
        User agent = new User("System", "(SSH recovery)", username + "@tsm.local",
                passwordEncoder.encode(rawPassword), UserRole.AGENT, username, UserStatus.ACTIVE);
        User saved = userRepository.save(agent);
        log.info("Seeded SSH-recovery agent account username={}", username);
        return saved.getId();
    }

    private String randomSecret() {
        byte[] bytes = new byte[24];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
