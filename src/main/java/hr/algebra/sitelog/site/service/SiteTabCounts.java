package hr.algebra.sitelog.site.service;

/**
 * The two counters of the site tab bar (Overview, Daily logs, Incidents, Compliance), shown the
 * same on every tab: the TOTAL number of daily logs and of incidents of the site, whatever their
 * status and whatever filter the current list applies. "Open incidents" is a KPI of the
 * overview, not a tab counter.
 */
public record SiteTabCounts(long dailyLogs, long incidents) {
}
