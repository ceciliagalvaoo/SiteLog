package hr.algebra.sitelog.ai.domain;

/**
 * Life cycle of an AI incident draft. Values match {@code ck_incident_draft_status} in V3.
 *
 * <pre>
 * PENDING_REVIEW ----+--> ACCEPTED (supervisor signed it: an Incident was created)
 * NEEDS_MANUAL_INPUT +--> REJECTED (supervisor discarded it)
 * </pre>
 *
 * Only a SAFETY_SUPERVISOR moves a draft out of the two open states; the AI output never becomes
 * an incident by itself.
 */
public enum IncidentDraftStatus {
	/** The model returned a complete, valid proposal; waiting for the supervisor. */
	PENDING_REVIEW,
	/** The proposal is missing or incomplete ({@link ManualInputReason} says why); the supervisor completes it. */
	NEEDS_MANUAL_INPUT,
	/** Signed by a supervisor: {@code incident_id} points to the incident created from it. */
	ACCEPTED,
	/** Discarded by a supervisor. */
	REJECTED;

	/** PENDING_REVIEW and NEEDS_MANUAL_INPUT: the supervisor can still edit, sign or reject it. */
	public boolean isOpen() {
		return this == PENDING_REVIEW || this == NEEDS_MANUAL_INPUT;
	}
}
