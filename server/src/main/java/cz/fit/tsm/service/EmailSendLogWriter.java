package cz.fit.tsm.service;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import cz.fit.tsm.model.EmailSendLog;
import cz.fit.tsm.repository.EmailSendLogRepository;

/**
 * Persists one F6 {@code email_send_log} row in its OWN transaction
 * ({@link Propagation#REQUIRES_NEW}), so that recording a send outcome can never
 * poison — or roll back — the import transaction that triggered it (design D3).
 *
 * <p>Mirrors {@link StudentRowImporter}'s per-row {@code REQUIRES_NEW} isolation:
 * this is a separate Spring component precisely so the proxy applies the new
 * transaction when {@link StudentEmailService} calls it across the bean boundary.
 */
@Component
public class EmailSendLogWriter {

	private final EmailSendLogRepository logRepository;

	public EmailSendLogWriter(EmailSendLogRepository logRepository) {
		this.logRepository = logRepository;
	}

	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public void record(EmailSendLog row) {
		logRepository.save(row);
	}
}
