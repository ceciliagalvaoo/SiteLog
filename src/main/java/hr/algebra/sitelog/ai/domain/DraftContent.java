package hr.algebra.sitelog.ai.domain;

import java.time.Instant;
import java.util.List;

import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;

/**
 * The human-edited values of a draft, as {@link IncidentDraft#edit} stores them: the four
 * proposal fields (crews by name, see {@link CrewNamesConverter}) and the incident fields the site
 * manager fills in (title, description, when, optional daily log of the site and the four AR2
 * fields). Every value may be null: a draft may be saved half done.
 */
public record DraftContent(Severity severity, IncidentCategory category, List<String> affectedCrewNames,
		String immediateAction, String title, String description, Instant occurredAt, Long dailyLogId,
		String rootCause, String witnesses, String medicalTreatment, Boolean authorityNotified) {

	public DraftContent {
		affectedCrewNames = affectedCrewNames == null ? List.of() : List.copyOf(affectedCrewNames);
	}

}
