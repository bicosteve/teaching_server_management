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
 * An append-only audit entry (F15): records that an operation was
 * <em>generated</em> (admin-approved) or <em>confirmed</em> (client reported a
 * COMPLETED run). {@code action} is a short human-readable string; {@code userId}
 * is the actor. Rows are never updated or deleted by the application.
 */
@Entity
@Table(name = "audit_logs")
public class AuditLog {

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@Column(name = "user_id", nullable = false)
	private UUID userId;

	@Column(nullable = false)
	private String action;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	protected AuditLog() {
	}

	public AuditLog(UUID userId, String action) {
		this.userId = userId;
		this.action = action;
		this.createdAt = Instant.now();
	}

	public UUID getId() {
		return id;
	}

	public UUID getUserId() {
		return userId;
	}

	public String getAction() {
		return action;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}
}
