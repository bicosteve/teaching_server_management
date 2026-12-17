package cz.fit.tsm.dto;

/**
 * The outcome of processing a single student row during CSV import.
 */
public enum ImportOutcome {
    /** New user created and enrolled. */
    CREATED,
    /** Existing user updated (name/login/status) and newly enrolled. */
    UPDATED_ENROLLED,
    /** Existing user updated; was already enrolled in the course. */
    UPDATED_ALREADY_ENROLLED,
    /** User already present and already enrolled; no change. */
    ALREADY_ENROLLED,
    /** Row validated and queued, awaiting admin approval before it is applied. */
    PENDING,
    /** Row rejected (validation failure or a conflict such as a taken login). */
    ERROR
}
