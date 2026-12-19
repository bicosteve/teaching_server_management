package cz.fit.tsm.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import cz.fit.tsm.model.ServerOperation;
import cz.fit.tsm.model.ServerOperationStatus;
import cz.fit.tsm.model.ServerOperationType;

public interface ServerOperationRepository extends JpaRepository<ServerOperation, UUID> {

	List<ServerOperation> findAllByOrderByCreatedAtDesc();

	/**
	 * F18: all {@code RECOVER_SSH_LOCKOUT} operations targeting a student, found
	 * through the {@code server_operation_students} link (not the JSON payload),
	 * for the idempotency and cooldown checks. Joins the link entity to the
	 * operation by id.
	 */
	@Query("select o from ServerOperation o, ServerOperationStudent s "
			+ "where s.operationId = o.id and s.studentId = :studentId "
			+ "and o.type = cz.fit.tsm.model.ServerOperationType.RECOVER_SSH_LOCKOUT")
	List<ServerOperation> findRecoveryOpsForStudent(@Param("studentId") UUID studentId);

	List<ServerOperation> findByStatusOrderByCreatedAtDesc(ServerOperationStatus status);

	List<ServerOperation> findByTypeAndStatusOrderByCreatedAtDesc(
			ServerOperationType type, ServerOperationStatus status);

	List<ServerOperation> findByRequestedByOrderByCreatedAtDesc(UUID requestedBy);

	List<ServerOperation> findByRequestedByAndStatusOrderByCreatedAtDesc(UUID requestedBy, ServerOperationStatus status);

	Optional<ServerOperation> findByIdAndRequestedBy(UUID id, UUID requestedBy);
}
