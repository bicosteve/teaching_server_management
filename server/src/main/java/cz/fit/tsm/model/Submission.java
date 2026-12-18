package cz.fit.tsm.model;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "submissions")
public class Submission {

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@Column(name = "project_id")
	private UUID projectId;

	@Column(name = "assignment_id")
	private UUID assignmentId;

	@Column(name = "student_id")
	private UUID studentId;

	@Column(name = "team_id")
	private UUID teamId;

	@Column(name = "storage_path", nullable = false)
	private String storagePath;

	@Column(name = "submitted_at", nullable = false)
	private Instant submittedAt;

	protected Submission() {
	}

	private Submission(UUID projectId, UUID assignmentId, UUID studentId, UUID teamId,
			String storagePath, Instant submittedAt) {
		this.projectId = projectId;
		this.assignmentId = assignmentId;
		this.studentId = studentId;
		this.teamId = teamId;
		this.storagePath = storagePath;
		this.submittedAt = submittedAt;
	}

	public static Submission forAssignment(UUID assignmentId, UUID studentId, String storagePath,
			Instant submittedAt) {
		return new Submission(null, assignmentId, studentId, null, storagePath, submittedAt);
	}

	public static Submission forTeam(UUID projectId, UUID teamId, String storagePath,
			Instant submittedAt) {
		return new Submission(projectId, null, null, teamId, storagePath, submittedAt);
	}

	public UUID getId() {
		return id;
	}

	public UUID getProjectId() {
		return projectId;
	}

	public UUID getAssignmentId() {
		return assignmentId;
	}

	public UUID getStudentId() {
		return studentId;
	}

	public UUID getTeamId() {
		return teamId;
	}

	public String getStoragePath() {
		return storagePath;
	}

	public Instant getSubmittedAt() {
		return submittedAt;
	}

	public void setStoragePath(String storagePath) {
		this.storagePath = storagePath;
	}

	public void setSubmittedAt(Instant submittedAt) {
		this.submittedAt = submittedAt;
	}
}
