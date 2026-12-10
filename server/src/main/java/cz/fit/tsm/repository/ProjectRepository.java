package cz.fit.tsm.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import cz.fit.tsm.model.Project;

public interface ProjectRepository extends JpaRepository<Project, UUID> {

	List<Project> findByCourseIdOrderByNameAsc(UUID courseId);

	Optional<Project> findByIdAndCourseId(UUID id, UUID courseId);

	boolean existsByCourseIdAndNameIgnoreCase(UUID courseId, String name);

	boolean existsByCourseIdAndNameIgnoreCaseAndIdNot(UUID courseId, String name, UUID id);
}
