package hr.algebra.sitelog.api.ai;

import java.time.OffsetDateTime;

import hr.algebra.sitelog.ai.domain.IncidentDraftStatus;
import hr.algebra.sitelog.ai.domain.ManualInputReason;
import hr.algebra.sitelog.ai.service.IncidentDraftListItem;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;
import io.swagger.v3.oas.annotations.media.Schema;

/** One row of the draft list (the note shortened to 120 characters). */
@Schema(description = "Incident draft in a list")
public record IncidentDraftSummaryResponse(Long id, Long siteId, String siteCode, String shiftNoteExcerpt,
		@Schema(nullable = true) Severity severity, @Schema(nullable = true) IncidentCategory category,
		IncidentDraftStatus status, @Schema(nullable = true) ManualInputReason manualInputReason,
		String createdByName, OffsetDateTime createdAt) {

	static IncidentDraftSummaryResponse of(IncidentDraftListItem item) {
		return new IncidentDraftSummaryResponse(item.id(), item.siteId(), item.siteCode(), item.shiftNoteExcerpt(),
				item.severity(), item.category(), item.status(), item.manualInputReason(), item.createdByName(),
				item.createdAt().toOffsetDateTime());
	}

}
