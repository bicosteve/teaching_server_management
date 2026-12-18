package cz.fit.tsm.repository;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import cz.fit.tsm.model.Assignment;

public interface AssignmentRepository extends JpaRepository<Assignment, UUID> {

	List<Assignment> findByCourseId(UUID courseId);
}
