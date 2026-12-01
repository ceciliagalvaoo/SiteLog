package hr.algebra.sitelog.api.ai;

import java.time.OffsetDateTime;
import java.util.List;

import hr.algebra.sitelog.ai.domain.IncidentDraftStatus;
import hr.algebra.sitelog.ai.domain.ManualInputReason;
import hr.algebra.sitelog.ai.service.IncidentDraftView;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * One incident draft. {@code severity}, {@code category}, {@code immediateAction} are null when
 * the model gave no usable value ({@code status} NEEDS_MANUAL_INPUT, {@code manualInputReason}
 * says why). {@code incidentId} is set only when ACCEPTED.
 */
@Schema(description = "AI incident draft: a proposal waiting for a safety supervisor, never an incident by itself")
public record IncidentDraftResponse(Long id, Long siteId, String siteCode, String siteName, String shiftNote,
		@Schema(nullable = true) Severity severity, @Schema(nullable = true) IncidentCategory category,
		@Schema(description = "Crew names as stored on the draft") List<String> affectedCrewNames,
		@Schema(description = "The same crews resolved to active crews") List<Crew> affectedCrews,
		@Schema(nullable = true) String immediateAction,
		@Schema(nullable = true, description = "The model's short explanation") String rationale,
		IncidentDraftStatus status, @Schema(nullable = true) ManualInputReason manualInputReason,
		String createdByName, OffsetDateTime createdAt, @Schema(nullable = true) String reviewedByName,
		@Schema(nullable = true) OffsetDateTime reviewedAt, @Schema(nullable = true) Long incidentId) {

	/** An affected crew resolved to the crew list. */
	public record Crew(Long id, String name, String trade) {
	}

	static IncidentDraftResponse of(IncidentDraftView draft) {
		return new IncidentDraftResponse(draft.id(), draft.siteId(), draft.siteCode(), draft.siteName(),
				draft.shiftNote(), draft.severity(), draft.category(), draft.affectedCrewNames(),
				draft.affectedCrews().stream().map(crew -> new Crew(crew.id(), crew.name(), crew.trade())).toList(),
				draft.immediateAction(), draft.rationale(), draft.status(), draft.manualInputReason(),
				draft.createdByName(), draft.createdAt().toOffsetDateTime(), draft.reviewedByName(),
				draft.reviewedAt() == null ? null : draft.reviewedAt().toOffsetDateTime(), draft.incidentId());
	}

}
