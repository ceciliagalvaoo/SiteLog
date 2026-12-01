package hr.algebra.sitelog.ai.service;

import java.util.List;

import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;

/**
 * The supervisor's correction of the four proposed fields of a draft ("Save draft"). Any field
 * may be empty: a draft with severity, category and immediate action becomes PENDING_REVIEW,
 * otherwise it stays (or becomes) NEEDS_MANUAL_INPUT.
 * @param affectedCrewIds ids of crews (active, or already named on the draft)
 */
public record IncidentDraftEdit(Severity severity, IncidentCategory category, List<Long> affectedCrewIds,
		String immediateAction) {

	public IncidentDraftEdit {
		affectedCrewIds = affectedCrewIds == null ? List.of() : List.copyOf(affectedCrewIds);
		immediateAction = immediateAction == null || immediateAction.isBlank() ? null : immediateAction.strip();
	}

	/** Severity, category and immediate action are all there. */
	public boolean complete() {
		return severity != null && category != null && immediateAction != null;
	}

}
