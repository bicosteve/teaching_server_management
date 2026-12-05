package cz.fit.tsm.dto;

import java.time.Instant;

import cz.fit.tsm.model.ProjectType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record CreateProjectRequest(
		@NotBlank @Size(max = 200) String name,
		@Size(max = 2000) String description,
		@NotNull ProjectType type,
		Instant deadline) {
}
