package cz.fit.tsm.service;

import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.MessageSource;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

import cz.fit.tsm.model.User;

/**
 * F18: emails a student the one-time set-password link after their SSH account
 * was unlocked following repeated failed logins.
 *
 * <p>The copy ({@code f18.recovery.email.*}) reads as a lockout recovery, not an
 * initial-credentials email — the student is told their account was unlocked and
 * invited to set a new password. The send is best-effort and never throws: a
 * missing email returns {@link RecoveryEmailOutcome#NO_EMAIL} and a send failure
 * returns {@link RecoveryEmailOutcome#FAILED}, so the recovery operation still
 * completes (the account is already unlocked) and the caller audits the outcome.
 *
 * <p>No usable password is ever emailed — only a link the student must act on.
 */
@Service
public class SshRecoveryEmailService {

    private static final Logger log = LoggerFactory.getLogger(SshRecoveryEmailService.class);

    static final String KEY_SUBJECT = "f18.recovery.email.subject";
    static final String KEY_BODY = "f18.recovery.email.body";

    /** Outcome of a recovery-link send, so the caller can pick the audit variant. */
    public enum RecoveryEmailOutcome {
        SENT,
        NO_EMAIL,
        FAILED
    }

    private final JavaMailSender mailSender;
    private final MessageSource messageSource;
    private final String from;

    public SshRecoveryEmailService(JavaMailSender mailSender,
            MessageSource messageSource,
            @Value("${app.mail.from:no-reply@tsm.local}") String from) {
        this.mailSender = mailSender;
        this.messageSource = messageSource;
        this.from = from;
    }

    /**
     * Emails {@code student} their set-password link, best-effort. Returns
     * {@link RecoveryEmailOutcome#NO_EMAIL} when no email is on file (no send),
     * {@link RecoveryEmailOutcome#FAILED} on a send error, else
     * {@link RecoveryEmailOutcome#SENT}. Never throws.
     */
    public RecoveryEmailOutcome sendRecoveryLink(User student, String setPasswordUrl) {
        String email = student == null ? null : student.getEmail();
        if (email == null || email.isBlank()) {
            log.warn("F18: no email on file for login={} — account unlocked, no link sent",
                    student == null ? "?" : student.getUsername());
            return RecoveryEmailOutcome.NO_EMAIL;
        }
        try {
            mailSender.send(buildMessage(email, setPasswordUrl));
            log.info("F18: sent recovery link to login={}", student.getUsername());
            return RecoveryEmailOutcome.SENT;
        }
        catch (RuntimeException ex) {
            log.warn("F18: recovery-link send failed for login={}: {}",
                    student.getUsername(), ex.toString());
            return RecoveryEmailOutcome.FAILED;
        }
    }

    private SimpleMailMessage buildMessage(String to, String setPasswordUrl) {
        Locale locale = Locale.getDefault();
        SimpleMailMessage msg = new SimpleMailMessage();
        msg.setFrom(from);
        msg.setTo(to);
        msg.setSubject(messageSource.getMessage(KEY_SUBJECT, null, locale));
        msg.setText(messageSource.getMessage(KEY_BODY, new Object[] { setPasswordUrl }, locale));
        return msg;
    }
}
