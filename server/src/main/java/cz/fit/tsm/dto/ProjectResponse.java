package cz.fit.tsm.dto;

import java.util.UUID;

import cz.fit.tsm.model.Project;

/**
 * Minimal view of a {@link Project} for the teacher UI and REST surface (F7).
 */
public record ProjectResponse(
		UUID id,
		UUID courseId,
		String name,
		String type,
		String status) {

	public static ProjectResponse from(Project project) {
		return new ProjectResponse(
				project.getId(),
				project.getCourseId(),
				project.getName(),
				project.getType(),
				project.getStatus());
	}
}
