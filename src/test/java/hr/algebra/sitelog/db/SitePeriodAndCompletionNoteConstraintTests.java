package hr.algebra.sitelog.db;

import static hr.algebra.sitelog.db.DbFixtures.assertCheckViolation;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import hr.algebra.sitelog.TestcontainersConfiguration;

/**
 * The database layer of the week-16 rules (V15), on a real PostgreSQL: a daily log dated
 * outside its site's period and a site period that leaves out existing logs are refused by the
 * triggers; a DONE corrective action needs a non-blank completion note, and only a DONE one may
 * have a note or a completer. The services refuse the same first; these tests prove that a
 * write bypassing them (SQL, a future code path) cannot break the compliance report. Each test
 * is rolled back.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
class SitePeriodAndCompletionNoteConstraintTests {

	private final JdbcTemplate jdbc;

	private final DbFixtures fixtures;

	@Autowired
	SitePeriodAndCompletionNoteConstraintTests(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
		this.fixtures = new DbFixtures(jdbc);
	}

	/** A site of the fixtures (from 1 Jan 2026) that ends on 30 Nov 2026. */
	private long siteEndingInNovember() {
		long site = fixtures.newSite();
		jdbc.update("UPDATE site SET end_date = DATE '2026-11-30' WHERE id = ?", site);
		return site;
	}

	private int insertLog(long site, LocalDate date) {
		return jdbc.update("INSERT INTO daily_log (site_id, log_date) VALUES (?, ?)", site, date);
	}

	// ------------------------------------------------------------ daily log inside the site period

	@Test
	void logsOnTheFirstAndLastDayOfThePeriodAreAccepted() {
		long site = siteEndingInNovember();

		assertThat(insertLog(site, LocalDate.of(2026, 1, 1))).isEqualTo(1);
		assertThat(insertLog(site, LocalDate.of(2026, 11, 30))).isEqualTo(1);
	}

	// one violation per test: a refused statement aborts the (rolled back) test transaction

	@Test
	void logBeforeTheStartIsRejected() {
		long site = siteEndingInNovember();

		assertCheckViolation(() -> insertLog(site, LocalDate.of(2025, 12, 31)), "daily_log_outside_site_period");
	}

	@Test
	void logAfterTheEndIsRejected() {
		long site = siteEndingInNovember();

		assertCheckViolation(() -> insertLog(site, LocalDate.of(2026, 12, 1)), "daily_log_outside_site_period");
	}

	@Test
	void movingALogOutsideThePeriodIsRejected_butEditingItsOtherColumnsIsNot() {
		long site = siteEndingInNovember();
		long log = fixtures.newDraftLog(site);

		assertThat(jdbc.update("UPDATE daily_log SET notes = 'Corrected', log_date = log_date WHERE id = ?", log))
			.isEqualTo(1);
		assertCheckViolation(() -> jdbc.update("UPDATE daily_log SET log_date = DATE '2026-12-02' WHERE id = ?", log),
				"daily_log_outside_site_period");
	}

	@Test
	void aStartDateAfterALogIsRejected() {
		long site = fixtures.newSite();
		fixtures.newDraftLog(site); // 2 Nov 2026

		assertCheckViolation(() -> jdbc.update("UPDATE site SET start_date = DATE '2026-11-03' WHERE id = ?", site),
				"site_period_excludes_daily_logs");
	}

	@Test
	void anEndDateBeforeALogIsRejected() {
		long site = fixtures.newSite();
		fixtures.newDraftLog(site); // 2 Nov 2026

		assertCheckViolation(() -> jdbc.update("UPDATE site SET end_date = DATE '2026-11-01' WHERE id = ?", site),
				"site_period_excludes_daily_logs");
	}

	@Test
	void aPeriodThatStillContainsTheLogs_oraRename_isAccepted() {
		long site = fixtures.newSite();
		fixtures.newDraftLog(site); // 2 Nov 2026

		assertThat(jdbc.update("UPDATE site SET start_date = DATE '2026-11-02', end_date = DATE '2026-11-02' "
				+ "WHERE id = ?", site)).isEqualTo(1);
		assertThat(jdbc.update("UPDATE site SET name = 'Renamed', start_date = start_date WHERE id = ?", site))
			.isEqualTo(1);
	}

	// ------------------------------------------------------------ completion note of a corrective action

	private long newIncident() {
		long site = fixtures.newSite();
		return jdbc.queryForObject("""
				INSERT INTO incident (site_id, occurred_at, title, description, severity, category, status, reported_by)
				VALUES (?, now(), 'Test incident', 'Something happened', 'LOW', 'OTHER', 'REPORTED', ?)
				RETURNING id""", Long.class, site, fixtures.userId(DbFixtures.MANAGER_EMAIL));
	}

	private int insertAction(String status, String note, Long completedBy) {
		boolean done = "DONE".equals(status);
		return jdbc.update("""
				INSERT INTO corrective_action (incident_id, description, due_date, status, completed_at,
				                               completion_note, completed_by)
				VALUES (?, 'Fix it', DATE '2026-12-01', ?, ?, ?, ?)""", newIncident(), status,
				done ? java.sql.Timestamp.from(java.time.Instant.now()) : null, note, completedBy);
	}

	@Test
	void doneActionWithANoteAndItsCompleterIsAccepted() {
		long supervisor = fixtures.userId("supervisor@sitelog.test");

		assertThat(insertAction("DONE", "Guard rail fixed", supervisor)).isEqualTo(1);
	}

	@Test
	void doneActionWithoutANoteIsRejected() {
		assertCheckViolation(() -> insertAction("DONE", null, null), "ck_corrective_action_completion_note");
	}

	@Test
	void doneActionWithABlankNoteIsRejected() {
		assertCheckViolation(() -> insertAction("DONE", "  \n ", null), "ck_corrective_action_completion_note_text");
	}

	@Test
	void openActionCannotCarryANote() {
		assertCheckViolation(() -> insertAction("OPEN", "Not yet", null), "ck_corrective_action_completion_note");
	}

	@Test
	void openActionCannotCarryACompleter() {
		long supervisor = fixtures.userId("supervisor@sitelog.test");

		assertCheckViolation(() -> insertAction("OPEN", null, supervisor), "ck_corrective_action_completed_by");
	}

	@Test
	void actionsCompletedBeforeV15WereBackfilledWithTheNeutralNote() {
		assertThat(jdbc.queryForObject("""
				SELECT count(*) FROM corrective_action
				WHERE status = 'DONE' AND completed_by IS NULL
				  AND completion_note <> 'Completed before completion notes were recorded.'""", Long.class))
			.as("every DONE row of the demo data without a completer has the backfilled note").isZero();
	}

}
