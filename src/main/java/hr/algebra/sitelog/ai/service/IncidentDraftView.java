package hr.algebra.sitelog.ai.service;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import hr.algebra.sitelog.ai.domain.IncidentDraftStatus;
import hr.algebra.sitelog.ai.domain.ManualInputReason;
import hr.algebra.sitelog.crew.service.CrewOption;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;

/**
 * One draft for the draft screen (manager form, supervisor review form, read-only view) and
 * {@code GET /api/v1/incident-drafts/{id}}.
 *
 * <p>{@code severity}, {@code category}, {@code affectedCrewNames} and {@code immediateAction}
 * are the <b>current</b> values (as edited by the site manager / supervisor); {@link #ai()} holds
 * what the model originally proposed, so a screen can show "AI proposed X, set to Y".
 *
 * @param affectedCrewNames the crew names stored on the draft
 * @param affectedCrews the same crews resolved to the currently active crews (pre-selected in
 * the forms); a name that no longer matches an active crew is only in {@code affectedCrewNames}
 * @param rationale the model's explanation (part of the AI's proposal, never edited)
 * @param manualInputReason why the AI could not give a complete proposal, or {@code null}
 * @param details the incident fields the site manager filled in
 * @param submittedByName who sent it to the supervisors ({@code null} while MANAGER_REVIEW or DISCARDED)
 * @param reviewedByName who closed it: the supervisor, or the manager for DISCARDED
 * @param incidentId the incident created from it, only when ACCEPTED
 */
public record IncidentDraftView(Long id, Long siteId, String siteCode, String siteName, String shiftNote,
		Severity severity, IncidentCategory category, List<String> affectedCrewNames, List<CrewOption> affectedCrews,
		String immediateAction, String rationale, IncidentDraftStatus status, ManualInputReason manualInputReason,
		String createdByName, ZonedDateTime createdAt, String reviewedByName, ZonedDateTime reviewedAt,
		Long incidentId, AiProposal ai, Details details, String submittedByName, ZonedDateTime submittedAt) {

	/** What the model proposed when the draft was created; never changed afterwards. */
	public record AiProposal(Severity severity, IncidentCategory category, List<String> affectedCrewNames,
			String immediateAction) {

		public AiProposal {
			affectedCrewNames = affectedCrewNames == null ? List.of() : List.copyOf(affectedCrewNames);
		}

		public static final AiProposal NONE = new AiProposal(null, null, List.of(), null);

	}

	/** The incident fields of the draft (title, when, description, daily log, the AR2 fields). */
	public record Details(String title, String description, ZonedDateTime occurredAt, Long dailyLogId,
			String rootCause, String witnesses, String medicalTreatment, Boolean authorityNotified) {

		public static final Details NONE = new Details(null, null, null, null, null, null, null, null);

	}

	public IncidentDraftView {
		ai = ai == null ? AiProposal.NONE : ai;
		details = details == null ? Details.NONE : details;
	}

	/** Not closed yet (with the site manager or with the supervisor). */
	public boolean open() {
		return status.isOpen();
	}

	/** MANAGER_REVIEW: the site manager corrects it; not sent to the supervisors yet. */
	public boolean withManager() {
		return status.isWithManager();
	}

	/** Sent: the supervisor may still edit, sign or reject it. */
	public boolean withSupervisor() {
		return status.isWithSupervisor();
	}

	/** The provider gave no answer: the screen says so and offers the manual form. */
	public boolean providerFailed() {
		return manualInputReason != null && manualInputReason.isProviderFailure();
	}

	/** Message key of the manual-input reason, e.g. {@code aiDraft.manualReason.TIMEOUT}. */
	public String manualInputMessageKey() {
		return manualInputReason == null ? null : "aiDraft.manualReason." + manualInputReason.name();
	}

	public boolean severityChanged() {
		return !Objects.equals(ai.severity(), severity);
	}

	public boolean categoryChanged() {
		return !Objects.equals(ai.category(), category);
	}

	/** Same crews in any order count as unchanged. */
	public boolean crewsChanged() {
		return !Set.copyOf(ai.affectedCrewNames()).equals(Set.copyOf(affectedCrewNames));
	}

	public boolean immediateActionChanged() {
		return !Objects.equals(ai.immediateAction(), immediateAction);
	}

	/** A person changed at least one of the AI's proposed values. */
	public boolean changedByPeople() {
		return severityChanged() || categoryChanged() || crewsChanged() || immediateActionChanged();
	}

}
