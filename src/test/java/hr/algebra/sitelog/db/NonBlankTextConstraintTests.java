package hr.algebra.sitelog.db;

import static hr.algebra.sitelog.db.DbFixtures.assertCheckViolation;
import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import hr.algebra.sitelog.TestcontainersConfiguration;

/**
 * V9: every "not blank" CHECK refuses text made only of whitespace of any kind - tab, line feed,
 * carriage return, vertical tab, form feed - not only spaces (the V3/V6/V7 {@code btrim(x) <> ''}
 * let {@code "\t\n"} through). Each constraint gets the same blank values, and a real text as
 * the control that the statement itself is valid. Each test is rolled back.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
class NonBlankTextConstraintTests {

	static final List<String> CONSTRAINTS = List.of("ck_log_reopen_request_reason",
			"ck_log_reopen_request_decision_note", "ck_incident_draft_shift_note", "ck_notification_title",
			"ck_incident_severity_fields");

	static final List<String> BLANKS = List.of("\t\n", "   ", "\r\n", " \t\u000B\f ", "\n\n\n");

	private final JdbcTemplate jdbc;

	private final DbFixtures fixtures;

	@Autowired
	NonBlankTextConstraintTests(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
		this.fixtures = new DbFixtures(jdbc);
	}

	static Stream<Arguments> blankValuePerConstraint() {
		return CONSTRAINTS.stream().flatMap(c -> BLANKS.stream().map(blank -> Arguments.of(c, blank)));
	}

	@ParameterizedTest(name = "{0} refuses a whitespace-only value [{index}]")
	@MethodSource("blankValuePerConstraint")
	void whitespaceOnlyText_isRefused(String constraint, String blank) {
		assertCheckViolation(() -> write(constraint, blank), constraint);
	}

	@ParameterizedTest(name = "{0} accepts real text")
	@MethodSource("constraints")
	void realText_isAccepted(String constraint) {
		assertThat(write(constraint, "\tCrane stopped by the wind\n")).isEqualTo(1);
	}

	static Stream<String> constraints() {
		return CONSTRAINTS.stream();
	}

	/** ck_incident_severity_fields guards three text columns: a tab + line feed in any one of them is refused. */
	@ParameterizedTest(name = "signed-off HIGH incident refuses a whitespace-only {0}")
	@MethodSource("incidentTextColumns")
	void signedOffHighIncident_refusesWhitespaceOnlyTextInEachRequiredField(String column) {
		String rootCause = column.equals("root_cause") ? "\t\n" : "Hydraulic hose failure";
		String witnesses = column.equals("witnesses") ? "\t\n" : "Witness A";
		String treatment = column.equals("medical_treatment") ? "\t\n" : "First aid on site";
		assertCheckViolation(() -> jdbc.update("""
				INSERT INTO incident (site_id, occurred_at, title, description, severity, category, status,
				                      root_cause, witnesses, medical_treatment, authority_notified,
				                      reported_by, signed_off_by, signed_off_at)
				VALUES (?, now(), 'Test incident', 'Something happened', 'CRITICAL', 'MACHINERY', 'SIGNED_OFF',
				        ?, ?, ?, true, ?, ?, ?)""", fixtures.newSite(), rootCause, witnesses, treatment, manager(),
				manager(), Timestamp.from(Instant.now())), "ck_incident_severity_fields");
	}

	static Stream<String> incidentTextColumns() {
		return Stream.of("root_cause", "witnesses", "medical_treatment");
	}

	@Test
	void everyRecreatedConstraint_keepsItsName_andUsesTheRegex() {
		for (String name : CONSTRAINTS) {
			String definition = jdbc.queryForObject(
					"SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conname = ?", String.class, name);
			assertThat(definition).as(name).contains("'\\S'").doesNotContain("btrim");
		}
	}

	@Test
	void noOtherCheckConstraint_stillUsesBtrim() {
		Integer count = jdbc.queryForObject("""
				SELECT count(*) FROM pg_constraint
				WHERE contype = 'c' AND pg_get_constraintdef(oid) LIKE '%btrim%'""", Integer.class);
		assertThat(count).isZero();
	}

	/** The statement that stores {@code text} in the column the constraint guards; returns the row count. */
	private int write(String constraint, String text) {
		return switch (constraint) {
			case "ck_log_reopen_request_reason" -> jdbc.update("""
					INSERT INTO log_reopen_request (daily_log_id, reason, requested_by) VALUES (?, ?, ?)""",
					signedOffLog(), text, manager());
			case "ck_log_reopen_request_decision_note" -> {
				long request = jdbc.queryForObject("""
						INSERT INTO log_reopen_request (daily_log_id, reason, requested_by)
						VALUES (?, 'Wrong crew hours', ?) RETURNING id""", Long.class, signedOffLog(), manager());
				yield jdbc.update("""
						UPDATE log_reopen_request
						SET status = 'REJECTED', approved_by = ?, decided_at = now(), decision_note = ?
						WHERE id = ?""", fixtures.userId("supervisor@sitelog.test"), text, request);
			}
			case "ck_incident_draft_shift_note" -> jdbc.update("""
					INSERT INTO incident_draft (site_id, shift_note, status, created_by)
					VALUES (?, ?, 'PENDING_REVIEW', ?)""", fixtures.newSite(), text, manager());
			case "ck_notification_title" -> jdbc.update("""
					INSERT INTO notification (recipient_id, type, title, link)
					VALUES (?, 'REOPEN_REQUESTED', ?, '/daily-logs/1')""", manager(), text);
			// a signed-off HIGH incident: each of the three text fields must be filled; the blank
			// one is the root cause, the other two are real text
			case "ck_incident_severity_fields" -> jdbc.update("""
					INSERT INTO incident (site_id, occurred_at, title, description, severity, category, status,
					                      root_cause, witnesses, medical_treatment, authority_notified,
					                      reported_by, signed_off_by, signed_off_at)
					VALUES (?, now(), 'Test incident', 'Something happened', 'HIGH', 'MACHINERY', 'SIGNED_OFF',
					        ?, 'Witness A', 'First aid on site', true, ?, ?, ?)""",
					fixtures.newSite(), text, manager(), manager(), Timestamp.from(Instant.now()));
			default -> throw new IllegalArgumentException(constraint);
		};
	}

	private long manager() {
		return fixtures.userId(DbFixtures.MANAGER_EMAIL);
	}

	private long signedOffLog() {
		long log = fixtures.newDraftLog(fixtures.newSite());
		fixtures.newWorkEntry(log);
		fixtures.signOff(log);
		return log;
	}

}
