package hr.algebra.sitelog.ai.service;

import java.time.Instant;
import java.util.List;

import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;
import hr.algebra.sitelog.incident.service.IncidentCommand;

/**
 * What the supervisor signs with "Sign and create incident": the reviewed draft fields plus
 * the incident fields a shift note does not give (title, description, when, optional daily
 * log) and, for HIGH / CRITICAL, the four AR2 fields. The incident is created from exactly these
 * values ({@link #toIncidentCommand()}), never from the stored AI output.
 */
public record IncidentDraftAcceptance(Severity severity, IncidentCategory category, List<Long> affectedCrewIds,
		String immediateAction, String title, String description, Instant occurredAt, Long dailyLogId,
		String rootCause, String witnesses, String medicalTreatment, Boolean authorityNotified) {

	public IncidentDraftAcceptance {
		affectedCrewIds = affectedCrewIds == null ? List.of() : List.copyOf(affectedCrewIds);
		immediateAction = strip(immediateAction);
		title = strip(title);
		description = strip(description);
	}

	/** The draft part, written back to the draft so it records what was signed. */
	public IncidentDraftEdit edit() {
		return new IncidentDraftEdit(severity, category, affectedCrewIds, immediateAction);
	}

	public IncidentCommand toIncidentCommand() {
		return new IncidentCommand(occurredAt, title, description, severity, category, dailyLogId, affectedCrewIds,
				rootCause, witnesses, medicalTreatment, authorityNotified);
	}

	private static String strip(String value) {
		return value == null || value.isBlank() ? null : value.strip();
	}

}
