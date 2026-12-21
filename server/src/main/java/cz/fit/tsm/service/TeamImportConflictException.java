package cz.fit.tsm.service;

/** An import would assign a member to a different provisioned team in the course. */
public class TeamImportConflictException extends RuntimeException {
	public TeamImportConflictException() {
		super("operation.skipped.memberAlreadyTeamed");
	}
}
