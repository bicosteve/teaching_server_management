package cz.fit.tsm.model;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * An individual (per-student) assignment under a course, with a required
 * deadline. Distinct from {@link Project} (the team track) — the two share
 * only the folder tree, never entities or submission rows.
 */
@Entity
@Table(name = "assignments")
public class Assignment {

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@Column(name = "course_id", nullable = false)
	private UUID courseId;

	@Column(name = "name", nullable = false)
	private String name;

	@Column(name = "description")
	private String description;

	@Column(name = "deadline", nullable = false)
	private Instant deadline;

	protected Assignment() {
	}

	public Assignment(UUID courseId, String name, String description, Instant deadline) {
		this.courseId = courseId;
		this.name = name;
		this.description = description;
		this.deadline = deadline;
	}

	public UUID getId() {
		return id;
	}

	public UUID getCourseId() {
		return courseId;
	}

	public String getName() {
		return name;
	}

	public String getDescription() {
		return description;
	}

	public Instant getDeadline() {
		return deadline;
	}
}
