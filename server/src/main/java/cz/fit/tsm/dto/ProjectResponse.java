package cz.fit.tsm.dto;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

import cz.fit.tsm.model.Project;
import cz.fit.tsm.model.ProjectStatus;
import cz.fit.tsm.model.ProjectType;

public record ProjectResponse(
		UUID id,
		String name,
		String description,
		ProjectType type,
		Instant deadline,
		ProjectStatus status) {

	private static final DateTimeFormatter DEADLINE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

	public static ProjectResponse from(Project project) {
		return new ProjectResponse(
				project.getId(),
				project.getName(),
				project.getDescription(),
				project.getType(),
				project.getDeadline(),
				project.getStatus());
	}

	// The page works with local date-times; we use the server's zone both ways so it round-trips.
	public LocalDateTime deadlineLocal() {
		return deadline == null ? null : LocalDateTime.ofInstant(deadline, ZoneId.systemDefault());
	}

	public String deadlineText() {
		LocalDateTime local = deadlineLocal();
		return local == null ? "" : DEADLINE_FORMAT.format(local);
	}

	public String statusSeverity() {
		return switch (status) {
			case PENDING -> "warn";
			case APPROVED -> "info";
			case SYNCED -> "success";
			case REJECTED, FAILED -> "danger";
		};
	}

	public String statusTooltipKey() {
		return "project.status." + status.name();
	}

	public String typeKey() {
		return "project.type." + type.name();
	}
}
