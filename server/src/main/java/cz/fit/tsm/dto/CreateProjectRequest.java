package cz.fit.tsm.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Request body for creating a team-project in a course (F7). Carries only the
 * project name; the type (TEAM) is implied by the endpoint.
 */
public record CreateProjectRequest(
		@NotBlank @Size(max = 200) String name) {
}
