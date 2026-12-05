package cz.fit.tsm.model;

// Same values as the CHECK constraint on projects.status in init-db.sql.
public enum ProjectStatus {
	PENDING,
	APPROVED,
	REJECTED,
	SYNCED,
	FAILED
}
