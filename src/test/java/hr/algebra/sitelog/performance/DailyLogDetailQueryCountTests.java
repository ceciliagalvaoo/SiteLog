package hr.algebra.sitelog.performance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.hibernate.SessionFactory;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import hr.algebra.sitelog.TestcontainersConfiguration;
import hr.algebra.sitelog.crew.domain.Crew;
import hr.algebra.sitelog.dailylog.domain.CrewAssignment;
import hr.algebra.sitelog.dailylog.domain.DailyLog;
import hr.algebra.sitelog.dailylog.domain.LogStatus;
import hr.algebra.sitelog.dailylog.domain.WorkEntry;
import hr.algebra.sitelog.dailylog.repository.DailyLogRepository;
import hr.algebra.sitelog.site.domain.Site;
import hr.algebra.sitelog.support.JpaFixtures;
import jakarta.persistence.EntityManager;

/**
 * N+1 of the daily log DETAIL (docs/performance.md section 3), measured with Hibernate statistics
 * on two logs of different size: 10 work entries x 3 crew rows and 20 work entries x 3 crew rows,
 * three distinct crews.
 * <ul>
 * <li><b>Before</b> - {@code findById} and the page walking the lazy associations
 * ({@code site}, {@code signedOffBy}, {@code workEntries}, each entry's {@code assignments}, each
 * row's {@code crew}): 1 + 1 + 1 + 1 + one per work entry + one per distinct crew statements.</li>
 * <li><b>After</b> - {@code findDetailById}: one {@code select distinct ... left join fetch} of the
 * whole aggregate, one statement whatever the size; the detail SCREEN costs the same number of
 * statements for both logs.</li>
 * </ul>
 * The SQL of both variants is recorded by a {@link StatementInspector} and printed.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = { "spring.jpa.properties.hibernate.generate_statistics=true",
		"logging.level.org.hibernate.engine.internal.StatisticalLoggingSessionEventListener=warn",
		"spring.jpa.properties.hibernate.session_factory.statement_inspector="
				+ "hr.algebra.sitelog.performance.DailyLogDetailQueryCountTests$RecordingInspector" })
@AutoConfigureMockMvc
@Transactional
class DailyLogDetailQueryCountTests {

	static final int CREW_ROWS_PER_ENTRY = 3;

	@Autowired
	EntityManager em;

	@Autowired
	DailyLogRepository dailyLogs;

	@Autowired
	MockMvc mvc;

	@Autowired
	UserDetailsService userDetails;

	/** Keeps the SQL Hibernate sends, so the test can print it for the documentation. */
	public static class RecordingInspector implements StatementInspector {

		static final List<String> SQL = new CopyOnWriteArrayList<>();

		@Override
		public String inspect(String sql) {
			SQL.add(sql);
			return sql;
		}

	}

	@Test
	void lazyLoadingGrowsWithTheWorkEntriesWhileTheFetchJoinIsOneStatement() throws Exception {
		JpaFixtures fixtures = new JpaFixtures(em);
		List<Crew> crews = List.of(fixtures.newCrew(true), fixtures.newCrew(true), fixtures.newCrew(true));
		Long small = seedSignedOffLog(fixtures, 10, crews);
		Long large = seedSignedOffLog(fixtures, 20, crews);
		Statistics statistics = em.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();

		List<String> beforeSql = new ArrayList<>();
		long beforeSmall = statements(statistics, () -> walk(dailyLogs.findById(small).orElseThrow()), beforeSql);
		long beforeLarge = statements(statistics, () -> walk(dailyLogs.findById(large).orElseThrow()), null);
		List<String> afterSql = new ArrayList<>();
		long afterSmall = statements(statistics, () -> walk(dailyLogs.findDetailById(small).orElseThrow()), afterSql);
		long afterLarge = statements(statistics, () -> walk(dailyLogs.findDetailById(large).orElseThrow()), null);
		long screenSmall = screenStatements(statistics, small);
		long screenLarge = screenStatements(statistics, large);

		System.out.printf("N+1 daily log detail: before (findById + lazy) = %d statements for 10 entries, %d for 20; "
				+ "after (findDetailById) = %d and %d; detail screen = %d and %d statements%n", beforeSmall,
				beforeLarge, afterSmall, afterLarge, screenSmall, screenLarge);
		beforeSql.forEach(sql -> System.out.println("Detail BEFORE SQL: " + sql));
		afterSql.forEach(sql -> System.out.println("Detail AFTER SQL: " + sql));

		// log + site + signer + work entries + one per entry (assignments) + one per distinct crew
		assertThat(beforeSmall).isEqualTo(1 + 1 + 1 + 1 + 10 + 3);
		assertThat(beforeLarge).isEqualTo(1 + 1 + 1 + 1 + 20 + 3);
		assertThat(afterSmall).isEqualTo(1);
		assertThat(afterLarge).isEqualTo(1);
		assertThat(screenLarge).as("the screen does not grow with the work entries").isEqualTo(screenSmall);
	}

	/** What the detail page reads from the aggregate; returns the total crew hours (and checks them). */
	private static BigDecimal walk(DailyLog log) {
		log.getSite().getName();
		log.getSignedOffBy().getFullName();
		BigDecimal hours = BigDecimal.ZERO;
		for (WorkEntry entry : log.getWorkEntries()) {
			for (CrewAssignment assignment : entry.getAssignments()) {
				assignment.getCrew().getName();
				hours = hours.add(assignment.getHoursWorked());
			}
		}
		assertThat(hours).isEqualByComparingTo(new BigDecimal(log.getWorkEntries().size() * CREW_ROWS_PER_ENTRY * 2));
		return hours;
	}

	private long statements(Statistics statistics, Runnable action, List<String> sql) {
		em.clear();
		statistics.clear();
		RecordingInspector.SQL.clear();
		action.run();
		if (sql != null) {
			sql.addAll(RecordingInspector.SQL);
		}
		return statistics.getPrepareStatementCount();
	}

	/** Statements of the whole detail request (controller, services, template), as the supervisor. */
	private long screenStatements(Statistics statistics, Long logId) throws Exception {
		var supervisor = userDetails.loadUserByUsername(JpaFixtures.SUPERVISOR);
		em.clear();
		statistics.clear();
		mvc.perform(get("/daily-logs/{id}", logId).with(user(supervisor))).andExpect(status().isOk());
		return statistics.getPrepareStatementCount();
	}

	/**
	 * A log with {@code entries} work entries of {@value #CREW_ROWS_PER_ENTRY} crew rows (2 h
	 * each), signed off by the site manager. Children are written while the log is DRAFT: the V3
	 * trigger refuses children of a SIGNED_OFF log.
	 */
	private Long seedSignedOffLog(JpaFixtures fixtures, int entries, List<Crew> crews) {
		Site site = fixtures.newSite();
		DailyLog log = new DailyLog(site, LocalDate.parse("2026-11-16"));
		for (int e = 0; e < entries; e++) {
			WorkEntry entry = new WorkEntry("Entry " + e);
			entry.setStartTime(LocalTime.of(7, 0).plusMinutes(e));
			entry.setEndTime(LocalTime.of(15, 0));
			crews.forEach(crew -> entry.addAssignment(new CrewAssignment(crew, new BigDecimal("2"), 2, null)));
			log.addWorkEntry(entry);
		}
		em.persist(log);
		em.flush();
		log.setStatus(LogStatus.SIGNED_OFF);
		log.setSignedOffBy(site.getManager());
		log.setSignedOffAt(Instant.parse("2026-11-16T16:00:00Z"));
		fixtures.flushAndClear();
		return log.getId();
	}

}
