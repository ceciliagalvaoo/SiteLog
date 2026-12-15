package hr.algebra.sitelog.ai.domain;

/**
 * Why the AI could not give a complete, valid proposal. Values match
 * {@code ck_incident_draft_manual_input_reason} in V8; the screen shows the message
 * {@code aiDraft.manualReason.<NAME>}. Since V14 the reason is recorded when the draft is created
 * (still MANAGER_REVIEW: the site manager sees it and completes the draft) and kept afterwards as a
 * fact about the AI's answer; a NEEDS_MANUAL_INPUT draft always has one.
 *
 * <p>The first three are provider failures (no proposal at all, the site manager fills in the
 * whole form or uses the manual incident form); the others mean the model answered but the answer
 * could not be used as it is.
 */
public enum ManualInputReason {
	/** The provider could not be reached or answered with an error (5xx, bad key, network). */
	PROVIDER_UNAVAILABLE,
	/** The provider refused the call because of its own rate limit (HTTP 429). */
	RATE_LIMITED,
	/** No answer within the configured timeout (and its one retry). */
	TIMEOUT,
	/** The answer was not the expected JSON structure. */
	INVALID_OUTPUT,
	/** Valid JSON, but a required field (severity, category, immediate action) is missing or not an allowed value. */
	INCOMPLETE_OUTPUT,
	/** The model returned a crew id that is not one of the active crews it was given. */
	UNKNOWN_CREW,
	/** The model found no incident in the note (category NONE). */
	NO_INCIDENT_DETECTED;

	/** True when the provider gave no answer at all. */
	public boolean isProviderFailure() {
		return this == PROVIDER_UNAVAILABLE || this == RATE_LIMITED || this == TIMEOUT;
	}
}
