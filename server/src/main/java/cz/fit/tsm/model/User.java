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
@Table(name = "users")
public class User {

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@Column(name = "first_name", nullable = false)
	private String firstName;

	@Column(name = "last_name", nullable = false)
	private String lastName;

	@Column(nullable = false, unique = true)
	private String email;

	@Column(name = "password_hash", nullable = false)
	private String passwordHash;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false)
	private UserRole role;

	@Column(nullable = false, unique = true)
	private String username;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false)
	private UserStatus status;

	@Column(name = "admission_number")
	private String admissionNumber;

	@Column(name = "since_when")
	private String sinceWhen;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	protected User() {
	}

	public User(String firstName, String lastName, String email, String passwordHash, UserRole role,
			String username, UserStatus status) {
		this(firstName, lastName, email, passwordHash, role, username, status, null, null);
	}

	public User(String firstName, String lastName, String email, String passwordHash, UserRole role,
			String username, UserStatus status, String admissionNumber, String sinceWhen) {
		this.firstName = firstName;
		this.lastName = lastName;
		this.email = email;
		this.passwordHash = passwordHash;
		this.role = role;
		this.username = username;
		this.status = status;
		this.admissionNumber = admissionNumber;
		this.sinceWhen = sinceWhen;
		this.createdAt = Instant.now();
	}

	public UUID getId() {
		return id;
	}

	public String getFirstName() {
		return firstName;
	}

	public String getLastName() {
		return lastName;
	}

	public String getEmail() {
		return email;
	}

	public String getPasswordHash() {
		return passwordHash;
	}

	public UserRole getRole() {
		return role;
	}

	public String getUsername() {
		return username;
	}

	public UserStatus getStatus() {
		return status;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public String getAdmissionNumber() {
		return admissionNumber;
	}

	public String getSinceWhen() {
		return sinceWhen;
	}

	/**
	 * Updates the editable profile fields during a student CSV re-import.
	 */
	public void updateProfile(String firstName, String lastName, String username, String email, String sinceWhen) {
		this.firstName = firstName;
		this.lastName = lastName;
		this.username = username;
		this.email = email;
		this.sinceWhen = sinceWhen;
	}

	/** Marks the user ACTIVE, e.g. when an inactive student is re-imported. */
	public void activate() {
		this.status = UserStatus.ACTIVE;
	}

	/** Marks the user INACTIVE, e.g. when a DELETE_STUDENTS operation confirms their OS account was deleted. */
	public void deactivate() {
		this.status = UserStatus.INACTIVE;
	}

	/** Marks the user for removal (F5): a removed-by-re-import student awaiting confirmed deletion. Cannot log in (isEnabled() requires ACTIVE). */
	public void markForRemoval() {
		this.status = UserStatus.MARKED_FOR_REMOVAL;
	}

	/**
	 * Replaces the stored password hash. Used when a student sets their own
	 * password via a one-time set-password token (PR #18 C3); the caller is
	 * responsible for passing an already-encoded (BCrypt) hash.
	 */
	public void setPasswordHash(String passwordHash) {
		this.passwordHash = passwordHash;
	}
}
