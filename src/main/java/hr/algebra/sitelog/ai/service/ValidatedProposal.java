package hr.algebra.sitelog.ai.service;

import java.util.List;

import hr.algebra.sitelog.ai.domain.IncidentDraft;
import hr.algebra.sitelog.ai.domain.ManualInputReason;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;

/**
 * What {@link IncidentDraftProposalValidator} kept of a proposal: only allowed values and known
 * crews. {@code reason == null} means the proposal is complete (PENDING_REVIEW); otherwise the
 * draft is NEEDS_MANUAL_INPUT with that reason and whatever fields could be salvaged.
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

	/** Writes the result into a new draft: PENDING_REVIEW when complete, NEEDS_MANUAL_INPUT otherwise. */
	public void applyTo(IncidentDraft draft) {
		List<String> crewNames = crews.stream().map(CrewSummary::name).toList();
		if (complete()) {
			draft.propose(severity, category, crewNames, immediateAction, rationale);
		}
		else {
			draft.needsManualInput(reason, severity, category, crewNames, immediateAction, rationale);
		}
	}

}
