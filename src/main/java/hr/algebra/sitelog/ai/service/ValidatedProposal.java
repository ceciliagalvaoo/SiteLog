package hr.algebra.sitelog.ai.service;

import java.util.List;

import hr.algebra.sitelog.ai.domain.IncidentDraft;
import hr.algebra.sitelog.ai.domain.ManualInputReason;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;

/**
 * What {@link IncidentDraftProposalValidator} kept of a proposal: only allowed values and known
 * crews. {@code reason == null} means the proposal is complete; otherwise the draft records that
 * reason (shown to the site manager, who completes it) and whatever fields could be salvaged.
 */
public record ValidatedProposal(Severity severity, IncidentCategory category, List<CrewSummary> crews,
		String immediateAction, String rationale, ManualInputReason reason) {

	/** No proposal at all (provider failure or unreadable answer). */
	public static ValidatedProposal failed(ManualInputReason reason) {
		return new ValidatedProposal(null, null, List.of(), null, null, reason);
	}

	public boolean complete() {
		return reason == null;
	}

	/** Writes the result into a new draft (it stays MANAGER_REVIEW: the site manager reviews it first). */
	public void applyTo(IncidentDraft draft) {
		List<String> crewNames = crews.stream().map(CrewSummary::name).toList();
		draft.recordAiProposal(severity, category, crewNames, immediateAction, rationale, reason);
	}

}
