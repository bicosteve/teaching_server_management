package cz.fit.tsm.dto;

import java.time.Instant;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Request body for creating a team-project in a course (F7). Carries the
 * project name and a required deadline; the type (TEAM) is implied by the
 * endpoint.
 */
public record CreateProjectRequest(
		@NotBlank @Size(max = 200) String name,
		@NotNull Instant deadline) {
}
