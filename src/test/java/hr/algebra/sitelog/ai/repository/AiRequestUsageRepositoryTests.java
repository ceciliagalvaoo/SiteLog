package hr.algebra.sitelog.ai.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import hr.algebra.sitelog.ai.domain.IncidentDraft;
import hr.algebra.sitelog.ai.domain.IncidentDraftStatus;
import hr.algebra.sitelog.ai.domain.ManualInputReason;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;
import hr.algebra.sitelog.site.repository.SiteRepository;
import hr.algebra.sitelog.support.RepositoryTest;
import hr.algebra.sitelog.user.repository.AppUserRepository;
import jakarta.persistence.EntityManager;

/** V8 on PostgreSQL: the atomic counter of the request cap and the draft columns it adds. */
@RepositoryTest
@Import(AiRequestUsageRepository.class)
class AiRequestUsageRepositoryTests {

	static final LocalDate DAY = LocalDate.of(2026, 11, 29);

	@Autowired
	AiRequestUsageRepository usage;

	@Autowired
	IncidentDraftRepository drafts;

	@Autowired
	SiteRepository sites;

	@Autowired
	AppUserRepository users;

	@Autowired
	EntityManager entityManager;

	@Autowired
	JdbcTemplate jdbc;

	Long userId(String email) {
		return users.findAll().stream().filter(u -> u.getEmail().equals(email)).findFirst().orElseThrow().getId();
	}

	@Test
	void incrementAndGet_countsPerUserAndDay() {
		Long manager = userId("manager@sitelog.test");
		Long other = userId("manager.split@sitelog.test");

		assertThat(usage.countFor(manager, DAY)).isZero();
		assertThat(usage.incrementAndGet(manager, DAY)).isEqualTo(1);
		assertThat(usage.incrementAndGet(manager, DAY)).isEqualTo(2);
		assertThat(usage.incrementAndGet(other, DAY)).isEqualTo(1);
		assertThat(usage.incrementAndGet(manager, DAY.plusDays(1))).isEqualTo(1);

		assertThat(usage.countFor(manager, DAY)).isEqualTo(2);
		assertThat(jdbc.queryForObject("select count(*) from ai_request_usage where user_id = ?", Long.class, manager))
			.isEqualTo(2L);
	}

	@Test
	void draft_roundTripsTheV8AndV14ColumnsAndTheCrewNames() {
		var site = sites.findAll().getFirst();
		var author = users.getReferenceById(userId("manager@sitelog.test"));
		IncidentDraft draft = new IncidentDraft(site, "Forklift hit a rack.", author, java.time.Instant.now());
		draft.recordAiProposal(Severity.MEDIUM, IncidentCategory.MACHINERY, List.of("Elektro Novak", "Babić Concrete"),
				"Machine stopped.", "A crew that is not registered.", ManualInputReason.UNKNOWN_CREW);
		Long id = drafts.saveAndFlush(draft).getId();
		entityManager.clear();

		IncidentDraft loaded = drafts.findDetailById(id).orElseThrow();
		assertThat(loaded.getStatus()).isEqualTo(IncidentDraftStatus.MANAGER_REVIEW);
		assertThat(loaded.getSubmittedBy()).isNull();
		assertThat(loaded.getAiSeverity()).isEqualTo(Severity.MEDIUM);
		assertThat(loaded.getAiAffectedCrewNames()).containsExactly("Elektro Novak", "Babić Concrete");
		assertThat(loaded.getAiImmediateAction()).isEqualTo("Machine stopped.");
		assertThat(loaded.getManualInputReason()).isEqualTo(ManualInputReason.UNKNOWN_CREW);
		assertThat(loaded.getAffectedCrewNames()).containsExactly("Elektro Novak", "Babić Concrete");
		assertThat(loaded.getRationale()).isEqualTo("A crew that is not registered.");
		assertThat(jdbc.queryForObject("select affected_crews from incident_draft where id = ?", String.class, id))
			.isEqualTo("Elektro Novak\nBabić Concrete");
	}

	@Test
	void seedDrafts_areReadable_andTheOldManualInputRowGotAReason() {
		List<IncidentDraft> all = drafts.findAll();

		assertThat(all).extracting(IncidentDraft::getStatus).contains(IncidentDraftStatus.PENDING_REVIEW);
		assertThat(all).filteredOn(d -> d.getStatus() == IncidentDraftStatus.NEEDS_MANUAL_INPUT)
			.allSatisfy(d -> assertThat(d.getManualInputReason()).isNotNull());
	}

	/** V14 backfill: drafts from before the manager's review count as sent by their author when created. */
	@Test
	void seedDrafts_afterV14_wereSentByTheirAuthor_andKeepTheAiProposal() {
		// the three V4 rows (written on 28-30 Oct 2026, before V14)
		assertThat(jdbc.queryForObject("""
				select count(*) from incident_draft
				where created_at < '2026-11-01' and submitted_by = created_by and submitted_at = created_at""",
				Long.class)).isEqualTo(3L);
		// the accepted one can no longer change: its AI columns and its signed incident fields
		assertThat(jdbc.queryForMap("""
				select d.ai_severity, d.ai_category, d.ai_affected_crews, d.title = i.title as same_title
				from incident_draft d join incident i on i.id = d.incident_id
				where d.created_at < '2026-11-01' and d.status = 'ACCEPTED'"""))
			.containsEntry("ai_severity", "LOW")
			.containsEntry("ai_category", "SLIP_TRIP")
			.containsEntry("ai_affected_crews", "Elektro Novak")
			.containsEntry("same_title", true);
	}

}
