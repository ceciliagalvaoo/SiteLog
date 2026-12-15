package hr.algebra.sitelog.report.repository;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import hr.algebra.sitelog.site.domain.Site;

/**
 * Read-only queries of the compliance report (AR3). Every method is an aggregate JPQL query with a
 * constructor expression into a record: the database counts, no entity is loaded and nothing is
 * summed row by row in Java. The report therefore costs a fixed number of statements (three for
 * the summary, two for a page of the action table), however many logs, incidents and actions
 * the period holds.
 *
 * <p>{@code siteId = null} means "every site". The incident period is half-open
 * ({@code from <= occurredAt < toExclusive}) and given as instants: the service converts the
 * report's dates with the sites' time zone, so an incident at 23:30 in Zagreb belongs to that day.
 *
 * <p>A {@link Repository} of {@link Site} only because Spring Data needs a domain type; the
 * queries read sites, daily logs, incidents and corrective actions.
 */
public interface ComplianceReportRepository extends Repository<Site, Long> {

	/**
	 * Daily log counters per site. {@code from Site left join DailyLog ... on}: a site without any
	 * log in the period still gets its row (all zeros), which the service needs to count its days
	 * without a log. With a {@code siteId} the row is returned whatever the site's dates are (no row
	 * = no such site, 404); without one, only the sites active at some point of the period.
	 *
	 * <p>{@code extract(day of week ...)} is 1 = Sunday ... 7 = Saturday in HQL, so 2-6 are Monday to
	 * Friday.
	 *
	 * <p>Unlike the incident queries below, one query serves both cases: its "is null" condition
	 * only filters the small {@code site} table, and the join to {@code daily_log} is served by
	 * {@code uk_daily_log_site_date (site_id, log_date)} for one site and by
	 * {@code ix_daily_log_log_date} (V11) for every site, whatever plan PostgreSQL picks.
	 */
	@Query("""
			select new hr.algebra.sitelog.report.repository.SiteLogCounts(
			    s.id, s.code, s.name, s.startDate, s.endDate,
			    count(d),
			    sum(case when d.status = hr.algebra.sitelog.dailylog.domain.LogStatus.SIGNED_OFF then 1 else 0 end),
			    sum(case when d.status = hr.algebra.sitelog.dailylog.domain.LogStatus.DRAFT then 1 else 0 end),
			    sum(case when d.status = hr.algebra.sitelog.dailylog.domain.LogStatus.REOPENED then 1 else 0 end),
			    sum(case when d.revision > 0 then 1 else 0 end),
			    sum(case when extract(day of week from d.logDate) between 2 and 6
			              and d.logDate >= s.startDate
			              and (s.endDate is null or d.logDate <= s.endDate)
			              and d.logDate <= :today
			         then 1 else 0 end))
			from Site s
			left join DailyLog d on d.site = s and d.logDate between :from and :to
			where s.id = :siteId
			   or (:siteId is null and s.startDate <= :to and (s.endDate is null or s.endDate >= :from))
			group by s.id, s.code, s.name, s.startDate, s.endDate
			order by s.name, s.id""")
	List<SiteLogCounts> dailyLogCountsBySite(@Param("siteId") Long siteId, @Param("from") LocalDate from,
			@Param("to") LocalDate to, @Param("today") LocalDate today);

	// ------------------------------------------------------------------ incidents and corrective actions
	//
	// One query for ONE site ("... and i.site.id = :siteId") and one for EVERY site (no site
	// condition), chosen by the default methods below, instead of a single query with
	// "(:siteId is null or i.site.id = :siteId)". The JDBC driver turns a statement run 5 times
	// into a server-side prepared statement, and PostgreSQL may then use a generic plan, made
	// without knowing whether the parameter is null: the OR cannot become an index condition and
	// the composite index ix_incident_site_occurred_at (V11) is not used. Measured in
	// docs/performance.md section 2 (scripts/perf/queries/_generic-plan.sql).

	/**
	 * Incidents of the period counted per severity, category and status (at most 4 x 10 x 4 rows);
	 * {@code siteId = null} means every site.
	 */
	default List<IncidentCount> incidentCounts(Long siteId, Instant from, Instant toExclusive) {
		return siteId == null ? incidentCountsOfAllSites(from, toExclusive)
				: incidentCountsOfSite(siteId, from, toExclusive);
	}

	/** {@link #incidentCounts} of one site: served by {@code ix_incident_site_occurred_at}. */
	@Query(INCIDENT_COUNTS + " and i.site.id = :siteId" + INCIDENT_GROUPS)
	List<IncidentCount> incidentCountsOfSite(@Param("siteId") Long siteId, @Param("from") Instant from,
			@Param("toExclusive") Instant toExclusive);

	/** {@link #incidentCounts} of every site: served by {@code ix_incident_occurred_at}. */
	@Query(INCIDENT_COUNTS + INCIDENT_GROUPS)
	List<IncidentCount> incidentCountsOfAllSites(@Param("from") Instant from,
			@Param("toExclusive") Instant toExclusive);

	String INCIDENT_COUNTS = """
			select new hr.algebra.sitelog.report.repository.IncidentCount(i.severity, i.category, i.status, count(i))
			from Incident i
			where i.occurredAt >= :from and i.occurredAt < :toExclusive""";

	String INCIDENT_GROUPS = " group by i.severity, i.category, i.status";

	/**
	 * Corrective actions of the period's incidents, counted in one row; {@code siteId = null}
	 * means every site. "On time": completed on or before the due date, the completion instant
	 * taken as a date in the sites' time zone ({@code timezone(zone, completed_at)} in
	 * PostgreSQL). {@code coalesce} because {@code sum} over no rows is NULL.
	 */
	default CorrectiveActionCounts correctiveActionCounts(Long siteId, Instant from, Instant toExclusive,
			LocalDate today, String zone) {
		return siteId == null ? correctiveActionCountsOfAllSites(from, toExclusive, today, zone)
				: correctiveActionCountsOfSite(siteId, from, toExclusive, today, zone);
	}

	/** {@link #correctiveActionCounts} of one site. */
	@Query(ACTION_COUNTS + " and i.site.id = :siteId")
	CorrectiveActionCounts correctiveActionCountsOfSite(@Param("siteId") Long siteId, @Param("from") Instant from,
			@Param("toExclusive") Instant toExclusive, @Param("today") LocalDate today, @Param("zone") String zone);

	/** {@link #correctiveActionCounts} of every site. */
	@Query(ACTION_COUNTS)
	CorrectiveActionCounts correctiveActionCountsOfAllSites(@Param("from") Instant from,
			@Param("toExclusive") Instant toExclusive, @Param("today") LocalDate today, @Param("zone") String zone);

	String ACTION_COUNTS = """
			select new hr.algebra.sitelog.report.repository.CorrectiveActionCounts(
			    count(ca),
			    coalesce(sum(case when ca.status = hr.algebra.sitelog.incident.domain.CorrectiveActionStatus.OPEN
			                       and ca.dueDate >= :today then 1 else 0 end), 0L),
			    coalesce(sum(case when ca.status = hr.algebra.sitelog.incident.domain.CorrectiveActionStatus.DONE
			                 then 1 else 0 end), 0L),
			    coalesce(sum(case when ca.status = hr.algebra.sitelog.incident.domain.CorrectiveActionStatus.DONE
			                       and cast(function('timezone', :zone, ca.completedAt) as LocalDate) <= ca.dueDate
			                 then 1 else 0 end), 0L),
			    coalesce(sum(case when ca.status = hr.algebra.sitelog.incident.domain.CorrectiveActionStatus.OVERDUE
			                       or (ca.status = hr.algebra.sitelog.incident.domain.CorrectiveActionStatus.OPEN
			                           and ca.dueDate < :today)
			                 then 1 else 0 end), 0L))
			from CorrectiveAction ca
			join ca.incident i
			where i.occurredAt >= :from and i.occurredAt < :toExclusive""";

	/**
	 * The action table of the report: one page of the period's corrective actions in the order of
	 * the {@link Pageable} (property names of {@code CorrectiveAction}, alias {@code ca}), filtered by
	 * the status as of today ({@code ALL}, {@code OPEN}, {@code DONE},
	 * {@code OVERDUE} - the same rule as {@link #correctiveActionCounts}); {@code siteId = null}
	 * means every site. Assignee and completer are left joins (optional relations).
	 */
	default Page<ComplianceActionRow> correctiveActions(Long siteId, Instant from, Instant toExclusive,
			LocalDate today, String filter, Pageable pageable) {
		return siteId == null ? correctiveActionsOfAllSites(from, toExclusive, today, filter, pageable)
				: correctiveActionsOfSite(siteId, from, toExclusive, today, filter, pageable);
	}

	/** {@link #correctiveActions} of one site. */
	@Query(value = ACTION_ROWS + " and i.site.id = :siteId" + ACTION_FILTER,
			countQuery = ACTION_ROW_COUNT + " and i.site.id = :siteId" + ACTION_FILTER)
	Page<ComplianceActionRow> correctiveActionsOfSite(@Param("siteId") Long siteId, @Param("from") Instant from,
			@Param("toExclusive") Instant toExclusive, @Param("today") LocalDate today,
			@Param("filter") String filter, Pageable pageable);

	/** {@link #correctiveActions} of every site. */
	@Query(value = ACTION_ROWS + ACTION_FILTER, countQuery = ACTION_ROW_COUNT + ACTION_FILTER)
	Page<ComplianceActionRow> correctiveActionsOfAllSites(@Param("from") Instant from,
			@Param("toExclusive") Instant toExclusive, @Param("today") LocalDate today,
			@Param("filter") String filter, Pageable pageable);

	String ACTION_ROWS = """
			select new hr.algebra.sitelog.report.repository.ComplianceActionRow(
			    ca.id, ca.description, i.id, i.title, s.id, s.code, a.fullName, ca.dueDate, ca.status, ca.completedAt,
			    ca.completionNote, cb.fullName)
			from CorrectiveAction ca
			join ca.incident i
			join i.site s
			left join ca.assignee a
			left join ca.completedBy cb
			where i.occurredAt >= :from and i.occurredAt < :toExclusive""";

	String ACTION_ROW_COUNT = """
			select count(ca)
			from CorrectiveAction ca
			join ca.incident i
			where i.occurredAt >= :from and i.occurredAt < :toExclusive""";

	/** Starts with a line break: it is appended right after a condition. */
	String ACTION_FILTER = """

			and (:filter = 'ALL'
			       or (:filter = 'DONE' and ca.status = hr.algebra.sitelog.incident.domain.CorrectiveActionStatus.DONE)
			       or (:filter = 'OPEN' and ca.status = hr.algebra.sitelog.incident.domain.CorrectiveActionStatus.OPEN
			           and ca.dueDate >= :today)
			       or (:filter = 'OVERDUE'
			           and (ca.status = hr.algebra.sitelog.incident.domain.CorrectiveActionStatus.OVERDUE
			                or (ca.status = hr.algebra.sitelog.incident.domain.CorrectiveActionStatus.OPEN
			                    and ca.dueDate < :today))))""";

	/** Choices of the site filter, by name. */
	@Query("select new hr.algebra.sitelog.report.repository.ReportSiteOption(s.id, s.code, s.name) "
			+ "from Site s order by s.name, s.id")
	List<ReportSiteOption> siteOptions();

}
