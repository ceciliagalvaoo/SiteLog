package hr.algebra.sitelog.dailylog.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.annotation.DirtiesContext;

import hr.algebra.sitelog.TestcontainersConfiguration;
import hr.algebra.sitelog.common.exception.InvalidTransitionException;
import hr.algebra.sitelog.common.exception.LogLockedException;
import hr.algebra.sitelog.crew.service.CrewService;
import hr.algebra.sitelog.dailylog.domain.Weather;
import hr.algebra.sitelog.site.service.SiteCommand;
import hr.algebra.sitelog.site.service.SiteService;
import hr.algebra.sitelog.support.RunAs;

/**
 * Two users acting on the same record at the same moment, with two real threads and two real
 * transactions against PostgreSQL (no mocks, no {@code @Transactional} test: each service call
 * commits on its own thread). Both threads wait on a start gate so their calls overlap.
 *
 * <p>The assertions do not depend on which thread wins, only on the invariants: exactly one call
 * succeeds, the other gets the conflict the API turns into a 409, and the database is in the
 * state of the winner only (no double decision, no revision + 2, no half-applied change).
 *
 * <ul>
 * <li>Reopen decision - {@code SELECT ... FOR UPDATE} on the request: the second supervisor
 * waits for the first commit, then finds the request decided ({@code InvalidTransitionException},
 * {@code reopen.flash.alreadyDecided}).</li>
 * <li>Sign-off - {@code @Version}: both load version N, the second {@code UPDATE ... WHERE
 * version = N} matches no row ({@code ObjectOptimisticLockingFailureException}).</li>
 * </ul>
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ConcurrentDecisionTests {

	static final String ADMIN = "admin@sitelog.test";

	static final String MANAGER = "manager@sitelog.test";

	static final String SUPERVISOR = "supervisor@sitelog.test";

	/** A second safety supervisor, created for this class (the seed has one). */
	static final String SECOND_SUPERVISOR = "supervisor.two@sitelog.test";

	@Autowired
	UserDetailsService users;

	@Autowired
	SiteService siteService;

	@Autowired
	CrewService crewService;

	@Autowired
	DailyLogService dailyLogService;

	@Autowired
	LogReopenService reopenService;

	@Autowired
	WorkEntryService workEntryService;

	@Autowired
	CrewAssignmentService crewAssignmentService;

	@Autowired
	JdbcTemplate jdbc;

	Long siteId;

	Long crewId;

	@BeforeEach
	void siteAndSecondSupervisor() {
		if (count("select count(*) from app_user where email = ?", SECOND_SUPERVISOR) == 0) {
			jdbc.update("""
					insert into app_user (email, password_hash, full_name, preferred_language, active, role_id)
					select ?, u.password_hash, 'Second Supervisor', 'en', true, u.role_id
					from app_user u where u.email = ?""", SECOND_SUPERVISOR, SUPERVISOR);
		}
		Long managerId = jdbc.queryForObject("select id from app_user where email = ?", Long.class, MANAGER);
		String code = "CC-" + System.nanoTime() % 1_000_000;
		siteId = RunAs.user(users, ADMIN, () -> siteService.create(new SiteCommand(code, "Concurrency site",
				"Test street 2", null, LocalDate.now().minusYears(1), null, managerId)));
		crewId = RunAs.user(users, MANAGER, () -> crewService.activeOptions().getFirst().id());
	}

	// ------------------------------------------------------------------ reopen decision

	@RepeatedTest(3)
	void twoSupervisorsApprovingTheSameRequest_exactlyOneWins_andTheLogIsReopenedOnce() throws Exception {
		Long logId = signedOffLog();
		Long requestId = pendingRequest(logId);

		List<Throwable> outcomes = race(
				() -> RunAs.user(users, SUPERVISOR, () -> reopenService.approve(logId, requestId, null)),
				() -> RunAs.user(users, SECOND_SUPERVISOR, () -> reopenService.approve(logId, requestId, null)));

		assertExactlyOneWon(outcomes);
		assertThat(loser(outcomes)).isInstanceOfSatisfying(InvalidTransitionException.class,
				ex -> assertThat(ex.getMessageKey()).isEqualTo(LogReopenService.ALREADY_DECIDED));
		Map<String, Object> log = row("select status, revision from daily_log where id = ?", logId);
		assertThat(log).containsEntry("status", "REOPENED").containsEntry("revision", 1);
		assertThat(row("select status from log_reopen_request where id = ?", requestId))
			.containsEntry("status", "APPROVED");
		assertThat(outcomesRecorded("LOG_REOPEN_APPROVED", logId)).containsExactlyInAnyOrder("SUCCESS", "REJECTED");
	}

	@RepeatedTest(3)
	void approveRacingReject_onlyOneDecisionIsStored_andTheLogMatchesIt() throws Exception {
		Long logId = signedOffLog();
		Long requestId = pendingRequest(logId);

		List<Throwable> outcomes = race(
				() -> RunAs.user(users, SUPERVISOR, () -> reopenService.approve(logId, requestId, "Correct the hours")),
				() -> RunAs.user(users, SECOND_SUPERVISOR,
						() -> reopenService.reject(logId, requestId, "Record it in today's log")));

		assertExactlyOneWon(outcomes);
		assertThat(loser(outcomes)).isInstanceOfSatisfying(InvalidTransitionException.class,
				ex -> assertThat(ex.getMessageKey()).isEqualTo(LogReopenService.ALREADY_DECIDED));
		boolean approveWon = outcomes.get(0) == null;
		Map<String, Object> request = row("select status, decision_note from log_reopen_request where id = ?", requestId);
		Map<String, Object> log = row("select status, revision from daily_log where id = ?", logId);
		if (approveWon) {
			assertThat(request).containsEntry("status", "APPROVED").containsEntry("decision_note", "Correct the hours");
			assertThat(log).containsEntry("status", "REOPENED").containsEntry("revision", 1);
		}
		else {
			assertThat(request).containsEntry("status", "REJECTED")
				.containsEntry("decision_note", "Record it in today's log");
			assertThat(log).as("a rejected request leaves the log locked and untouched")
				.containsEntry("status", "SIGNED_OFF").containsEntry("revision", 0);
		}
	}

	@Test
	void alreadyDecidedRequest_approvedByBothAtOnce_isRefusedForBoth_andTheLogStaysLocked() throws Exception {
		Long logId = signedOffLog();
		Long requestId = pendingRequest(logId);
		RunAs.user(users, SUPERVISOR, () -> reopenService.reject(logId, requestId, "No"));

		// the losers' retry after a decision: both get the 409, neither a 404 nor a second decision
		List<Throwable> retry = race(
				() -> RunAs.user(users, SUPERVISOR, () -> reopenService.approve(logId, requestId, null)),
				() -> RunAs.user(users, SECOND_SUPERVISOR, () -> reopenService.approve(logId, requestId, null)));

		assertThat(retry).allSatisfy(ex -> assertThat(ex).isInstanceOfSatisfying(InvalidTransitionException.class,
				e -> assertThat(e.getMessageKey()).isEqualTo(LogReopenService.ALREADY_DECIDED)));
		assertThat(count("select count(*) from log_reopen_request where id = ? and status = 'REJECTED'", requestId))
			.isEqualTo(1);
		assertThat(row("select status from daily_log where id = ?", logId)).containsEntry("status", "SIGNED_OFF");
	}

	// ------------------------------------------------------------------ daily log sign-off

	@RepeatedTest(3)
	void twoSignOffsOfTheSameVersion_exactlyOneWins_theOtherIsAVersionConflict() throws Exception {
		Long logId = draftLog();
		Long version = RunAs.user(users, MANAGER, () -> dailyLogService.getDetail(logId)).version();

		// the same manager in two browser tabs
		List<Throwable> outcomes = race(
				() -> RunAs.user(users, MANAGER, () -> dailyLogService.signOff(logId, version)),
				() -> RunAs.user(users, MANAGER, () -> dailyLogService.signOff(logId, version)));

		assertExactlyOneWon(outcomes);
		assertThat(loser(outcomes)).isInstanceOf(ObjectOptimisticLockingFailureException.class);
		Map<String, Object> log = row("select status, version from daily_log where id = ?", logId);
		assertThat(log).containsEntry("status", "SIGNED_OFF");
		assertThat(((Number) log.get("version")).longValue()).as("one increment, not two").isEqualTo(version + 1);
		assertThat(outcomesRecorded("LOG_SIGNED_OFF", logId)).containsExactlyInAnyOrder("SUCCESS", "FAILED");
	}

	@RepeatedTest(3)
	void signOffRacingAnEdit_ofTheSameVersion_exactlyOneIsApplied() throws Exception {
		Long logId = draftLog();
		DailyLogDetails loaded = RunAs.user(users, MANAGER, () -> dailyLogService.getDetail(logId));
		DailyLogCommand edit = new DailyLogCommand(loaded.logDate(), Weather.RAIN, "edited in the other tab",
				List.of(new WorkEntryCommand(loaded.workEntries().getFirst().id(), "Formwork", "Level 1",
						LocalTime.of(7, 0), LocalTime.of(15, 0),
						List.of(new CrewAssignmentCommand(
								loaded.workEntries().getFirst().crewAssignments().getFirst().id(), crewId,
								new BigDecimal("6"), 3, "task")))));

		List<Throwable> outcomes = race(
				() -> RunAs.user(users, MANAGER, () -> dailyLogService.signOff(logId, loaded.version())),
				() -> RunAs.user(users, MANAGER, () -> dailyLogService.update(logId, loaded.version(), edit)));

		assertExactlyOneWon(outcomes);
		// every way the loser can lose is a 409 at the API: version conflict, the service lock check,
		// or the V3 trigger refusing a child row of a log that was signed off in the meantime
		assertThat(loser(outcomes)).satisfiesAnyOf(
				ex -> assertThat(ex).isInstanceOf(OptimisticLockingFailureException.class),
				ex -> assertThat(ex).isInstanceOf(LogLockedException.class),
				ex -> assertThat(ex).isInstanceOf(DataAccessException.class).hasMessageContaining("daily_log_locked"));
		Map<String, Object> log = row("select status, notes, weather from daily_log where id = ?", logId);
		if (outcomes.get(0) == null) {
			assertThat(log).as("signed off as loaded: the edit was not applied")
				.containsEntry("status", "SIGNED_OFF").containsEntry("notes", "notes").containsEntry("weather", "SUNNY");
		}
		else {
			assertThat(log).as("edited, still a draft: the sign-off of the old content was refused")
				.containsEntry("status", "DRAFT").containsEntry("notes", "edited in the other tab");
		}
	}

	// ------------------------------------------------------------------ concurrent child edits

	@RepeatedTest(3)
	void twoEditsOfDifferentWorkEntries_fromTheSameLogVersion_exactlyOneWins_theOtherIsAVersionConflict()
			throws Exception {
		Long logId = draftLogWithTwoEntries();
		DailyLogDetails loaded = RunAs.user(users, MANAGER, () -> dailyLogService.getDetail(logId));
		WorkEntryView first = loaded.workEntries().get(0);
		WorkEntryView second = loaded.workEntries().get(1);

		// two managers' tabs, each changing another child of the same log
		List<Throwable> outcomes = race(
				() -> RunAs.user(users, MANAGER, () -> workEntryService.update(logId, first.id(), loaded.version(),
						entry(first, "Formwork - edited in tab 1"))),
				() -> RunAs.user(users, MANAGER, () -> workEntryService.update(logId, second.id(), loaded.version(),
						entry(second, "Rebar - edited in tab 2"))));

		assertExactlyOneWon(outcomes);
		assertThat(loser(outcomes)).as("the API and web handlers map exactly this type to 409")
			.isInstanceOf(ObjectOptimisticLockingFailureException.class);
		assertThat(((Number) row("select version from daily_log where id = ?", logId).get("version")).longValue())
			.as("OPTIMISTIC_FORCE_INCREMENT: one increment for the single winner").isEqualTo(loaded.version() + 1);
		List<String> descriptions = jdbc.queryForList(
				"select description from work_entry where daily_log_id = ? order by id", String.class, logId);
		if (outcomes.get(0) == null) {
			assertThat(descriptions).containsExactly("Formwork - edited in tab 1", "Rebar");
		}
		else {
			assertThat(descriptions).containsExactly("Formwork", "Rebar - edited in tab 2");
		}
	}

	@RepeatedTest(3)
	void newWorkEntryRacingACrewRowEdit_fromTheSameLogVersion_exactlyOneIsApplied() throws Exception {
		Long logId = draftLog();
		DailyLogDetails loaded = RunAs.user(users, MANAGER, () -> dailyLogService.getDetail(logId));
		WorkEntryView entry = loaded.workEntries().getFirst();
		Long rowId = entry.crewAssignments().getFirst().id();

		List<Throwable> outcomes = race(
				() -> RunAs.user(users, MANAGER, () -> workEntryService.create(logId, loaded.version(),
						new WorkEntryCommand(null, "Cleanup", null, LocalTime.of(15, 0), LocalTime.of(16, 0),
								List.of()))),
				() -> RunAs.user(users, MANAGER, () -> crewAssignmentService.update(logId, rowId, loaded.version(),
						new CrewAssignmentCommand(null, crewId, new BigDecimal("6.5"), 3, "task"))));

		assertExactlyOneWon(outcomes);
		assertThat(loser(outcomes)).isInstanceOf(ObjectOptimisticLockingFailureException.class);
		assertThat(((Number) row("select version from daily_log where id = ?", logId).get("version")).longValue())
			.isEqualTo(loaded.version() + 1);
		long entries = count("select count(*) from work_entry where daily_log_id = ?", logId);
		BigDecimal hours = (BigDecimal) row("select hours_worked from crew_assignment where id = ?", rowId)
			.get("hours_worked");
		if (outcomes.get(0) == null) {
			assertThat(entries).as("entry added").isEqualTo(2);
			assertThat(hours).as("crew edit rolled back").isEqualByComparingTo("8");
		}
		else {
			assertThat(entries).as("entry insert rolled back").isEqualTo(1);
			assertThat(hours).as("crew edit applied").isEqualByComparingTo("6.5");
		}
	}

	// ------------------------------------------------------------------ helpers

	private Long draftLogWithTwoEntries() {
		Long logId = draftLog();
		RunAs.user(users, MANAGER, () -> workEntryService.create(logId, dailyLogService.getDetail(logId).version(),
				new WorkEntryCommand(null, "Rebar", "Level 2", LocalTime.of(8, 0), LocalTime.of(12, 0), List.of())));
		return logId;
	}

	private static WorkEntryCommand entry(WorkEntryView loaded, String description) {
		return new WorkEntryCommand(loaded.id(), description, loaded.location(), loaded.startTime(), loaded.endTime(),
				loaded.crewAssignments().stream()
					.map(row -> new CrewAssignmentCommand(row.id(), row.crewId(), row.hoursWorked(), row.workerCount(),
							row.task()))
					.toList());
	}

	private Long draftLog() {
		return RunAs.user(users, MANAGER, () -> dailyLogService.create(siteId,
				new DailyLogCommand(LocalDate.now().minusDays(1 + count("select count(*) from daily_log where site_id = ?",
						siteId)), Weather.SUNNY, "notes",
						List.of(new WorkEntryCommand(null, "Formwork", "Level 1", LocalTime.of(7, 0), LocalTime.of(15, 0),
								List.of(new CrewAssignmentCommand(null, crewId, new BigDecimal("8"), 3, "task")))))));
	}

	private Long signedOffLog() {
		Long logId = draftLog();
		RunAs.user(users, MANAGER,
				() -> dailyLogService.signOff(logId, dailyLogService.getDetail(logId).version()));
		return logId;
	}

	private Long pendingRequest(Long logId) {
		return RunAs.user(users, MANAGER, () -> reopenService.request(logId,
				dailyLogService.getDetail(logId).version(), "Hours of the wrong crew"));
	}

	/**
	 * Runs both actions on their own thread, released together by a start gate; returns what
	 * each one threw ({@code null} for success), in the order of the arguments.
	 */
	private static List<Throwable> race(Runnable first, Runnable second) throws Exception {
		ExecutorService pool = Executors.newFixedThreadPool(2);
		CountDownLatch ready = new CountDownLatch(2);
		CountDownLatch go = new CountDownLatch(1);
		try {
			List<Future<Throwable>> futures = new ArrayList<>();
			for (Runnable action : List.of(first, second)) {
				futures.add(pool.submit(() -> {
					ready.countDown();
					go.await();
					try {
						action.run();
						return null;
					}
					catch (RuntimeException ex) {
						return ex;
					}
				}));
			}
			assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
			go.countDown();
			List<Throwable> outcomes = new ArrayList<>();
			for (Future<Throwable> future : futures) {
				outcomes.add(future.get(30, TimeUnit.SECONDS));
			}
			return outcomes;
		}
		finally {
			pool.shutdownNow();
		}
	}

	private static void assertExactlyOneWon(List<Throwable> outcomes) {
		assertThat(outcomes).hasSize(2);
		assertThat(outcomes.stream().filter(Objects::isNull).count()).as("successful calls in " + outcomes)
			.isEqualTo(1);
	}

	private static Throwable loser(List<Throwable> outcomes) {
		return outcomes.stream().filter(Objects::nonNull).findFirst().orElseThrow();
	}

	/** Outcomes the aspect stored for this action on this log (the race leaves one row per call). */
	private List<String> outcomesRecorded(String action, Long logId) {
		return jdbc.queryForList("""
				select outcome from domain_action
				where action = ? and entity_type = 'DAILY_LOG' and entity_id = ?""", String.class, action, logId);
	}

	private Map<String, Object> row(String sql, Object... args) {
		return jdbc.queryForMap(sql, args);
	}

	private long count(String sql, Object... args) {
		return jdbc.queryForObject(sql, Long.class, args);
	}

}
