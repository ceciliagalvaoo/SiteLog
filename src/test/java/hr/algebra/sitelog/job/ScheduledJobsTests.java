package hr.algebra.sitelog.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;

import hr.algebra.sitelog.dailylog.service.UnsignedDailyLogReminderService;
import hr.algebra.sitelog.dailylog.service.UnsignedDailyLogReminderService.ReminderRun;
import hr.algebra.sitelog.incident.service.CorrectiveActionOverdueService;
import hr.algebra.sitelog.incident.service.CorrectiveActionOverdueService.OverdueRun;
import hr.algebra.sitelog.job.config.SchedulingConfig;
import net.javacrumbs.shedlock.core.LockAssert;

/**
 * The job classes without Spring: which day they pass to the service (sites' time zone, not
 * UTC), the lock assertion, the run log; and the on/off switch of {@code @Scheduled}.
 */
@ExtendWith(MockitoExtension.class)
class ScheduledJobsTests {

	/** 00:15 in Zagreb on 16/11/2026 is still 15/11 in UTC: the job must use the Zagreb date. */
	static final Clock JUST_AFTER_MIDNIGHT_IN_ZAGREB = Clock.fixed(Instant.parse("2026-11-15T23:15:00Z"),
			ZoneId.of("Europe/Zagreb"));

	static final LocalDate ZAGREB_TODAY = LocalDate.of(2026, 11, 16);

	@Mock
	CorrectiveActionOverdueService overdueService;

	@Mock
	UnsignedDailyLogReminderService reminderService;

	@AfterEach
	void restoreLockAssert() {
		LockAssert.TestHelper.makeAllAssertsPass(false);
	}

	@Test
	void overdueJob_passesTodayInTheSitesTimeZone() {
		LockAssert.TestHelper.makeAllAssertsPass(true);
		when(overdueService.markOverdue(ZAGREB_TODAY)).thenReturn(new OverdueRun(2, 5));

		new OverdueCorrectiveActionsJob(overdueService, JUST_AFTER_MIDNIGHT_IN_ZAGREB).run();

		verify(overdueService).markOverdue(ZAGREB_TODAY);
	}

	@Test
	void unsignedJob_passesTodayInTheSitesTimeZone() {
		LockAssert.TestHelper.makeAllAssertsPass(true);
		when(reminderService.remind(ZAGREB_TODAY)).thenReturn(new ReminderRun(3, 2, 1));

		new UnsignedDailyLogsJob(reminderService, JUST_AFTER_MIDNIGHT_IN_ZAGREB).run();

		verify(reminderService).remind(ZAGREB_TODAY);
	}

	@Test
	void aJobCalledWithoutTheShedLockProxy_refusesToRun() {
		OverdueCorrectiveActionsJob job = new OverdueCorrectiveActionsJob(overdueService, JUST_AFTER_MIDNIGHT_IN_ZAGREB);

		assertThatThrownBy(job::run).isInstanceOf(IllegalStateException.class);
		verifyNoInteractions(overdueService);
	}

	@Test
	void aFailingRun_isLoggedAndTheExceptionPropagates() {
		LockAssert.TestHelper.makeAllAssertsPass(true);
		when(overdueService.markOverdue(ZAGREB_TODAY)).thenThrow(new IllegalStateException("database down"));

		assertThatThrownBy(new OverdueCorrectiveActionsJob(overdueService, JUST_AFTER_MIDNIGHT_IN_ZAGREB)::run)
			.isInstanceOf(IllegalStateException.class)
			.hasMessage("database down");
	}

	@Test
	void runLog_returnsTheResultAndFormatsTheMetrics() {
		assertThat(JobRunLog.run("test", ZAGREB_TODAY, () -> new OverdueRun(1, 3), OverdueCorrectiveActionsJob::fields))
			.isEqualTo(new OverdueRun(1, 3));
		assertThat(OverdueCorrectiveActionsJob.fields(new OverdueRun(1, 3))).isEqualTo("updated=1 notified=3");
		assertThat(UnsignedDailyLogsJob.fields(new ReminderRun(4, 3, 1))).isEqualTo("unsigned=4 notified=3 skipped=1");
	}

	@Test
	void scheduling_isOnOnlyWhenTheSwitchIsTrue() {
		ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(SchedulingConfig.class);

		runner.withPropertyValues("sitelog.jobs.enabled=true")
			.run(context -> assertThat(context).hasSingleBean(ScheduledAnnotationBeanPostProcessor.class));
		runner.withPropertyValues("sitelog.jobs.enabled=false")
			.run(context -> assertThat(context).doesNotHaveBean(ScheduledAnnotationBeanPostProcessor.class));
		runner.run(context -> assertThat(context).doesNotHaveBean(ScheduledAnnotationBeanPostProcessor.class));
	}

}
