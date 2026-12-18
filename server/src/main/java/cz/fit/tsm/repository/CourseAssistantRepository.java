package cz.fit.tsm.repository;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import cz.fit.tsm.model.CourseAssistant;

public interface CourseAssistantRepository extends JpaRepository<CourseAssistant, UUID> {

 List<CourseAssistant> findAllByAssistantId(UUID assistantId);

 boolean existsByCourseIdAndAssistantId(UUID courseId, UUID assistantId);
}
