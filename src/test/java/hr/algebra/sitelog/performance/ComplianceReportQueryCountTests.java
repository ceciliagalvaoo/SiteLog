package hr.algebra.sitelog.performance;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.hibernate.SessionFactory;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.test.context.support.WithUserDetails;
import org.springframework.transaction.annotation.Transactional;

import hr.algebra.sitelog.TestcontainersConfiguration;
import hr.algebra.sitelog.dailylog.domain.DailyLog;
import hr.algebra.sitelog.dailylog.domain.LogStatus;
import hr.algebra.sitelog.incident.domain.CorrectiveAction;
import hr.algebra.sitelog.incident.domain.CorrectiveActionStatus;
import hr.algebra.sitelog.incident.domain.Incident;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;
import hr.algebra.sitelog.report.service.ActionFilter;
import hr.algebra.sitelog.report.service.ComplianceReport;
import hr.algebra.sitelog.report.service.ComplianceReportService;
import hr.algebra.sitelog.site.domain.Site;
import hr.algebra.sitelog.support.JpaFixtures;
import hr.algebra.sitelog.user.domain.AppUser;
import jakarta.persistence.EntityManager;

/**
 * The compliance report (AR3) costs a FIXED number of SQL statements, whatever the amount of data:
 * three for the figures (daily logs per site, incidents grouped, corrective actions counted) and
 * two for a page of the action table (page + count). Measured with Hibernate statistics on an
 * empty site and on a site with 120 logs, 60 incidents and 180 corrective actions - same count.
 * The statements are recorded by a {@link StatementInspector} and printed (input of the M4-02
 * performance notes: these are the queries the composite index will serve).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = { "spring.jpa.properties.hibernate.generate_statistics=true",
		"logging.level.org.hibernate.engine.internal.StatisticalLoggingSessionEventListener=warn",
		"spring.jpa.properties.hibernate.session_factory.statement_inspector="
				+ "hr.algebra.sitelog.performance.ComplianceReportQueryCountTests$RecordingInspector" })
@Transactional
class ComplianceReportQueryCountTests {

	static final LocalDate FROM = LocalDate.parse("2026-01-01");

	static final LocalDate TO = LocalDate.parse("2026-06-30");

	@Autowired
	EntityManager em;

	@Autowired
	ComplianceReportService reportService;

	/** Keeps the SQL Hibernate sends, so the test can print the report's statements. */
	public static class RecordingInspector implements StatementInspector {

		static final List<String> SQL = new CopyOnWriteArrayList<>();

		@Override
		public String inspect(String sql) {
			SQL.add(sql);
			return sql;
		}

	}

	@Test
	@WithUserDetails(JpaFixtures.INSPECTOR)
	void theReportIsThreeStatementsAndAnActionPageTwoForAnEmptyAndForALargeSite() {
		JpaFixtures fixtures = new JpaFixtures(em);
		Site empty = fixtures.newSite();
		Site largeSite = fixtures.newSite();
		seed(largeSite);
		fixtures.flushAndClear();
		Statistics statistics = em.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();

		long emptyReport = statements(statistics, () -> reportService.report(empty.getId(), FROM, TO));
		long everySite = statements(statistics, () -> reportService.report(null, FROM, TO));
		RecordingInspector.SQL.clear();
		long largePage = statements(statistics, () -> reportService.correctiveActions(largeSite.getId(), FROM, TO,
				ActionFilter.ALL, PageRequest.of(0, 20)));
		List<String> pageSql = new ArrayList<>(RecordingInspector.SQL);
		RecordingInspector.SQL.clear();
		ComplianceReport[] large = new ComplianceReport[1];
		long largeReport = statements(statistics, () -> large[0] = reportService.report(largeSite.getId(), FROM, TO));
		long entitiesLoaded = statistics.getEntityLoadCount();
		List<String> reportSql = new ArrayList<>(RecordingInspector.SQL);
		ComplianceReport report = large[0];

		System.out.printf("AR3 compliance report: empty site = %d statements, large site = %d, every site = %d, "
				+ "action page = %d%n", emptyReport, largeReport, everySite, largePage);
		reportSql.forEach(sql -> System.out.println("AR3 report SQL: " + sql));
		pageSql.forEach(sql -> System.out.println("AR3 action page SQL: " + sql));

		assertThat(emptyReport).isEqualTo(3);
		assertThat(largeReport).isEqualTo(3);
		assertThat(everySite).isEqualTo(3);
		assertThat(largePage).isEqualTo(2);
		assertThat(reportSql).hasSize(3);
		assertThat(entitiesLoaded).as("no entity is loaded by the report").isZero();

		assertThat(report.logs().total()).isEqualTo(120);
		assertThat(report.incidents().total()).isEqualTo(60);
		assertThat(report.actions().total()).isEqualTo(180);
		assertThat(report.actions().done()).isEqualTo(60);
		assertThat(report.actions().doneOnTime()).isEqualTo(60);
		assertThat(report.actions().onTimePercent()).isEqualTo(100);
	}

	private static long statements(Statistics statistics, Runnable action) {
		statistics.clear();
		action.run();
		return statistics.getPrepareStatementCount();
	}

	/** 120 logs (a third DRAFT), 60 incidents with 3 actions each: OPEN, OVERDUE, DONE on time. */
	private void seed(Site site) {
		AppUser manager = site.getManager();
		for (int day = 0; day < 120; day++) {
			LocalDate date = FROM.plusDays(day);
			DailyLog log = new DailyLog(site, date);
			if (day % 3 != 0) {
				log.setStatus(LogStatus.SIGNED_OFF);
				log.setSignedOffBy(manager);
				log.setSignedOffAt(Instant.parse(date + "T16:00:00Z"));
			}
			em.persist(log);
		}
		for (int i = 0; i < 60; i++) {
			Instant occurredAt = Instant.parse(FROM.plusDays(i * 2L) + "T09:00:00Z");
			Incident incident = new Incident(site, occurredAt, "Incident " + i, "Description", Severity.values()[i % 2],
					IncidentCategory.values()[i % IncidentCategory.values().length], manager);
			incident.addCorrectiveAction(action(LocalDate.parse("2027-01-31"), CorrectiveActionStatus.OPEN, null));
			incident.addCorrectiveAction(action(LocalDate.parse("2026-02-01"), CorrectiveActionStatus.OVERDUE, null));
			incident.addCorrectiveAction(action(LocalDate.parse("2026-12-31"), CorrectiveActionStatus.DONE,
					occurredAt.plusSeconds(86_400)));
			em.persist(incident);
		}
	}

	private static CorrectiveAction action(LocalDate due, CorrectiveActionStatus status, Instant completedAt) {
		CorrectiveAction action = new CorrectiveAction("Action", due);
		if (status == CorrectiveActionStatus.DONE) {
			action.complete("Done on time", null, completedAt);
		}
		else {
			action.setStatus(status);
		}
		return action;
	}

}
