package cz.fit.tsm.service;

import java.util.UUID;

import org.springframework.stereotype.Service;

import cz.fit.tsm.model.AuditLog;
import cz.fit.tsm.repository.AuditLogRepository;

/**
 * Writes append-only audit entries (F15). {@link #record} saves within the
 * caller's transaction, so the audit row commits iff the state change it
 * records commits.
 */
@Service
public class AuditService {

	private final AuditLogRepository auditLogRepository;

	public AuditService(AuditLogRepository auditLogRepository) {
		this.auditLogRepository = auditLogRepository;
	}

	public void record(UUID actorId, String action) {
		auditLogRepository.save(new AuditLog(actorId, action));
	}
}
