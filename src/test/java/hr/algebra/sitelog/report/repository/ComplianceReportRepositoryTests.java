package hr.algebra.sitelog.report.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

import hr.algebra.sitelog.dailylog.domain.DailyLog;
import hr.algebra.sitelog.dailylog.domain.LogStatus;
import hr.algebra.sitelog.incident.domain.CorrectiveAction;
import hr.algebra.sitelog.incident.domain.CorrectiveActionStatus;
import hr.algebra.sitelog.incident.domain.Incident;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.IncidentStatus;
import hr.algebra.sitelog.incident.domain.Severity;
import hr.algebra.sitelog.site.domain.Site;
import hr.algebra.sitelog.support.JpaFixtures;
import hr.algebra.sitelog.support.RepositoryTest;
import hr.algebra.sitelog.user.domain.AppUser;
import jakarta.persistence.EntityManager;

/**
 * The AR3 aggregate queries against PostgreSQL with a controlled data set on a fresh site, so every
 * number of the report is known in advance (the V4 seed has nothing in November 2026 on a new site).
 *
 * <p>Period 2 Nov (Mon) - 15 Nov 2026 (Sun), "today" 12 Nov (Thu), zone Europe/Zagreb (UTC+1).
 * <ul>
 * <li>Logs: 2 Nov SIGNED_OFF, 3 Nov SIGNED_OFF revision 1, 4 Nov REOPENED revision 1, 5 Nov DRAFT,
 * 7 Nov (Saturday) SIGNED_OFF; outside: 1 Nov (Sunday) and 30 Oct. Working days with a log: 4.</li>
 * <li>Incidents in the period: LOW/NEAR_MISS/REPORTED, MEDIUM/NEAR_MISS/UNDER_REVIEW,
 * HIGH/FALL/SIGNED_OFF, CRITICAL/FALL/CLOSED at 15 Nov 23:30 Zagreb (last minutes of the period),
 * LOW/MACHINERY/REPORTED at 2 Nov 00:30 Zagreb (= 1 Nov 23:30 UTC, inside); outside: 1 Nov 23:30
 * Zagreb.</li>
 * <li>Actions: OPEN due 20 Nov (open); OPEN due 10 Nov (overdue, the job has not run); OVERDUE;
 * DONE on 9 Nov 23:30 Zagreb, due 9 Nov (on time); DONE on 10 Nov 00:30 Zagreb = 9 Nov 23:30 UTC,
 * due 9 Nov (LATE - in UTC it would look on time); DONE on 11 Nov, due 20 Nov (on time); one OPEN
 * action on the incident outside the period (not counted).</li>
 * </ul>
 */
@RepositoryTest
class ComplianceReportRepositoryTests {

	static final ZoneId ZAGREB = ZoneId.of("Europe/Zagreb");

	static final LocalDate FROM = LocalDate.parse("2026-11-02");

	static final LocalDate TO = LocalDate.parse("2026-11-15");

	static final LocalDate TODAY = LocalDate.parse("2026-11-12");

	static final Instant START = FROM.atStartOfDay(ZAGREB).toInstant();

	static final Instant END = TO.plusDays(1).atStartOfDay(ZAGREB).toInstant();

	private final ComplianceReportRepository reports;

	private final EntityManager em;

	private final JpaFixtures fixtures;

	private Site site;

	private Site finishedSite;

	private AppUser supervisor;

	@Autowired
	ComplianceReportRepositoryTests(ComplianceReportRepository reports, EntityManager em) {
		this.reports = reports;
		this.em = em;
		this.fixtures = new JpaFixtures(em);
	}

	@BeforeEach
	void seed() {
		supervisor = fixtures.user(JpaFixtures.SUPERVISOR);
		AppUser manager = fixtures.user(JpaFixtures.MANAGER);
		site = fixtures.newSite();
		site.setName("AAA compliance test site");

		log("2026-10-30", LogStatus.SIGNED_OFF, 0);
		log("2026-11-01", LogStatus.DRAFT, 0);
		log("2026-11-02", LogStatus.SIGNED_OFF, 0);
		log("2026-11-03", LogStatus.SIGNED_OFF, 1);
		log("2026-11-04", LogStatus.REOPENED, 1);
		log("2026-11-05", LogStatus.DRAFT, 0);
		log("2026-11-07", LogStatus.SIGNED_OFF, 0);

		Incident nearMiss = incident(site, "2026-11-03T09:00:00Z", Severity.LOW, IncidentCategory.NEAR_MISS,
				IncidentStatus.REPORTED);
		action(nearMiss, "2026-11-20", CorrectiveActionStatus.OPEN, null, manager);
		action(nearMiss, "2026-11-10", CorrectiveActionStatus.OPEN, null, null);
		Incident review = incident(site, "2026-11-05T09:00:00Z", Severity.MEDIUM, IncidentCategory.NEAR_MISS,
				IncidentStatus.UNDER_REVIEW);
		action(review, "2026-11-08", CorrectiveActionStatus.OVERDUE, null, manager);
		Incident fall = incident(site, "2026-11-06T09:00:00Z", Severity.HIGH, IncidentCategory.FALL_FROM_HEIGHT,
				IncidentStatus.SIGNED_OFF);
		action(fall, "2026-11-09", CorrectiveActionStatus.DONE, "2026-11-09T22:30:00Z", manager);
		action(fall, "2026-11-09", CorrectiveActionStatus.DONE, "2026-11-09T23:30:00Z", manager);
		Incident closed = incident(site, "2026-11-15T22:30:00Z", Severity.CRITICAL, IncidentCategory.FALL_FROM_HEIGHT,
				IncidentStatus.CLOSED);
		action(closed, "2026-11-20", CorrectiveActionStatus.DONE, "2026-11-11T08:00:00Z", supervisor);
		incident(site, "2026-11-01T23:30:00Z", Severity.LOW, IncidentCategory.MACHINERY, IncidentStatus.REPORTED);
		Incident outside = incident(site, "2026-11-01T22:30:00Z", Severity.LOW, IncidentCategory.MACHINERY,
				IncidentStatus.REPORTED);
		action(outside, "2026-11-20", CorrectiveActionStatus.OPEN, null, null);

		finishedSite = fixtures.newSite();
		finishedSite.setEndDate(LocalDate.parse("2026-10-31"));
		fixtures.flushAndClear();
	}

	// ---------------------------------------------------------------- daily logs

	@Test
	void dailyLogCountsOfOneSiteCountStatusesRevisionsAndWorkingDayLogs() {
		List<SiteLogCounts> rows = reports.dailyLogCountsBySite(site.getId(), FROM, TO, TODAY);

		assertThat(rows).singleElement().satisfies(row -> {
			assertThat(row.siteCode()).isEqualTo(site.getCode());
			assertThat(row.siteStartDate()).isEqualTo(LocalDate.parse("2026-01-01"));
			assertThat(row.siteEndDate()).isNull();
			assertThat(row.total()).isEqualTo(5);
			assertThat(row.signedOff()).isEqualTo(3);
			assertThat(row.draft()).isEqualTo(1);
			assertThat(row.reopened()).isEqualTo(1);
			assertThat(row.revised()).isEqualTo(2);
			// 2, 3, 4 and 5 Nov; the Saturday log does not count against a working day
			assertThat(row.workingDayLogs()).isEqualTo(4);
		});
	}

	@Test
	void aSiteWithoutLogsStillGetsItsRowAndAnUnknownSiteGetsNone() {
		assertThat(reports.dailyLogCountsBySite(finishedSite.getId(), FROM, TO, TODAY)).singleElement()
			.satisfies(row -> {
				assertThat(row.total()).isZero();
				assertThat(row.siteEndDate()).isEqualTo(LocalDate.parse("2026-10-31"));
			});
		assertThat(reports.dailyLogCountsBySite(-1L, FROM, TO, TODAY)).isEmpty();
	}

	@Test
	void everySiteReportListsOnlyTheSitesActiveInThePeriod() {
		List<SiteLogCounts> rows = reports.dailyLogCountsBySite(null, FROM, TO, TODAY);

		assertThat(rows).extracting(SiteLogCounts::siteId).contains(site.getId()).doesNotContain(finishedSite.getId());
		assertThat(rows.getFirst().siteId()).as("ordered by name").isEqualTo(site.getId());
	}

	// ---------------------------------------------------------------- incidents

	@Test
	void incidentCountsUseTheSitesTimeZoneForThePeriodBoundaries() {
		List<IncidentCount> rows = reports.incidentCounts(site.getId(), START, END);

		assertThat(rows.stream().mapToLong(IncidentCount::count).sum()).isEqualTo(5);
		assertThat(sum(rows, IncidentCount::severity)).containsEntry(Severity.LOW, 2L)
			.containsEntry(Severity.MEDIUM, 1L).containsEntry(Severity.HIGH, 1L).containsEntry(Severity.CRITICAL, 1L);
		assertThat(sum(rows, IncidentCount::category)).containsEntry(IncidentCategory.NEAR_MISS, 2L)
			.containsEntry(IncidentCategory.FALL_FROM_HEIGHT, 2L).containsEntry(IncidentCategory.MACHINERY, 1L)
			.hasSize(3);
		assertThat(sum(rows, IncidentCount::status)).containsEntry(IncidentStatus.REPORTED, 2L)
			.containsEntry(IncidentStatus.UNDER_REVIEW, 1L).containsEntry(IncidentStatus.SIGNED_OFF, 1L)
			.containsEntry(IncidentStatus.CLOSED, 1L);
	}

	@Test
	void incidentCountsOfEverySiteIncludeThisSite() {
		long everySite = reports.incidentCounts(null, START, END).stream().mapToLong(IncidentCount::count).sum();

		assertThat(everySite).isGreaterThanOrEqualTo(5);
	}

	// ---------------------------------------------------------------- corrective actions

	@Test
	void correctiveActionCountsSplitOpenOverdueAndDoneOnTimeInTheSitesTimeZone() {
		CorrectiveActionCounts counts = reports.correctiveActionCounts(site.getId(), START, END, TODAY,
				ZAGREB.getId());

		assertThat(counts).isEqualTo(new CorrectiveActionCounts(6, 1, 3, 2, 2));
	}

	@Test
	void correctiveActionCountsAreZeroWithoutIncidents() {
		CorrectiveActionCounts counts = reports.correctiveActionCounts(finishedSite.getId(), START, END, TODAY,
				ZAGREB.getId());

		assertThat(counts).isEqualTo(new CorrectiveActionCounts(0, 0, 0, 0, 0));
	}

	@Test
	void actionTableFiltersByTheStatusAsOfToday() {
		PageRequest page = PageRequest.of(0, 20, Sort.by("dueDate", "id"));

		Page<ComplianceActionRow> overdue = reports.correctiveActions(site.getId(), START, END, TODAY, "OVERDUE", page);
		assertThat(overdue.getContent()).extracting(ComplianceActionRow::dueDate)
			.containsExactly(LocalDate.parse("2026-11-08"), LocalDate.parse("2026-11-10"));
		assertThat(overdue.getContent()).extracting(ComplianceActionRow::status)
			.containsExactly(CorrectiveActionStatus.OVERDUE, CorrectiveActionStatus.OPEN);
		assertThat(overdue.getContent().get(1).assigneeName()).as("optional assignee").isNull();

		assertThat(reports.correctiveActions(site.getId(), START, END, TODAY, "OPEN", page).getTotalElements())
			.isEqualTo(1);
		assertThat(reports.correctiveActions(site.getId(), START, END, TODAY, "DONE", page).getTotalElements())
			.isEqualTo(3);
		Page<ComplianceActionRow> all = reports.correctiveActions(site.getId(), START, END, TODAY, "ALL",
				PageRequest.of(0, 4, Sort.by("dueDate", "id")));
		assertThat(all.getTotalElements()).isEqualTo(6);
		assertThat(all.getContent()).hasSize(4);
		assertThat(all.getContent().getFirst().siteCode()).isEqualTo(site.getCode());
		assertThat(all.getContent().getFirst().incidentTitle()).isEqualTo("Incident MEDIUM");
	}

	/**
	 * {@code siteId = null} runs the "every site" query (no site condition, M4-02): it sees this
	 * site's rows plus any other site's, and agrees with the per-site query for this site.
	 */
	@Test
	void everySiteQueriesIncludeThisSitesActions() {
		CorrectiveActionCounts everySite = reports.correctiveActionCounts(null, START, END, TODAY, ZAGREB.getId());
		CorrectiveActionCounts thisSite = reports.correctiveActionCountsOfSite(site.getId(), START, END, TODAY,
				ZAGREB.getId());
		Page<ComplianceActionRow> rows = reports.correctiveActions(null, START, END, TODAY, "ALL",
				PageRequest.of(0, 50, Sort.by("dueDate", "id")));

		assertThat(thisSite).isEqualTo(new CorrectiveActionCounts(6, 1, 3, 2, 2));
		assertThat(everySite.total()).isGreaterThanOrEqualTo(thisSite.total());
		assertThat(rows.getTotalElements()).isEqualTo(everySite.total());
		assertThat(rows.getContent()).filteredOn(row -> row.siteId().equals(site.getId())).hasSize(6);
	}

	@Test
	void eachQueryIsOneStatementAndThePageAddsItsCount() {
		Statistics statistics = fixtures.freshStatistics();

		reports.dailyLogCountsBySite(site.getId(), FROM, TO, TODAY);
		reports.incidentCounts(site.getId(), START, END);
		reports.correctiveActionCounts(site.getId(), START, END, TODAY, ZAGREB.getId());
		assertThat(statistics.getPrepareStatementCount()).isEqualTo(3);

		statistics.clear();
		reports.correctiveActions(site.getId(), START, END, TODAY, "ALL", PageRequest.of(0, 2, Sort.by("dueDate")));
		assertThat(statistics.getPrepareStatementCount()).as("page + count").isEqualTo(2);
		assertThat(statistics.getEntityLoadCount()).as("constructor expressions load no entity").isZero();
	}

	// ---------------------------------------------------------------- fixtures

	private void log(String date, LogStatus status, int revision) {
		DailyLog log = new DailyLog(site, LocalDate.parse(date));
		log.setStatus(status);
		log.setRevision(revision);
		if (status != LogStatus.DRAFT) {
			log.setSignedOffBy(site.getManager());
			log.setSignedOffAt(Instant.parse(date + "T16:00:00Z"));
		}
		em.persist(log);
	}

	private Incident incident(Site where, String occurredAt, Severity severity, IncidentCategory category,
			IncidentStatus status) {
		Incident incident = new Incident(where, Instant.parse(occurredAt), "Incident " + severity, "Description",
				severity, category, where.getManager());
		incident.setStatus(status);
		if (!status.isOpen()) {
			incident.setSignedOffBy(supervisor);
			incident.setSignedOffAt(Instant.parse(occurredAt).plusSeconds(3600));
			incident.setRootCause("Root cause");
			incident.setWitnesses("Witness");
			incident.setMedicalTreatment("None");
			incident.setAuthorityNotified(false);
		}
		em.persist(incident);
		return incident;
	}

	private void action(Incident incident, String dueDate, CorrectiveActionStatus status, String completedAt,
			AppUser assignee) {
		CorrectiveAction action = new CorrectiveAction("Action due " + dueDate, LocalDate.parse(dueDate));
		action.setAssignee(assignee);
		if (status == CorrectiveActionStatus.DONE) {
			action.complete("Done for the report test", assignee, Instant.parse(completedAt));
		}
		else {
			action.setStatus(status);
		}
		incident.addCorrectiveAction(action);
	}

	private static <K> Map<K, Long> sum(List<IncidentCount> rows, Function<IncidentCount, K> key) {
		return rows.stream().collect(Collectors.groupingBy(key, Collectors.summingLong(IncidentCount::count)));
	}

}
