package hr.algebra.sitelog.report.service;

/**
 * Daily log compliance of one site, or of every site added up.
 *
 * @param expectedDays   working days (Monday to Friday) of the period on which the site was active,
 *                       up to today: one log is expected per such day
 * @param total          logs dated in the period (weekend logs included)
 * @param signedOff      currently signed off (legally final, AR1)
 * @param draft          never signed off
 * @param reopened       reopened for a correction and not signed off again yet
 * @param revised        corrected at least once after sign-off (revision &gt; 0)
 * @param daysWithoutLog expected days that have no log
 */
public record LogCompliance(long expectedDays, long total, long signedOff, long draft, long reopened, long revised,
		long daysWithoutLog) {

	static final LogCompliance EMPTY = new LogCompliance(0, 0, 0, 0, 0, 0, 0);

	LogCompliance plus(LogCompliance other) {
		return new LogCompliance(expectedDays + other.expectedDays, total + other.total, signedOff + other.signedOff,
				draft + other.draft, reopened + other.reopened, revised + other.revised,
				daysWithoutLog + other.daysWithoutLog);
	}

}
