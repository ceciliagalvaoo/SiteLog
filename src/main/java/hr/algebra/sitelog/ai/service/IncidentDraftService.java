package hr.algebra.sitelog.ai.service;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;

import hr.algebra.sitelog.ai.config.AiProperties;
import hr.algebra.sitelog.ai.domain.IncidentDraft;
import hr.algebra.sitelog.ai.domain.IncidentDraftStatus;
import hr.algebra.sitelog.ai.domain.ManualInputReason;
import hr.algebra.sitelog.ai.repository.IncidentDraftRepository;
import hr.algebra.sitelog.common.exception.InvalidFieldException;
import hr.algebra.sitelog.common.exception.NotFoundException;
import hr.algebra.sitelog.crew.domain.Crew;
import hr.algebra.sitelog.crew.repository.CrewRepository;
import hr.algebra.sitelog.crew.service.CrewOption;
import hr.algebra.sitelog.site.domain.Site;
import hr.algebra.sitelog.site.repository.SiteRepository;
import hr.algebra.sitelog.user.domain.AppUser;
import hr.algebra.sitelog.user.domain.RoleName;
import hr.algebra.sitelog.user.repository.AppUserRepository;
import hr.algebra.sitelog.user.service.CurrentUser;
import hr.algebra.sitelog.user.service.CurrentUserProvider;

// AI feature: shift note -> AI proposal -> IncidentDraft (never an Incident). A supervisor reviews and signs;
// only then IncidentService.createSignedOffFromDraft creates the real incident.
/**
 * AI incident drafts: a site manager's free-text shift note becomes a structured
 * {@link IncidentDraft} (severity, category, affected crews, immediate action), plus the reads of
 * the drafts.
 *
 * <p><b>Only drafts.</b> This service never creates an incident. A new draft is MANAGER_REVIEW:
 * the site manager corrects and completes it and sends it to the safety supervisors, who review
 * and sign it; only that signature ({@link IncidentDraftReviewService#accept}) creates the
 * incident, through the AR2 rules of {@code IncidentService}.
 *
 * <p><b>Creating a draft</b> ({@link #createFromShiftNote}):
 * <ol>
 * <li>the note is checked (not blank, at most {@code sitelog.ai.max-shift-note-length});</li>
 * <li>one request of the user's daily quota is taken ({@link AiRequestCap}; over the limit:
 * {@link AiRequestLimitExceededException}, REST 429, nothing stored);</li>
 * <li>the {@link IncidentDraftExtractor} is called - Claude or the stub, depending on the
 * profile - with the active crews;</li>
 * <li>the answer is validated ({@link IncidentDraftProposalValidator});</li>
 * <li>the draft is stored as MANAGER_REVIEW with the AI's proposal (kept unchanged in the
 * {@code ai_*} columns) and, when the proposal is incomplete, the reason. Nobody is notified yet:
 * the supervisors hear about it when the manager sends it
 * ({@link IncidentDraftReviewService#submit}).</li>
 * </ol>
 * A provider failure (down, 429, timeout, unreadable answer) or any unexpected exception of the
 * extractor also ends in step 5, with the reason: the user never sees an error page, gets the
 * draft with the note and the message to fill it in manually.
 *
 * <p><b>Transactions.</b> {@code createFromShiftNote} is deliberately <b>not</b> transactional:
 * the call to the model can take seconds, and a database connection must not be held meanwhile
 * (the pool has 5 connections). The quota (step 2) and the save (step 5) each run in their own
 * short transaction ({@link TransactionOperations}).
 */
@Service
@PreAuthorize("isAuthenticated()")
public class IncidentDraftService {

	public static final String SHIFT_NOTE_REQUIRED = "validation.aiDraft.shiftNote.required";

	public static final String SHIFT_NOTE_TOO_LONG = "validation.aiDraft.shiftNote.tooLong";

	// Which draft statuses each role sees in its queue.
	/** The supervisor's review queue: drafts sent to her that still need a decision. */
	public static final Set<IncidentDraftStatus> SUPERVISOR_QUEUE = EnumSet.of(IncidentDraftStatus.PENDING_REVIEW,
			IncidentDraftStatus.NEEDS_MANUAL_INPUT);

	/** The site manager's queue: his drafts not sent yet. */
	public static final Set<IncidentDraftStatus> MANAGER_QUEUE = EnumSet.of(IncidentDraftStatus.MANAGER_REVIEW);

	private static final Logger LOG = LoggerFactory.getLogger(IncidentDraftService.class);

	private final IncidentDraftRepository drafts;

	private final SiteRepository sites;

	private final CrewRepository crews;

	private final AppUserRepository users;

	private final CurrentUserProvider currentUser;

	// The port (interface): Anthropic adapter with profile 'ai', stub adapter otherwise. This class never knows which.
	private final IncidentDraftExtractor extractor;

	// Checks the AI output before anything is stored (severity, category, known crews...).
	private final IncidentDraftProposalValidator validator;

	// Daily limit of AI calls per user (cost control).
	private final AiRequestCap requestCap;

	private final AiProperties properties;

	// Programmatic transaction: only the save is transactional, not the slow AI call.
	private final TransactionOperations transactions;

	private final Clock clock;

	public IncidentDraftService(IncidentDraftRepository drafts, SiteRepository sites, CrewRepository crews,
			AppUserRepository users, CurrentUserProvider currentUser, IncidentDraftExtractor extractor,
			IncidentDraftProposalValidator validator, AiRequestCap requestCap, AiProperties properties,
			TransactionOperations transactions, Clock clock) {
		this.drafts = drafts;
		this.sites = sites;
		this.crews = crews;
		this.users = users;
		this.currentUser = currentUser;
		this.extractor = extractor;
		this.validator = validator;
		this.requestCap = requestCap;
		this.properties = properties;
		this.transactions = transactions;
		this.clock = clock;
	}

	// ------------------------------------------------------------------ write (site manager)

	// Only the manager of the site; NOT_SUPPORTED = no transaction open during the AI call (no DB connection held).
	/**
	 * Turns a shift note of the manager's own site into a stored draft and returns it.
	 * @param locale language of the free-text fields the model writes (the UI language)
	 * @throws InvalidFieldException {@code shiftNote}: blank or too long (422)
	 * @throws NotFoundException the site does not exist (404)
	 * @throws AiRequestLimitExceededException no AI request left today (429)
	 */
	@PreAuthorize("hasRole('SITE_MANAGER') and @siteAccess.canManageSite(#siteId)")
	@Transactional(propagation = Propagation.NOT_SUPPORTED)
	public IncidentDraftView createFromShiftNote(Long siteId, String shiftNote, Locale locale) {
		// 1) Validate the note: required, max length from configuration.
		String note = requireValidNote(shiftNote);
		if (!sites.existsById(siteId)) {
			throw new NotFoundException(Site.class, siteId);
		}
		// The active crews are sent to the AI so it can only pick names that exist.
		List<CrewSummary> crewsOnSite = crews.findByActiveTrueOrderByNameAsc().stream().map(CrewSummary::of).toList();
		Long userId = currentUser.currentUserId();

		// 2) Count the call against today's cap (over the limit -> AiRequestLimitExceededException).
		requestCap.reserve(userId);
		// 3) Call the AI through the port and validate the answer; any failure becomes a NEEDS_MANUAL_INPUT draft.
		ValidatedProposal result = extract(note, crewsOnSite, locale == null ? Locale.ENGLISH : locale);

		// 4) Save the draft in a short transaction of its own.
		return transactions.execute(status -> {
			// microseconds: what PostgreSQL stores, so the returned view equals a later read
			Site site = sites.getReferenceById(siteId);
			AppUser author = users.getReferenceById(userId);
			IncidentDraft draft = new IncidentDraft(site, note, author,
					Instant.now(clock).truncatedTo(ChronoUnit.MICROS));
			// Copies the validated proposal (or the failure reason) into the draft.
			result.applyTo(draft);
			return toView(drafts.save(draft));
		});
	}

	/**
	 * Sites the signed-in site manager may write shift notes for (his or her own sites, by
	 * name); empty for every other role, whose screen shows no shift note form.
	 */
	@Transactional(readOnly = true)
	public List<DraftSiteOption> shiftNoteSites() {
		if (!currentUser.currentUser().hasRole(RoleName.SITE_MANAGER)) {
			return List.of();
		}
		return sites.findByManager_IdOrderByNameAsc(currentUser.currentUserId()).stream()
			.map(site -> new DraftSiteOption(site.getId(), site.getCode(), site.getName()))
			.toList();
	}

	/** Screen of one draft: note, proposal and, for the site manager or a supervisor, the form. */
	public static String reviewLink(Long draftId) {
		return "/assisted-reporting/drafts/" + draftId;
	}

	// ------------------------------------------------------------------ reads (every signed-in user)

	/** One draft with its site, author, sender, reviewer and incident (read-only: every signed-in user). */
	@Transactional(readOnly = true)
	public IncidentDraftView get(Long id) {
		return toView(drafts.findDetailById(id).orElseThrow(() -> new NotFoundException(IncidentDraft.class, id)));
	}

	/** One draft for its screen, with what the signed-in user may do there ({@link #screenOf}). */
	@Transactional(readOnly = true)
	public IncidentDraftScreen getScreen(Long id) {
		return screenOf(get(id));
	}

	/**
	 * The rules of the draft screen for the signed-in user (the same rules as the
	 * {@code @PreAuthorize} of {@link IncidentDraftReviewService}, so a button is only shown when
	 * its POST is allowed):
	 * <ul>
	 * <li>manager form - the draft is MANAGER_REVIEW and the user is the SITE_MANAGER of its site;</li>
	 * <li>review form - the draft has been sent and the user is a SAFETY_SUPERVISOR;</li>
	 * <li>manual form link - the provider failed, the draft is not sent yet and the user may write
	 * it (the rule of the "report incident" form, {@code @siteAccess.canManageSite}).</li>
	 * </ul>
	 */
	@Transactional(readOnly = true)
	public IncidentDraftScreen screenOf(IncidentDraftView draft) {
		CurrentUser user = currentUser.currentUser();
		// What the current user may do on the draft page (buttons shown only when allowed).
		boolean ownSiteManager = draft.withManager() && user.hasRole(RoleName.SITE_MANAGER)
				&& sites.existsByIdAndManager_Id(draft.siteId(), user.id());
		boolean canReview = draft.withSupervisor() && user.hasRole(RoleName.SAFETY_SUPERVISOR);
		return new IncidentDraftScreen(draft, ownSiteManager, canReview, ownSiteManager && draft.providerFailed());
	}

	/**
	 * Drafts, newest first.
	 * <ul>
	 * <li>Without a status: the caller's to-do list - for a SITE_MANAGER his unsent drafts
	 * ({@link #MANAGER_QUEUE}, his sites only), for everyone else the drafts sent to the
	 * supervisors ({@link #SUPERVISOR_QUEUE}). An unsent draft is never in the supervisor's queue.</li>
	 * <li>With a status: the drafts in that status on every site (reading is open to every
	 * signed-in user, as for incidents).</li>
	 * </ul>
	 * @param siteId only this site; {@code null} for every site
	 */
	@Transactional(readOnly = true)
	public Page<IncidentDraftListItem> list(Long siteId, IncidentDraftStatus status, Pageable pageable) {
		Long managerId = null;
		Set<IncidentDraftStatus> statuses;
		// The queue depends on the role: managers see drafts sent back to them, supervisors the ones to review.
		if (status != null) {
			statuses = EnumSet.of(status);
		}
		else if (currentUser.currentUser().hasRole(RoleName.SITE_MANAGER)) {
			statuses = MANAGER_QUEUE;
			managerId = currentUser.currentUserId();
		}
		else {
			statuses = SUPERVISOR_QUEUE;
		}
		ZoneId zone = clock.getZone();
		return drafts.search(siteId, managerId, statuses, pageable).map(draft -> IncidentDraftListItem.of(draft, zone));
	}

	/** AI requests the signed-in user made today and the daily limit. */
	public AiUsageToday usageToday() {
		return requestCap.usageToday(currentUser.currentUserId());
	}

	// ------------------------------------------------------------------ helpers

	private String requireValidNote(String shiftNote) {
		if (shiftNote == null || shiftNote.isBlank()) {
			throw new InvalidFieldException("shiftNote", SHIFT_NOTE_REQUIRED);
		}
		String note = shiftNote.strip();
		if (note.length() > properties.maxShiftNoteLength()) {
			throw new InvalidFieldException("shiftNote", SHIFT_NOTE_TOO_LONG);
		}
		return note;
	}

	/** Calls the port; whatever goes wrong becomes a NEEDS_MANUAL_INPUT result, never an exception. */
	private ValidatedProposal extract(String note, List<CrewSummary> crewsOnSite, Locale locale) {
		try {
			// Port call + validation; the exceptions below never reach the user: the draft is kept for manual input.
			return validator.validate(extractor.extract(note, crewsOnSite, locale), crewsOnSite);
		}
		catch (IncidentDraftExtractionException ex) {
			LOG.warn("AI extraction failed ({}): {}", ex.getReason(), ex.getMessage());
			return ValidatedProposal.failed(ex.getReason());
		}
		// Any unexpected error (timeout, network) is handled like an unavailable provider.
		catch (RuntimeException ex) {
			LOG.error("Unexpected error in the AI extractor", ex);
			return ValidatedProposal.failed(ManualInputReason.PROVIDER_UNAVAILABLE);
		}
	}

	// Entity -> DTO for the draft page (AI proposal and the reviewed details side by side).
	IncidentDraftView toView(IncidentDraft draft) {
		ZoneId zone = clock.getZone();
		Map<String, Crew> activeByName = crews.findByActiveTrueOrderByNameAsc().stream()
			.collect(Collectors.toMap(Crew::getName, Function.identity(), (a, b) -> a));
		List<CrewOption> resolved = draft.getAffectedCrewNames().stream()
			.map(activeByName::get)
			.filter(crew -> crew != null)
			.map(crew -> new CrewOption(crew.getId(), crew.getName(), crew.getTrade(), crew.isActive()))
			.toList();
		Site site = draft.getSite();
		IncidentDraftView.AiProposal ai = new IncidentDraftView.AiProposal(draft.getAiSeverity(), draft.getAiCategory(),
				draft.getAiAffectedCrewNames(), draft.getAiImmediateAction());
		IncidentDraftView.Details details = new IncidentDraftView.Details(draft.getTitle(), draft.getDescription(),
				atZone(draft.getOccurredAt(), zone), draft.getDailyLogId(), draft.getRootCause(), draft.getWitnesses(),
				draft.getMedicalTreatment(), draft.getAuthorityNotified());
		return new IncidentDraftView(draft.getId(), site.getId(), site.getCode(), site.getName(), draft.getShiftNote(),
				draft.getSeverity(), draft.getCategory(), draft.getAffectedCrewNames(), resolved,
				draft.getImmediateAction(), draft.getRationale(), draft.getStatus(), draft.getManualInputReason(),
				draft.getCreatedBy().getFullName(), draft.getCreatedAt().atZone(zone),
				draft.getReviewedBy() == null ? null : draft.getReviewedBy().getFullName(),
				atZone(draft.getReviewedAt(), zone), draft.getIncident() == null ? null : draft.getIncident().getId(),
				ai, details, draft.getSubmittedBy() == null ? null : draft.getSubmittedBy().getFullName(),
				atZone(draft.getSubmittedAt(), zone));
	}

	private static ZonedDateTime atZone(Instant instant, ZoneId zone) {
		return instant == null ? null : instant.atZone(zone);
	}

}
