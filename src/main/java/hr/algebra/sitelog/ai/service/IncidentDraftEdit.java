package hr.algebra.sitelog.ai.service;

import java.time.Instant;
import java.util.List;

import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;
import hr.algebra.sitelog.incident.service.IncidentCommand;

/**
 * Every value a person can set on a draft - the site manager in MANAGER_REVIEW, the supervisor
 * once it is sent ("Save draft", "Send to supervisor", "Sign"): the four proposal fields and the
 * incident fields (title, description, when, optional daily log, the four AR2 fields). Any field
 * may be empty when the draft is only saved; sending and signing check them
 * ({@link IncidentDraftReviewService}). Blank text becomes {@code null}.
 * @param affectedCrewIds ids of crews (active, or already named on the draft)
 */
public record IncidentDraftEdit(Severity severity, IncidentCategory category, List<Long> affectedCrewIds,
		String immediateAction, String title, String description, Instant occurredAt, Long dailyLogId,
		String rootCause, String witnesses, String medicalTreatment, Boolean authorityNotified) {

	public IncidentDraftEdit {
		affectedCrewIds = affectedCrewIds == null ? List.of() : List.copyOf(affectedCrewIds);
		immediateAction = strip(immediateAction);
		title = strip(title);
		description = strip(description);
		rootCause = strip(rootCause);
		witnesses = strip(witnesses);
		medicalTreatment = strip(medicalTreatment);
	}

	/** Only the four proposal fields; the incident fields stay empty. */
	public static IncidentDraftEdit proposal(Severity severity, IncidentCategory category, List<Long> affectedCrewIds,
			String immediateAction) {
		return new IncidentDraftEdit(severity, category, affectedCrewIds, immediateAction, null, null, null, null, null,
				null, null, null);
	}

	/** The incident these values describe (the AR2 rules are applied by {@code IncidentService}). */
	public IncidentCommand toIncidentCommand() {
		return new IncidentCommand(occurredAt, title, description, severity, category, dailyLogId, affectedCrewIds,
				rootCause, witnesses, medicalTreatment, authorityNotified);
	}

	static String strip(String value) {
		return value == null || value.isBlank() ? null : value.strip();
	}

}
