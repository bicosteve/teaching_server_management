package cz.fit.tsm.repository;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import cz.fit.tsm.model.ServerOperationStudent;

public interface ServerOperationStudentRepository
		extends JpaRepository<ServerOperationStudent, UUID> {
	// The link row is written at creation (save); cooldown/idempotency queries go
	// through ServerOperationRepository.findRecoveryOpsForStudent (the JOIN).
}
