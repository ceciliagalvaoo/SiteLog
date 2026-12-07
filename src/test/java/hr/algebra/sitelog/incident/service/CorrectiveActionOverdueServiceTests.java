package hr.algebra.sitelog.incident.service;

import static hr.algebra.sitelog.incident.service.IncidentFixtures.action;
import static hr.algebra.sitelog.incident.service.IncidentFixtures.incident;
import static hr.algebra.sitelog.support.TestEntities.NOW;
import static hr.algebra.sitelog.support.TestEntities.TODAY;
import static hr.algebra.sitelog.support.TestEntities.manager;
import static hr.algebra.sitelog.support.TestEntities.site;
import static hr.algebra.sitelog.support.TestEntities.user;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import hr.algebra.sitelog.audit.domain.ActionOutcome;
import hr.algebra.sitelog.audit.domain.DomainActionType;
import hr.algebra.sitelog.audit.service.DomainActionRecorder;
import hr.algebra.sitelog.incident.domain.CorrectiveAction;
import hr.algebra.sitelog.incident.domain.CorrectiveActionStatus;
import hr.algebra.sitelog.incident.domain.Incident;
import hr.algebra.sitelog.incident.domain.IncidentStatus;
import hr.algebra.sitelog.incident.domain.Severity;
import hr.algebra.sitelog.incident.repository.CorrectiveActionRepository;
import hr.algebra.sitelog.incident.repository.IncidentRepository;
import hr.algebra.sitelog.incident.service.CorrectiveActionOverdueService.OverdueRun;
import hr.algebra.sitelog.notification.domain.NotificationType;
import hr.algebra.sitelog.notification.service.NotificationPublisher;
import hr.algebra.sitelog.site.domain.Site;
import hr.algebra.sitelog.support.TestEntities;
import hr.algebra.sitelog.user.domain.AppUser;
import hr.algebra.sitelog.user.domain.RoleName;
import hr.algebra.sitelog.user.repository.AppUserRepository;

/** The nightly domain job's logic with a fixed clock (15/11/2026, Zagreb). */
@ExtendWith(MockitoExtension.class)
class CorrectiveActionOverdueServiceTests {

	@Mock
	CorrectiveActionRepository actions;

	@Mock
	IncidentRepository incidents;

	@Mock
	AppUserRepository users;

	@Mock
	NotificationPublisher notifications;

	@Mock
	DomainActionRecorder audit;

	CorrectiveActionOverdueService service;

	AppUser supervisor = user(9L, "Ivana Babic", RoleName.SAFETY_SUPERVISOR, true);

	AppUser assignee = manager(2L);

	Site site;

	@BeforeEach
	void setUp() {
		service = new CorrectiveActionOverdueService(actions, incidents, users, notifications, audit,
				TestEntities.fixedClock());
		site = site(1L, "ZG-01", assignee);
	}

	@Test
	void nothingDue_changesNothingAndNotifiesNobody() {
		when(actions.markOverdueDueBefore(TODAY)).thenReturn(List.of());

		OverdueRun run = service.markOverdue(TODAY);

		assertThat(run).isEqualTo(new OverdueRun(0, 0));
		verify(incidents, never()).incrementVersions(anyCollection());
		verifyNoInteractions(users, notifications, audit);
	}

	@Test
	void changedActions_bumpTheirIncidentsOnce_notifySupervisorsAndAssignee_andWriteTheTimeline() {
		Incident first = incident(10L, site, Severity.HIGH, IncidentStatus.SIGNED_OFF, assignee, 3);
		Incident second = incident(11L, site, Severity.LOW, IncidentStatus.REPORTED, assignee, 0);
		CorrectiveAction a1 = action(100L, first, CorrectiveActionStatus.OVERDUE, LocalDate.of(2026, 11, 10), assignee);
		CorrectiveAction a2 = action(101L, first, CorrectiveActionStatus.OVERDUE, LocalDate.of(2026, 11, 14), null);
		CorrectiveAction a3 = action(102L, second, CorrectiveActionStatus.OVERDUE, LocalDate.of(2026, 11, 1), assignee);
		when(actions.markOverdueDueBefore(TODAY)).thenReturn(List.of(100L, 101L, 102L));
		when(actions.findForNotificationByIdIn(List.of(100L, 101L, 102L))).thenReturn(List.of(a3, a1, a2));
		when(users.findByRole_NameAndActiveTrueOrderByFullNameAsc(RoleName.SAFETY_SUPERVISOR))
			.thenReturn(List.of(supervisor));
		when(notifications.notifyUsers(anyCollection(), any(), any(), any(Object[].class)))
			.thenAnswer(call -> ((Collection<?>) call.getArgument(0)).size());

		OverdueRun run = service.markOverdue(TODAY);

		// a1 and a3: supervisor + assignee; a2 has no assignee: supervisor only
		assertThat(run).isEqualTo(new OverdueRun(3, 5));
		@SuppressWarnings("unchecked")
		ArgumentCaptor<Collection<Long>> bumped = ArgumentCaptor.forClass(Collection.class);
		verify(incidents).incrementVersions(bumped.capture());
		assertThat(bumped.getValue()).containsExactly(10L, 11L);
		verify(notifications).notifyUsers(Set.of(supervisor, assignee), NotificationType.CORRECTIVE_ACTION_OVERDUE,
				"/incidents/10", "ZG-01", "Reinstall edge protection", LocalDate.of(2026, 11, 10));
		verify(notifications).notifyUsers(Set.of(supervisor), NotificationType.CORRECTIVE_ACTION_OVERDUE,
				"/incidents/10", "ZG-01", "Reinstall edge protection", LocalDate.of(2026, 11, 14));
		verify(audit).record(DomainActionType.CORRECTIVE_ACTION_OVERDUE, 10L, null, null, NOW, ActionOutcome.SUCCESS,
				0, "corrective_action=100");
		verify(audit).record(DomainActionType.CORRECTIVE_ACTION_OVERDUE, 10L, null, null, NOW, ActionOutcome.SUCCESS,
				0, "corrective_action=101");
		verify(audit).record(eq(DomainActionType.CORRECTIVE_ACTION_OVERDUE), eq(11L), eq(null), eq(null), eq(NOW),
				eq(ActionOutcome.SUCCESS), eq(0), eq("corrective_action=102"));
	}

	@Test
	void recipients_addsAnActiveAssigneeOnce_andLeavesOutAnInactiveOne() {
		AppUser otherSupervisor = user(12L, "Petra Horvat", RoleName.SAFETY_SUPERVISOR, true);
		List<AppUser> supervisors = List.of(supervisor, otherSupervisor);

		assertThat(CorrectiveActionOverdueService.recipients(supervisors, assignee))
			.containsExactly(supervisor, otherSupervisor, assignee);
		// an assignee who is one of the supervisors is not notified twice
		assertThat(CorrectiveActionOverdueService.recipients(supervisors, supervisor))
			.containsExactly(supervisor, otherSupervisor);
		assertThat(CorrectiveActionOverdueService.recipients(supervisors,
				user(13L, "Former Employee", RoleName.SITE_MANAGER, false)))
			.containsExactly(supervisor, otherSupervisor);
		assertThat(CorrectiveActionOverdueService.recipients(supervisors, null))
			.containsExactly(supervisor, otherSupervisor);
	}

}
