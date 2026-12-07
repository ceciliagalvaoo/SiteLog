package hr.algebra.sitelog.incident.repository;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import hr.algebra.sitelog.incident.domain.CorrectiveAction;
import hr.algebra.sitelog.incident.domain.CorrectiveActionStatus;

public interface CorrectiveActionRepository extends JpaRepository<CorrectiveAction, Long> {

	/** "Mark as done" by the assignee ({@code IncidentAccess#isAssignee}). */
	boolean existsByIdAndAssignee_Id(Long actionId, Long assigneeId);

	/** Site KPI: corrective actions still to do (OPEN or OVERDUE) on a site's incidents. */
	long countByIncident_Site_IdAndStatusIn(Long siteId, Collection<CorrectiveActionStatus> statuses);

	/**
	 * Job "corrective actions -> OVERDUE" (ADR-0004): every OPEN action due before {@code today}
	 * becomes OVERDUE in ONE statement, and the ids of exactly the rows this statement changed
	 * are returned ({@code RETURNING id}, PostgreSQL). Those ids are what the job notifies about,
	 * so a second run the same day changes nothing and notifies nobody (idempotent), and an
	 * action marked DONE by a user a moment earlier is not changed (the WHERE is re-checked on
	 * the committed row). Served by the partial index {@code ix_corrective_action_open_due} (V13).
	 *
	 * <p>Native SQL because JPQL has no {@code RETURNING}; read with {@code getResultList} (not
	 * {@code @Modifying}), which is how a statement that returns rows is executed. Nothing of
	 * {@code corrective_action} is loaded in the persistence context before it (see the job's
	 * service), so no managed entity can hold the old status. {@code @Transactional}: the
	 * repository default is read-only, an UPDATE needs a read-write transaction.
	 */
	@Transactional
	@Query(value = """
			UPDATE corrective_action SET status = 'OVERDUE'
			WHERE status = 'OPEN' AND due_date < :today
			RETURNING id""", nativeQuery = true)
	List<Long> markOverdueDueBefore(@Param("today") LocalDate today);

	/**
	 * The actions the job just marked, with what the notification needs (incident, site and the
	 * optional assignee, left join) in one query.
	 */
	@EntityGraph(attributePaths = { "incident", "incident.site", "assignee" })
	@Query("select a from CorrectiveAction a where a.id in :ids order by a.dueDate, a.id")
	List<CorrectiveAction> findForNotificationByIdIn(@Param("ids") Collection<Long> ids);

}
