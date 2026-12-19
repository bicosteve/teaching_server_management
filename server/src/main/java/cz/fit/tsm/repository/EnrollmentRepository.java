package cz.fit.tsm.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import cz.fit.tsm.model.Enrollment;
import cz.fit.tsm.model.EnrollmentStatus;

public interface EnrollmentRepository extends JpaRepository<Enrollment, UUID> {

	boolean existsByCourseIdAndStudentId(UUID courseId, UUID studentId);

	void deleteByCourseIdAndStudentId(UUID courseId, UUID studentId);

	List<Enrollment> findByCourseId(UUID courseId);

	/**
	 * Every enrollment for a student, across all their courses and in ANY status
	 * (ACTIVE / WITHDRAWN / COMPLETED). Backs the student's own registration-status
	 * view, which shows withdrawn courses too so a dropped student can see it.
	 */
	List<Enrollment> findByStudentId(UUID studentId);

	Optional<Enrollment> findByCourseIdAndStudentId(UUID courseId, UUID studentId);

	List<Enrollment> findByCourseIdAndStatus(UUID courseId, EnrollmentStatus status);

	/**
	 * How many students are currently enrolled in a given status in this course.
	 * Used with {@code status = ACTIVE} to enforce the minimum-roster rule before
	 * a teacher may add coursework (assignments / team projects) to the course.
	 */
	long countByCourseIdAndStatus(UUID courseId, EnrollmentStatus status);

	/**
	 * F17: is this student in a given status in some course OTHER than the one
	 * named? Used with {@code status = ACTIVE} to answer "is the OS account still
	 * needed elsewhere?" so one course letting go never locks/deletes an account
	 * another course still needs.
	 */
	boolean existsByStudentIdAndStatusAndCourseIdNot(UUID studentId, EnrollmentStatus status, UUID courseId);
}
