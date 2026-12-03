package hr.algebra.sitelog.report.service;

import java.util.List;

/**
 * The compliance report (AR3) of one site or of every site, for one period.
 *
 * @param site    the site, {@code null} for the report over every site
 * @param logs    daily log compliance (the site's, or every site added up)
 * @param sites   the same per site: one row for a site report, one per active site otherwise
 */
public record ComplianceReport(ReportSite site, CompliancePeriod period, LogCompliance logs,
		List<SiteLogCompliance> sites, IncidentSummary incidents, ActionSummary actions) {

	public boolean global() {
		return site == null;
	}

}
