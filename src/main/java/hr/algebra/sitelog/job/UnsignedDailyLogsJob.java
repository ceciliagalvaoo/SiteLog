package hr.algebra.sitelog.job;

import java.time.Clock;
import java.time.LocalDate;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import hr.algebra.sitelog.dailylog.service.UnsignedDailyLogReminderService;
import hr.algebra.sitelog.dailylog.service.UnsignedDailyLogReminderService.ReminderRun;
import net.javacrumbs.shedlock.core.LockAssert;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * Every morning ({@code sitelog.jobs.unsigned-daily-logs.cron}, 08:00 in the sites' time zone):
 * daily logs of earlier days still DRAFT or REOPENED -> {@code DAILY_LOG_UNSIGNED} reminder to the
 * site's manager. The work is in {@link UnsignedDailyLogReminderService}; same lock settings and
 * reasons as {@link OverdueCorrectiveActionsJob}.
 */
@Component
public class UnsignedDailyLogsJob {

	public static final String NAME = "unsigned-daily-logs";

	private final UnsignedDailyLogReminderService service;

	private final Clock clock;

	public UnsignedDailyLogsJob(UnsignedDailyLogReminderService service, Clock clock) {
		this.service = service;
		this.clock = clock;
	}

	// Daily job (cron in application.yml); ShedLock makes sure only one instance runs it.
	@Scheduled(cron = "${sitelog.jobs.unsigned-daily-logs.cron}", zone = "${sitelog.time-zone}")
	@SchedulerLock(name = NAME, lockAtMostFor = "PT10M", lockAtLeastFor = "PT1M")
	public void run() {
		LockAssert.assertLocked();
		LocalDate today = LocalDate.now(clock);
		JobRunLog.run(NAME, today, () -> service.remind(today), UnsignedDailyLogsJob::fields);
	}

	static String fields(ReminderRun run) {
		return "unsigned=" + run.unsignedLogs() + " notified=" + run.notifications() + " skipped="
				+ run.alreadyReminded();
	}

}
