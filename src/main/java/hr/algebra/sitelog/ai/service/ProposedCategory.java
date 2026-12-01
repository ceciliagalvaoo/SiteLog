package hr.algebra.sitelog.ai.service;

import java.util.Optional;

import hr.algebra.sitelog.incident.domain.IncidentCategory;

/**
 * The categories the model may answer with: every {@link IncidentCategory} plus {@link #NONE}
 * for a note that describes no incident. NONE exists only in the model's answer; it is never
 * stored ({@code ck_incident_draft_category} does not allow it), the draft is then
 * NEEDS_MANUAL_INPUT / NO_INCIDENT_DETECTED.
 */
public enum ProposedCategory {
	FALL_FROM_HEIGHT,
	STRUCK_BY_OBJECT,
	MACHINERY,
	ELECTRICAL,
	MANUAL_HANDLING,
	SLIP_TRIP,
	FIRE_EXPLOSION,
	ENVIRONMENTAL,
	NEAR_MISS,
	OTHER,
	NONE;

	/** The incident category with the same name; empty for NONE. */
	public Optional<IncidentCategory> toIncidentCategory() {
		return this == NONE ? Optional.empty() : Optional.of(IncidentCategory.valueOf(name()));
	}
}
