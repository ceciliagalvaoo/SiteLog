package hr.algebra.sitelog.api.ai;

import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.List;

import hr.algebra.sitelog.ai.domain.IncidentDraftStatus;
import hr.algebra.sitelog.ai.domain.ManualInputReason;
import hr.algebra.sitelog.ai.service.IncidentDraftView;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * One incident draft. {@code severity}, {@code category}, {@code affectedCrewNames} and
 * {@code immediateAction} are the current values (as the site manager and the supervisor edited
 * them); {@code aiProposal} is what the model originally proposed, never changed. Any value may be
 * null while the draft is open ({@code manualInputReason} says why the AI could not fill it in).
 * {@code incidentId} is set only when ACCEPTED.
 */
@Schema(description = "AI incident draft: a proposal reviewed by the site manager, then by a safety supervisor; "
		+ "never an incident by itself")
public record IncidentDraftResponse(Long id, Long siteId, String siteCode, String siteName, String shiftNote,
		@Schema(nullable = true) Severity severity, @Schema(nullable = true) IncidentCategory category,
		@Schema(description = "Crew names as stored on the draft") List<String> affectedCrewNames,
		@Schema(description = "The same crews resolved to active crews") List<Crew> affectedCrews,
		@Schema(nullable = true) String immediateAction,
		@Schema(nullable = true, description = "The model's short explanation") String rationale,
		@Schema(description = "MANAGER_REVIEW: with the site manager, not sent yet; PENDING_REVIEW / "
				+ "NEEDS_MANUAL_INPUT: sent, waiting for a safety supervisor; ACCEPTED / REJECTED: decided by "
				+ "the supervisor; DISCARDED: withdrawn by the site manager before sending")
		IncidentDraftStatus status,
		@Schema(nullable = true, description = "Why the AI could not give a complete proposal")
		ManualInputReason manualInputReason,
		@Schema(description = "What the model proposed when the draft was created") AiProposal aiProposal,
		@Schema(nullable = true) String title, @Schema(nullable = true) String description,
		@Schema(nullable = true) OffsetDateTime occurredAt, @Schema(nullable = true) Long dailyLogId,
		@Schema(nullable = true) String rootCause, @Schema(nullable = true) String witnesses,
		@Schema(nullable = true) String medicalTreatment, @Schema(nullable = true) Boolean authorityNotified,
		String createdByName, OffsetDateTime createdAt,
		@Schema(nullable = true, description = "Site manager who sent it to the supervisors") String submittedByName,
		@Schema(nullable = true) OffsetDateTime submittedAt,
		@Schema(nullable = true, description = "Who closed it: the supervisor, or the site manager for DISCARDED")
		String reviewedByName,
		@Schema(nullable = true) OffsetDateTime reviewedAt, @Schema(nullable = true) Long incidentId) {

	/** An affected crew resolved to the crew list. */
	public record Crew(Long id, String name, String trade) {
	}

	/** The model's original proposal. */
	public record AiProposal(@Schema(nullable = true) Severity severity,
			@Schema(nullable = true) IncidentCategory category, List<String> affectedCrewNames,
			@Schema(nullable = true) String immediateAction) {
	}

	static IncidentDraftResponse of(IncidentDraftView draft) {
		IncidentDraftView.Details details = draft.details();
		IncidentDraftView.AiProposal ai = draft.ai();
		return new IncidentDraftResponse(draft.id(), draft.siteId(), draft.siteCode(), draft.siteName(),
				draft.shiftNote(), draft.severity(), draft.category(), draft.affectedCrewNames(),
				draft.affectedCrews().stream().map(crew -> new Crew(crew.id(), crew.name(), crew.trade())).toList(),
				draft.immediateAction(), draft.rationale(), draft.status(), draft.manualInputReason(),
				new AiProposal(ai.severity(), ai.category(), ai.affectedCrewNames(), ai.immediateAction()),
				details.title(), details.description(), offset(details.occurredAt()), details.dailyLogId(),
				details.rootCause(), details.witnesses(), details.medicalTreatment(), details.authorityNotified(),
				draft.createdByName(), offset(draft.createdAt()), draft.submittedByName(), offset(draft.submittedAt()),
				draft.reviewedByName(), offset(draft.reviewedAt()), draft.incidentId());
	}

	private static OffsetDateTime offset(ZonedDateTime time) {
		return time == null ? null : time.toOffsetDateTime();
	}

}
