package cz.fit.tsm.service;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

import cz.fit.tsm.dto.IssuedCredential;
import cz.fit.tsm.model.EmailSendLog;
import cz.fit.tsm.model.User;
import cz.fit.tsm.repository.EmailSendLogRepository;
import cz.fit.tsm.repository.UserRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * F6 best-effort sender: emails each new student their set-password link and records a
 * {@code SENT}/{@code FAILED} row per recipient. A send failure never throws — the import
 * that triggered it must survive (D3).
 */
class StudentEmailServiceTest {

	private final JavaMailSender mailSender = mock(JavaMailSender.class);
	private final UserRepository userRepository = mock(UserRepository.class);
	private final EmailSendLogRepository logRepository = mock(EmailSendLogRepository.class);
	private final StudentEmailService service =
			new StudentEmailService(mailSender, userRepository, logRepository);

	private User userWithEmail(String email) {
		User u = mock(User.class);
		when(u.getEmail()).thenReturn(email);
		return u;
	}

	@Test
	void sendsLinkAndLogsSent() {
		UUID opId = UUID.randomUUID();
		User student = userWithEmail("a@x.com");
		when(userRepository.findByUsername("login01")).thenReturn(Optional.of(student));

		service.sendCredentialEmails(opId, List.of(new IssuedCredential("login01", "https://set/abc")));

		ArgumentCaptor<SimpleMailMessage> msg = ArgumentCaptor.forClass(SimpleMailMessage.class);
		verify(mailSender).send(msg.capture());
		assertTrue(String.join(" ", msg.getValue().getText()).contains("https://set/abc"),
				"email body must carry the set-password link");
		assertEquals("a@x.com", msg.getValue().getTo()[0]);

		ArgumentCaptor<EmailSendLog> row = ArgumentCaptor.forClass(EmailSendLog.class);
		verify(logRepository).save(row.capture());
		assertEquals("SENT", row.getValue().getStatus());
		assertEquals("a@x.com", row.getValue().getEmail());
	}

	@Test
	void noUserLogsNoEmailFailure() {
		UUID opId = UUID.randomUUID();
		when(userRepository.findByUsername("ghost")).thenReturn(Optional.empty());

		service.sendCredentialEmails(opId, List.of(new IssuedCredential("ghost", "https://set/x")));

		verify(mailSender, never()).send(any(SimpleMailMessage.class));
		ArgumentCaptor<EmailSendLog> row = ArgumentCaptor.forClass(EmailSendLog.class);
		verify(logRepository).save(row.capture());
		assertEquals("FAILED", row.getValue().getStatus());
		assertNull(row.getValue().getEmail());
		assertEquals("noEmail", row.getValue().getError());
	}

	@Test
	void mailExceptionLogsFailedAndContinues() {
		UUID opId = UUID.randomUUID();
		User s1 = userWithEmail("a@x.com");
		User s2 = userWithEmail("b@x.com");
		when(userRepository.findByUsername("login01")).thenReturn(Optional.of(s1));
		when(userRepository.findByUsername("login02")).thenReturn(Optional.of(s2));
		doThrow(new MailSendException("smtp down")).when(mailSender).send(any(SimpleMailMessage.class));

		// Must NOT throw even though every send fails.
		service.sendCredentialEmails(opId, List.of(
				new IssuedCredential("login01", "https://set/1"),
				new IssuedCredential("login02", "https://set/2")));

		ArgumentCaptor<EmailSendLog> rows = ArgumentCaptor.forClass(EmailSendLog.class);
		verify(logRepository, org.mockito.Mockito.times(2)).save(rows.capture());
		assertTrue(rows.getAllValues().stream().allMatch(r -> "FAILED".equals(r.getStatus())),
				"both recipients recorded FAILED");
		assertTrue(rows.getAllValues().stream().allMatch(r -> r.getError() != null),
				"a failed send records its reason");
	}

	@Test
	void emptyCredentialsSavesNothing() {
		service.sendCredentialEmails(UUID.randomUUID(), List.of());

		verify(mailSender, never()).send(any(SimpleMailMessage.class));
		verify(logRepository, never()).save(any());
	}
}
