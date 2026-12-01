package hr.algebra.sitelog.ai.service;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import hr.algebra.sitelog.ai.domain.IncidentDraft;
import hr.algebra.sitelog.ai.domain.ManualInputReason;
import hr.algebra.sitelog.ai.repository.IncidentDraftRepository;
import hr.algebra.sitelog.audit.aspect.AuditedAction;
import hr.algebra.sitelog.audit.domain.DomainActionType;
import hr.algebra.sitelog.common.exception.InvalidFieldException;
import hr.algebra.sitelog.common.exception.InvalidTransitionException;
import hr.algebra.sitelog.common.exception.NotFoundException;
import hr.algebra.sitelog.crew.domain.Crew;
import hr.algebra.sitelog.crew.repository.CrewRepository;
import hr.algebra.sitelog.incident.repository.IncidentRepository;
import hr.algebra.sitelog.incident.service.IncidentService;
import hr.algebra.sitelog.user.repository.AppUserRepository;
import hr.algebra.sitelog.user.service.CurrentUserProvider;

/**
 * The SAFETY_SUPERVISOR's review of an AI incident draft - the human step between the model
 * and the domain. Three actions, all only for a safety supervisor ({@code @PreAuthorize}),
 * all recorded by the {@code @AuditedAction} aspect, all only on an open draft (PENDING_REVIEW
 * or NEEDS_MANUAL_INPUT; a decided draft is a 409):
 * <ul>
 * <li>{@link #update} - "Save draft": corrects severity, category, crews and immediate action.
 * Nothing else happens; the draft stays a proposal.</li>
 * <li>{@link #reject} - "Reject": the draft becomes REJECTED; no incident.</li>
 * <li>{@link #accept} - "Sign and create incident": in <b>one</b> transaction, the incident is
 * created from the values the supervisor signed, through
 * {@link IncidentService#createSignedOffFromDraft} (the same AR2 rules as a reported incident,
 * born SIGNED_OFF by this supervisor), and the draft becomes ACCEPTED and points to it. If any
 * rule refuses (missing HIGH / CRITICAL fields: 422; future date, inactive crew, daily log of
 * another site: 422), the transaction rolls back: no incident and the draft unchanged.</li>
 * </ul>
 * Each action locks the draft row first ({@link IncidentDraftRepository#findForReviewById}), so
 * two supervisors deciding the same draft at the same time are serialized: the second one finds
 * it decided (409) and a draft never produces two incidents ({@code uk_incident_draft_incident}
 * is the database safety net).
 */
@Service
@Transactional(readOnly = true)
@PreAuthorize("isAuthenticated()")
public class IncidentDraftReviewService {

	public static final String ALREADY_DECIDED = "aiDraft.flash.alreadyDecided";

	public static final String CREWS_INVALID = "validation.aiDraft.crews.invalid";

	public static final String IMMEDIATE_ACTION_REQUIRED = "validation.aiDraft.immediateAction.required";

	public static final String SEVERITY_REQUIRED = "validation.incident.severity.required";

	public static final String CATEGORY_REQUIRED = "validation.incident.category.required";

	public static final String TITLE_REQUIRED = "validation.incident.title.required";

	public static final String DESCRIPTION_REQUIRED = "validation.incident.description.required";

	public static final String OCCURRED_AT_REQUIRED = "validation.incident.occurredAt.required";

	private final IncidentDraftRepository drafts;

	private final CrewRepository crews;

	private final IncidentRepository incidents;

	private final AppUserRepository users;

	private final IncidentService incidentService;

	private final CurrentUserProvider currentUser;

	private final IncidentDraftService draftService;

	private final Clock clock;

	public IncidentDraftReviewService(IncidentDraftRepository drafts, CrewRepository crews,
			IncidentRepository incidents, AppUserRepository users, IncidentService incidentService,
			CurrentUserProvider currentUser, IncidentDraftService draftService, Clock clock) {
		this.drafts = drafts;
		this.draftService = draftService;
		this.crews = crews;
		this.incidents = incidents;
		this.users = users;
		this.incidentService = incidentService;
		this.currentUser = currentUser;
		this.clock = clock;
	}

	/**
	 * The draft for the review form; also the access check of the review POSTs, so a refused
	 * caller gets 403 before any validation detail.
	 * @throws InvalidTransitionException the draft is already decided (409)
	 */
	@PreAuthorize("hasRole('SAFETY_SUPERVISOR')")
	public IncidentDraftView getForReview(Long id) {
		IncidentDraftView draft = draftService.get(id);
		if (!draft.open()) {
			throw new InvalidTransitionException(ALREADY_DECIDED, "incident draft " + id + " is " + draft.status());
		}
		return draft;
	}

	/**
	 * Saves the supervisor's correction of the proposal. Complete (severity, category, immediate
	 * action) -> PENDING_REVIEW; otherwise NEEDS_MANUAL_INPUT, keeping the original reason
	 * (INCOMPLETE_OUTPUT when the draft had none).
	 * @throws InvalidFieldException {@code affectedCrewIds}: unknown or newly chosen inactive crew (422)
	 * @throws InvalidTransitionException the draft is already decided (409)
	 */
	@PreAuthorize("hasRole('SAFETY_SUPERVISOR')")
	@AuditedAction(DomainActionType.INCIDENT_DRAFT_UPDATED)
	@Transactional
	public void update(Long id, IncidentDraftEdit edit) {
		IncidentDraft draft = loadOpen(id);
		apply(draft, edit);
	}

	/**
	 * Discards the draft: REJECTED, with the reviewer and the time. No incident.
	 * @throws InvalidTransitionException the draft is already decided (409)
	 */
	@PreAuthorize("hasRole('SAFETY_SUPERVISOR')")
	@AuditedAction(DomainActionType.INCIDENT_DRAFT_REJECTED)
	@Transactional
	public void reject(Long id) {
		IncidentDraft draft = loadOpen(id);
		draft.markRejected(users.getReferenceById(currentUser.currentUserId()), now());
	}

	/**
	 * "Sign and create incident": creates the incident from the signed values and marks the
	 * draft ACCEPTED with the incident's id, in one transaction.
	 * @return the id of the new incident (SIGNED_OFF by the caller)
	 * @throws InvalidFieldException a required field is missing or a rule on one field refused it (422)
	 * @throws hr.algebra.sitelog.common.exception.MissingSeverityFieldsException HIGH / CRITICAL
	 * without root cause, witnesses, medical treatment or authority notified (422)
	 * @throws InvalidTransitionException the draft is already decided (409)
	 */
	@PreAuthorize("hasRole('SAFETY_SUPERVISOR')")
	@AuditedAction(DomainActionType.INCIDENT_DRAFT_ACCEPTED)
	@Transactional
	public Long accept(Long id, IncidentDraftAcceptance acceptance) {
		IncidentDraft draft = loadOpen(id);
		requireIncidentFields(acceptance);
		// the draft records what was signed (crew names are checked here, ids again by IncidentService)
		apply(draft, acceptance.edit());
		Long incidentId = incidentService.createSignedOffFromDraft(draft.getSite().getId(),
				draft.getCreatedBy().getId(), acceptance.toIncidentCommand());
		draft.markAccepted(incidents.getReferenceById(incidentId), users.getReferenceById(currentUser.currentUserId()),
				now());
		return incidentId;
	}

	// ------------------------------------------------------------------ helpers

	private IncidentDraft loadOpen(Long id) {
		IncidentDraft draft = drafts.findForReviewById(id)
			.orElseThrow(() -> new NotFoundException(IncidentDraft.class, id));
		if (!draft.getStatus().isOpen()) {
			throw new InvalidTransitionException(ALREADY_DECIDED, "incident draft " + id + " is " + draft.getStatus());
		}
		return draft;
	}

	private void apply(IncidentDraft draft, IncidentDraftEdit edit) {
		List<String> crewNames = crewNames(draft, edit.affectedCrewIds());
		if (edit.complete()) {
			draft.propose(edit.severity(), edit.category(), crewNames, edit.immediateAction(), draft.getRationale());
		}
		else {
			ManualInputReason reason = draft.getManualInputReason() == null ? ManualInputReason.INCOMPLETE_OUTPUT
					: draft.getManualInputReason();
			draft.needsManualInput(reason, edit.severity(), edit.category(), crewNames, edit.immediateAction(),
					draft.getRationale());
		}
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

	/** The fields an incident cannot exist without (the form and the REST body check them first). */
	private static void requireIncidentFields(IncidentDraftAcceptance acceptance) {
		if (acceptance.title() == null) {
			throw new InvalidFieldException("title", TITLE_REQUIRED);
		}
		if (acceptance.occurredAt() == null) {
			throw new InvalidFieldException("occurredAt", OCCURRED_AT_REQUIRED);
		}
		if (acceptance.severity() == null) {
			throw new InvalidFieldException("severity", SEVERITY_REQUIRED);
		}
		if (acceptance.category() == null) {
			throw new InvalidFieldException("category", CATEGORY_REQUIRED);
		}
		if (acceptance.description() == null) {
			throw new InvalidFieldException("description", DESCRIPTION_REQUIRED);
		}
		if (acceptance.immediateAction() == null) {
			throw new InvalidFieldException("immediateAction", IMMEDIATE_ACTION_REQUIRED);
		}
	}

	/** Microseconds: what PostgreSQL stores. */
	private Instant now() {
		return Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
	}

}
