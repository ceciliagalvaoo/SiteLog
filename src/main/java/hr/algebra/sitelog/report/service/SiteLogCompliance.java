package hr.algebra.sitelog.report.service;

/** Daily log compliance of one site (one row of the "all sites" report). */
public record SiteLogCompliance(ReportSite site, LogCompliance logs) {
}
