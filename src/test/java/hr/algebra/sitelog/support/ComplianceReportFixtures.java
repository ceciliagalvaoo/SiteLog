package hr.algebra.sitelog.support;

import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import hr.algebra.sitelog.incident.domain.CorrectiveActionStatus;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.IncidentStatus;
import hr.algebra.sitelog.incident.domain.Severity;
import hr.algebra.sitelog.report.service.ActionSummary;
import hr.algebra.sitelog.report.service.CategoryCount;
import hr.algebra.sitelog.report.service.ComplianceActionItem;
import hr.algebra.sitelog.report.service.CompliancePeriod;
import hr.algebra.sitelog.report.service.ComplianceReport;
import hr.algebra.sitelog.report.service.IncidentSummary;
import hr.algebra.sitelog.report.service.LogCompliance;
import hr.algebra.sitelog.report.service.ReportSite;
import hr.algebra.sitelog.report.service.SiteLogCompliance;

/**
 * A compliance report (AR3) with the numbers of Figma 27 (Low 8 / Medium 5 / High 3 / Critical 1,
 * actions Open 12 / Done 6 / Overdue 3, 5 of 6 closed on time) for the screen and REST slice tests.
 * Period 17 Oct - 15 Nov 2026.
 */
public final class ComplianceReportFixtures {

	private ComplianceReportFixtures() {
	}

	public static ComplianceReport report(ReportSite site) {
		Map<Severity, Long> severities = new EnumMap<>(Severity.class);
		severities.put(Severity.LOW, 8L);
		severities.put(Severity.MEDIUM, 5L);
		severities.put(Severity.HIGH, 3L);
		severities.put(Severity.CRITICAL, 1L);
		Map<IncidentStatus, Long> statuses = new EnumMap<>(IncidentStatus.class);
		for (IncidentStatus status : IncidentStatus.values()) {
			statuses.put(status, 2L);
		}
		LogCompliance logs = new LogCompliance(22, 20, 17, 2, 1, 1, 4);
		ReportSite row = site != null ? site : new ReportSite(3L, "ZG-01", "Residential Complex Lanište");
		return new ComplianceReport(site, new CompliancePeriod(LocalDate.parse("2026-10-17"), LocalDate.parse("2026-11-15")), logs, List.of(new SiteLogCompliance(row, logs)),
				new IncidentSummary(17, 6, severities, statuses,
						List.of(new CategoryCount(IncidentCategory.NEAR_MISS, 7))),
				new ActionSummary(21, 12, 6, 5, 1, 3, 83));
	}

	public static PageImpl<ComplianceActionItem> actions(Pageable pageable) {
		return new PageImpl<>(List.of(new ComplianceActionItem(9L, "Replace damaged edge protection", 1042L,
				"Fall from slab edge", 3L, "ZG-01", "Jordan Lee", LocalDate.parse("2026-11-16"),
				CorrectiveActionStatus.OPEN, null, null, null, null),
				new ComplianceActionItem(10L, "Complete toolbox talk", 1036L, "Back strain", 3L, "ZG-01", null,
						LocalDate.parse("2026-11-10"), CorrectiveActionStatus.DONE,
						ZonedDateTime.of(2026, 11, 9, 14, 0, 0, 0, TestEntities.ZONE), true,
						"Toolbox talk held with the formwork crew", "Ivana Babic")),
				pageable, 2);
	}

}
