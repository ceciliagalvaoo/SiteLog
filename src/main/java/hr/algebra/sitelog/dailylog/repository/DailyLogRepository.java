package hr.algebra.sitelog.dailylog.repository;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import hr.algebra.sitelog.dailylog.domain.DailyLog;
import hr.algebra.sitelog.dailylog.domain.LogStatus;
import jakarta.persistence.LockModeType;

// Spring Data: an interface only; Spring generates the implementation.
// JpaRepository<DailyLog, Long> already gives save, findById, delete, findAll(Pageable)...
/**
 * Queries of the DailyLog aggregate. Every association is LAZY and open-in-view is off, so each
 * use case says here what it loads.
 */
public interface DailyLogRepository extends JpaRepository<DailyLog, Long> {

	/**
	 * Paged log list of a site with the to-one data shown on each row (site, signer) fetched in
	 * the same query. Work entries are NOT loaded: touching {@code getWorkEntries()} on each row
	 * would issue one query per log (the N+1 documented in {@code docs/performance.md}); use
	 * {@link #findSummariesBySiteId} for counts and totals.
	 */
	// Entity graph: the list loads site and signer in the same query (no N+1 per row).
	@EntityGraph(attributePaths = { "site", "signedOffBy" })
	Page<DailyLog> findBySite_Id(Long siteId, Pageable pageable);

	// JPQL (entity and field names, not tables); 'select new' builds a DTO directly from the query.
	// Text block """ ... """: a multi-line string. :siteId is the parameter bound by @Param.
	/**
	 * Log list with counts per row in one statement (the N+1 fix): number of work entries,
	 * distinct crews and total crew hours per log. Sorting by {@code d.logDate} etc. comes from
	 * the {@link Pageable}.
	 */
	@Query(value = """
			select new hr.algebra.sitelog.dailylog.repository.DailyLogSummary(
			    d.id, d.logDate, d.status, d.weather, d.revision,
			    count(distinct w.id), count(distinct a.crew.id), sum(a.hoursWorked))
			from DailyLog d
			left join d.workEntries w
			left join w.assignments a
			where d.site.id = :siteId
			group by d.id, d.logDate, d.status, d.weather, d.revision""",
			countQuery = "select count(d) from DailyLog d where d.site.id = :siteId")
	Page<DailyLogSummary> findSummariesBySiteId(@Param("siteId") Long siteId, Pageable pageable);

	/**
	 * Log detail: the log, its site and signer, its work entries, their crew assignments and the
	 * crew of each assignment, all in one SQL statement. Both collections are Sets, so the
	 * repeated rows of the join (one per assignment) do not duplicate work entries.
	 */
	// N+1 fix: one query with join fetch for the whole aggregate of the detail page.
	@Query("""
			select distinct d from DailyLog d
			join fetch d.site
			left join fetch d.signedOffBy
			left join fetch d.workEntries w
			left join fetch w.assignments a
			left join fetch a.crew
			where d.id = :id""")
	Optional<DailyLog> findDetailById(@Param("id") Long id);

	// Lock mode on a query: version + 1 at commit even if only children changed.
	/**
	 * Loads the log for a change to one of its children (work entry, crew assignment) and forces
	 * {@code version = version + 1} at commit (ADR-0001 item 6): two concurrent edits of the same
	 * log, even on different children, then conflict on {@code daily_log.version} (409).
	 * On a SIGNED_OFF log the forced UPDATE is also rejected by the V3 lock trigger.
	 *
	 * <p>No {@code join fetch}: Hibernate applies the lock mode to every entity the query fetches,
	 * and {@code Site} has no {@code @Version}, so fetching it here fails with "has no version and
	 * may not be locked at level OPTIMISTIC_FORCE_INCREMENT". The site stays a lazy proxy.
	 */
	// Child edits bump the log version too, so concurrent edits of one log conflict (409).
	@Lock(LockModeType.OPTIMISTIC_FORCE_INCREMENT)
	@Query("select d from DailyLog d where d.id = :id")
	Optional<DailyLog> findForChildUpdateById(@Param("id") Long id);

	// @EntityGraph: like a join fetch without writing the query (the method name defines the WHERE).
	/** Header of the child pages (work entry / crew assignment forms): the log and its site, no children. */
	@EntityGraph(attributePaths = "site")
	Optional<DailyLog> findWithSiteById(Long id);

	// Derived queries: Spring builds the SQL from the method name (existsBy..., countBy..., findTop60By...).
	// Site_Id = navigate to the site association, then its id.
	/** Uniqueness check before insert/update ({@code uk_daily_log_site_date}). */
	boolean existsBySite_IdAndLogDate(Long siteId, LocalDate logDate);

	/** "Own site" authorization check ({@code SiteAccess}): is this user the manager of the log's site? */
	boolean existsByIdAndSite_Manager_Id(Long dailyLogId, Long managerId);

	boolean existsBySite_IdAndLogDateAndIdNot(Long siteId, LocalDate logDate, Long id);

	/** Daily log choices of the incident form: the site's latest logs, newest first. */
	List<DailyLog> findTop60BySite_IdOrderByLogDateDesc(Long siteId);

	/** Incident rule: the linked daily log must belong to the incident's site. */
	boolean existsByIdAndSite_Id(Long dailyLogId, Long siteId);

	/** Delete rule for sites: a site with daily logs cannot be deleted. */
	boolean existsBySite_Id(Long siteId);

	// ---- site KPIs ----

	// KPI counters of the site page (SELECT COUNT(*) ...).
	long countBySite_Id(Long siteId);

	long countBySite_IdAndStatus(Long siteId, LogStatus status);

	/** Earliest log date of a site (a new site period must still contain it), empty when it has no logs. */
	@Query("select min(d.logDate) from DailyLog d where d.site.id = :siteId")
	Optional<LocalDate> findFirstLogDateBySiteId(@Param("siteId") Long siteId);

	/** Latest log date of a site (shown on the site detail), empty when the site has no logs. */
	@Query("select max(d.logDate) from DailyLog d where d.site.id = :siteId")
	Optional<LocalDate> findLastLogDateBySiteId(@Param("siteId") Long siteId);

	// Used by the scheduled reminder job (ShedLock makes sure only one instance runs it).
	/**
	 * Job "unsigned daily logs" (ADR-0004): logs in one of {@code statuses} (DRAFT, REOPENED)
	 * whose day is in {@code [from, before)}, on a site that was still running in that window
	 * (no end date, or an end date on or after {@code from}) and whose manager is active - the
	 * one who gets the reminder. Site and manager are fetched in the same query (join fetch).
	 * The range on log_date uses {@code ix_daily_log_log_date} (V11).
	 */
	@Query("""
			select d from DailyLog d
			join fetch d.site s
			join fetch s.manager m
			where d.status in :statuses
			  and d.logDate >= :from and d.logDate < :before
			  and (s.endDate is null or s.endDate >= :from)
			  and m.active = true
			order by s.code, d.logDate""")
	List<DailyLog> findUnsignedForReminder(@Param("statuses") Collection<LogStatus> statuses,
			@Param("from") LocalDate from, @Param("before") LocalDate before);

}
