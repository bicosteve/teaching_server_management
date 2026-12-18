package cz.fit.tsm.repository;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import cz.fit.tsm.model.Enrollment;

public interface EnrollmentRepository extends JpaRepository<Enrollment, UUID> {

    boolean existsByCourseIdAndStudentId(UUID courseId, UUID studentId);

void deleteByCourseIdAndStudentId(UUID courseId, UUID studentId);

    List<Enrollment> findByCourseId(UUID courseId);
}
