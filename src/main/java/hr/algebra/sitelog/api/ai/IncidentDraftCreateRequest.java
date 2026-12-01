package hr.algebra.sitelog.api.ai;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

/**
 * Body of {@code POST /api/v1/incident-drafts}. The note has no {@code @NotBlank} / {@code @Size}
 * on purpose: a blank or too long note is a well-formed request refused by the rule of
 * {@code IncidentDraftService} (422 with {@code shiftNote} in {@code errors}), the same rule the
 * screen applies, and it is refused before any call to the model.
 */
@Schema(description = "Free-text shift note to turn into an incident draft")
public record IncidentDraftCreateRequest(
		@NotNull(message = "{validation.aiDraft.site.required}")
		@Schema(description = "A site the caller manages", example = "1")
		Long siteId,

		@Schema(description = "The note, English or Croatian, at most sitelog.ai.max-shift-note-length characters",
				example = "Around 10:20 a worker of Kovač Formwork fell from the scaffold on level 3, ambulance called.")
		String shiftNote) {
}
