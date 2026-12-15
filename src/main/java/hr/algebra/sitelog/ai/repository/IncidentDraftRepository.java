package hr.algebra.sitelog.ai.repository;

import java.util.Collection;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import hr.algebra.sitelog.ai.domain.IncidentDraft;
import hr.algebra.sitelog.ai.domain.IncidentDraftStatus;
import jakarta.persistence.LockModeType;

public interface IncidentDraftRepository extends JpaRepository<IncidentDraft, Long> {

	/** Draft detail / review page: site, author, sender, reviewer and incident in one statement. */
	@EntityGraph(attributePaths = { "site", "createdBy", "submittedBy", "reviewedBy", "incident" })
	@Query("select d from IncidentDraft d where d.id = :id")
	Optional<IncidentDraft> findDetailById(@Param("id") Long id);

	/**
	 * The draft a site manager is about to edit, send or discard, or a supervisor is about to
	 * edit, reject or accept, locked ({@code SELECT ... FOR UPDATE}) until the end of the
	 * transaction. The table has no version column; the row lock makes two requests on the same
	 * draft (a double click on "Send", two supervisors signing) run one after the other, so the
	 * second one sees the new status (409) and a draft is never sent twice nor creates a second
	 * incident.
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select d from IncidentDraft d where d.id = :id")
	Optional<IncidentDraft> findForReviewById(@Param("id") Long id);

	/**
	 * Draft list, newest first: optional site ({@code null} = every site), optional site manager
	 * ({@code null} = any; the manager's own queue passes his id) and the statuses to show.
	 */
	@EntityGraph(attributePaths = { "site", "createdBy" })
	@Query("""
			select d from IncidentDraft d
			where (:siteId is null or d.site.id = :siteId)
			  and (:managerId is null or d.site.manager.id = :managerId)
			  and d.status in :statuses""")
	Page<IncidentDraft> search(@Param("siteId") Long siteId, @Param("managerId") Long managerId,
			@Param("statuses") Collection<IncidentDraftStatus> statuses, Pageable pageable);

	/** {@code @incidentDraftAccess}: is the draft on a site this user manages? */
	boolean existsByIdAndSite_Manager_Id(Long id, Long managerId);

	/** {@code @incidentDraftAccess}: has the site manager sent it to the supervisors? */
	boolean existsByIdAndSubmittedByIsNotNull(Long id);

}
