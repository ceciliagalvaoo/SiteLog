package hr.algebra.sitelog.api.incident;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Body of {@code POST .../corrective-actions/{id}/done}. */
@Schema(description = "Mark a corrective action as done on the incident version the caller read, saying what was done")
public record CorrectiveActionDoneRequest(
		@NotNull(message = "{validation.version.required}")
		@Schema(description = "Version of the incident the client last read", example = "3")
		Long incidentVersion,
		@NotBlank(message = "{validation.correctiveAction.completionNote.required}")
		@Size(max = 2000, message = "{validation.size.max}")
		@Schema(description = "What was done to complete the action (required, at most 2000 characters)",
				example = "Edge protection reinstalled on level 3 and checked by the site manager.")
		String completionNote) {
}
