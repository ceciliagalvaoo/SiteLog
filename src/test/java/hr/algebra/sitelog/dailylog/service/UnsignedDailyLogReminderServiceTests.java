package hr.algebra.sitelog.dailylog.service;

import static hr.algebra.sitelog.support.TestEntities.TODAY;
import static hr.algebra.sitelog.support.TestEntities.log;
import static hr.algebra.sitelog.support.TestEntities.manager;
import static hr.algebra.sitelog.support.TestEntities.site;
import static hr.algebra.sitelog.support.TestEntities.user;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import hr.algebra.sitelog.dailylog.domain.DailyLog;
import hr.algebra.sitelog.dailylog.domain.LogStatus;
import hr.algebra.sitelog.dailylog.repository.DailyLogRepository;
import hr.algebra.sitelog.dailylog.service.UnsignedDailyLogReminderService.ReminderRun;
import hr.algebra.sitelog.notification.domain.NotificationType;
import hr.algebra.sitelog.notification.repository.SentNotification;
import hr.algebra.sitelog.notification.service.NotificationPublisher;
import hr.algebra.sitelog.site.domain.Site;
import hr.algebra.sitelog.support.TestEntities;
import hr.algebra.sitelog.user.domain.AppUser;
import hr.algebra.sitelog.user.domain.RoleName;

/** Morning reminder logic with a fixed clock (15/11/2026, Zagreb) and a 7-day window. */
@ExtendWith(MockitoExtension.class)
class UnsignedDailyLogReminderServiceTests {

	/** Midnight of 15/11/2026 in Zagreb (UTC+1). */
	static final Instant START_OF_TODAY = Instant.parse("2026-11-14T23:00:00Z");

	@Mock
	DailyLogRepository logs;

	@Mock
	NotificationPublisher notifications;

	UnsignedDailyLogReminderService service;

	AppUser zagrebManager = manager(2L);

	AppUser splitManager = user(3L, "Ana Juric", RoleName.SITE_MANAGER, true);

	Site zagreb;

	Site split;

	@BeforeEach
	void setUp() {
		service = new UnsignedDailyLogReminderService(logs, notifications, TestEntities.fixedClock(), 7);
		zagreb = site(1L, "ZG-01", zagrebManager);
		split = site(2L, "ST-01", splitManager);
	}

	@Test
	void looksForDraftAndReopenedLogsFromSevenDaysAgoUntilYesterday() {
		when(logs.findUnsignedForReminder(Set.of(LogStatus.DRAFT, LogStatus.REOPENED), TODAY.minusDays(7), TODAY))
			.thenReturn(List.of());

		assertThat(service.remind(TODAY)).isEqualTo(new ReminderRun(0, 0, 0));
		verifyNoInteractions(notifications);
	}

	@Test
	void remindsTheManagerOfEachLog_exceptTheOnesAlreadyRemindedToday() {
		DailyLog yesterday = log(40L, zagreb, TODAY.minusDays(1), LogStatus.DRAFT, 0);
		DailyLog reopened = log(41L, zagreb, TODAY.minusDays(3), LogStatus.REOPENED, 4);
		DailyLog splitLog = log(42L, split, TODAY.minusDays(1), LogStatus.DRAFT, 0);
		when(logs.findUnsignedForReminder(any(), any(), any())).thenReturn(List.of(yesterday, reopened, splitLog));
		// already reminded today about log 41; another manager's reminder about log 40 does not count
		when(notifications.sentSince(NotificationType.DAILY_LOG_UNSIGNED, START_OF_TODAY))
			.thenReturn(Set.of(new SentNotification(2L, "/daily-logs/41"), new SentNotification(3L, "/daily-logs/40")));

		ReminderRun run = service.remind(TODAY);

		assertThat(run).isEqualTo(new ReminderRun(3, 2, 1));
		verify(notifications).notifyUser(zagrebManager, NotificationType.DAILY_LOG_UNSIGNED, "/daily-logs/40", "ZG-01",
				TODAY.minusDays(1));
		verify(notifications).notifyUser(splitManager, NotificationType.DAILY_LOG_UNSIGNED, "/daily-logs/42", "ST-01",
				TODAY.minusDays(1));
		verify(notifications, never()).notifyUser(any(), any(), org.mockito.ArgumentMatchers.eq("/daily-logs/41"),
				any(Object[].class));
	}

	@Test
	void aLookbackOfLessThanOneDayIsRejectedAtStartup() {
		assertThatThrownBy(() -> new UnsignedDailyLogReminderService(logs, notifications, TestEntities.fixedClock(), 0))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("lookback-days");
	}

}
