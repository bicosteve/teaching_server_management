package cz.fit.tsm.repository;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import cz.fit.tsm.model.AuditLog;

public interface AuditLogRepository extends JpaRepository<AuditLog, UUID> {

	List<AuditLog> findTop100ByOrderByCreatedAtDesc();
}
