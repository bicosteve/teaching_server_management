package cz.fit.tsm.service;

import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

import cz.fit.tsm.dto.IssuedCredential;
import cz.fit.tsm.model.EmailSendLog;
import cz.fit.tsm.repository.EmailSendLogRepository;
import cz.fit.tsm.repository.UserRepository;

/**
 * F6: on import approval, emails each newly created student their one-time
 * set-password link (never a password — satisfies N2) and records a per-recipient
 * {@code SENT}/{@code FAILED} row the teacher's send-status window reads back.
 *
 * <p>Best-effort by contract: each recipient is wrapped in its own try/catch so no
 * SMTP failure can propagate into — and roll back — the import that triggered it
 * (design D3). A login that resolves to no user or a blank email is recorded as
 * {@code FAILED} with reason {@code noEmail}; the student still exists and the link
 * is still recoverable from the credentials CSV download.
 */
@Service
public class StudentEmailService {

	private static final Logger log = LoggerFactory.getLogger(StudentEmailService.class);

	static final String STATUS_SENT = "SENT";
	static final String STATUS_FAILED = "FAILED";
	static final String REASON_NO_EMAIL = "noEmail";

	private final JavaMailSender mailSender;
	private final UserRepository userRepository;
	private final EmailSendLogRepository logRepository;

	@Value("${app.mail.from:no-reply@tsm.local}")
	private String from;

	public StudentEmailService(JavaMailSender mailSender, UserRepository userRepository,
			EmailSendLogRepository logRepository) {
		this.mailSender = mailSender;
		this.userRepository = userRepository;
		this.logRepository = logRepository;
	}

	/**
	 * Emails each credential's student their set-password link, best-effort, logging
	 * the outcome per recipient. Never throws: the import must survive a mail failure.
	 */
	public void sendCredentialEmails(UUID operationId, List<IssuedCredential> credentials) {
		for (IssuedCredential credential : credentials) {
			String login = credential.login();
			String email = userRepository.findByUsername(login)
					.map(u -> u.getEmail())
					.filter(e -> e != null && !e.isBlank())
					.orElse(null);

			if (email == null) {
				logRepository.save(new EmailSendLog(operationId, login, null, STATUS_FAILED, REASON_NO_EMAIL));
				log.warn("F6: no email for login={} (op={}) — recorded FAILED noEmail", login, operationId);
				continue;
			}

			try {
				mailSender.send(buildMessage(email, credential.setPasswordUrl()));
				logRepository.save(new EmailSendLog(operationId, login, email, STATUS_SENT, null));
			}
			catch (RuntimeException ex) {
				logRepository.save(new EmailSendLog(operationId, login, email, STATUS_FAILED, ex.getMessage()));
				log.warn("F6: send failed for login={} email={} (op={}): {}", login, email, operationId, ex.toString());
			}
		}
	}

	private SimpleMailMessage buildMessage(String to, String setPasswordUrl) {
		SimpleMailMessage msg = new SimpleMailMessage();
		msg.setFrom(from);
		msg.setTo(to);
		msg.setSubject("Set your password for your student account");
		msg.setText("Hello,\n\n"
				+ "A student account has been created for you. Use the link below to set your own password. "
				+ "This link is for you only; do not share it.\n\n"
				+ setPasswordUrl + "\n\n"
				+ "If you did not expect this email, you can ignore it.");
		return msg;
	}
}
