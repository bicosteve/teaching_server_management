package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.security.crypto.password.PasswordEncoder;

import cz.fit.tsm.model.User;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.model.UserStatus;
import cz.fit.tsm.repository.UserRepository;

/**
 * F18 Task 4: the "System (SSH recovery)" agent account is seeded idempotently.
 * When it is absent, exactly one ACTIVE, {@code AGENT}-role user is created with
 * a non-blank password hash; when it already exists, nothing is saved and its id
 * is returned. The seeded account MUST be ACTIVE — the JWT filter rejects any
 * non-ACTIVE principal, so a non-ACTIVE agent could never authenticate the cron.
 */
class SshRecoveryAgentSeedTest {

    private static final String AGENT_USERNAME = "svc-ssh-recovery";
    private static final UUID AGENT_ID = UUID.randomUUID();

    private UserRepository userRepository;
    private PasswordEncoder passwordEncoder;

    @BeforeEach
    void setUp() {
        userRepository = Mockito.mock(UserRepository.class);
        passwordEncoder = Mockito.mock(PasswordEncoder.class);
        when(passwordEncoder.encode(any())).thenReturn("$2a$encoded");
    }

    private SshRecoveryAgentComponent component(String configuredPassword) {
        return new SshRecoveryAgentComponent(userRepository, passwordEncoder,
                AGENT_USERNAME, configuredPassword);
    }

    private static void setId(User u, UUID id) {
        try {
            Field f = User.class.getDeclaredField("id");
            f.setAccessible(true);
            f.set(u, id);
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    void seedsOneActiveAgentUserWhenAbsent() {
        when(userRepository.findByUsername(AGENT_USERNAME)).thenReturn(Optional.empty());
        when(userRepository.save(any(User.class))).thenAnswer(inv -> {
            User saved = inv.getArgument(0);
            setId(saved, AGENT_ID);
            return saved;
        });

        UUID id = component("secret").id();

        assertEquals(AGENT_ID, id);
        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository, times(1)).save(captor.capture());
        User seeded = captor.getValue();
        assertEquals(UserRole.AGENT, seeded.getRole());
        assertEquals(UserStatus.ACTIVE, seeded.getStatus());
        assertEquals(AGENT_USERNAME, seeded.getUsername());
        assertFalse(seeded.getPasswordHash() == null || seeded.getPasswordHash().isBlank(),
                "agent must have a non-blank password hash");
    }

    @Test
    void reusesExistingAgentUserAndSavesNothing() {
        User existing = new User("System", "(SSH recovery)", AGENT_USERNAME + "@tsm.local",
                "$2a$existing", UserRole.AGENT, AGENT_USERNAME, UserStatus.ACTIVE);
        setId(existing, AGENT_ID);
        when(userRepository.findByUsername(AGENT_USERNAME)).thenReturn(Optional.of(existing));

        UUID id = component("secret").id();

        assertEquals(AGENT_ID, id);
        verify(userRepository, never()).save(any());
    }

    @Test
    void generatesPasswordWhenNoneConfiguredStillSeedsActiveAgent() {
        when(userRepository.findByUsername(AGENT_USERNAME)).thenReturn(Optional.empty());
        when(userRepository.save(any(User.class))).thenAnswer(inv -> {
            User saved = inv.getArgument(0);
            setId(saved, AGENT_ID);
            return saved;
        });

        // blank configured password -> component generates one and still seeds ACTIVE
        UUID id = component("").id();

        assertEquals(AGENT_ID, id);
        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(captor.capture());
        assertEquals(UserStatus.ACTIVE, captor.getValue().getStatus());
        assertFalse(captor.getValue().getPasswordHash() == null
                || captor.getValue().getPasswordHash().isBlank());
    }
}
