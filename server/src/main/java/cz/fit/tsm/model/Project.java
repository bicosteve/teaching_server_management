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

@Entity
@Table(name = "projects")
public class Project {

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@Column(name = "course_id", nullable = false)
	private UUID courseId;

	@Column(nullable = false)
	private String name;

	@Column
	private String description;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false)
	private ProjectType type;

	@Column
	private Instant deadline;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false)
	private ProjectStatus status;

	protected Project() {
	}

	public Project(UUID courseId, String name, String description, ProjectType type, Instant deadline,
			ProjectStatus status) {
		this.courseId = courseId;
		this.name = name;
		this.description = description;
		this.type = type;
		this.deadline = deadline;
		this.status = status;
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

	public ProjectType getType() {
		return type;
	}

	public Instant getDeadline() {
		return deadline;
	}

	public ProjectStatus getStatus() {
		return status;
	}

	public void updateDetails(String name, String description, ProjectType type, Instant deadline) {
		this.name = name;
		this.description = description;
		this.type = type;
		this.deadline = deadline;
		// a rejected or failed project goes back to the queue once the teacher fixes it
		if (this.status == ProjectStatus.FAILED || this.status == ProjectStatus.REJECTED) {
			this.status = ProjectStatus.PENDING;
		}
	}

	// Once the admin has approved it (or it is already on the server) we can't just delete the row.
	public boolean isLockedForRemoval() {
		return status == ProjectStatus.APPROVED || status == ProjectStatus.SYNCED;
	}
}
