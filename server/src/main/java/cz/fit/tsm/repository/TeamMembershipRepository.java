package cz.fit.tsm.repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import cz.fit.tsm.model.TeamMembership;
import cz.fit.tsm.model.TeamMembership.TeamMembershipId;

public interface TeamMembershipRepository extends JpaRepository<TeamMembership, TeamMembershipId> {

    List<TeamMembership> findByProjectId(UUID projectId);

    void deleteByProjectId(UUID projectId);

 void deleteByTeamIdIn(Collection<UUID> teamIds);

    boolean existsByProjectIdAndStudentId(UUID projectId, UUID studentId);
}
