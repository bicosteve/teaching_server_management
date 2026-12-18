package cz.fit.tsm.repository;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import cz.fit.tsm.model.Project;

public interface ProjectRepository extends JpaRepository<Project, UUID> {

    List<Project> findByCourseId(UUID courseId);
}
