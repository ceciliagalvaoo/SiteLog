package hr.algebra.sitelog.incident.service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import hr.algebra.sitelog.audit.domain.ActionOutcome;
import hr.algebra.sitelog.audit.domain.DomainActionType;
import hr.algebra.sitelog.audit.service.DomainActionRecorder;
import hr.algebra.sitelog.incident.domain.CorrectiveAction;
import hr.algebra.sitelog.incident.repository.CorrectiveActionRepository;
import hr.algebra.sitelog.incident.repository.IncidentRepository;
import hr.algebra.sitelog.notification.domain.NotificationType;
import hr.algebra.sitelog.notification.service.NotificationPublisher;
import hr.algebra.sitelog.user.domain.AppUser;
import hr.algebra.sitelog.user.domain.RoleName;
import hr.algebra.sitelog.user.repository.AppUserRepository;

/**
 * The domain job of the incident aggregate (run every night by {@code OverdueCorrectiveActionsJob}):
 * OPEN corrective actions whose due date has passed become OVERDUE and are escalated - every
 * active safety supervisor and the action's assignee (if active) get a
 * {@code CORRECTIVE_ACTION_OVERDUE} notification, and the incident's timeline gets a
 * {@code CORRECTIVE_ACTION_OVERDUE} entry by "System".
 *
 * <p><b>No {@code @PreAuthorize}, on purpose.</b> A scheduled job has no signed-in user. The
 * alternatives were rejected: putting a fake "system" authentication in the security context
 * would make every role expression accept a user that does not exist (and the audit would show
 * it as a person); calling the user-facing {@link CorrectiveActionService} is impossible anyway,
 * it needs the incident version the user saw. This is an internal system service, like
 * {@link NotificationPublisher}: it is never injected into a controller, its only caller is the
 * job, and it cannot be reached over HTTP.
 *
 * <p><b>Efficient and idempotent.</b> One {@code UPDATE ... RETURNING id} marks every due action
 * and returns exactly the rows it changed; only those are notified. Running it twice the same
 * day changes nothing the second time and creates no notification (no dedup table needed: the
 * status transition OPEN -> OVERDUE happens once). Queries per run, whatever the number of
 * actions: the UPDATE, one select of the changed actions with incident, site and assignee, one
 * UPDATE of the incident versions, one select of the supervisors, then the inserts.
 *
 * <p><b>Aggregate and concurrency.</b> Every change of a corrective action bumps its incident's
 * version ({@code OPTIMISTIC_FORCE_INCREMENT} in {@link CorrectiveActionService}); the job does the
 * same in bulk ({@link IncidentRepository#incrementVersions}). A supervisor who opened the
 * incident before the job ran therefore gets a 409 on save, instead of writing the old status
 * back. Locks are taken in the same order as a user's change (action rows, then the incident
 * row), so the two cannot deadlock. A DONE committed by a user just before is safe: PostgreSQL
 * re-checks {@code status = 'OPEN'} on the committed row and skips it.
 *
 * <p>One transaction: the status change, the version bump, the notifications and the timeline
 * entries commit together or not at all (then the next run does everything again).
 */
@Service
public class CorrectiveActionOverdueService {

	private final CorrectiveActionRepository actions;

	private final IncidentRepository incidents;

	private final AppUserRepository users;

	private final NotificationPublisher notifications;

	private final DomainActionRecorder audit;

	private final Clock clock;

	public CorrectiveActionOverdueService(CorrectiveActionRepository actions, IncidentRepository incidents,
			AppUserRepository users, NotificationPublisher notifications, DomainActionRecorder audit, Clock clock) {
		this.actions = actions;
		this.incidents = incidents;
		this.users = users;
		this.notifications = notifications;
		this.audit = audit;
		this.clock = clock;
	}

	/**
	 * Marks every OPEN action due before {@code today} as OVERDUE and notifies about each of them.
	 * @param today today in the sites' time zone (an action due today is not overdue yet)
	 * @return how many actions changed and how many notifications were created
	 */
	@Transactional
	public OverdueRun markOverdue(LocalDate today) {
		List<Long> changedIds = actions.markOverdueDueBefore(today);
		if (changedIds.isEmpty()) {
			return new OverdueRun(0, 0);
		}
		List<CorrectiveAction> changed = actions.findForNotificationByIdIn(changedIds);
		Set<Long> incidentIds = new TreeSet<>();
		changed.forEach(action -> incidentIds.add(action.getIncident().getId()));
		incidents.incrementVersions(incidentIds);

		List<AppUser> supervisors = users.findByRole_NameAndActiveTrueOrderByFullNameAsc(RoleName.SAFETY_SUPERVISOR);
		Instant now = Instant.now(clock);
		int notified = 0;
		for (CorrectiveAction action : changed) {
			Long incidentId = action.getIncident().getId();
			notified += notifications.notifyUsers(recipients(supervisors, action.getAssignee()),
					NotificationType.CORRECTIVE_ACTION_OVERDUE, "/incidents/" + incidentId,
					action.getIncident().getSite().getCode(), action.getDescription(), action.getDueDate());
			audit.record(DomainActionType.CORRECTIVE_ACTION_OVERDUE, incidentId, null, null, now,
					ActionOutcome.SUCCESS, 0, "corrective_action=" + action.getId());
		}
		return new OverdueRun(changedIds.size(), notified);
	}

	/** Supervisors plus the assignee when active; an assignee who is a supervisor is notified once. */
	static Set<AppUser> recipients(List<AppUser> supervisors, AppUser assignee) {
		Set<AppUser> recipients = new LinkedHashSet<>(supervisors);
		if (assignee != null && assignee.isActive()) {
			recipients.add(assignee);
		}
		return recipients;
	}

	/**
	 * Result of one run, written to the job's log line.
	 * @param markedOverdue actions changed from OPEN to OVERDUE
	 * @param notifications notifications created
	 */
	public record OverdueRun(int markedOverdue, int notifications) {
	}

}
