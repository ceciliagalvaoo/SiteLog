package hr.algebra.sitelog.report.service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import hr.algebra.sitelog.common.exception.NotFoundException;
import hr.algebra.sitelog.report.repository.ComplianceReportRepository;
import hr.algebra.sitelog.report.repository.ReportSiteOption;
import hr.algebra.sitelog.report.repository.SiteLogCounts;
import hr.algebra.sitelog.site.domain.Site;

/**
 * Compliance report per site and period (AR3): daily log discipline, incidents by severity /
 * category / status, and corrective actions with the share closed on time.
 *
 * <p>Reading only, for every role ({@code hasAnyRole} lists the four on purpose: the INSPECTOR,
 * who may do nothing else, is the main audience). Every number comes from an aggregate query of
 * {@link ComplianceReportRepository}; this class only applies the period rules, works out the
 * expected days of each site and adds the per-site rows up. One report = three SQL statements
 * whatever the amount of data (proved by {@code ComplianceReportQueryCountTests}).
 *
 * <p>Same rules for the screen and {@code GET /api/v1/reports/compliance}: both call this service.
 */
// AR3: who may read the compliance report is decided by this @PreAuthorize.
@Service
@Transactional(readOnly = true)
@PreAuthorize("hasAnyRole('ADMIN', 'SITE_MANAGER', 'SAFETY_SUPERVISOR', 'INSPECTOR')")
public class ComplianceReportService {

	// Sort whitelist of the corrective-action table of the report.
	/** Properties the action table can be sorted by. */
	public static final Set<String> ACTION_SORT = Set.of("dueDate", "status", "description", "id");

	/** Earliest due date first; the id keeps the order stable between pages. */
	public static final Sort DEFAULT_ACTION_SORT = Sort.by("dueDate", "id");

	private final ComplianceReportRepository reports;

	private final Clock clock;

	public ComplianceReportService(ComplianceReportRepository reports, Clock clock) {
		this.reports = reports;
		this.clock = clock;
	}

	// AR3: the report for one site (siteId) or every site (null) over a period; read-only.
	/**
	 * The report of one site ({@code siteId}) or of every site active in the period
	 * ({@code siteId = null}). Missing dates take the defaults of {@link CompliancePeriod}.
	 *
	 * @throws InvalidReportPeriodException {@code from} after {@code to}, or more than a year
	 * @throws NotFoundException            no site with this id
	 */
	public ComplianceReport report(Long siteId, LocalDate from, LocalDate to) {
		LocalDate today = LocalDate.now(clock);
		ZoneId zone = clock.getZone();
		// Period from the filter, with defaults; 'today' from the Clock.
		CompliancePeriod period = CompliancePeriod.resolve(from, to, today);

		// Aggregate query: log counts per site in one SQL statement (not one query per site).
		List<SiteLogCounts> rows = reports.dailyLogCountsBySite(siteId, period.from(), period.to(), today);
		if (siteId != null && rows.isEmpty()) {
			throw new NotFoundException(Site.class, siteId);
		}
		List<SiteLogCompliance> sites = rows.stream().map(row -> siteLogs(row, period, today)).toList();
		LogCompliance logs = sites.stream().map(SiteLogCompliance::logs).reduce(LogCompliance.EMPTY, LogCompliance::plus);

		// Incident and corrective-action counters for the same period.
		IncidentSummary incidents = IncidentSummary
			.of(reports.incidentCounts(siteId, period.start(zone), period.endExclusive(zone)));
		ActionSummary actions = ActionSummary.of(reports.correctiveActionCounts(siteId, period.start(zone),
				period.endExclusive(zone), today, zone.getId()));

		ReportSite site = siteId == null ? null : sites.getFirst().site();
		return new ComplianceReport(site, period, logs, sites, incidents, actions);
	}

	// Paged list of corrective actions of the report, with an optional status filter.
	/**
	 * One page of the corrective action table of the report. Sort properties are those of
	 * {@code CorrectiveAction} ({@link #ACTION_SORT}, checked by the controllers); unsorted means
	 * {@link #DEFAULT_ACTION_SORT}, earliest due date first. Same period rules as {@link #report}.
	 */
	public Page<ComplianceActionItem> correctiveActions(Long siteId, LocalDate from, LocalDate to, ActionFilter filter,
			Pageable pageable) {
		LocalDate today = LocalDate.now(clock);
		ZoneId zone = clock.getZone();
		CompliancePeriod period = CompliancePeriod.resolve(from, to, today);
		Pageable page = pageable.getSort().isSorted() ? pageable
				: PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), DEFAULT_ACTION_SORT);
		return reports
			.correctiveActions(siteId, period.start(zone), period.endExclusive(zone), today,
					(filter == null ? ActionFilter.ALL : filter).name(), page)
			.map(row -> ComplianceActionItem.of(row, today, zone));
	}

	/** Choices of the site filter of the report screen. */
	public List<ReportSiteOption> siteOptions() {
		return reports.siteOptions();
	}

	// Expected logs = working days the site was running inside the period; missing = expected - logged.
	/**
	 * Expected days of a site: the working days of the period on which it was active (from its
	 * start date to its end date, if any) and that are not in the future. Days without a log =
	 * expected days minus the logs written on such days (one log per site and day, so no day is
	 * counted twice).
	 */
	private static SiteLogCompliance siteLogs(SiteLogCounts row, CompliancePeriod period, LocalDate today) {
		LocalDate start = max(period.from(), row.siteStartDate());
		LocalDate end = min(period.to(), today);
		if (row.siteEndDate() != null) {
			end = min(end, row.siteEndDate());
		}
		long expected = CompliancePeriod.workingDays(start, end);
		long missing = Math.max(0, expected - row.workingDayLogs());
		LogCompliance logs = new LogCompliance(expected, row.total(), row.signedOff(), row.draft(), row.reopened(),
				row.revised(), missing);
		return new SiteLogCompliance(new ReportSite(row.siteId(), row.siteCode(), row.siteName()), logs);
	}

	private static LocalDate max(LocalDate a, LocalDate b) {
		return a.isAfter(b) ? a : b;
	}

	private static LocalDate min(LocalDate a, LocalDate b) {
		return a.isBefore(b) ? a : b;
	}

}
