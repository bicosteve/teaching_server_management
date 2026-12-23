package cz.fit.tsm.service;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.MessageSource;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import cz.fit.tsm.dto.IssuedCredential;
import cz.fit.tsm.model.EmailSendLog;
import cz.fit.tsm.model.User;
import cz.fit.tsm.repository.UserRepository;

/**
 * F6: on import approval, emails each newly created student their one-time
 * set-password link (never a password — satisfies N2) and records a per-recipient
 * {@code SENT}/{@code FAILED} row the teacher's send-status window reads back.
 *
 * <p>Best-effort by contract (design D3): every recipient is wrapped in its own
 * try/catch so no failure — neither an SMTP error nor a failure to persist the log
 * row — can propagate into, and roll back, the import that triggered it. The log
 * write itself goes through {@link EmailSendLogWriter}, which commits each row in a
 * {@code REQUIRES_NEW} transaction, so a persistence error can never poison the
 * import's transaction even at commit time. A login that resolves to no user or a
 * blank email is recorded as {@code FAILED} with reason {@code noEmail}; the student
 * still exists and the link is still recoverable from the credentials CSV download.
 *
 * <p>Immediate registration schedules delivery through
 * {@link #sendCredentialEmailsAfterCommit} so rolled-back credentials are never
 * emailed; each delivery runs in its own {@code REQUIRES_NEW} transaction after
 * commit.
 *
 * <p>The email subject and body are resolved from i18n ({@code f6.email.subject} /
 * {@code f6.email.body}) so the copy has a single source of truth.
 */
@Service
public class StudentEmailService {

	private static final Logger log = LoggerFactory.getLogger(StudentEmailService.class);

	static final String STATUS_SENT = "SENT";
	static final String STATUS_FAILED = "FAILED";
	static final String REASON_NO_EMAIL = "noEmail";
	static final String KEY_SUBJECT = "f6.email.subject";
	static final String KEY_BODY = "f6.email.body";

	private final JavaMailSender mailSender;
	private final UserRepository userRepository;
	private final EmailSendLogWriter logWriter;
	private final MessageSource messageSource;
	private final String from;
	private final TransactionTemplate afterCommitDelivery;

	public StudentEmailService(JavaMailSender mailSender, UserRepository userRepository,
			EmailSendLogWriter logWriter, MessageSource messageSource,
			@Value("${app.mail.from:no-reply@tsm.local}") String from,
			PlatformTransactionManager transactionManager) {
		this.mailSender = mailSender;
		this.userRepository = userRepository;
		this.logWriter = logWriter;
		this.messageSource = messageSource;
		this.from = from;
		this.afterCommitDelivery = new TransactionTemplate(transactionManager);
		this.afterCommitDelivery.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
	}

	/**
	 * Schedules credential emails to run only if the caller's transaction commits.
	 * The caller must have an active transaction synchronization; credentials are
	 * copied immediately so later mutation cannot alter the deferred payload. Each
	 * delivery attempt uses a fresh {@code REQUIRES_NEW} transaction through
	 * {@link #sendCredentialEmails}, and delivery failures are contained after
	 * commit without changing the committed registration's outcome.
	 */
	public void sendCredentialEmailsAfterCommit(UUID operationId, List<IssuedCredential> credentials) {
		if (!TransactionSynchronizationManager.isSynchronizationActive()) {
			throw new IllegalStateException(
					"Credential emails require an active transaction synchronization");
		}
		List<IssuedCredential> snapshot = List.copyOf(credentials);
		if (snapshot.isEmpty()) {
			return;
		}
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCommit() {
				try {
					afterCommitDelivery.executeWithoutResult(
							status -> sendCredentialEmails(operationId, snapshot));
				}
				catch (RuntimeException ex) {
					// The registration is already committed; report the delivery failure
					// without credential data and without failing the caller.
					log.error("F6: after-commit credential email delivery failed for op={} — "
							+ "registration remains committed: {}", operationId, ex.toString());
				}
			}
		});
	}

	/**
	 * Emails each credential's student their set-password link, best-effort, logging
	 * the outcome per recipient. Never throws: the import must survive a failure of a
	 * send <em>or</em> of recording its outcome (D3).
	 */
	public void sendCredentialEmails(UUID operationId, List<IssuedCredential> credentials) {
		for (IssuedCredential credential : credentials) {
			String login = credential.login();
			try {
				sendOne(operationId, credential, login);
			}
			catch (RuntimeException ex) {
				// Last-resort guard: nothing in a single recipient's processing —
				// including a failed log-row write — may fail the import (D3).
				log.error("F6: recording send outcome failed for login={} (op={}) — import unaffected: {}",
						login, operationId, ex.toString());
			}
		}
	}

	private void sendOne(UUID operationId, IssuedCredential credential, String login) {
		String email = userRepository.findByUsername(login)
				.map(User::getEmail)
				.filter(e -> e != null && !e.isBlank())
				.orElse(null);

		if (email == null) {
			logWriter.record(new EmailSendLog(operationId, login, null, STATUS_FAILED, REASON_NO_EMAIL));
			log.warn("F6: no email for login={} (op={}) — recorded FAILED noEmail", login, operationId);
			return;
		}

		// Wrap ONLY the send: a send failure yields a FAILED row. The subsequent
		// record() is outside this try, so a failure to write the SENT row is NOT
		// mistaken for a send failure — it bubbles to the outer guard (D3) instead
		// of spuriously recording the same recipient a second time.
		EmailSendLog outcome;
		try {
			mailSender.send(buildMessage(email, credential.setPasswordUrl()));
			outcome = new EmailSendLog(operationId, login, email, STATUS_SENT, null);
		}
		catch (RuntimeException ex) {
			outcome = new EmailSendLog(operationId, login, email, STATUS_FAILED, ex.getMessage());
			log.warn("F6: send failed for login={} email={} (op={}): {}", login, email, operationId, ex.toString());
		}
		logWriter.record(outcome);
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
