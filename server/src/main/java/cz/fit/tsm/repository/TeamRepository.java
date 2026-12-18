package cz.fit.tsm.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import cz.fit.tsm.model.Team;

public interface TeamRepository extends JpaRepository<Team, UUID> {

    Optional<Team> findByProjectIdAndName(UUID projectId, String name);

    List<Team> findByProjectId(UUID projectId);
}
