package hr.algebra.sitelog.report.repository;

/**
 * Corrective action counters of the incidents of the period, one row from one aggregate query
 * ({@link ComplianceReportRepository#correctiveActionCounts}). "Open" and "overdue" are as of
 * today: an OPEN action past its due date counts as overdue even before the nightly job marks it.
 *
 * @param doneOnTime DONE and completed (in the sites' time zone) on or before the due date
 */
public record CorrectiveActionCounts(long total, long open, long done, long doneOnTime, long overdue) {
}
