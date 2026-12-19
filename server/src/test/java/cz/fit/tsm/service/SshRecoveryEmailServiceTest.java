package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Locale;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.MessageSource;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

import cz.fit.tsm.model.User;
import cz.fit.tsm.service.SshRecoveryEmailService.RecoveryEmailOutcome;

/**
 * F18 Task 7: the recovery email uses the dedicated {@code f18.recovery.email.*}
 * copy (lockout recovery, not initial credentials), is sent from the configured
 * {@code app.mail.from} to the student's address with the set-password link in
 * the body, and is best-effort: a missing email is a no-throw {@code NO_EMAIL}
 * (no send) and a send error is a no-throw {@code FAILED}. Mirrors
 * {@link StudentEmailServiceTest}.
 */
class SshRecoveryEmailServiceTest {

    private final JavaMailSender mailSender = mock(JavaMailSender.class);
    private final MessageSource messageSource = mock(MessageSource.class);
    private final SshRecoveryEmailService service =
            new SshRecoveryEmailService(mailSender, messageSource, "no-reply@tsm.local");

    SshRecoveryEmailServiceTest() {
        when(messageSource.getMessage(eq("f18.recovery.email.subject"), any(), any(Locale.class)))
                .thenReturn("Your teaching-server account was unlocked");
        when(messageSource.getMessage(eq("f18.recovery.email.body"), any(), any(Locale.class)))
                .thenAnswer(inv -> {
                    Object[] args = inv.getArgument(1);
                    String url = args != null && args.length > 0 ? String.valueOf(args[0]) : "";
                    return "Your account was unlocked. Set a new password:\n\n" + url;
                });
    }

    private User studentWithEmail(String email) {
        User u = mock(User.class);
        when(u.getEmail()).thenReturn(email);
        when(u.getUsername()).thenReturn("xnovak01");
        return u;
    }

    @Test
    void sendsRecoveryLinkFromConfiguredAddressWithF18Copy() {
        RecoveryEmailOutcome outcome =
                service.sendRecoveryLink(studentWithEmail("x@fit.vut.cz"),
                        "https://host/set-password?token=tok123");

        assertEquals(RecoveryEmailOutcome.SENT, outcome);
        ArgumentCaptor<SimpleMailMessage> captor = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender).send(captor.capture());
        SimpleMailMessage msg = captor.getValue();
        assertEquals("no-reply@tsm.local", msg.getFrom());
        assertEquals("x@fit.vut.cz", msg.getTo()[0]);
        assertEquals("Your teaching-server account was unlocked", msg.getSubject());
        assertTrue(msg.getText().contains("https://host/set-password?token=tok123"),
                "body must carry the set-password link");
        // The recovery copy must read as an unlock, never as initial credentials.
        assertTrue(msg.getText().toLowerCase().contains("unlock"),
                "recovery copy must mention the account was unlocked");
    }

    @Test
    void noEmailOnFileIsNoThrowNoSend() {
        RecoveryEmailOutcome outcome =
                service.sendRecoveryLink(studentWithEmail(null), "https://host/x");

        assertEquals(RecoveryEmailOutcome.NO_EMAIL, outcome);
        verify(mailSender, never()).send(any(SimpleMailMessage.class));
    }

    @Test
    void sendFailureIsNoThrowFailedOutcome() {
        doThrow(new MailSendException("smtp down")).when(mailSender)
                .send(any(SimpleMailMessage.class));

        RecoveryEmailOutcome outcome =
                service.sendRecoveryLink(studentWithEmail("x@fit.vut.cz"), "https://host/x");

        assertEquals(RecoveryEmailOutcome.FAILED, outcome);
    }
}
