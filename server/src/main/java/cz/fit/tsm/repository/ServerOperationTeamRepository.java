package cz.fit.tsm.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import cz.fit.tsm.model.ServerOperationTeam;

public interface ServerOperationTeamRepository extends JpaRepository<ServerOperationTeam, UUID> {

	Optional<ServerOperationTeam> findByOperationId(UUID operationId);
}
