package hr.algebra.sitelog.api.report;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.IncidentStatus;
import hr.algebra.sitelog.incident.domain.Severity;
import hr.algebra.sitelog.report.service.ActionSummary;
import hr.algebra.sitelog.report.service.ComplianceReport;
import hr.algebra.sitelog.report.service.IncidentSummary;
import hr.algebra.sitelog.report.service.LogCompliance;
import hr.algebra.sitelog.report.service.ReportSite;
import hr.algebra.sitelog.report.service.SiteLogCompliance;
import io.swagger.v3.oas.annotations.media.Schema;

/** The compliance report (AR3) as JSON: the same figures as the screen. */
@Schema(description = "Compliance report of one site or of every site for a period")
public record ComplianceReportResponse(
		@Schema(nullable = true, description = "The site; null for the report over every site") SiteRef site,
		@Schema(description = "First day of the applied period (default: 29 days before 'to')") LocalDate from,
		@Schema(description = "Last day of the applied period, included (default: today)") LocalDate to,
		@Schema(description = "Days in the period, both ends included") long days,
		@Schema(description = "Daily log compliance, added up over the sites") DailyLogs dailyLogs,
		@Schema(description = "Daily log compliance per site (one row for a site report)") List<SiteDailyLogs> sites,
		Incidents incidents,
		CorrectiveActions correctiveActions) {

	@Schema(description = "A site")
	public record SiteRef(Long id, String code, String name) {

		static SiteRef of(ReportSite site) {
			return site == null ? null : new SiteRef(site.id(), site.code(), site.name());
		}

	}

	@Schema(description = "Daily logs of the period")
	public record DailyLogs(
			@Schema(description = "Working days (Monday to Friday) on which the site was active, up to today")
			long expectedDays,
			@Schema(description = "Logs dated in the period") long total,
			long signedOff,
			long draft,
			@Schema(description = "Reopened and not yet signed off again") long reopened,
			@Schema(description = "Corrected at least once after sign-off (revision > 0)") long revised,
			@Schema(description = "Expected days without a log") long daysWithoutLog) {

		static DailyLogs of(LogCompliance logs) {
			return new DailyLogs(logs.expectedDays(), logs.total(), logs.signedOff(), logs.draft(), logs.reopened(),
					logs.revised(), logs.daysWithoutLog());
		}

	}

	@Schema(description = "Daily logs of one site")
	public record SiteDailyLogs(SiteRef site, DailyLogs dailyLogs) {

		static SiteDailyLogs of(SiteLogCompliance row) {
			return new SiteDailyLogs(SiteRef.of(row.site()), DailyLogs.of(row.logs()));
		}

	}

	@Schema(description = "Incidents that occurred in the period")
	public record Incidents(
			long total,
			@Schema(description = "REPORTED or UNDER_REVIEW") long open,
			@Schema(description = "Every severity, zeros included") Map<Severity, Long> bySeverity,
			@Schema(description = "Every workflow status, zeros included") Map<IncidentStatus, Long> byStatus,
			@Schema(description = "Categories that occurred, most frequent first") List<CategoryCount> byCategory) {

		static Incidents of(IncidentSummary incidents) {
			return new Incidents(incidents.total(), incidents.open(), incidents.bySeverity(), incidents.byStatus(),
					incidents.byCategory().stream().map(c -> new CategoryCount(c.category(), c.count())).toList());
		}

	}

	@Schema(description = "Incidents of one category")
	public record CategoryCount(IncidentCategory category, long count) {
	}

	@Schema(description = "Corrective actions of the period's incidents, as of today")
	public record CorrectiveActions(
			long total,
			@Schema(description = "Not done, due today or later") long open,
			long done,
			@Schema(description = "Done on or before the due date") long doneOnTime,
			@Schema(description = "Done after the due date") long doneLate,
			@Schema(description = "Not done and past the due date") long overdue,
			@Schema(nullable = true, description = "doneOnTime / done in %, rounded; null while nothing is done")
			Integer onTimePercent) {

		static CorrectiveActions of(ActionSummary actions) {
			return new CorrectiveActions(actions.total(), actions.open(), actions.done(), actions.doneOnTime(),
					actions.doneLate(), actions.overdue(), actions.onTimePercent());
		}

	}

	static ComplianceReportResponse of(ComplianceReport report) {
		return new ComplianceReportResponse(SiteRef.of(report.site()), report.period().from(), report.period().to(),
				report.period().days(), DailyLogs.of(report.logs()),
				report.sites().stream().map(SiteDailyLogs::of).toList(), Incidents.of(report.incidents()),
				CorrectiveActions.of(report.actions()));
	}

}
