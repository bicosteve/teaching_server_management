package cz.fit.tsm.model;

public enum UserStatus {
	/** Transitional state: the student was marked for removal by an F2 re-import diff
	 * but is NOT yet deleted. A separate confirmed DELETE_STUDENTS operation (F5)
	 * performs the actual account deletion and deactivation.
	 * Cannot log in — isEnabled() requires ACTIVE. */
	MARKED_FOR_REMOVAL,
	ACTIVE,
	INACTIVE,
	PENDING
}
