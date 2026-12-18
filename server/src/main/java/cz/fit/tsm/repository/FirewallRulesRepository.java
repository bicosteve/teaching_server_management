package cz.fit.tsm.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import cz.fit.tsm.model.FirewallRules;

public interface FirewallRulesRepository extends JpaRepository<FirewallRules, UUID> {

	Optional<FirewallRules> findByTeamId(UUID teamId);

	boolean existsByTeamId(UUID teamId);
}
