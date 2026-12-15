package hr.algebra.sitelog.api.ai;

import java.time.OffsetDateTime;
import java.util.List;

import hr.algebra.sitelog.ai.service.IncidentDraftAcceptance;
import hr.algebra.sitelog.api.docs.ApiDocs;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Body of {@code POST /api/v1/incident-drafts/{id}/accept}: what the supervisor signs - normally
 * the values the site manager sent (see {@code GET /{id}}), corrected where needed. As in
 * {@code IncidentRequest}, the four AR2 fields are not {@code @NotBlank}: whether they are
 * required depends on the severity, so a HIGH / CRITICAL acceptance without them is a 422 with
 * the missing fields, not a 400.
 */
@Schema(description = "The reviewed draft and the incident fields the supervisor signs")
public record IncidentDraftAcceptRequest(
		@NotNull(message = "{validation.incident.severity.required}")
		@Schema(description = ApiDocs.SEVERITY_GUIDE, example = "HIGH") Severity severity,

		@NotNull(message = "{validation.incident.category.required}")
		@Schema(example = "FALL_FROM_HEIGHT") IncidentCategory category,

		@Schema(nullable = true, description = "Active crews involved") List<@NotNull Long> affectedCrewIds,

		@NotBlank(message = "{validation.aiDraft.immediateAction.required}")
		@Size(max = 2000, message = "{validation.size.max}")
		@Schema(example = "Area closed, first aid given, ambulance called.") String immediateAction,

		@NotBlank(message = "{validation.incident.title.required}")
		@Size(max = 200, message = "{validation.size.max}")
		@Schema(example = "Fall from scaffold on level 3") String title,

		@NotBlank(message = "{validation.incident.description.required}")
		@Size(max = 5000, message = "{validation.size.max}") String description,

		@NotNull(message = "{validation.incident.occurredAt.required}")
		@Schema(description = "When it happened, with its UTC offset; not in the future",
				example = "2026-11-24T10:20:00+01:00") OffsetDateTime occurredAt,

		@Schema(nullable = true, description = "Optional daily log of the draft's site") Long dailyLogId,

		@Size(max = 5000, message = "{validation.size.max}")
		@Schema(nullable = true, description = "Required for HIGH / CRITICAL") String rootCause,

		@Size(max = 2000, message = "{validation.size.max}")
		@Schema(nullable = true, description = "Required for HIGH / CRITICAL (\"None\" if nobody saw it)") String witnesses,

		@Size(max = 2000, message = "{validation.size.max}")
		@Schema(nullable = true, description = "Required for HIGH / CRITICAL (\"None\" if not needed)") String medicalTreatment,

		@Schema(nullable = true, description = "Required for HIGH / CRITICAL") Boolean authorityNotified) {

	IncidentDraftAcceptance toAcceptance() {
		return new IncidentDraftAcceptance(severity, category, affectedCrewIds, immediateAction, title, description,
				occurredAt == null ? null : occurredAt.toInstant(), dailyLogId, rootCause, witnesses, medicalTreatment,
				authorityNotified);
	}

}
