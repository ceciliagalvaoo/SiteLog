package hr.algebra.sitelog.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.SQLException;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import hr.algebra.sitelog.TestcontainersConfiguration;
import hr.algebra.sitelog.audit.domain.ActionOutcome;
import hr.algebra.sitelog.audit.domain.DomainActionType;

/**
 * V7 {@code domain_action} on a real PostgreSQL: the CHECK constraints match the Java enums,
 * and the table is append-only like the Envers tables of V5 (same guard function, so the same
 * SQLSTATE P0001 and message {@code audit_append_only}). Each test is rolled back, and every
 * rejected statement is the last one of its test (PostgreSQL aborts the transaction after an error).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
class DomainActionAppendOnlyTriggerTests {

	private final JdbcTemplate jdbc;

	private long actorId;

	private long actionId;

	@Autowired
	DomainActionAppendOnlyTriggerTests(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@BeforeEach
	void insertOneAction() {
		actorId = new DbFixtures(jdbc).userId(DbFixtures.MANAGER_EMAIL);
		actionId = insert("LOG_SIGNED_OFF", "DAILY_LOG", "SUCCESS", 12);
	}

	private long insert(String action, String entityType, String outcome, int durationMs) {
		return jdbc.queryForObject("""
				INSERT INTO domain_action (action, entity_type, entity_id, actor_id, actor_email, outcome, duration_ms)
				VALUES (?, ?, 900001, ?, 'manager@sitelog.test', ?, ?)
				RETURNING id""", Long.class, action, entityType, actorId, outcome, durationMs);
	}

	@Test
	void insert_withDefaults_fillsTheTimeAndKeepsTheRow() {
		long id = jdbc.queryForObject("""
				INSERT INTO domain_action (action, entity_type, outcome) VALUES ('INCIDENT_CLOSED', 'INCIDENT', 'FAILED')
				RETURNING id""", Long.class);

		// a scheduled job has no user: actor and entity id may be null, time and duration get defaults
		assertThat(jdbc.queryForMap("SELECT actor_id, duration_ms, occurred_at FROM domain_action WHERE id = ?", id))
			.containsEntry("actor_id", null)
			.containsEntry("duration_ms", 0)
			.extractingByKey("occurred_at").isNotNull();
	}

	@ParameterizedTest
	@EnumSource(DomainActionType.class)
	void everyJavaActionType_isAcceptedWithItsEntityType(DomainActionType type) {
		assertThat(insert(type.name(), type.entityType().name(), "SUCCESS", 1)).isPositive();
	}

	@ParameterizedTest
	@EnumSource(ActionOutcome.class)
	void everyJavaOutcome_isAccepted(ActionOutcome outcome) {
		assertThat(insert("INCIDENT_SIGNED_OFF", "INCIDENT", outcome.name(), 1)).isPositive();
	}

	@Test
	void unknownAction_isRejectedByTheCheck() {
		DbFixtures.assertCheckViolation(() -> insert("LOG_DELETED", "DAILY_LOG", "SUCCESS", 1),
				"ck_domain_action_action");
	}

	@Test
	void unknownEntityType_isRejectedByTheCheck() {
		DbFixtures.assertCheckViolation(() -> insert("LOG_SIGNED_OFF", "SITE", "SUCCESS", 1),
				"ck_domain_action_entity_type");
	}

	@Test
	void unknownOutcome_isRejectedByTheCheck() {
		DbFixtures.assertCheckViolation(() -> insert("LOG_SIGNED_OFF", "DAILY_LOG", "OK", 1),
				"ck_domain_action_outcome");
	}

	@Test
	void negativeDuration_isRejectedByTheCheck() {
		DbFixtures.assertCheckViolation(() -> insert("LOG_SIGNED_OFF", "DAILY_LOG", "SUCCESS", -1),
				"ck_domain_action_duration");
	}

	@ParameterizedTest
	@ValueSource(strings = { "outcome = 'FAILED'", "actor_email = 'someone@else.test'", "occurred_at = now() - interval '1 day'" })
	void rewritingARecordedAction_isRejected(String assignment) {
		assertAppendOnly(() -> jdbc.update("UPDATE domain_action SET " + assignment + " WHERE id = ?", actionId));
	}

	@Test
	void deletingARecordedAction_isRejected() {
		assertAppendOnly(() -> jdbc.update("DELETE FROM domain_action WHERE id = ?", actionId));
	}

	@Test
	void truncatingTheActionLog_isRejected() {
		assertAppendOnly(() -> jdbc.execute("TRUNCATE domain_action"));
	}

	@Test
	void updateMatchingNoRow_doesNotFireTheRowTrigger() {
		// FOR EACH ROW: nothing to guard, nothing refused (the guard is not a blanket table lock)
		assertThat(jdbc.update("UPDATE domain_action SET outcome = 'FAILED' WHERE id = -1")).isZero();
		assertThat(jdbc.queryForObject("SELECT outcome FROM domain_action WHERE id = ?", String.class, actionId))
			.isEqualTo("SUCCESS");
	}

	private static void assertAppendOnly(ThrowingCallable statement) {
		assertThatThrownBy(statement)
			.isInstanceOf(DataAccessException.class)
			.hasMessageContaining("audit_append_only")
			.satisfies(ex -> assertThat(sqlState(ex)).isEqualTo("P0001"));
	}

	private static String sqlState(Throwable ex) {
		for (Throwable t = ex; t != null; t = t.getCause()) {
			if (t instanceof SQLException sql) {
				return sql.getSQLState();
			}
		}
		return null;
	}

}
