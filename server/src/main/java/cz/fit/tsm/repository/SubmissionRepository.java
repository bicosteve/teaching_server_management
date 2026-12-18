package cz.fit.tsm.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import cz.fit.tsm.model.Submission;

public interface SubmissionRepository extends JpaRepository<Submission, UUID> {

	Optional<Submission> findByAssignmentIdAndStudentId(UUID assignmentId, UUID studentId);

	Optional<Submission> findByProjectIdAndTeamId(UUID projectId, UUID teamId);

	List<Submission> findByAssignmentIdIn(Collection<UUID> assignmentIds);

	List<Submission> findByProjectIdIn(Collection<UUID> projectIds);

	boolean existsByProjectId(UUID projectId);

	boolean existsByAssignmentId(UUID assignmentId);
}
