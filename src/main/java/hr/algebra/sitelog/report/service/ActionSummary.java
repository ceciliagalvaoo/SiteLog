package hr.algebra.sitelog.report.service;

import hr.algebra.sitelog.report.repository.CorrectiveActionCounts;

/**
 * Corrective actions of the period's incidents (card "Corrective actions" and the KPI "Closed on
 * time" of Figma 27 / 33). The KPI counts <b>actions</b>, not incidents (design rationale: the
 * caption reads "5 of 6 actions"): {@code doneOnTime} of {@code done}.
 *
 * @param open           not done, due date today or later
 * @param overdue        not done, due date passed (status OVERDUE, or OPEN not yet marked by the job)
 * @param doneLate       done after the due date
 * @param onTimePercent  {@code doneOnTime * 100 / done} rounded, {@code null} when nothing is done yet
 */
public record ActionSummary(long total, long open, long done, long doneOnTime, long doneLate, long overdue,
		Integer onTimePercent) {

	static ActionSummary of(CorrectiveActionCounts counts) {
		Integer percent = counts.done() == 0 ? null : (int) Math.round(counts.doneOnTime() * 100.0 / counts.done());
		return new ActionSummary(counts.total(), counts.open(), counts.done(), counts.doneOnTime(),
				counts.done() - counts.doneOnTime(), counts.overdue(), percent);
	}

}
