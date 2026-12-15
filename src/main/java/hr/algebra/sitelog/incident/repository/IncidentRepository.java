package hr.algebra.sitelog.incident.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import hr.algebra.sitelog.incident.domain.Incident;
import hr.algebra.sitelog.incident.domain.IncidentStatus;
import hr.algebra.sitelog.incident.domain.Severity;
import jakarta.persistence.LockModeType;

public interface IncidentRepository extends JpaRepository<Incident, Long>, JpaSpecificationExecutor<Incident> {

	/**
	 * Filtered incident list (site, status, severity - each optional, combined by
	 * {@code IncidentService}) with the to-one data shown on each row in the same query.
	 */
	@Override
	@EntityGraph(attributePaths = { "site", "reportedBy" })
	Page<Incident> findAll(Specification<Incident> specification, Pageable pageable);

	/** Incident list of a site with the to-one data shown on each row. */
	@EntityGraph(attributePaths = { "site", "reportedBy" })
	Page<Incident> findBySite_Id(Long siteId, Pageable pageable);

	/** Incident list across sites ({@code GET /api/v1/incidents}). */
	@EntityGraph(attributePaths = { "site", "reportedBy" })
	@Query("select i from Incident i")
	Page<Incident> findAllWithSite(Pageable pageable);

	/**
	 * Incident detail: site, optional daily log, reporter, signer, affected crews (Set) and
	 * corrective actions (Set) with their optional assignee and completer, in one SQL statement.
	 */
	@Query("""
			select distinct i from Incident i
			join fetch i.site
			left join fetch i.dailyLog
			join fetch i.reportedBy
			left join fetch i.signedOffBy
			left join fetch i.affectedCrews
			left join fetch i.correctiveActions ca
			left join fetch ca.assignee
			left join fetch ca.completedBy
			where i.id = :id""")
	Optional<Incident> findDetailById(@Param("id") Long id);

	/** Same rule as for daily logs: a change to a corrective action bumps the incident's version. */
	@Lock(LockModeType.OPTIMISTIC_FORCE_INCREMENT)
	@Query("select i from Incident i where i.id = :id")
	Optional<Incident> findForChildUpdateById(@Param("id") Long id);

	/**
	 * Job "corrective actions -> OVERDUE": the incident is the aggregate root, so a change of one
	 * of its actions must change the incident's version, as {@code OPTIMISTIC_FORCE_INCREMENT}
	 * does for a user's change. A user who opened the incident before the job ran then gets a
	 * 409 instead of silently writing the old status back. One UPDATE for every incident touched.
	 */
	@Transactional
	@Modifying(flushAutomatically = true)
	@Query("update Incident i set i.version = i.version + 1 where i.id in :ids")
	int incrementVersions(@Param("ids") Collection<Long> ids);

	// ---- authorization (IncidentAccess) ----

	/** "Own site": is this user the manager of the incident's site? */
	boolean existsByIdAndSite_Manager_Id(Long incidentId, Long managerId);

	/** "Own site and low severity": the site manager may handle LOW / MEDIUM incidents of his or her site. */
	boolean existsByIdAndSite_Manager_IdAndSeverityIn(Long incidentId, Long managerId, Collection<Severity> severities);

	// ---- delete rules ----

	/** A site with incidents cannot be deleted. */
	boolean existsBySite_Id(Long siteId);

	/** A DRAFT daily log referenced by an incident cannot be deleted ({@code fk_incident_daily_log}). */
	boolean existsByDailyLog_Id(Long dailyLogId);

	/** A crew listed as affected by an incident is deactivated, not deleted. */
	boolean existsByAffectedCrews_Id(Long crewId);

	// ---- site KPIs ----

	long countBySite_Id(Long siteId);

	/** When the earliest incident of a site happened (a new site period must still contain it). */
	@Query("select min(i.occurredAt) from Incident i where i.site.id = :siteId")
	Optional<Instant> findFirstOccurredAtBySiteId(@Param("siteId") Long siteId);

	/** When the latest incident of a site happened (a new site period must still contain it). */
	@Query("select max(i.occurredAt) from Incident i where i.site.id = :siteId")
	Optional<Instant> findLastOccurredAtBySiteId(@Param("siteId") Long siteId);

	/** Badge of the "Incidents" sidebar link: open incidents on all sites. */
	long countByStatusIn(Collection<IncidentStatus> statuses);

	long countBySite_IdAndStatusIn(Long siteId, Collection<IncidentStatus> statuses);

}
