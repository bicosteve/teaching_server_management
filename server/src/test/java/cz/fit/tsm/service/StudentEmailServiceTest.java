package cz.fit.tsm.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.MessageSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import cz.fit.tsm.dto.IssuedCredential;
import cz.fit.tsm.model.EmailSendLog;
import cz.fit.tsm.model.User;
import cz.fit.tsm.repository.UserRepository;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * F6 best-effort sender: emails each new student their set-password link and records a
 * {@code SENT}/{@code FAILED} row per recipient. A send failure — or a failure to write
 * the log row itself — never throws; the import that triggered it must survive (D3).
 */
class StudentEmailServiceTest {

	private final JavaMailSender mailSender = mock(JavaMailSender.class);
	private final UserRepository userRepository = mock(UserRepository.class);
	private final EmailSendLogWriter logWriter = mock(EmailSendLogWriter.class);
	private final MessageSource messageSource = mock(MessageSource.class);
	private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
	private final StudentEmailService service =
			new StudentEmailService(mailSender, userRepository, logWriter, messageSource, "no-reply@tsm.local",
					transactionManager);

	StudentEmailServiceTest() {
		// Subject/body resolved from i18n; echo the arg so the body carries the link.
		when(messageSource.getMessage(eq("f6.email.subject"), any(), any(Locale.class)))
				.thenReturn("Set your password for your student account");
		when(messageSource.getMessage(eq("f6.email.body"), any(), any(Locale.class)))
				.thenAnswer(inv -> {
					Object[] args = inv.getArgument(1);
					String url = args != null && args.length > 0 ? String.valueOf(args[0]) : "";
					return "Hello,\n\nUse the link below to set your password.\n\n" + url;
				});
	}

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
		verify(logWriter).record(row.capture());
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
		verify(logWriter).record(row.capture());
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
		verify(logWriter, org.mockito.Mockito.times(2)).record(rows.capture());
		assertTrue(rows.getAllValues().stream().allMatch(r -> "FAILED".equals(r.getStatus())),
				"both recipients recorded FAILED");
		assertTrue(rows.getAllValues().stream().allMatch(r -> r.getError() != null),
				"a failed send records its reason");
	}

	@Test
	void emptyCredentialsSavesNothing() {
		service.sendCredentialEmails(UUID.randomUUID(), List.of());

		verify(mailSender, never()).send(any(SimpleMailMessage.class));
		verify(logWriter, never()).record(any());
	}

	@Test
	void logWriteFailure_doesNotPropagate_importSurvives() {
		// D3: if recording the outcome itself throws, the import that called this
		// must still survive — sendCredentialEmails must swallow it, not re-throw.
		UUID opId = UUID.randomUUID();
		User s1 = userWithEmail("a@x.com");
		User s2 = userWithEmail("b@x.com");
		when(userRepository.findByUsername("login01")).thenReturn(Optional.of(s1));
		when(userRepository.findByUsername("login02")).thenReturn(Optional.of(s2));
		doThrow(new DataIntegrityViolationException("boom")).when(logWriter).record(any());

		// Must NOT throw even though every log write fails — and must keep going
		// to the next recipient (both record attempts made).
		service.sendCredentialEmails(opId, List.of(
				new IssuedCredential("login01", "https://set/1"),
				new IssuedCredential("login02", "https://set/2")));

		verify(logWriter, org.mockito.Mockito.times(2)).record(any());
	}

	@Test
	void subjectAndBodyComeFromI18n() {
		UUID opId = UUID.randomUUID();
		User student = userWithEmail("a@x.com");
		when(userRepository.findByUsername("login01")).thenReturn(Optional.of(student));

		service.sendCredentialEmails(opId, List.of(new IssuedCredential("login01", "https://set/abc")));

		// The i18n keys were consulted — copy is not hardcoded in the service.
		verify(messageSource).getMessage(eq("f6.email.subject"), any(), any(Locale.class));
		verify(messageSource).getMessage(eq("f6.email.body"),
				any(Object[].class), any(Locale.class));
		// And the resolved subject is what landed on the message.
		ArgumentCaptor<SimpleMailMessage> msg = ArgumentCaptor.forClass(SimpleMailMessage.class);
		verify(mailSender).send(msg.capture());
		assertEquals("Set your password for your student account", msg.getValue().getSubject());
	}

	// ── Task 4: after-commit credential email scheduling ─────────────────────

	@Test
	void afterCommitSchedulesDeliveryOnlyAfterCommitWithCopiedCredentialsAndRequiresNew() {
		UUID opId = UUID.randomUUID();
		User student = userWithEmail("a@x.com");
		when(userRepository.findByUsername("login01")).thenReturn(Optional.of(student));
		when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
		List<IssuedCredential> credentials = new ArrayList<>(
				List.of(new IssuedCredential("login01", "https://set/late")));
		TransactionSynchronizationManager.initSynchronization();
		try {
			service.sendCredentialEmailsAfterCommit(opId, credentials);

			// No synchronous fallback: nothing sent before commit.
			verify(mailSender, never()).send(any(SimpleMailMessage.class));
			verify(logWriter, never()).record(any());
			verify(transactionManager, never()).getTransaction(any());

			// Mutating the caller list after scheduling cannot change what is sent.
			credentials.clear();
			for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
				sync.afterCommit();
			}

			verify(transactionManager).getTransaction(argThat(def -> def != null
					&& def.getPropagationBehavior() == TransactionDefinition.PROPAGATION_REQUIRES_NEW));
			ArgumentCaptor<SimpleMailMessage> msg = ArgumentCaptor.forClass(SimpleMailMessage.class);
			verify(mailSender).send(msg.capture());
			assertTrue(String.join(" ", msg.getValue().getText()).contains("https://set/late"));
			ArgumentCaptor<EmailSendLog> row = ArgumentCaptor.forClass(EmailSendLog.class);
			verify(logWriter).record(row.capture());
			assertEquals("SENT", row.getValue().getStatus());
		}
		finally {
			TransactionSynchronizationManager.clearSynchronization();
		}
	}

	@Test
	void afterCommitRegistersNothingOnRolledBackTransaction() {
		UUID opId = UUID.randomUUID();
		User student = userWithEmail("a@x.com");
		when(userRepository.findByUsername("login01")).thenReturn(Optional.of(student));
		when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
		TransactionSynchronizationManager.initSynchronization();
		try {
			service.sendCredentialEmailsAfterCommit(opId,
					List.of(new IssuedCredential("login01", "https://set/rolledback")));

			for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
				sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
			}

			verify(mailSender, never()).send(any(SimpleMailMessage.class));
			verify(logWriter, never()).record(any());
			verify(transactionManager, never()).getTransaction(any());
		}
		finally {
			TransactionSynchronizationManager.clearSynchronization();
		}
	}

	@Test
	void afterCommitRequiresActiveTransactionSynchronization() {
		IllegalStateException ex = assertThrows(IllegalStateException.class,
				() -> service.sendCredentialEmailsAfterCommit(UUID.randomUUID(),
						List.of(new IssuedCredential("login01", "https://set/no-tx"))));
		assertTrue(ex.getMessage().contains("synchronization"));
		verify(mailSender, never()).send(any(SimpleMailMessage.class));
		verify(logWriter, never()).record(any());
	}

	@Test
	void afterCommitEmptyCredentialsDoesNotSendOrOpenTransaction() {
		TransactionSynchronizationManager.initSynchronization();
		try {
			service.sendCredentialEmailsAfterCommit(UUID.randomUUID(), List.of());
			for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
				sync.afterCommit();
			}
			verify(mailSender, never()).send(any(SimpleMailMessage.class));
			verify(logWriter, never()).record(any());
			verify(transactionManager, never()).getTransaction(any());
		}
		finally {
			TransactionSynchronizationManager.clearSynchronization();
		}
	}

	@Test
	void afterCommitDeliveryFailureIsContainedAndDoesNotRecoverSynchronously() {
		UUID opId = UUID.randomUUID();
		User student = userWithEmail("a@x.com");
		when(userRepository.findByUsername("login01")).thenReturn(Optional.of(student));
		when(transactionManager.getTransaction(any())).thenThrow(new RuntimeException("tx unavailable"));
		TransactionSynchronizationManager.initSynchronization();
		try {
			service.sendCredentialEmailsAfterCommit(opId,
					List.of(new IssuedCredential("login01", "https://set/fail")));

			assertDoesNotThrow(() -> {
				for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
					sync.afterCommit();
				}
			});

			// Delivery is attempted once after commit; it is not retried via a
			// synchronous fallback and does not rethrow into the committed caller.
			verify(transactionManager).getTransaction(any());
			verify(mailSender, never()).send(any(SimpleMailMessage.class));
			verify(logWriter, never()).record(any());
		}
		finally {
			TransactionSynchronizationManager.clearSynchronization();
		}
	}

	@Test
	void afterCommitCommitFailureDoesNotEscapeToCommittedRegistration() {
		UUID opId = UUID.randomUUID();
		User student = userWithEmail("a@x.com");
		when(userRepository.findByUsername("login01")).thenReturn(Optional.of(student));
		SimpleTransactionStatus status = new SimpleTransactionStatus();
		when(transactionManager.getTransaction(any())).thenReturn(status);
		doThrow(new RuntimeException("email transaction commit failed"))
				.when(transactionManager).commit(status);
		TransactionSynchronizationManager.initSynchronization();
		try {
			service.sendCredentialEmailsAfterCommit(opId,
					List.of(new IssuedCredential("login01", "https://set/commit-fail")));

			assertDoesNotThrow(() -> {
				for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
					sync.afterCommit();
				}
			});

			verify(mailSender).send(any(SimpleMailMessage.class));
			verify(transactionManager).commit(status);
			verify(transactionManager, never()).rollback(any());
		}
		finally {
			TransactionSynchronizationManager.clearSynchronization();
		}
	}
}
