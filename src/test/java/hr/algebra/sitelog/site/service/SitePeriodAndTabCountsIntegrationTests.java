package hr.algebra.sitelog.site.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.annotation.DirtiesContext;

import hr.algebra.sitelog.TestcontainersConfiguration;
import hr.algebra.sitelog.common.exception.InvalidFieldException;
import hr.algebra.sitelog.crew.service.CrewService;
import hr.algebra.sitelog.dailylog.domain.Weather;
import hr.algebra.sitelog.dailylog.service.CrewAssignmentCommand;
import hr.algebra.sitelog.dailylog.service.DailyLogCommand;
import hr.algebra.sitelog.dailylog.service.DailyLogService;
import hr.algebra.sitelog.dailylog.service.WorkEntryCommand;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;
import hr.algebra.sitelog.incident.service.IncidentCommand;
import hr.algebra.sitelog.incident.service.IncidentService;
import hr.algebra.sitelog.support.RunAs;

/**
 * Week-16 fixes end to end on PostgreSQL with the real security: the site tab counters are the
 * totals of the site (they follow creating / closing incidents and creating / deleting logs, and
 * the overview's "open incidents" KPI stays the open ones), daily logs and incidents must be
 * dated inside the site period, a site period cannot leave existing records out, and a LOW
 * incident notifies the safety supervisors. Committed transactions (not {@code @Transactional}),
 * so the V15 triggers run as in production; {@code @DirtiesContext} drops the container afterwards.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SitePeriodAndTabCountsIntegrationTests {

	static final String ADMIN = "admin@sitelog.test";

	static final String MANAGER = "manager@sitelog.test";

	static final String SUPERVISOR = "supervisor@sitelog.test";

	static final ZoneId ZONE = ZoneId.of("Europe/Zagreb");

	@Autowired
	UserDetailsService users;

	@Autowired
	SiteService siteService;

	@Autowired
	CrewService crewService;

	@Autowired
	DailyLogService dailyLogService;

	@Autowired
	IncidentService incidentService;

	@Autowired
	JdbcTemplate jdbc;

	LocalDate today;

	LocalDate start;

	Long managerId;

	Long siteId;

	Long crewId;

	String code;

	@BeforeEach
	void site() {
		today = LocalDate.now(ZONE);
		start = today.minusDays(10);
		managerId = jdbc.queryForObject("select id from app_user where email = ?", Long.class, MANAGER);
		code = "SP-" + System.nanoTime() % 100000;
		siteId = as(ADMIN, () -> siteService.create(new SiteCommand(code, "Period site", "Test street 1", null, start,
				null, managerId)));
		crewId = as(MANAGER, () -> crewService.activeOptions().getFirst().id());
	}

	private DailyLogCommand log(LocalDate date) {
		return new DailyLogCommand(date, Weather.SUNNY, "notes",
				List.of(new WorkEntryCommand(null, "Formwork", "Level 1", LocalTime.of(7, 0), LocalTime.of(15, 0),
						List.of(new CrewAssignmentCommand(null, crewId, new BigDecimal("8"), 3, "task")))));
	}

	private static IncidentCommand incident(Instant occurredAt) {
		return new IncidentCommand(occurredAt, "Slip on wet stairs", "Worker slipped", Severity.LOW,
				IncidentCategory.SLIP_TRIP, null, List.of(), null, null, null, null);
	}

	private SiteCommand period(LocalDate newStart, LocalDate newEnd, String name) {
		return new SiteCommand(code, name, "Test street 1", null, newStart, newEnd, managerId);
	}

	private <T> T as(String email, Supplier<T> action) {
		return RunAs.user(users, email, action);
	}

	private void as(String email, Runnable action) {
		RunAs.user(users, email, action);
	}

	@Test
	void tabCountsAreTheSiteTotals_andFollowCreatingAndClosingIncidentsAndLogs() {
		assertThat(as(MANAGER, () -> siteService.tabCounts(siteId))).isEqualTo(new SiteTabCounts(0, 0));

		Long logId = as(MANAGER, () -> dailyLogService.create(siteId, log(today.minusDays(1))));
		Long incidentId = as(MANAGER, () -> incidentService.report(siteId,
				incident(Instant.now().minus(1, ChronoUnit.HOURS))));
		assertThat(as(MANAGER, () -> siteService.tabCounts(siteId))).isEqualTo(new SiteTabCounts(1, 1));

		// close the incident: the tab still counts it, the overview KPI "open incidents" does not
		Long v0 = as(SUPERVISOR, () -> incidentService.getDetail(incidentId)).version();
		as(SUPERVISOR, () -> incidentService.startReview(incidentId, v0));
		Long v1 = as(SUPERVISOR, () -> incidentService.getDetail(incidentId)).version();
		as(SUPERVISOR, () -> incidentService.signOff(incidentId, v1));
		Long v2 = as(SUPERVISOR, () -> incidentService.getDetail(incidentId)).version();
		as(SUPERVISOR, () -> incidentService.close(incidentId, v2));
		assertThat(as(SUPERVISOR, () -> siteService.tabCounts(siteId))).isEqualTo(new SiteTabCounts(1, 1));
		assertThat(as(SUPERVISOR, () -> siteService.get(siteId)).openIncidentCount()).isZero();

		Long logVersion = as(MANAGER, () -> dailyLogService.getDetail(logId)).version();
		as(MANAGER, () -> dailyLogService.delete(logId, logVersion));
		assertThat(as(MANAGER, () -> siteService.tabCounts(siteId))).isEqualTo(new SiteTabCounts(0, 1));
	}

	@Test
	void aLowIncident_notifiesEverySafetySupervisorWithTheReportedText() {
		Long incidentId = as(MANAGER, () -> incidentService.report(siteId,
				incident(Instant.now().minus(1, ChronoUnit.HOURS))));

		assertThat(jdbc.queryForObject("""
				select count(*) from notification n join app_user u on u.id = n.recipient_id
				where u.email = ? and n.type = 'INCIDENT_REPORTED' and n.link = ?""", Long.class, SUPERVISOR,
				"/incidents/" + incidentId)).isEqualTo(1);
		assertThat(jdbc.queryForObject("select count(*) from notification where type = 'HIGH_SEVERITY_INCIDENT' "
				+ "and link = ?", Long.class, "/incidents/" + incidentId)).isZero();
	}

	@Test
	void logsAndIncidentsOutsideTheSitePeriod_areRefusedBeforeReachingTheDatabase() {
		assertThatThrownBy(() -> as(MANAGER, () -> dailyLogService.create(siteId, log(start.minusDays(1)))))
			.isInstanceOfSatisfying(InvalidFieldException.class,
					e -> assertThat(e.getMessageKey()).isEqualTo(DailyLogService.DATE_BEFORE_SITE_START));
		Instant dayBeforeStart = start.minusDays(1).atTime(12, 0).atZone(ZONE).toInstant();
		assertThatThrownBy(() -> as(MANAGER, () -> incidentService.report(siteId, incident(dayBeforeStart))))
			.isInstanceOfSatisfying(InvalidFieldException.class,
					e -> assertThat(e.getMessageKey()).isEqualTo(IncidentService.OCCURRED_BEFORE_SITE_START));

		// a finished site takes no log after its end date
		as(ADMIN, () -> siteService.update(siteId, period(start, today.minusDays(3), "Period site")));
		assertThatThrownBy(() -> as(MANAGER, () -> dailyLogService.create(siteId, log(today.minusDays(2)))))
			.isInstanceOfSatisfying(InvalidFieldException.class,
					e -> assertThat(e.getMessageKey()).isEqualTo(DailyLogService.DATE_AFTER_SITE_END));
		as(MANAGER, () -> dailyLogService.create(siteId, log(today.minusDays(3))));
		assertThat(jdbc.queryForObject("select count(*) from daily_log where site_id = ?", Long.class, siteId))
			.isEqualTo(1);
	}

	@Test
	void theSitePeriodCannotLeaveOutExistingRecords_butRenamingStillWorks() {
		as(MANAGER, () -> dailyLogService.create(siteId, log(today.minusDays(5))));
		as(MANAGER, () -> incidentService.report(siteId, incident(today.minusDays(2).atTime(10, 0).atZone(ZONE)
			.toInstant())));

		assertThatThrownBy(() -> as(ADMIN, () -> siteService.update(siteId, period(today.minusDays(4), null,
				"Period site"))))
			.isInstanceOfSatisfying(InvalidFieldException.class, e -> {
				assertThat(e.getField()).isEqualTo("startDate");
				assertThat(e.getMessageKey()).isEqualTo(SiteService.START_AFTER_RECORDS);
			});
		assertThatThrownBy(() -> as(ADMIN, () -> siteService.update(siteId, period(start, today.minusDays(3),
				"Period site"))))
			.as("the incident of two days ago is after this end date")
			.isInstanceOfSatisfying(InvalidFieldException.class, e -> assertThat(e.getField()).isEqualTo("endDate"));

		as(ADMIN, () -> siteService.update(siteId, period(today.minusDays(5), today.minusDays(2), "Renamed site")));
		assertThat(as(ADMIN, () -> siteService.get(siteId))).satisfies(site -> {
			assertThat(site.name()).isEqualTo("Renamed site");
			assertThat(site.startDate()).isEqualTo(today.minusDays(5));
			assertThat(site.endDate()).isEqualTo(today.minusDays(2));
		});
	}

}
