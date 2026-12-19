package cz.fit.tsm.repository;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import cz.fit.tsm.model.EmailSendLog;

public interface EmailSendLogRepository extends JpaRepository<EmailSendLog, UUID> {

	List<EmailSendLog> findByOperationIdOrderBySentAtAsc(UUID operationId);
}
