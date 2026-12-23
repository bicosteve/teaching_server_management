package cz.fit.tsm.repository;

import java.util.Collection;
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

	/** IMPORT_TEAMS reservations use this with the in-flight statuses (PENDING, APPROVED). */
	List<ServerOperation> findByTypeAndStatusInOrderByCreatedAtDesc(
			ServerOperationType type, Collection<ServerOperationStatus> statuses);

	/**
	 * Locks the operation row ({@code FOR UPDATE}) and returns its current status, read
	 * from the database rather than the persistence context. A concurrent approval either
	 * committed first (its status is returned) or waits until this transaction ends.
	 */
	@Query(value = "select status from server_operations where id = :id for update", nativeQuery = true)
	Optional<String> lockStatusById(@Param("id") UUID id);

	List<ServerOperation> findByRequestedByOrderByCreatedAtDesc(UUID requestedBy);

	List<ServerOperation> findByRequestedByAndStatusOrderByCreatedAtDesc(UUID requestedBy, ServerOperationStatus status);

	Optional<ServerOperation> findByIdAndRequestedBy(UUID id, UUID requestedBy);

	/**
	 * Item 2: does a still-PENDING operation of the given type, linked to the
	 * given course and requested by the given user, already exist? Used to reject
	 * a duplicate request of the same kind while an earlier one awaits approval.
	 * Joins the {@code server_operation_courses} link to the operation by id.
	 */
	@Query("select (count(o) > 0) from ServerOperation o, ServerOperationCourse soc "
			+ "where soc.operationId = o.id and soc.courseId = :courseId "
			+ "and o.type = :type and o.requestedBy = :requestedBy "
			+ "and o.status = cz.fit.tsm.model.ServerOperationStatus.PENDING")
	boolean existsPendingOfTypeForCourseByRequester(@Param("type") ServerOperationType type,
			@Param("courseId") UUID courseId, @Param("requestedBy") UUID requestedBy);

	/**
	 * True when any operation of the given type linked to the given course is still
	 * in one of the given statuses (for PROVISION_STUDENTS recovery request guarding).
	 */
	@Query("select (count(o) > 0) from ServerOperation o, ServerOperationCourse soc "
			+ "where soc.operationId = o.id and soc.courseId = :courseId "
			+ "and o.type = :type and o.status in :statuses")
	boolean existsOfTypeWithStatusInForCourse(@Param("type") ServerOperationType type,
			@Param("courseId") UUID courseId, @Param("statuses") Collection<ServerOperationStatus> statuses);
}
