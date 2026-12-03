package hr.algebra.sitelog.report.service;

import hr.algebra.sitelog.common.exception.InvalidFieldException;

/**
 * The report period cannot be used: {@code from} after {@code to}, or longer than
 * {@link CompliancePeriod#MAX_DAYS}. A malformed request, so HTTP <b>400</b> in the API (not the
 * 422 of its parent class: nothing about the stored data is wrong); on the screen the controller
 * shows it next to the date field, like any {@link InvalidFieldException}.
 */
public class InvalidReportPeriodException extends InvalidFieldException {

	public InvalidReportPeriodException(String field, String messageKey) {
		super(field, messageKey);
	}

}
