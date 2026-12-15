package hr.algebra.sitelog.incident.service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import hr.algebra.sitelog.audit.aspect.AuditedAction;
import hr.algebra.sitelog.audit.domain.DomainActionType;
import hr.algebra.sitelog.common.exception.InvalidFieldException;
import hr.algebra.sitelog.common.exception.InvalidTransitionException;
import hr.algebra.sitelog.common.exception.NotFoundException;
import hr.algebra.sitelog.incident.domain.CorrectiveAction;
import hr.algebra.sitelog.incident.domain.CorrectiveActionStatus;
import hr.algebra.sitelog.incident.domain.Incident;
import hr.algebra.sitelog.incident.domain.IncidentStatus;
import hr.algebra.sitelog.incident.repository.IncidentRepository;
import hr.algebra.sitelog.notification.domain.NotificationType;
import hr.algebra.sitelog.notification.service.NotificationPublisher;
import hr.algebra.sitelog.user.domain.AppUser;
import hr.algebra.sitelog.user.domain.RoleName;
import hr.algebra.sitelog.user.repository.AppUserRepository;
import hr.algebra.sitelog.user.service.CurrentUserProvider;
import hr.algebra.sitelog.user.service.UserOption;

/**
 * Corrective actions of an incident (child of the Incident aggregate).
 *
 * <ul>
 * <li><b>Who</b> - the SAFETY_SUPERVISOR creates, changes, assigns and deletes them on any
 * site; "mark as done" is also allowed to the action's own assignee
 * ({@code @incidentAccess.isAssignee}).</li>
 * <li><b>Rules</b> - not on a CLOSED incident; the due date cannot be in the past (an unchanged
 * past date of an overdue action may stay); the assignee must be an active site manager or
 * safety supervisor; a DONE action is final (no edit, no delete).</li>
 * <li><b>Status</b> - OPEN -> DONE with a mandatory completion note, the time and who did it
 * ({@code ck_corrective_action_completed}, {@code ck_corrective_action_completion_note});
 * OPEN -> OVERDUE is the nightly job ({@link CorrectiveActionOverdueService}); moving the due date of an OVERDUE action to today or
 * later makes it OPEN again.</li>
 * <li><b>Notification</b> - the assignee is told (CORRECTIVE_ACTION_ASSIGNED) when an action is
 * created with an assignee or its assignee changes to someone else; not when the signed-in user
 * assigns it to himself or herself, and not again when the assignee stays the same.</li>
 * <li><b>Concurrency</b> - the incident is the aggregate root: it is loaded with
 * {@code OPTIMISTIC_FORCE_INCREMENT}, so every change of an action bumps the incident's version
 * and two concurrent changes conflict (409), exactly like work entries of a daily log.</li>
 * </ul>
 */
@Service
@Transactional(readOnly = true)
@PreAuthorize("isAuthenticated()")
public class CorrectiveActionService {

	public static final String INCIDENT_CLOSED = "correctiveAction.flash.incidentClosed";

	public static final String ACTION_DONE = "correctiveAction.flash.done.final";

	public static final String DUE_DATE_PAST = "validation.correctiveAction.dueDate.past";

	public static final String ASSIGNEE_INVALID = "validation.correctiveAction.assignee.invalid";

	public static final String COMPLETION_NOTE_REQUIRED = "validation.correctiveAction.completionNote.required";

	public static final String COMPLETION_NOTE_TOO_LONG = "validation.correctiveAction.completionNote.size";

	/** Same limit as the column ({@code completion_note varchar(2000)}, V15) and the forms. */
	public static final int COMPLETION_NOTE_MAX = 2000;

	/** Roles that can be responsible for a corrective action. */
	static final EnumSet<RoleName> ASSIGNEE_ROLES = EnumSet.of(RoleName.SITE_MANAGER, RoleName.SAFETY_SUPERVISOR);

	private final IncidentRepository incidents;

	private final AppUserRepository users;

	private final CurrentUserProvider currentUser;

	private final NotificationPublisher notifications;

	private final Clock clock;

	public CorrectiveActionService(IncidentRepository incidents, AppUserRepository users,
			CurrentUserProvider currentUser, NotificationPublisher notifications, Clock clock) {
		this.incidents = incidents;
		this.users = users;
		this.currentUser = currentUser;
		this.notifications = notifications;
		this.clock = clock;
	}

	/** Header of the form: the incident and the version the form sends back. */
	@PreAuthorize("hasRole('SAFETY_SUPERVISOR')")
	public IncidentHeader incidentForActions(Long incidentId) {
		Incident incident = incidents.findDetailById(incidentId)
			.orElseThrow(() -> new NotFoundException(Incident.class, incidentId));
		requireNotClosed(incident);
		return IncidentHeader.of(incident);
	}

	/** One action for the edit form. */
	@PreAuthorize("hasRole('SAFETY_SUPERVISOR')")
	public CorrectiveActionView get(Long incidentId, Long actionId) {
		Incident incident = incidents.findDetailById(incidentId)
			.orElseThrow(() -> new NotFoundException(Incident.class, incidentId));
		CorrectiveAction action = actionOf(incident, actionId);
		requireNotDone(action);
		return CorrectiveActionView.of(action, LocalDate.now(clock), clock.getZone());
	}

	/**
	 * Every action of the incident with the incident's current version (REST list; any
	 * signed-in user, like the incident detail). One query: the incident with its actions.
	 */
	public List<VersionedCorrectiveAction> listActions(Long incidentId) {
		Incident incident = incidents.findDetailById(incidentId)
			.orElseThrow(() -> new NotFoundException(Incident.class, incidentId));
		LocalDate today = LocalDate.now(clock);
		return incident.getCorrectiveActions().stream()
			.map(action -> versioned(action, incident, today))
			.toList();
	}

	/**
	 * One action of the incident with the incident's current version (any signed-in user; DONE
	 * actions included). Called after a change has committed, it returns the version the
	 * OPTIMISTIC_FORCE_INCREMENT of that change produced - the one the client must send next.
	 * @throws NotFoundException no such incident, or the action is not one of its actions (404)
	 */
	public VersionedCorrectiveAction getAction(Long incidentId, Long actionId) {
		Incident incident = incidents.findDetailById(incidentId)
			.orElseThrow(() -> new NotFoundException(Incident.class, incidentId));
		return versioned(actionOf(incident, actionId), incident, LocalDate.now(clock));
	}

	/**
	 * Access check of the "Mark as done" modal, same rule as {@link #markDone}: the controller calls
	 * it before looking at the submitted note, so a caller who may not complete the action gets
	 * 403 - never a validation message - whatever he or she typed.
	 * @throws NotFoundException no such incident, or the action is not one of its actions (404)
	 */
	@PreAuthorize("hasRole('SAFETY_SUPERVISOR') or @incidentAccess.isAssignee(#actionId)")
	public void checkMayComplete(Long incidentId, Long actionId) {
		Incident incident = incidents.findDetailById(incidentId)
			.orElseThrow(() -> new NotFoundException(Incident.class, incidentId));
		actionOf(incident, actionId);
	}

	/** Active site managers and safety supervisors, by name, for the assignee select. */
	public List<UserOption> assigneeOptions() {
		return users.findByRole_NameInAndActiveTrueOrderByFullNameAsc(ASSIGNEE_ROLES).stream()
			.map(user -> new UserOption(user.getId(), user.getFullName(), user.getEmail()))
			.toList();
	}

	@PreAuthorize("hasRole('SAFETY_SUPERVISOR')")
	@AuditedAction(DomainActionType.CORRECTIVE_ACTION_ADDED)
	@Transactional
	public Long create(Long incidentId, Long incidentVersion, CorrectiveActionCommand command) {
		Incident incident = loadForChange(incidentId, incidentVersion);
		requireFutureOrToday(command.dueDate());
		CorrectiveAction action = new CorrectiveAction(command.description().strip(), command.dueDate());
		action.setAssignee(assignee(command.assigneeId(), null));
		incident.addCorrectiveAction(action);
		incidents.flush();
		notifyAssigned(incident, action, null);
		return action.getId();
	}

	@PreAuthorize("hasRole('SAFETY_SUPERVISOR')")
	@AuditedAction(DomainActionType.CORRECTIVE_ACTION_UPDATED)
	@Transactional
	public void update(Long incidentId, Long actionId, Long incidentVersion, CorrectiveActionCommand command) {
		Incident incident = loadForChange(incidentId, incidentVersion);
		CorrectiveAction action = actionOf(incident, actionId);
		requireNotDone(action);
		if (!Objects.equals(action.getDueDate(), command.dueDate())) {
			requireFutureOrToday(command.dueDate());
		}
		AppUser previousAssignee = action.getAssignee();
		action.setDescription(command.description().strip());
		action.setDueDate(command.dueDate());
		action.setAssignee(assignee(command.assigneeId(), previousAssignee));
		if (action.getStatus() == CorrectiveActionStatus.OVERDUE && !command.dueDate().isBefore(LocalDate.now(clock))) {
			action.setStatus(CorrectiveActionStatus.OPEN);
		}
		notifyAssigned(incident, action, previousAssignee);
	}

	/**
	 * OPEN / OVERDUE -> DONE, by a supervisor or by the assignee, with a note saying what was
	 * done (required, at most {@value #COMPLETION_NOTE_MAX} characters: the form and the API check
	 * it too; this is the rule for every caller). Records who completed it and when.
	 * @throws InvalidFieldException {@code completionNote} blank or too long (422 in the API)
	 */
	@PreAuthorize("hasRole('SAFETY_SUPERVISOR') or @incidentAccess.isAssignee(#actionId)")
	@AuditedAction(DomainActionType.CORRECTIVE_ACTION_DONE)
	@Transactional
	public void markDone(Long incidentId, Long actionId, Long incidentVersion, String completionNote) {
		Incident incident = loadForChange(incidentId, incidentVersion);
		CorrectiveAction action = actionOf(incident, actionId);
		requireNotDone(action);
		action.complete(completionNote(completionNote), users.getReferenceById(currentUser.currentUserId()),
				Instant.now(clock));
	}

	@PreAuthorize("hasRole('SAFETY_SUPERVISOR')")
	@AuditedAction(DomainActionType.CORRECTIVE_ACTION_DELETED)
	@Transactional
	public void delete(Long incidentId, Long actionId, Long incidentVersion) {
		Incident incident = loadForChange(incidentId, incidentVersion);
		CorrectiveAction action = actionOf(incident, actionId);
		requireNotDone(action);
		incident.removeCorrectiveAction(action);
	}

	/**
	 * 1) registers OPTIMISTIC_FORCE_INCREMENT on the incident (version + 1 at commit even though
	 * only a child changes); 2) the same managed instance with its actions initialised.
	 */
	private Incident loadForChange(Long incidentId, Long incidentVersion) {
		Incident incident = incidents.findForChildUpdateById(incidentId)
			.orElseThrow(() -> new NotFoundException(Incident.class, incidentId));
		incidents.findDetailById(incidentId);
		IncidentRules.requireVersion(incident, incidentVersion);
		requireNotClosed(incident);
		return incident;
	}

	private VersionedCorrectiveAction versioned(CorrectiveAction action, Incident incident, LocalDate today) {
		return new VersionedCorrectiveAction(CorrectiveActionView.of(action, today, clock.getZone()),
				incident.getVersion());
	}

	private static CorrectiveAction actionOf(Incident incident, Long actionId) {
		return incident.getCorrectiveActions().stream()
			.filter(action -> action.getId().equals(actionId))
			.findFirst()
			.orElseThrow(() -> new NotFoundException(CorrectiveAction.class, actionId));
	}

	private static void requireNotClosed(Incident incident) {
		if (incident.getStatus() == IncidentStatus.CLOSED) {
			throw new InvalidTransitionException(INCIDENT_CLOSED, "incident " + incident.getId() + " is CLOSED");
		}
	}

	private static void requireNotDone(CorrectiveAction action) {
		if (action.getStatus() == CorrectiveActionStatus.DONE) {
			throw new InvalidTransitionException(ACTION_DONE, "corrective_action " + action.getId() + " is DONE");
		}
	}

	private static String completionNote(String note) {
		if (note == null || note.isBlank()) {
			throw new InvalidFieldException("completionNote", COMPLETION_NOTE_REQUIRED);
		}
		String stripped = note.strip();
		if (stripped.length() > COMPLETION_NOTE_MAX) {
			throw new InvalidFieldException("completionNote", COMPLETION_NOTE_TOO_LONG);
		}
		return stripped;
	}

	/**
	 * Tells the assignee about the action when it was just given to him or her: a new assignee
	 * (none before, or another user) who is not the signed-in user. Unchanged assignee or
	 * self-assignment: nothing.
	 */
	private void notifyAssigned(Incident incident, CorrectiveAction action, AppUser previousAssignee) {
		AppUser assignee = action.getAssignee();
		if (assignee == null
				|| (previousAssignee != null && previousAssignee.getId().equals(assignee.getId()))
				|| assignee.getId().equals(currentUser.currentUserId())) {
			return;
		}
		notifications.notifyUser(assignee, NotificationType.CORRECTIVE_ACTION_ASSIGNED, "/incidents/" + incident.getId(),
				incident.getSite().getCode(), incident.getTitle(), action.getDescription(), action.getDueDate());
	}

	private void requireFutureOrToday(LocalDate dueDate) {
		if (dueDate.isBefore(LocalDate.now(clock))) {
			throw new InvalidFieldException("dueDate", DUE_DATE_PAST);
		}
	}

	/** The new assignee: must be active and in an assignee role, unless it is the unchanged current one. */
	private AppUser assignee(Long assigneeId, AppUser current) {
		if (assigneeId == null) {
			return null;
		}
		if (current != null && assigneeId.equals(current.getId())) {
			return current;
		}
		return users.findWithRoleById(assigneeId)
			.filter(user -> user.isActive() && ASSIGNEE_ROLES.contains(user.getRole().getName()))
			.orElseThrow(() -> new InvalidFieldException("assigneeId", ASSIGNEE_INVALID));
	}

}
