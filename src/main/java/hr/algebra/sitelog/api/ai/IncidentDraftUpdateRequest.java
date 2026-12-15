package hr.algebra.sitelog.api.ai;

import java.time.OffsetDateTime;
import java.util.List;

import hr.algebra.sitelog.ai.service.IncidentDraftEdit;
import hr.algebra.sitelog.api.docs.ApiDocs;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Body of {@code PUT /api/v1/incident-drafts/{id}} ("Save draft") and the optional body of
 * {@code POST .../submit} ("Send to supervisor"): every value a person can set on a draft. The
 * whole draft is replaced (PUT): a field left out is stored empty. Nothing is required here; the
 * rules of sending (required fields, the AR2 fields for HIGH / CRITICAL, no future date) are
 * checked by {@code IncidentDraftReviewService.submit} and answered with 422.
 */
@Schema(description = "Values of a draft: the proposal fields and the incident fields")
public record IncidentDraftUpdateRequest(
		@Schema(nullable = true, description = ApiDocs.SEVERITY_GUIDE, example = "HIGH") Severity severity,

		@Schema(nullable = true, example = "FALL_FROM_HEIGHT") IncidentCategory category,

		@Schema(nullable = true, description = "Active crews (or crews already named on the draft)")
		List<@NotNull Long> affectedCrewIds,

		@Size(max = 2000, message = "{validation.size.max}")
		@Schema(nullable = true, example = "Area closed, first aid given, ambulance called.")
		String immediateAction,

		@Size(max = 200, message = "{validation.size.max}")
		@Schema(nullable = true, example = "Fall from scaffold on level 3") String title,

		@Size(max = 5000, message = "{validation.size.max}")
		@Schema(nullable = true) String description,

		@Schema(nullable = true, description = "When it happened, with its UTC offset; not in the future when sent",
				example = "2026-11-24T10:20:00+01:00") OffsetDateTime occurredAt,

		@Schema(nullable = true, description = "Optional daily log of the draft's site") Long dailyLogId,

		@Size(max = 5000, message = "{validation.size.max}")
		@Schema(nullable = true, description = "Required for HIGH / CRITICAL to send or sign") String rootCause,

		@Size(max = 2000, message = "{validation.size.max}")
		@Schema(nullable = true, description = "Required for HIGH / CRITICAL to send or sign (\"None\" if nobody saw it)")
		String witnesses,

		@Size(max = 2000, message = "{validation.size.max}")
		@Schema(nullable = true, description = "Required for HIGH / CRITICAL to send or sign (\"None\" if not needed)")
		String medicalTreatment,

		@Schema(nullable = true, description = "Required for HIGH / CRITICAL to send or sign") Boolean authorityNotified) {

	IncidentDraftEdit toEdit() {
		return new IncidentDraftEdit(severity, category, affectedCrewIds, immediateAction, title, description,
				occurredAt == null ? null : occurredAt.toInstant(), dailyLogId, rootCause, witnesses, medicalTreatment,
				authorityNotified);
	}

}
