package hr.algebra.sitelog.ai.service;

import java.time.ZonedDateTime;
import java.util.List;

import hr.algebra.sitelog.ai.domain.IncidentDraftStatus;
import hr.algebra.sitelog.ai.domain.ManualInputReason;
import hr.algebra.sitelog.crew.service.CrewOption;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;

/**
 * One draft for the result screen, the supervisor's review form and {@code GET
 * /api/v1/incident-drafts/{id}}.
 *
 * @param affectedCrewNames the crew names stored on the draft
 * @param affectedCrews the same crews resolved to the currently active crews (pre-selected in
 * the review form); a name that no longer matches an active crew is only in
 * {@code affectedCrewNames}
 * @param manualInputReason why the draft needs manual input ({@code null} when PENDING_REVIEW
 * or when a decided draft never needed it)
 * @param incidentId the incident created from it, only when ACCEPTED
 */
public record IncidentDraftView(Long id, Long siteId, String siteCode, String siteName, String shiftNote,
		Severity severity, IncidentCategory category, List<String> affectedCrewNames, List<CrewOption> affectedCrews,
		String immediateAction, String rationale, IncidentDraftStatus status, ManualInputReason manualInputReason,
		String createdByName, ZonedDateTime createdAt, String reviewedByName, ZonedDateTime reviewedAt,
		Long incidentId) {

	/** The supervisor may still edit, sign or reject it. */
	public boolean open() {
		return status.isOpen();
	}

	/** The provider gave no answer: the screen says so and offers the manual form. */
	public boolean providerFailed() {
		return manualInputReason != null && manualInputReason.isProviderFailure();
	}

	/** Message key of the manual-input reason, e.g. {@code aiDraft.manualReason.TIMEOUT}. */
	public String manualInputMessageKey() {
		return manualInputReason == null ? null : "aiDraft.manualReason." + manualInputReason.name();
	}

}
