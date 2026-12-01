package hr.algebra.sitelog.ai.service;

import java.time.ZoneId;
import java.time.ZonedDateTime;

import hr.algebra.sitelog.ai.domain.IncidentDraft;
import hr.algebra.sitelog.ai.domain.IncidentDraftStatus;
import hr.algebra.sitelog.ai.domain.ManualInputReason;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;

/** One row of the draft list / review queue. {@code shiftNoteExcerpt} is at most 120 characters. */
public record IncidentDraftListItem(Long id, Long siteId, String siteCode, String shiftNoteExcerpt, Severity severity,
		IncidentCategory category, IncidentDraftStatus status, ManualInputReason manualInputReason,
		String createdByName, ZonedDateTime createdAt) {

	static final int EXCERPT_LENGTH = 120;

	static IncidentDraftListItem of(IncidentDraft draft, ZoneId zone) {
		return new IncidentDraftListItem(draft.getId(), draft.getSite().getId(), draft.getSite().getCode(),
				excerpt(draft.getShiftNote()), draft.getSeverity(), draft.getCategory(), draft.getStatus(),
				draft.getManualInputReason(), draft.getCreatedBy().getFullName(), draft.getCreatedAt().atZone(zone));
	}

	static String excerpt(String note) {
		String flat = note.strip().replaceAll("\\s+", " ");
		return flat.length() <= EXCERPT_LENGTH ? flat : flat.substring(0, EXCERPT_LENGTH - 1).strip() + "…";
	}

}
