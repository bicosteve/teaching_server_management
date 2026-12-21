package cz.fit.tsm.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import cz.fit.tsm.model.Course;

public interface CourseRepository extends JpaRepository<Course, UUID> {

	/** Serialize team reservation checks and provisioning in the caller's transaction. */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select c from Course c where c.id = :id")
	Optional<Course> lockById(@Param("id") UUID id);


	List<Course> findByTeacherIdAndArchivedAtIsNullOrderByNameAsc(UUID teacherId);

	List<Course> findByTeacherIdAndArchivedAtIsNotNullOrderByNameAsc(UUID teacherId);

	Optional<Course> findByIdAndTeacherId(UUID id, UUID teacherId);

	boolean existsByNameAndAcademicYear(String name, String academicYear);

	boolean existsByNameAndAcademicYearAndIdNot(String name, String academicYear, UUID id);

	List<Course> findByIdInAndArchivedAtIsNullOrderByNameAsc(Collection<UUID> ids);
}