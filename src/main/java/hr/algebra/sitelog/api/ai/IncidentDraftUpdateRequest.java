package hr.algebra.sitelog.api.ai;

import java.util.List;

import hr.algebra.sitelog.ai.service.IncidentDraftEdit;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Body of {@code PUT /api/v1/incident-drafts/{id}}: the supervisor's correction of the four
 * proposed fields. Every field may be null (the draft then stays NEEDS_MANUAL_INPUT).
 */
@Schema(description = "Correction of the proposed fields of a draft")
public record IncidentDraftUpdateRequest(
		@Schema(nullable = true, example = "HIGH") Severity severity,

		@Schema(nullable = true, example = "FALL_FROM_HEIGHT") IncidentCategory category,

		@Schema(nullable = true, description = "Active crews (or crews already named on the draft)")
		List<@NotNull Long> affectedCrewIds,

		@Size(max = 2000, message = "{validation.size.max}")
		@Schema(nullable = true, example = "Area closed, first aid given, ambulance called.")
		String immediateAction) {

	IncidentDraftEdit toEdit() {
		return new IncidentDraftEdit(severity, category, affectedCrewIds, immediateAction);
	}

}
