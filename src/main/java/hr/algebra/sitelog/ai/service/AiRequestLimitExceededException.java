package hr.algebra.sitelog.ai.service;

import hr.algebra.sitelog.common.exception.DomainException;

/**
 * The user has used every AI request of the day ({@code sitelog.ai.daily-request-limit}).
 * REST: 429 Too Many Requests ({@code ApiExceptionHandler}); screens: flash message and back
 * to the form, where the manual incident form is still available.
 */
public class AiRequestLimitExceededException extends DomainException {

	public static final String MESSAGE_KEY = "aiDraft.flash.limitReached";

	private final int limit;

	public AiRequestLimitExceededException(int limit) {
		super(MESSAGE_KEY, "daily AI request limit of " + limit + " reached", limit);
		this.limit = limit;
	}

	public int getLimit() {
		return limit;
	}

}
