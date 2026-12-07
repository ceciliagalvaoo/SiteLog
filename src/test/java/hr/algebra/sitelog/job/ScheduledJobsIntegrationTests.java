package hr.algebra.sitelog.job;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.test.annotation.DirtiesContext;

import hr.algebra.sitelog.TestcontainersConfiguration;
import hr.algebra.sitelog.dailylog.service.UnsignedDailyLogReminderService;
import hr.algebra.sitelog.dailylog.service.UnsignedDailyLogReminderService.ReminderRun;
import hr.algebra.sitelog.incident.service.CorrectiveActionOverdueService;
import hr.algebra.sitelog.incident.service.CorrectiveActionOverdueService.OverdueRun;
import net.javacrumbs.shedlock.core.DefaultLockingTaskExecutor;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.LockingTaskExecutor;

/**
 * Both jobs and the lock against PostgreSQL (Testcontainers) with the real schema, the V12
 * {@code shedlock} table and the ShedLock proxy. Data is inserted and committed with plain SQL
 * on a fresh site, and every assertion is about that data, so the seed and other tests do not
 * matter. {@code @DirtiesContext}: the 1-minute lockAtLeastFor rows and the changed statuses are
 * thrown away with the container afterwards.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ScheduledJobsIntegrationTests {

	static final String MANAGER = "manager@sitelog.test";

	@Autowired
	ApplicationContext context;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	Clock clock;

	@Autowired
	CorrectiveActionOverdueService overdueService;

	@Autowired
	UnsignedDailyLogReminderService reminderService;

	@Autowired
	OverdueCorrectiveActionsJob overdueJob;

	@Autowired
	UnsignedDailyLogsJob unsignedJob;

	@Autowired
	LockProvider lockProvider;

	LocalDate today;

	long managerId;

	long siteId;

	@BeforeEach
	void site() {
		today = LocalDate.now(clock);
		managerId = jdbc.queryForObject("select id from app_user where email = ?", Long.class, MANAGER);
		siteId = jdbc.queryForObject("""
				insert into site (code, name, address, start_date, manager_id)
				values (?, 'Jobs test site', 'Test street 1, Zagreb', date '2026-01-01', ?)
				returning id""", Long.class, "J-" + UUID.randomUUID().toString().substring(0, 8), managerId);
	}

	// ---- the switch ----

	@Test
	void inTheTestContext_noCronTriggerIsRegistered_butTheJobsExistBehindTheLockProxy() {
		assertThat(context.getBeanNamesForType(ScheduledAnnotationBeanPostProcessor.class)).isEmpty();
		assertThat(AopUtils.isAopProxy(overdueJob)).isTrue();
		assertThat(AopUtils.isAopProxy(unsignedJob)).isTrue();
	}

	// ---- job 1: corrective actions -> OVERDUE ----

	@Test
	void overdueJob_marksPastDueActions_bumpsTheIncident_notifies_writesTheTimeline_andASecondRunDoesNothing() {
		long incidentId = newIncident();
		long pastDue = newAction(incidentId, today.minusDays(1), managerId);
		long dueToday = newAction(incidentId, today, managerId);
		long versionBefore = incidentVersion(incidentId);
		long supervisors = count("""
				select count(*) from app_user u join role r on r.id = u.role_id
				where r.name = 'SAFETY_SUPERVISOR' and u.active""");

		OverdueRun first = overdueService.markOverdue(today);

		assertThat(first.markedOverdue()).isPositive();
		assertThat(status(pastDue)).isEqualTo("OVERDUE");
		assertThat(status(dueToday)).as("due today is not overdue yet").isEqualTo("OPEN");
		assertThat(incidentVersion(incidentId)).as("the aggregate root's version").isEqualTo(versionBefore + 1);
		assertThat(notificationsAbout("/incidents/" + incidentId, "CORRECTIVE_ACTION_OVERDUE"))
			.as("every active supervisor + the assignee").isEqualTo(supervisors + 1);
		assertThat(count("""
				select count(*) from notification n where n.link = ? and n.recipient_id = ?
				  and n.body_key = 'notification.body.CORRECTIVE_ACTION_OVERDUE'""", "/incidents/" + incidentId, managerId))
			.isEqualTo(1);
		Map<String, Object> timeline = jdbc.queryForMap("""
				select actor_id, actor_email, outcome, detail from domain_action
				where action = 'CORRECTIVE_ACTION_OVERDUE' and entity_type = 'INCIDENT' and entity_id = ?""", incidentId);
		assertThat(timeline.get("actor_id")).as("actor = system").isNull();
		assertThat(timeline.get("actor_email")).isNull();
		assertThat(timeline.get("outcome")).isEqualTo("SUCCESS");
		assertThat(timeline.get("detail")).isEqualTo("corrective_action=" + pastDue);

		OverdueRun second = overdueService.markOverdue(today);

		assertThat(second).isEqualTo(new OverdueRun(0, 0));
		assertThat(notificationsAbout("/incidents/" + incidentId, "CORRECTIVE_ACTION_OVERDUE"))
			.isEqualTo(supervisors + 1);
		assertThat(incidentVersion(incidentId)).isEqualTo(versionBefore + 1);
	}

	// ---- job 2: unsigned daily logs ----

	@Test
	void unsignedJob_remindsTheManagerOnceADay_aboutEarlierDaysOnly() {
		long yesterday = newLog(today.minusDays(1), "DRAFT");
		long ofToday = newLog(today, "DRAFT");

		ReminderRun first = reminderService.remind(today);

		assertThat(first.notifications()).isPositive();
		assertThat(count("select count(*) from notification where recipient_id = ? and link = ? and type = ?",
				managerId, "/daily-logs/" + yesterday, "DAILY_LOG_UNSIGNED")).isEqualTo(1);
		assertThat(notificationsAbout("/daily-logs/" + ofToday, "DAILY_LOG_UNSIGNED"))
			.as("today's log can still be signed today").isZero();

		ReminderRun second = reminderService.remind(today);

		assertThat(second.notifications()).isZero();
		assertThat(second.alreadyReminded()).isEqualTo(second.unsignedLogs());
		assertThat(notificationsAbout("/daily-logs/" + yesterday, "DAILY_LOG_UNSIGNED")).isEqualTo(1);
	}

	// ---- ShedLock ----

	@Test
	void aJobRunThroughItsBean_takesTheLockRow_andARunWithinLockAtLeastForIsSkipped() {
		unsignedJob.run();
		overdueJob.run();

		Map<String, Object> lock = jdbc.queryForMap("select * from shedlock where name = ?", OverdueCorrectiveActionsJob.NAME);
		Instant lockedAt = ((Timestamp) lock.get("locked_at")).toInstant();
		Instant lockUntil = ((Timestamp) lock.get("lock_until")).toInstant();
		assertThat(Duration.between(lockedAt, lockUntil)).as("kept for lockAtLeastFor after the run")
			.isGreaterThanOrEqualTo(Duration.ofSeconds(59));
		assertThat((String) lock.get("locked_by")).isNotBlank();
		assertThat(count("select count(*) from shedlock where name = ?", UnsignedDailyLogsJob.NAME)).isEqualTo(1);

		// a second trigger within the minute (another instance, or this one again) is skipped
		long action = newAction(newIncident(), today.minusDays(2), null);
		overdueJob.run();
		assertThat(status(action)).isEqualTo("OPEN");

		// the service itself is not locked: the next run would do it
		overdueService.markOverdue(today);
		assertThat(status(action)).isEqualTo("OVERDUE");
	}

	@Test
	void twoInstancesRacingForTheSameLock_onlyOneRunsTheTask() throws Exception {
		// two executors on the same database = two application instances
		LockingTaskExecutor instanceA = new DefaultLockingTaskExecutor(lockProvider);
		LockingTaskExecutor instanceB = new DefaultLockingTaskExecutor(lockProvider);
		String name = "it-race-" + UUID.randomUUID();
		AtomicInteger executions = new AtomicInteger();
		CountDownLatch aIsRunning = new CountDownLatch(1);
		CountDownLatch releaseA = new CountDownLatch(1);
		ExecutorService threads = Executors.newSingleThreadExecutor();
		try {
			Future<?> a = threads.submit(() -> instanceA.executeWithLock((Runnable) () -> {
				executions.incrementAndGet();
				aIsRunning.countDown();
				await(releaseA);
			}, lock(name)));
			assertThat(aIsRunning.await(10, TimeUnit.SECONDS)).isTrue();

			instanceB.executeWithLock((Runnable) executions::incrementAndGet, lock(name));

			assertThat(executions).as("B found the lock taken and skipped").hasValue(1);
			releaseA.countDown();
			a.get(10, TimeUnit.SECONDS);
		}
		finally {
			releaseA.countDown();
			threads.shutdownNow();
		}
		// lockAtLeastFor = 0 here: once A finished, the next run gets the lock
		instanceB.executeWithLock((Runnable) executions::incrementAndGet, lock(name));
		assertThat(executions).hasValue(2);
	}

	// ---- fixtures (committed SQL) ----

	private static LockConfiguration lock(String name) {
		return new LockConfiguration(Instant.now(), name, Duration.ofMinutes(1), Duration.ZERO);
	}

	private static void await(CountDownLatch latch) {
		try {
			latch.await(10, TimeUnit.SECONDS);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	private long newIncident() {
		return jdbc.queryForObject("""
				insert into incident (site_id, occurred_at, title, description, severity, category, status, reported_by)
				values (?, now() - interval '3 days', 'Loose guardrail', 'Guardrail on level 2 was loose.',
				        'LOW', 'NEAR_MISS', 'REPORTED', ?)
				returning id""", Long.class, siteId, managerId);
	}

	private long newAction(long incidentId, LocalDate due, Long assigneeId) {
		return jdbc.queryForObject("""
				insert into corrective_action (incident_id, description, assignee_id, due_date, status)
				values (?, 'Fix the guardrail', ?, ?, 'OPEN')
				returning id""", Long.class, incidentId, assigneeId, due);
	}

	private long newLog(LocalDate day, String status) {
		return jdbc.queryForObject("""
				insert into daily_log (site_id, log_date, status, weather, notes)
				values (?, ?, ?, 'SUNNY', 'Formwork on level 2')
				returning id""", Long.class, siteId, day, status);
	}

	private String status(long actionId) {
		return jdbc.queryForObject("select status from corrective_action where id = ?", String.class, actionId);
	}

	private long incidentVersion(long incidentId) {
		return jdbc.queryForObject("select version from incident where id = ?", Long.class, incidentId);
	}

	private long notificationsAbout(String link, String type) {
		return count("select count(*) from notification where link = ? and type = ?", link, type);
	}

	private long count(String sql, Object... args) {
		return jdbc.queryForObject(sql, Long.class, args);
	}

}
