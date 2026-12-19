package cz.fit.tsm.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import cz.fit.tsm.model.ServerOperationProject;

public interface ServerOperationProjectRepository extends JpaRepository<ServerOperationProject, UUID> {

    Optional<ServerOperationProject> findByOperationId(UUID operationId);

	List<ServerOperationProject> findAllByOperationIdIn(Collection<UUID> operationIds);

	List<ServerOperationProject> findAllByProjectIdIn(Collection<UUID> projectIds);
}
