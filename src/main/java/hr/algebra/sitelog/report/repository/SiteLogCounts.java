package hr.algebra.sitelog.report.repository;

import java.time.LocalDate;

/**
 * Daily log counters of one site in the report period, one row per site from a single
 * {@code GROUP BY} query ({@link ComplianceReportRepository#dailyLogCountsBySite}).
 *
 * @param siteStartDate  first day the site is active (a log is expected from then on)
 * @param siteEndDate    last day the site is active, {@code null} while it runs
 * @param total          logs dated inside the period
 * @param signedOff      of those, currently SIGNED_OFF
 * @param draft          currently DRAFT (never signed)
 * @param reopened       currently REOPENED (an approved correction still being edited)
 * @param revised        logs corrected at least once after sign-off ({@code revision > 0}, AR1)
 * @param workingDayLogs logs on a working day (Monday to Friday) on which the site was active,
 *                       not after today: the days that count against the expected days
 */
public record SiteLogCounts(
		Long siteId,
		String siteCode,
		String siteName,
		LocalDate siteStartDate,
		LocalDate siteEndDate,
		long total,
		long signedOff,
		long draft,
		long reopened,
		long revised,
		long workingDayLogs) {
}
