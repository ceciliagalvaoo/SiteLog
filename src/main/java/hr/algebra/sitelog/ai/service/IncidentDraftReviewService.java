package hr.algebra.sitelog.ai.service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import hr.algebra.sitelog.ai.domain.DraftContent;
import hr.algebra.sitelog.ai.domain.IncidentDraft;
import hr.algebra.sitelog.ai.domain.IncidentDraftStatus;
import hr.algebra.sitelog.ai.repository.IncidentDraftRepository;
import hr.algebra.sitelog.audit.aspect.AuditedAction;
import hr.algebra.sitelog.audit.domain.DomainActionType;
import hr.algebra.sitelog.common.exception.InvalidFieldException;
import hr.algebra.sitelog.common.exception.InvalidTransitionException;
import hr.algebra.sitelog.common.exception.MissingSeverityFieldsException;
import hr.algebra.sitelog.common.exception.NotFoundException;
import hr.algebra.sitelog.crew.domain.Crew;
import hr.algebra.sitelog.crew.repository.CrewRepository;
import hr.algebra.sitelog.dailylog.repository.DailyLogRepository;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;
import hr.algebra.sitelog.incident.repository.IncidentRepository;
import hr.algebra.sitelog.incident.service.IncidentRules;
import hr.algebra.sitelog.incident.service.IncidentService;
import hr.algebra.sitelog.notification.domain.NotificationType;
import hr.algebra.sitelog.notification.service.NotificationPublisher;
import hr.algebra.sitelog.user.domain.AppUser;
import hr.algebra.sitelog.user.domain.RoleName;
import hr.algebra.sitelog.user.repository.AppUserRepository;
import hr.algebra.sitelog.user.service.CurrentUserProvider;

/**
 * The human review of an AI incident draft - the two steps between the model and the domain
 * (decision of 14 Dec 2026, V14):
 *
 * <ol>
 * <li><b>The site manager</b> (MANAGER_REVIEW, only the SITE_MANAGER of the draft's site,
 * {@code @incidentDraftAccess.isOnOwnSite}). He was on site, so he corrects the AI and fills in
 * what the incident needs, exactly like the manual incident form:
 * <ul>
 * <li>{@link #update} "Save draft" - any value, half done is fine;</li>
 * <li>{@link #submit} "Send to supervisor" - the same checks as signing (required fields, the AR2
 * fields for HIGH / CRITICAL, no future date, crews, daily log of the site); then PENDING_REVIEW
 * and every safety supervisor is notified (AI_DRAFT_SUBMITTED);</li>
 * <li>{@link #discard} "Discard" - DISCARDED, never reaches a supervisor.</li>
 * </ul></li>
 * <li><b>A safety supervisor</b> (PENDING_REVIEW / NEEDS_MANUAL_INPUT, any SAFETY_SUPERVISOR). The
 * form is pre-filled with what the manager sent; normally she only checks and signs:
 * <ul>
 * <li>{@link #update} "Save draft" - corrects anything;</li>
 * <li>{@link #reject} "Reject" - REJECTED, no incident;</li>
 * <li>{@link #accept} "Sign and create incident" - in <b>one</b> transaction the incident is
 * created from the signed values through {@link IncidentService#createSignedOffFromDraft} (the
 * AR2 rules, born SIGNED_OFF by this supervisor) and the draft becomes ACCEPTED. Any refusal rolls
 * everything back.</li>
 * </ul></li>
 * </ol>
 *
 * <p><b>403 or 409?</b> 403 ({@code @PreAuthorize}) when the draft is not the caller's business:
 * a supervisor cannot send or discard, a manager cannot sign or reject, another site's manager
 * cannot touch the draft, and a supervisor has no right on a draft the manager has not sent yet
 * (it is his work in progress; it is not in her queue either). 409
 * ({@link InvalidTransitionException}) when it was the caller's business but the status moved on:
 * the manager's draft is already sent, the draft is closed, a second click on "Send" / "Sign".
 * Every action is recorded by the {@code @AuditedAction} aspect.
 *
 * <p><b>Double clicks and concurrent users.</b> Each action locks the draft row first
 * ({@link IncidentDraftRepository#findForReviewById}, {@code SELECT ... FOR UPDATE}); the second
 * request waits, then finds the new status (409): a draft is sent once, notifies once and never
 * produces two incidents ({@code uk_incident_draft_incident} is the database safety net).
 */
@Service
@Transactional(readOnly = true)
@PreAuthorize("isAuthenticated()")
public class IncidentDraftReviewService {

	public static final String ALREADY_DECIDED = "aiDraft.flash.alreadyDecided";

	public static final String NOT_SENT = "aiDraft.flash.notSent";

	public static final String ALREADY_SENT = "aiDraft.flash.alreadySent";

	public static final String CREWS_INVALID = "validation.aiDraft.crews.invalid";

	public static final String IMMEDIATE_ACTION_REQUIRED = "validation.aiDraft.immediateAction.required";

	public static final String SEVERITY_REQUIRED = "validation.incident.severity.required";

	public static final String CATEGORY_REQUIRED = "validation.incident.category.required";

	public static final String TITLE_REQUIRED = "validation.incident.title.required";

	public static final String DESCRIPTION_REQUIRED = "validation.incident.description.required";

	public static final String OCCURRED_AT_REQUIRED = "validation.incident.occurredAt.required";

	private final IncidentDraftRepository drafts;

	private final CrewRepository crews;

	private final DailyLogRepository dailyLogs;

	private final IncidentRepository incidents;

	private final AppUserRepository users;

	private final IncidentService incidentService;

	private final CurrentUserProvider currentUser;

	private final IncidentDraftService draftService;

	private final NotificationPublisher notifications;

	private final Clock clock;

	public IncidentDraftReviewService(IncidentDraftRepository drafts, CrewRepository crews,
			DailyLogRepository dailyLogs, IncidentRepository incidents, AppUserRepository users,
			IncidentService incidentService, CurrentUserProvider currentUser, IncidentDraftService draftService,
			NotificationPublisher notifications, Clock clock) {
		this.drafts = drafts;
		this.crews = crews;
		this.dailyLogs = dailyLogs;
		this.incidents = incidents;
		this.users = users;
		this.incidentService = incidentService;
		this.currentUser = currentUser;
		this.draftService = draftService;
		this.notifications = notifications;
		this.clock = clock;
	}

	// ------------------------------------------------------------------ protected reads (access checks of the POSTs)

	/**
	 * The draft for the site manager's form; also the access check of his POSTs, so a refused
	 * caller gets 403 before any validation detail.
	 * @throws InvalidTransitionException already sent or closed (409)
	 */
	@PreAuthorize("hasRole('SITE_MANAGER') and @incidentDraftAccess.isOnOwnSite(#id)")
	public IncidentDraftView getForManager(Long id) {
		IncidentDraftView draft = draftService.get(id);
		requireWithManager(id, draft.status());
		return draft;
	}

	/**
	 * The draft for the supervisor's review form; also the access check of her POSTs.
	 * @throws InvalidTransitionException not sent yet or already closed (409)
	 */
	@PreAuthorize("hasRole('SAFETY_SUPERVISOR') and @incidentDraftAccess.wasSent(#id)")
	public IncidentDraftView getForReview(Long id) {
		IncidentDraftView draft = draftService.get(id);
		requireWithSupervisor(id, draft.status());
		return draft;
	}

	/**
	 * The draft for "Save draft" of either step: the site manager's own unsent draft, or a sent
	 * draft for a supervisor (the same rule as {@link #update}).
	 * @throws InvalidTransitionException the draft is not in the caller's hands (409)
	 */
	@PreAuthorize("(hasRole('SAFETY_SUPERVISOR') and @incidentDraftAccess.wasSent(#id))"
			+ " or (hasRole('SITE_MANAGER') and @incidentDraftAccess.isOnOwnSite(#id))")
	public IncidentDraftView getForUpdate(Long id) {
		IncidentDraftView draft = draftService.get(id);
		if (isSupervisor()) {
			requireWithSupervisor(id, draft.status());
		}
		else {
			requireWithManager(id, draft.status());
		}
		return draft;
	}

	// ------------------------------------------------------------------ both steps

	/**
	 * "Save draft": replaces every value a person can set (the AI's proposal stays unchanged).
	 * <ul>
	 * <li>site manager, MANAGER_REVIEW: nothing is required yet; the draft stays MANAGER_REVIEW;</li>
	 * <li>supervisor, sent draft: complete severity, category and immediate action -> PENDING_REVIEW,
	 * otherwise NEEDS_MANUAL_INPUT.</li>
	 * </ul>
	 * @throws InvalidFieldException {@code affectedCrewIds}: unknown or newly chosen inactive crew;
	 * {@code dailyLogId}: not a daily log of the draft's site (422)
	 * @throws InvalidTransitionException the draft is not in the caller's hands (409)
	 */
	@PreAuthorize("(hasRole('SAFETY_SUPERVISOR') and @incidentDraftAccess.wasSent(#id))"
			+ " or (hasRole('SITE_MANAGER') and @incidentDraftAccess.isOnOwnSite(#id))")
	@AuditedAction(DomainActionType.INCIDENT_DRAFT_UPDATED)
	@Transactional
	public void update(Long id, IncidentDraftEdit edit) {
		IncidentDraft draft = lock(id);
		if (isSupervisor()) {
			requireWithSupervisor(id, draft.getStatus());
			draft.edit(content(draft, edit));
			draft.refreshSupervisorStatus();
		}
		else {
			requireWithManager(id, draft.getStatus());
			draft.edit(content(draft, edit));
		}
	}

	// ------------------------------------------------------------------ site manager

	/**
	 * "Send to supervisor": stores the values and checks them with the rules of signing - the
	 * same rules, and the same field messages, as the manual incident form - then PENDING_REVIEW,
	 * with the sender and the time, and every active safety supervisor is notified.
	 * @param edit the values of the form, or {@code null} to send the stored values as they are
	 * @throws InvalidFieldException a required field is missing, the date is in the future, a crew
	 * or the daily log is not valid (422)
	 * @throws MissingSeverityFieldsException HIGH / CRITICAL without root cause, witnesses, medical
	 * treatment or authority notified (422)
	 * @throws InvalidTransitionException already sent or closed (409)
	 */
	@PreAuthorize("hasRole('SITE_MANAGER') and @incidentDraftAccess.isOnOwnSite(#id)")
	@AuditedAction(DomainActionType.INCIDENT_DRAFT_SUBMITTED)
	@Transactional
	public void submit(Long id, IncidentDraftEdit edit) {
		IncidentDraft draft = lock(id);
		requireWithManager(id, draft.getStatus());
		if (edit != null) {
			draft.edit(content(draft, edit));
		}
		requireReadyForSupervisor(draft);
		AppUser manager = users.getReferenceById(currentUser.currentUserId());
		draft.submit(manager, now());
		notifications.notifyRole(RoleName.SAFETY_SUPERVISOR, NotificationType.AI_DRAFT_SUBMITTED,
				IncidentDraftService.reviewLink(id), draft.getSite().getCode(), manager.getFullName());
	}

	/**
	 * "Discard": the manager withdraws his unsent draft (DISCARDED, with him and the time as the
	 * one who closed it). No supervisor ever sees it in her queue; the row and the audit entry stay.
	 * @throws InvalidTransitionException already sent or closed (409)
	 */
	@PreAuthorize("hasRole('SITE_MANAGER') and @incidentDraftAccess.isOnOwnSite(#id)")
	@AuditedAction(DomainActionType.INCIDENT_DRAFT_DISCARDED)
	@Transactional
	public void discard(Long id) {
		IncidentDraft draft = lock(id);
		requireWithManager(id, draft.getStatus());
		draft.discard(users.getReferenceById(currentUser.currentUserId()), now());
	}

	// ------------------------------------------------------------------ safety supervisor

	/**
	 * Discards the draft: REJECTED, with the reviewer and the time. No incident.
	 * @throws InvalidTransitionException not sent yet or already closed (409)
	 */
	@PreAuthorize("hasRole('SAFETY_SUPERVISOR') and @incidentDraftAccess.wasSent(#id)")
	@AuditedAction(DomainActionType.INCIDENT_DRAFT_REJECTED)
	@Transactional
	public void reject(Long id) {
		IncidentDraft draft = lock(id);
		requireWithSupervisor(id, draft.getStatus());
		draft.markRejected(users.getReferenceById(currentUser.currentUserId()), now());
	}

	/**
	 * "Sign and create incident": creates the incident from the signed values and marks the
	 * draft ACCEPTED with the incident's id, in one transaction.
	 * @return the id of the new incident (SIGNED_OFF by the caller)
	 * @throws InvalidFieldException a required field is missing or a rule on one field refused it (422)
	 * @throws MissingSeverityFieldsException HIGH / CRITICAL without root cause, witnesses, medical
	 * treatment or authority notified (422)
	 * @throws InvalidTransitionException not sent yet or already closed (409)
	 */
	@PreAuthorize("hasRole('SAFETY_SUPERVISOR') and @incidentDraftAccess.wasSent(#id)")
	@AuditedAction(DomainActionType.INCIDENT_DRAFT_ACCEPTED)
	@Transactional
	public Long accept(Long id, IncidentDraftAcceptance acceptance) {
		IncidentDraft draft = lock(id);
		requireWithSupervisor(id, draft.getStatus());
		IncidentDraftEdit edit = acceptance.edit();
		requireIncidentFields(edit.title(), edit.occurredAt(), edit.severity(), edit.category(), edit.description(),
				edit.immediateAction());
		// the draft records what was signed (crew names are checked here, ids again by IncidentService)
		draft.edit(content(draft, edit));
		draft.refreshSupervisorStatus();
		Long incidentId = incidentService.createSignedOffFromDraft(draft.getSite().getId(),
				draft.getCreatedBy().getId(), acceptance.toIncidentCommand());
		draft.markAccepted(incidents.getReferenceById(incidentId), users.getReferenceById(currentUser.currentUserId()),
				now());
		return incidentId;
	}

	// ------------------------------------------------------------------ helpers

	private IncidentDraft lock(Long id) {
		return drafts.findForReviewById(id).orElseThrow(() -> new NotFoundException(IncidentDraft.class, id));
	}

	private boolean isSupervisor() {
		return currentUser.currentUser().hasRole(RoleName.SAFETY_SUPERVISOR);
	}

	private static void requireWithManager(Long id, IncidentDraftStatus status) {
		if (status.isWithManager()) {
			return;
		}
		throw new InvalidTransitionException(status.isWithSupervisor() ? ALREADY_SENT : ALREADY_DECIDED,
				"incident draft " + id + " is " + status);
	}

	private static void requireWithSupervisor(Long id, IncidentDraftStatus status) {
		if (status.isWithSupervisor()) {
			return;
		}
		throw new InvalidTransitionException(status.isWithManager() ? NOT_SENT : ALREADY_DECIDED,
				"incident draft " + id + " is " + status);
	}

	/**
	 * The edit as the draft stores it: crew ids become names, the daily log must be one of the
	 * draft's site.
	 */
	private DraftContent content(IncidentDraft draft, IncidentDraftEdit edit) {
		List<String> crewNames = crewNames(draft, edit.affectedCrewIds());
		if (edit.dailyLogId() != null && !dailyLogs.existsByIdAndSite_Id(edit.dailyLogId(), draft.getSite().getId())) {
			throw new InvalidFieldException("dailyLogId", IncidentService.DAILY_LOG_INVALID);
		}
		return new DraftContent(edit.severity(), edit.category(), crewNames, edit.immediateAction(), edit.title(),
				edit.description(), edit.occurredAt(), edit.dailyLogId(), edit.rootCause(), edit.witnesses(),
				edit.medicalTreatment(), edit.authorityNotified());
	}

	/**
	 * Names of the chosen crews (the draft stores names, see {@code CrewNamesConverter}). Every id
	 * must exist; a crew must be active unless the draft already named it (deactivated since).
	 */
	private List<String> crewNames(IncidentDraft draft, List<Long> crewIds) {
		Set<Long> wanted = new LinkedHashSet<>(crewIds);
		if (wanted.isEmpty()) {
			return List.of();
		}
		List<Crew> found = crews.findAllById(wanted);
		List<String> already = draft.getAffectedCrewNames();
		if (found.size() != wanted.size()
				|| found.stream().anyMatch(crew -> !crew.isActive() && !already.contains(crew.getName()))) {
			throw new InvalidFieldException("affectedCrewIds", CREWS_INVALID);
		}
		return found.stream().map(Crew::getName).sorted().toList();
	}

	/**
	 * "Send to supervisor" applies the rules of signing to the stored draft, so the supervisor
	 * receives a draft she can sign as it is: the required incident fields, the AR2 fields for
	 * HIGH / CRITICAL ({@link IncidentRules#missingSeverityFields}, the rule of the incident form),
	 * no date in the future or outside the site's period. Crews and daily log were checked when the values were stored.
	 */
	private void requireReadyForSupervisor(IncidentDraft draft) {
		requireIncidentFields(draft.getTitle(), draft.getOccurredAt(), draft.getSeverity(), draft.getCategory(),
				draft.getDescription(), draft.getImmediateAction());
		List<String> missing = IncidentRules.missingSeverityFields(draft.getSeverity(), draft.getRootCause(),
				draft.getWitnesses(), draft.getMedicalTreatment(), draft.getAuthorityNotified());
		if (!missing.isEmpty()) {
			throw new MissingSeverityFieldsException("incident draft " + draft.getId(), missing);
		}
		if (draft.getOccurredAt().isAfter(Instant.now(clock))) {
			throw new InvalidFieldException("occurredAt", IncidentService.OCCURRED_FUTURE);
		}
		// the site period rule of the incident form, checked here so the manager fixes the date
		// before sending instead of the supervisor getting the error when she signs
		LocalDate day = LocalDate.ofInstant(draft.getOccurredAt(), clock.getZone());
		if (draft.getSite().startsAfter(day)) {
			throw new InvalidFieldException("occurredAt", IncidentService.OCCURRED_BEFORE_SITE_START);
		}
		if (draft.getSite().endsBefore(day)) {
			throw new InvalidFieldException("occurredAt", IncidentService.OCCURRED_AFTER_SITE_END);
		}
	}

	/** The fields an incident cannot exist without (the forms and the REST body check them first). */
	private static void requireIncidentFields(String title, Instant occurredAt, Severity severity,
			IncidentCategory category, String description, String immediateAction) {
		if (title == null) {
			throw new InvalidFieldException("title", TITLE_REQUIRED);
		}
		if (occurredAt == null) {
			throw new InvalidFieldException("occurredAt", OCCURRED_AT_REQUIRED);
		}
		if (severity == null) {
			throw new InvalidFieldException("severity", SEVERITY_REQUIRED);
		}
		if (category == null) {
			throw new InvalidFieldException("category", CATEGORY_REQUIRED);
		}
		if (description == null) {
			throw new InvalidFieldException("description", DESCRIPTION_REQUIRED);
		}
		if (immediateAction == null) {
			throw new InvalidFieldException("immediateAction", IMMEDIATE_ACTION_REQUIRED);
		}
	}

	/** Microseconds: what PostgreSQL stores. */
	private Instant now() {
		return Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
	}

}
