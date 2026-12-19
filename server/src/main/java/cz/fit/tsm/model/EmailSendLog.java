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
 * A per-recipient send record (F6): for one student in one approved import batch,
 * whether their set-password-link email was {@code SENT} or {@code FAILED}, and why.
 * Keyed by {@code operationId} (the import op), it is read back per batch by the
 * teacher's send-status window. Not an audit trail — rows cascade away with their
 * operation. {@code email} is nullable because a {@code noEmail} failure has no address.
 */
@Entity
@Table(name = "email_send_log")
public class EmailSendLog {

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@Column(name = "operation_id", nullable = false)
	private UUID operationId;

	@Column(nullable = false)
	private String login;

	@Column
	private String email;

	@Column(nullable = false)
	private String status;

	@Column
	private String error;

	@Column(name = "sent_at", nullable = false)
	private Instant sentAt;

	protected EmailSendLog() {
	}

	public EmailSendLog(UUID operationId, String login, String email, String status, String error) {
		this.operationId = operationId;
		this.login = login;
		this.email = email;
		this.status = status;
		this.error = error;
		this.sentAt = Instant.now();
	}

	public UUID getId() {
		return id;
	}

	public UUID getOperationId() {
		return operationId;
	}

	public String getLogin() {
		return login;
	}

	public String getEmail() {
		return email;
	}

	public String getStatus() {
		return status;
	}

	public String getError() {
		return error;
	}

	public Instant getSentAt() {
		return sentAt;
	}
}
