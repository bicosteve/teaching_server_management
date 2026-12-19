package cz.fit.tsm.model;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

@Entity
@Table(name = "enrollments", uniqueConstraints = @UniqueConstraint(columnNames = { "course_id", "student_id" }))
public class Enrollment {

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@Column(name = "course_id", nullable = false)
	private UUID courseId;

	@Column(name = "student_id", nullable = false)
	private UUID studentId;

	@Enumerated(EnumType.STRING)
	@Column(name = "status", nullable = false)
	private EnrollmentStatus status = EnrollmentStatus.ACTIVE;

	@Column(name = "status_updated_at", nullable = false)
	private Instant statusUpdatedAt = Instant.now();

	protected Enrollment() {
	}

	public Enrollment(UUID courseId, UUID studentId) {
		this.courseId = courseId;
		this.studentId = studentId;
		this.status = EnrollmentStatus.ACTIVE;
		this.statusUpdatedAt = Instant.now();
	}

	public UUID getId() {
		return id;
	}

	public UUID getCourseId() {
		return courseId;
	}

	public UUID getStudentId() {
		return studentId;
	}

	public EnrollmentStatus getStatus() {
		return status;
	}

	public Instant getStatusUpdatedAt() {
		return statusUpdatedAt;
	}

	/** Deregister from this course: WITHDRAWN, stamped. Row is kept (history). */
	public void withdraw(Instant when) {
		this.status = EnrollmentStatus.WITHDRAWN;
		this.statusUpdatedAt = when;
	}

	/** Finish this course successfully (set when the course is archived). */
	public void complete(Instant when) {
		this.status = EnrollmentStatus.COMPLETED;
		this.statusUpdatedAt = when;
	}

	/** Return to ACTIVE (e.g. unarchiving a course reverses a COMPLETED flip). */
	public void reactivate(Instant when) {
		this.status = EnrollmentStatus.ACTIVE;
		this.statusUpdatedAt = when;
	}
}
