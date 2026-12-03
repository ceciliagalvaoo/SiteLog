package hr.algebra.sitelog.report.service;

import java.util.Locale;

/**
 * Filter of the report's corrective action table (segmented control All / Open / Done / Overdue
 * of Figma 27). Status as of today, see {@link ComplianceActionItem#status()}.
 */
public enum ActionFilter {

	ALL,
	OPEN,
	DONE,
	OVERDUE;

	/** Lenient parsing of the request parameter: an unknown or missing value means {@link #ALL}. */
	public static ActionFilter fromParam(String value) {
		if (value == null || value.isBlank()) {
			return ALL;
		}
		try {
			return valueOf(value.trim().toUpperCase(Locale.ROOT));
		}
		catch (IllegalArgumentException e) {
			return ALL;
		}
	}

}
