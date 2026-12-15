package hr.algebra.sitelog.job;

import java.time.Clock;
import java.time.LocalDate;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import hr.algebra.sitelog.incident.service.CorrectiveActionOverdueService;
import hr.algebra.sitelog.incident.service.CorrectiveActionOverdueService.OverdueRun;
import net.javacrumbs.shedlock.core.LockAssert;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * Domain job, every night ({@code sitelog.jobs.overdue-corrective-actions.cron}, 00:15 in the
 * sites' time zone): OPEN corrective actions past their due date -> OVERDUE + notification to the
 * safety supervisors and the assignee. The work is in {@link CorrectiveActionOverdueService}; this
 * class only decides when, under which lock, and logs the run.
 *
 * <p>Lock ({@code @SchedulerLock}, ADR-0004):
 * <ul>
 * <li>{@code lockAtMostFor = 10 min}: if the instance dies mid-run, the lock frees itself after
 * 10 min. A run takes milliseconds to a few seconds, so 10 min is far above the longest run
 * (a lock that expires while the job still runs would let a second instance start).</li>
 * <li>{@code lockAtLeastFor = 1 min}: the lock is kept 1 min even after a run that took 50 ms,
 * so an instance whose trigger fires a few seconds later (clock drift, a slow start) finds it
 * still taken and skips, instead of running the job a second time right after the first.</li>
 * </ul>
 * Even if a second run happened, it would change nothing: the service is idempotent.
 */
@Component
public class OverdueCorrectiveActionsJob {

	public static final String NAME = "overdue-corrective-actions";

	private final CorrectiveActionOverdueService service;

	private final Clock clock;

	public OverdueCorrectiveActionsJob(CorrectiveActionOverdueService service, Clock clock) {
		this.service = service;
		this.clock = clock;
	}

	// Domain job: marks overdue corrective actions; ShedLock prevents a double run on two instances.
	@Scheduled(cron = "${sitelog.jobs.overdue-corrective-actions.cron}", zone = "${sitelog.time-zone}")
	@SchedulerLock(name = NAME, lockAtMostFor = "PT10M", lockAtLeastFor = "PT1M")
	public void run() {
		// fails if the method was called without going through the ShedLock proxy
		LockAssert.assertLocked();
		LocalDate today = LocalDate.now(clock);
		JobRunLog.run(NAME, today, () -> service.markOverdue(today), OverdueCorrectiveActionsJob::fields);
	}

	static String fields(OverdueRun run) {
		return "updated=" + run.markedOverdue() + " notified=" + run.notifications();
	}

}
