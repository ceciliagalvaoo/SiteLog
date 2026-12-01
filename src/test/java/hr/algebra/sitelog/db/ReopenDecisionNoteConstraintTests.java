package hr.algebra.sitelog.db;

import static hr.algebra.sitelog.db.DbFixtures.assertCheckViolation;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import hr.algebra.sitelog.TestcontainersConfiguration;

/**
 * V7 {@code ck_log_reopen_request_decision_note} (AR1, "a defensible process both ways"): a
 * REJECTED request always carries the supervisor's reason, an APPROVED one may, a PENDING one
 * has none yet. Also checks that the V7 data fix left no seed row breaking the rule. Each test
 * is rolled back.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
class ReopenDecisionNoteConstraintTests {

	private static final String CONSTRAINT = "ck_log_reopen_request_decision_note";

	private final JdbcTemplate jdbc;

	private final DbFixtures fixtures;

	private long logId;

	private long managerId;

	private long supervisorId;

	@Autowired
	ReopenDecisionNoteConstraintTests(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
		this.fixtures = new DbFixtures(jdbc);
	}

	@BeforeEach
	void signedOffLog() {
		managerId = fixtures.userId(DbFixtures.MANAGER_EMAIL);
		supervisorId = fixtures.userId("supervisor@sitelog.test");
		logId = fixtures.newDraftLog(fixtures.newSite());
		fixtures.newWorkEntry(logId);
		fixtures.signOff(logId);
	}

	private long pendingRequest() {
		return jdbc.queryForObject("""
				INSERT INTO log_reopen_request (daily_log_id, reason, requested_by)
				VALUES (?, 'Wrong crew hours', ?) RETURNING id""", Long.class, logId, managerId);
	}

	private int decide(long requestId, String status, String note) {
		return jdbc.update("""
				UPDATE log_reopen_request
				SET status = ?, approved_by = ?, decided_at = now(), decision_note = ?
				WHERE id = ?""", status, supervisorId, note, requestId);
	}

	@Test
	void rejection_withAReason_isAccepted() {
		long id = pendingRequest();

		assertThat(decide(id, "REJECTED", "Record it in today's log")).isEqualTo(1);
		assertThat(jdbc.queryForObject("SELECT decision_note FROM log_reopen_request WHERE id = ?", String.class, id))
			.isEqualTo("Record it in today's log");
	}

	@ParameterizedTest
	@NullSource
	@ValueSource(strings = { "", "   " })
	void rejection_withoutAReason_isRejectedByTheCheck(String note) {
		long id = pendingRequest();

		assertCheckViolation(() -> decide(id, "REJECTED", note), CONSTRAINT);
	}

	@ParameterizedTest
	@NullSource
	@ValueSource(strings = { "Approved, correct the hours" })
	void approval_withOrWithoutANote_isAccepted(String note) {
		long id = pendingRequest();

		assertThat(decide(id, "APPROVED", note)).isEqualTo(1);
	}

	@Test
	void pendingRequest_withANoteAlready_isRejectedByTheCheck() {
		assertCheckViolation(() -> jdbc.update("""
				INSERT INTO log_reopen_request (daily_log_id, reason, requested_by, decision_note)
				VALUES (?, 'Wrong crew hours', ?, 'decided before anyone looked')""", logId, managerId), CONSTRAINT);
	}

	@Test
	void everyStoredRequest_satisfiesTheRule_includingTheSeedRejection() {
		// the V7 data fix gave the V4 seed rejection a note before the constraint was added
		assertThat(jdbc.queryForObject("""
				SELECT count(*) FROM log_reopen_request
				WHERE status = 'REJECTED' AND nullif(btrim(decision_note), '') IS NULL""", Long.class)).isZero();
		assertThat(jdbc.queryForObject("SELECT count(*) FROM log_reopen_request WHERE status = 'REJECTED'", Long.class))
			.isPositive();
	}

}
