package cz.fit.tsm.dto;

import java.time.Instant;
import java.util.UUID;

import cz.fit.tsm.model.Assignment;

/**
 * Minimal view of an {@link Assignment} for the teacher UI.
 */
public record AssignmentResponse(
		UUID id,
		UUID courseId,
		String name,
		String description,
		Instant deadline) {

	public static AssignmentResponse from(Assignment assignment) {
		return new AssignmentResponse(
				assignment.getId(),
				assignment.getCourseId(),
				assignment.getName(),
				assignment.getDescription(),
				assignment.getDeadline());
	}
}
