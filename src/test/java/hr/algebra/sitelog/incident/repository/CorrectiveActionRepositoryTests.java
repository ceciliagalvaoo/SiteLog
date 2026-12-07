package hr.algebra.sitelog.incident.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import org.hibernate.Hibernate;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import hr.algebra.sitelog.incident.domain.CorrectiveAction;
import hr.algebra.sitelog.incident.domain.CorrectiveActionStatus;
import hr.algebra.sitelog.incident.domain.Incident;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;
import hr.algebra.sitelog.support.JpaFixtures;
import hr.algebra.sitelog.support.RepositoryTest;
import jakarta.persistence.EntityManager;

/**
 * {@link CorrectiveActionRepository} on the V4 seed: OPEN actions due 15/12/2026 (ZG-02),
 * 31/01/2027 (ZG-01) and 15/02/2027 (ST-01, no assignee); one OVERDUE (ST-01); two DONE.
 */
@RepositoryTest
class CorrectiveActionRepositoryTests {

	private static final List<CorrectiveActionStatus> TO_DO = List.of(CorrectiveActionStatus.OPEN,
			CorrectiveActionStatus.OVERDUE);

	private final CorrectiveActionRepository actions;
	private final IncidentRepository incidents;
	private final JpaFixtures fixtures;

	@Autowired
	CorrectiveActionRepositoryTests(CorrectiveActionRepository actions, IncidentRepository incidents,
			EntityManager em) {
		this.actions = actions;
		this.incidents = incidents;
		this.fixtures = new JpaFixtures(em);
	}

	@Test
	void countByIncidentSiteIdAndStatusIn_countsOpenAndOverdueButNotDone() {
		assertThat(actions.countByIncident_Site_IdAndStatusIn(fixtures.site("ZG-01").getId(), TO_DO)).isEqualTo(1);
		assertThat(actions.countByIncident_Site_IdAndStatusIn(fixtures.site("ZG-02").getId(), TO_DO)).isEqualTo(1);
		assertThat(actions.countByIncident_Site_IdAndStatusIn(fixtures.site("ST-01").getId(), TO_DO)).isEqualTo(2);
		assertThat(actions.countByIncident_Site_IdAndStatusIn(fixtures.site("ST-01").getId(),
				List.of(CorrectiveActionStatus.DONE))).isEqualTo(1);
		assertThat(actions.countByIncident_Site_IdAndStatusIn(fixtures.newSite().getId(), TO_DO)).isZero();
	}

	@Test
	void markOverdueDueBefore_changesOnlyOpenActionsStrictlyBeforeTheDay_andReturnsExactlyThoseIds() {
		// due date equal to the parameter is not "before"
		assertThat(actions.markOverdueDueBefore(LocalDate.parse("2026-12-15"))).isEmpty();

		List<Long> changed = actions.markOverdueDueBefore(LocalDate.parse("2026-12-31"));

		assertThat(changed).hasSize(1);
		fixtures.flushAndClear();
		CorrectiveAction action = actions.findById(changed.getFirst()).orElseThrow();
		assertThat(action.getDescription()).isEqualTo("Provide pallet trucks and lifting aids for block deliveries.");
		assertThat(action.getStatus()).isEqualTo(CorrectiveActionStatus.OVERDUE);
		// a second run the same day finds nothing left to change
		assertThat(actions.markOverdueDueBefore(LocalDate.parse("2026-12-31"))).isEmpty();
	}

	@Test
	void markOverdueDueBefore_neverTouchesDoneOrAlreadyOverdueActions() {
		long doneBefore = countByStatus(CorrectiveActionStatus.DONE);
		long overdueBefore = countByStatus(CorrectiveActionStatus.OVERDUE);

		List<Long> changed = actions.markOverdueDueBefore(LocalDate.parse("2027-03-01"));

		assertThat(changed).hasSize(3);
		fixtures.flushAndClear();
		assertThat(countByStatus(CorrectiveActionStatus.DONE)).isEqualTo(doneBefore);
		assertThat(countByStatus(CorrectiveActionStatus.OVERDUE)).isEqualTo(overdueBefore + 3);
		assertThat(countByStatus(CorrectiveActionStatus.OPEN)).isZero();
	}

	@Test
	void findForNotificationByIdIn_fetchesIncidentSiteAndOptionalAssigneeInOneStatement() {
		List<Long> ids = actions.findAll().stream()
			.filter(a -> a.getStatus() == CorrectiveActionStatus.OPEN)
			.map(CorrectiveAction::getId)
			.toList();
		fixtures.flushAndClear();
		Statistics statistics = fixtures.freshStatistics();

		List<CorrectiveAction> loaded = actions.findForNotificationByIdIn(ids);

		assertThat(loaded).hasSize(3);
		// ordered by due date; the entity graph uses a left join on the optional assignee
		assertThat(loaded).extracting(a -> a.getIncident().getSite().getCode())
			.containsExactly("ZG-02", "ZG-01", "ST-01");
		assertThat(loaded).filteredOn(a -> a.getAssignee() == null).hasSize(1);
		assertThat(loaded).allSatisfy(a -> {
			assertThat(Hibernate.isInitialized(a.getIncident())).isTrue();
			assertThat(Hibernate.isInitialized(a.getIncident().getSite())).isTrue();
		});
		assertThat(statistics.getPrepareStatementCount()).isEqualTo(1);
	}

	private long countByStatus(CorrectiveActionStatus status) {
		return actions.findAll().stream().filter(a -> a.getStatus() == status).count();
	}

	@Test
	void save_withoutAssignee_isAllowed() {
		Incident incident = new Incident(fixtures.newSite(), Instant.parse("2026-11-03T08:00:00Z"), "Near miss",
				"Pallet tipped over.", Severity.LOW, IncidentCategory.NEAR_MISS, fixtures.user(JpaFixtures.MANAGER));
		CorrectiveAction action = new CorrectiveAction("Restack pallets", LocalDate.parse("2026-11-10"));
		incident.addCorrectiveAction(action);
		incidents.saveAndFlush(incident);
		fixtures.flushAndClear();

		CorrectiveAction loaded = actions.findById(action.getId()).orElseThrow();

		assertThat(loaded.getAssignee()).isNull();
		assertThat(loaded.getStatus()).isEqualTo(CorrectiveActionStatus.OPEN);
		assertThat(actions.countByIncident_Site_IdAndStatusIn(incident.getSite().getId(), TO_DO)).isEqualTo(1);
	}

}
