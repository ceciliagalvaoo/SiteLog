package hr.algebra.sitelog.ai.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.annotation.DirtiesContext;

import hr.algebra.sitelog.TestcontainersConfiguration;
import hr.algebra.sitelog.ai.adapter.StubIncidentDraftExtractor;
import hr.algebra.sitelog.ai.domain.IncidentDraftStatus;
import hr.algebra.sitelog.ai.domain.ManualInputReason;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;
import hr.algebra.sitelog.support.RunAs;

/**
 * Shift note -> draft end to end on PostgreSQL with the real security and the stub extractor
 * (tests never run with the {@code ai} profile). Proves that a draft is all that is stored -
 * no incident appears without the supervisor's sign-off - that the draft is the site manager's
 * until he sends it (V14: not in the supervisors' queue, 403 for them, only his own sites), and
 * that the cap holds on the persisted counter. The limit is lowered to 3 for this class.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "sitelog.ai.daily-request-limit=3")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IncidentDraftFlowTests {

	static final String MANAGER = "manager@sitelog.test";

	static final String SPLIT_MANAGER = "manager.split@sitelog.test";

	static final String SUPERVISOR = "supervisor@sitelog.test";

	@Autowired
	UserDetailsService users;

	@Autowired
	IncidentDraftService drafts;

	@Autowired
	IncidentDraftReviewService review;

	@Autowired
	IncidentDraftExtractor extractor;

	@Autowired
	JdbcTemplate jdbc;

	Long siteId(String code) {
		return jdbc.queryForObject("select id from site where code = ?", Long.class, code);
	}

	long count(String table) {
		return jdbc.queryForObject("select count(*) from " + table, Long.class);
	}

	@Test
	void withoutTheAiProfile_theStubIsTheExtractor() {
		assertThat(extractor).isInstanceOf(StubIncidentDraftExtractor.class);
	}

	@Test
	void managerShiftNote_storesOnlyADraft_neverAnIncident() {
		long incidentsBefore = count("incident");
		String crew = jdbc.queryForObject("select name from crew where active order by name limit 1", String.class);

		IncidentDraftView draft = RunAs.user(users, MANAGER, () -> drafts.createFromShiftNote(siteId("ZG-01"),
				"A worker of " + crew + " fell from the scaffold, ambulance called.", Locale.ENGLISH));

		assertThat(draft.status()).isEqualTo(IncidentDraftStatus.MANAGER_REVIEW);
		assertThat(draft.ai().severity()).isEqualTo(Severity.CRITICAL);
		assertThat(draft.severity()).isEqualTo(Severity.CRITICAL);
		assertThat(draft.category()).isEqualTo(IncidentCategory.FALL_FROM_HEIGHT);
		assertThat(draft.affectedCrewNames()).containsExactly(crew);
		assertThat(draft.affectedCrews()).singleElement().satisfies(option -> assertThat(option.name()).isEqualTo(crew));
		assertThat(draft.incidentId()).isNull();
		assertThat(count("incident")).isEqualTo(incidentsBefore);
		assertThat(jdbc.queryForObject("select status from incident_draft where id = ?", String.class, draft.id()))
			.isEqualTo("MANAGER_REVIEW");

		IncidentDraftView reloaded = RunAs.user(users, SUPERVISOR, () -> drafts.get(draft.id()));
		assertThat(reloaded).isEqualTo(draft);
		// not sent: in the manager's queue, not in the supervisors'
		assertThat(RunAs.user(users, SUPERVISOR, () -> drafts.list(null, null, PageRequest.of(0, 50))))
			.extracting(IncidentDraftListItem::id)
			.doesNotContain(draft.id());
		assertThat(RunAs.user(users, MANAGER, () -> drafts.list(null, null, PageRequest.of(0, 50))))
			.extracting(IncidentDraftListItem::id)
			.contains(draft.id());
	}

	@Test
	void managerSendsTheDraft_thenOnlyTheSupervisorsSignatureCreatesTheIncident() {
		long incidentsBefore = count("incident");
		Long site = siteId("ZG-02");
		IncidentDraftView draft = RunAs.user(users, MANAGER, () -> drafts.createFromShiftNote(site,
				"Flow test: a bucket fell next to a worker, nobody hurt.", Locale.ENGLISH));
		Long id = draft.id();
		IncidentDraftEdit edit = new IncidentDraftEdit(Severity.MEDIUM, IncidentCategory.STRUCK_BY_OBJECT, List.of(),
				"Area closed.", "Flow test: bucket fell", "A bucket fell from level 3.",
				Instant.now().minus(1, ChronoUnit.HOURS), null, null, null, null, null);

		// the supervisor has no right on it yet; another site's manager neither
		assertThatThrownBy(() -> RunAs.user(users, SUPERVISOR, () -> review.reject(id)))
			.isInstanceOf(AccessDeniedException.class);
		assertThatThrownBy(() -> RunAs.user(users, SPLIT_MANAGER, () -> review.submit(id, edit)))
			.isInstanceOf(AccessDeniedException.class);

		RunAs.user(users, MANAGER, () -> review.submit(id, edit));
		IncidentDraftView sent = RunAs.user(users, SUPERVISOR, () -> drafts.get(id));

		assertThat(sent.status()).isEqualTo(IncidentDraftStatus.PENDING_REVIEW);
		assertThat(sent.submittedByName()).isNotNull();
		assertThat(sent.severity()).isEqualTo(Severity.MEDIUM);
		assertThat(sent.ai()).isEqualTo(draft.ai());
		assertThat(count("incident")).isEqualTo(incidentsBefore);
		assertThat(RunAs.user(users, SUPERVISOR, () -> drafts.list(null, null, PageRequest.of(0, 50))))
			.extracting(IncidentDraftListItem::id)
			.contains(id);

		RunAs.user(users, SUPERVISOR, () -> review.reject(id));
		assertThat(count("incident")).isEqualTo(incidentsBefore);
	}

	@Test
	void noteWithoutIncident_staysWithTheManager_withTheReason() {
		IncidentDraftView draft = RunAs.user(users, MANAGER, () -> drafts.createFromShiftNote(siteId("ZG-01"),
				"Concrete poured on level 2 as planned.", Locale.ENGLISH));

		assertThat(draft.status()).isEqualTo(IncidentDraftStatus.MANAGER_REVIEW);
		assertThat(draft.manualInputReason()).isEqualTo(ManualInputReason.NO_INCIDENT_DETECTED);
	}

	@Test
	void onlyTheManagerOfTheSite_mayWriteShiftNotes() {
		Long zagreb = siteId("ZG-01");

		assertThatThrownBy(() -> RunAs.user(users, SUPERVISOR,
				() -> drafts.createFromShiftNote(zagreb, "Fire in the container.", Locale.ENGLISH)))
			.isInstanceOf(AccessDeniedException.class);
		assertThatThrownBy(() -> RunAs.user(users, SPLIT_MANAGER,
				() -> drafts.createFromShiftNote(zagreb, "Fire in the container.", Locale.ENGLISH)))
			.isInstanceOf(AccessDeniedException.class);
	}

	@Test
	void requestCap_fourthCallOfTheDayIsRefused_andNothingIsStored() {
		Long split = siteId("ST-01");
		for (int i = 0; i < 3; i++) {
			RunAs.user(users, SPLIT_MANAGER, () -> drafts.createFromShiftNote(split, "Worker slipped.", Locale.ENGLISH));
		}
		long draftsBefore = count("incident_draft");

		assertThatThrownBy(() -> RunAs.user(users, SPLIT_MANAGER,
				() -> drafts.createFromShiftNote(split, "Worker slipped again.", Locale.ENGLISH)))
			.isInstanceOf(AiRequestLimitExceededException.class);

		assertThat(count("incident_draft")).isEqualTo(draftsBefore);
		AiUsageToday usage = RunAs.user(users, SPLIT_MANAGER, () -> drafts.usageToday());
		assertThat(usage.used()).isEqualTo(3);
		assertThat(usage.exhausted()).isTrue();
	}

}
