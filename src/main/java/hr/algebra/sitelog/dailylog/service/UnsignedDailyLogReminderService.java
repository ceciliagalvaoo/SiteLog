package hr.algebra.sitelog.dailylog.service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import hr.algebra.sitelog.dailylog.domain.DailyLog;
import hr.algebra.sitelog.dailylog.domain.LogStatus;
import hr.algebra.sitelog.dailylog.repository.DailyLogRepository;
import hr.algebra.sitelog.notification.domain.NotificationType;
import hr.algebra.sitelog.notification.repository.SentNotification;
import hr.algebra.sitelog.notification.service.NotificationPublisher;
import hr.algebra.sitelog.user.domain.AppUser;

/**
 * Daily reminder to site managers (run every morning by {@code UnsignedDailyLogsJob}): every
 * daily log of an earlier day that is still DRAFT or REOPENED - i.e. not signed off although its
 * day is over - gives its site's manager a {@code DAILY_LOG_UNSIGNED} notification linking to the
 * log. Only the last {@code sitelog.jobs.unsigned-daily-logs.lookback-days} days are reminded.
 *
 * <p><b>"More than 24 h"</b>: the log of day D can be signed during D; from the morning of D+1
 * its 24 hours are over and the reminder goes out (08:00 by default). Today's log is never
 * reminded: the crew may still be writing it.
 *
 * <p><b>Idempotent per day</b>: before notifying, the run reads (in one query) which manager
 * already got a {@code DAILY_LOG_UNSIGNED} about which log since midnight (sites' time zone),
 * read or not, and skips those. A second run the same day creates nothing; the next day the
 * still-unsigned log is reminded again, once. Nothing changes state here, so unlike the overdue
 * job there is no status transition to make it idempotent - hence the explicit check.
 *
 * <p>No {@code @PreAuthorize}: a system service called only by the job, which has no user (see
 * {@code CorrectiveActionOverdueService}).
 */
@Service
public class UnsignedDailyLogReminderService {

	static final Set<LogStatus> UNSIGNED = EnumSet.of(LogStatus.DRAFT, LogStatus.REOPENED);

	private final DailyLogRepository logs;

	private final NotificationPublisher notifications;

	private final Clock clock;

	private final int lookbackDays;

	public UnsignedDailyLogReminderService(DailyLogRepository logs, NotificationPublisher notifications, Clock clock,
			@Value("${sitelog.jobs.unsigned-daily-logs.lookback-days:7}") int lookbackDays) {
		if (lookbackDays < 1) {
			throw new IllegalArgumentException("sitelog.jobs.unsigned-daily-logs.lookback-days must be at least 1");
		}
		this.logs = logs;
		this.notifications = notifications;
		this.clock = clock;
		this.lookbackDays = lookbackDays;
	}

	/**
	 * Reminds the managers of the unsigned logs from {@code today - lookbackDays} to yesterday.
	 * @param today today in the sites' time zone
	 */
	@Transactional
	public ReminderRun remind(LocalDate today) {
		List<DailyLog> unsigned = logs.findUnsignedForReminder(UNSIGNED, today.minusDays(lookbackDays), today);
		if (unsigned.isEmpty()) {
			return new ReminderRun(0, 0, 0);
		}
		Instant startOfToday = today.atStartOfDay(clock.getZone()).toInstant();
		Set<SentNotification> alreadySent = notifications.sentSince(NotificationType.DAILY_LOG_UNSIGNED, startOfToday);
		int notified = 0;
		for (DailyLog log : unsigned) {
			AppUser manager = log.getSite().getManager();
			String link = "/daily-logs/" + log.getId();
			if (alreadySent.contains(new SentNotification(manager.getId(), link))) {
				continue;
			}
			notifications.notifyUser(manager, NotificationType.DAILY_LOG_UNSIGNED, link, log.getSite().getCode(),
					log.getLogDate());
			notified++;
		}
		return new ReminderRun(unsigned.size(), notified, unsigned.size() - notified);
	}

	/**
	 * Result of one run, written to the job's log line.
	 * @param unsignedLogs unsigned logs found in the window
	 * @param notifications reminders created now
	 * @param alreadyReminded logs skipped because their manager was already reminded today
	 */
	public record ReminderRun(int unsignedLogs, int notifications, int alreadyReminded) {
	}

}
