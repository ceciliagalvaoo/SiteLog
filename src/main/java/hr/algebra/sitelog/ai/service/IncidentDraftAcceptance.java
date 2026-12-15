package hr.algebra.sitelog.ai.service;

import java.time.Instant;
import java.util.List;

import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;
import hr.algebra.sitelog.incident.service.IncidentCommand;

/**
 * What the supervisor signs with "Sign and create incident": the reviewed draft - normally what
 * the site manager sent, corrected where needed - including the incident fields and, for HIGH /
 * CRITICAL, the four AR2 fields. The incident is created from exactly these values
 * ({@link #toIncidentCommand()}), never from the stored AI output.
 */
public record IncidentDraftAcceptance(Severity severity, IncidentCategory category, List<Long> affectedCrewIds,
		String immediateAction, String title, String description, Instant occurredAt, Long dailyLogId,
		String rootCause, String witnesses, String medicalTreatment, Boolean authorityNotified) {

	public IncidentDraftAcceptance {
		affectedCrewIds = affectedCrewIds == null ? List.of() : List.copyOf(affectedCrewIds);
		immediateAction = IncidentDraftEdit.strip(immediateAction);
		title = IncidentDraftEdit.strip(title);
		description = IncidentDraftEdit.strip(description);
	}

	/** The same values as a draft edit, written back to the draft so it records what was signed. */
	public IncidentDraftEdit edit() {
		return new IncidentDraftEdit(severity, category, affectedCrewIds, immediateAction, title, description,
				occurredAt, dailyLogId, rootCause, witnesses, medicalTreatment, authorityNotified);
	}

	public IncidentCommand toIncidentCommand() {
		return new IncidentCommand(occurredAt, title, description, severity, category, dailyLogId, affectedCrewIds,
				rootCause, witnesses, medicalTreatment, authorityNotified);
	}

}
