package hr.algebra.sitelog.ai.service;

import hr.algebra.sitelog.ai.domain.ManualInputReason;

/**
 * An extractor got no usable answer. Never reaches the user: {@link IncidentDraftService}
 * stores the draft as NEEDS_MANUAL_INPUT with {@link #getReason()} and the screen offers the
 * manual form.
 */
public class IncidentDraftExtractionException extends RuntimeException {

	private final ManualInputReason reason;

	public IncidentDraftExtractionException(ManualInputReason reason, String message, Throwable cause) {
		super(message, cause);
		this.reason = reason;
	}

	public IncidentDraftExtractionException(ManualInputReason reason, String message) {
		this(reason, message, null);
	}

	public ManualInputReason getReason() {
		return reason;
	}

}
