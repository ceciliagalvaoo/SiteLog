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

	/** Draft detail / review page: site, author, reviewer and incident in one statement. */
	@EntityGraph(attributePaths = { "site", "createdBy", "reviewedBy", "incident" })
	@Query("select d from IncidentDraft d where d.id = :id")
	Optional<IncidentDraft> findDetailById(@Param("id") Long id);

	/**
	 * The draft a supervisor is about to edit, reject or accept, locked ({@code SELECT ... FOR
	 * UPDATE}) until the end of the review transaction. The table has no version column; the
	 * row lock makes two supervisors deciding the same draft run one after the other, so the
	 * second one sees it already ACCEPTED / REJECTED (409) and never creates a second incident.
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select d from IncidentDraft d where d.id = :id")
	Optional<IncidentDraft> findForReviewById(@Param("id") Long id);

	/**
	 * Draft list, newest first: optional site ({@code null} = every site) and the statuses to show
	 * (the review queue passes PENDING_REVIEW and NEEDS_MANUAL_INPUT).
	 */
	@EntityGraph(attributePaths = { "site", "createdBy" })
	@Query("""
			select d from IncidentDraft d
			where (:siteId is null or d.site.id = :siteId)
			  and d.status in :statuses""")
	Page<IncidentDraft> search(@Param("siteId") Long siteId, @Param("statuses") Collection<IncidentDraftStatus> statuses,
			Pageable pageable);

}
