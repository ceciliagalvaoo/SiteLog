package hr.algebra.sitelog.ai.domain;

/**
 * Life cycle of an AI incident draft. Values match {@code ck_incident_draft_status} (V3, V14).
 *
 * <pre>
 *                  site manager                       safety supervisor
 * MANAGER_REVIEW --"Send to supervisor"--> PENDING_REVIEW ----+--> ACCEPTED (signed: an Incident was created)
 *       |                                  NEEDS_MANUAL_INPUT -+--> REJECTED (discarded by the supervisor)
 *       +--"Discard"--> DISCARDED
 * </pre>
 *
 * Two people review the AI output, one after the other: first the SITE_MANAGER of the site, who
 * was there (he corrects the proposal and fills in the incident and investigation fields), then a
 * SAFETY_SUPERVISOR, who checks and signs. The AI output never becomes an incident by itself.
 *
 * <p>NEEDS_MANUAL_INPUT is a supervisor-side status only: drafts created before V14 started there,
 * and the supervisor's "Save draft" moves a draft there when she clears a required field. A new
 * draft whose AI answer was unusable is MANAGER_REVIEW with a {@link ManualInputReason}.
 */
public enum IncidentDraftStatus {
	/** Just analysed: the site manager corrects and completes it; the supervisors do not see it yet (V14). */
	MANAGER_REVIEW,
	/** Sent by the site manager (or complete after a supervisor's correction): waiting for the supervisor. */
	PENDING_REVIEW,
	/** With the supervisor, but severity, category or immediate action is missing ({@link ManualInputReason}). */
	NEEDS_MANUAL_INPUT,
	/** Signed by a supervisor: {@code incident_id} points to the incident created from it. */
	ACCEPTED,
	/** Discarded by a supervisor. */
	REJECTED,
	/**
	 * Withdrawn by the site manager before sending it (V14). A separate status, not REJECTED:
	 * REJECTED means "a safety supervisor decided this is not an incident", while a discarded
	 * draft never reached a supervisor - the record and the audit trail keep the two facts apart.
	 */
	DISCARDED;

	/** Not closed yet: someone can still edit it (the manager or the supervisor, see below). */
	public boolean isOpen() {
		return isWithManager() || isWithSupervisor();
	}

	/** MANAGER_REVIEW: only the site manager of the draft's site may edit, send or discard it. */
	public boolean isWithManager() {
		return this == MANAGER_REVIEW;
	}

	/** PENDING_REVIEW and NEEDS_MANUAL_INPUT: sent; only a safety supervisor may edit, sign or reject it. */
	public boolean isWithSupervisor() {
		return this == PENDING_REVIEW || this == NEEDS_MANUAL_INPUT;
	}
}
