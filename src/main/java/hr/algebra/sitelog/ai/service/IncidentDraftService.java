package hr.algebra.sitelog.ai.service;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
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
import hr.algebra.sitelog.notification.domain.NotificationType;
import hr.algebra.sitelog.notification.service.NotificationPublisher;
import hr.algebra.sitelog.site.domain.Site;
import hr.algebra.sitelog.site.repository.SiteRepository;
import hr.algebra.sitelog.user.domain.AppUser;
import hr.algebra.sitelog.user.domain.RoleName;
import hr.algebra.sitelog.user.repository.AppUserRepository;
import hr.algebra.sitelog.user.service.CurrentUser;
import hr.algebra.sitelog.user.service.CurrentUserProvider;

/**
 * AI incident drafts: a site manager's free-text shift note becomes a structured
 * {@link IncidentDraft} (severity, category, affected crews, immediate action).
 *
 * <p><b>Only drafts.</b> This service never creates an incident. The draft waits for a
 * SAFETY_SUPERVISOR, who reviews, edits and signs it; only that step
 * ({@link IncidentDraftReviewService#accept}) creates the incident, through the AR2 rules of
 * {@code IncidentService}.
 *
 * <p><b>Creating a draft</b> ({@link #createFromShiftNote}):
 * <ol>
 * <li>the note is checked (not blank, at most {@code sitelog.ai.max-shift-note-length});</li>
 * <li>one request of the user's daily quota is taken ({@link AiRequestCap}; over the limit:
 * {@link AiRequestLimitExceededException}, REST 429, nothing stored);</li>
 * <li>the {@link IncidentDraftExtractor} is called - Claude or the stub, depending on the
 * profile - with the active crews;</li>
 * <li>the answer is validated ({@link IncidentDraftProposalValidator});</li>
 * <li>the draft is stored: PENDING_REVIEW when complete, otherwise NEEDS_MANUAL_INPUT with the
 * reason and whatever could be kept; every active safety supervisor gets an AI_DRAFT_CREATED
 * notification in the same transaction.</li>
 * </ol>
 * A provider failure (down, 429, timeout, unreadable answer) or any unexpected exception of the
 * extractor also ends in step 5 as NEEDS_MANUAL_INPUT: the user never sees an error page, gets
 * the draft with the note and the message to fill it in manually.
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

	/** The supervisor's review queue: drafts that still need a decision. */
	public static final Set<IncidentDraftStatus> OPEN_STATUSES = EnumSet.of(IncidentDraftStatus.PENDING_REVIEW,
			IncidentDraftStatus.NEEDS_MANUAL_INPUT);

	private static final Logger LOG = LoggerFactory.getLogger(IncidentDraftService.class);

	private final IncidentDraftRepository drafts;

	private final SiteRepository sites;

	private final CrewRepository crews;

	private final AppUserRepository users;

	private final CurrentUserProvider currentUser;

	private final IncidentDraftExtractor extractor;

	private final IncidentDraftProposalValidator validator;

	private final AiRequestCap requestCap;

	private final AiProperties properties;

	private final TransactionOperations transactions;

	private final NotificationPublisher notifications;

	private final Clock clock;

	public IncidentDraftService(IncidentDraftRepository drafts, SiteRepository sites, CrewRepository crews,
			AppUserRepository users, CurrentUserProvider currentUser, IncidentDraftExtractor extractor,
			IncidentDraftProposalValidator validator, AiRequestCap requestCap, AiProperties properties,
			TransactionOperations transactions, NotificationPublisher notifications, Clock clock) {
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
		this.notifications = notifications;
		this.clock = clock;
	}

	// ------------------------------------------------------------------ write (site manager)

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
		String note = requireValidNote(shiftNote);
		if (!sites.existsById(siteId)) {
			throw new NotFoundException(Site.class, siteId);
		}
		List<CrewSummary> crewsOnSite = crews.findByActiveTrueOrderByNameAsc().stream().map(CrewSummary::of).toList();
		Long userId = currentUser.currentUserId();

		requestCap.reserve(userId);
		ValidatedProposal result = extract(note, crewsOnSite, locale == null ? Locale.ENGLISH : locale);

		return transactions.execute(status -> {
			// microseconds: what PostgreSQL stores, so the returned view equals a later read
			Site site = sites.getReferenceById(siteId);
			AppUser author = users.getReferenceById(userId);
			IncidentDraft draft = new IncidentDraft(site, note, author,
					Instant.now(clock).truncatedTo(ChronoUnit.MICROS));
			result.applyTo(draft);
			IncidentDraft saved = drafts.save(draft);
			notifications.notifyRole(RoleName.SAFETY_SUPERVISOR, NotificationType.AI_DRAFT_CREATED,
					reviewLink(saved.getId()), site.getCode(), author.getFullName());
			return toView(saved);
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

	/** Screen of one draft: note, proposal and, for a supervisor, the review form. */
	public static String reviewLink(Long draftId) {
		return "/assisted-reporting/drafts/" + draftId;
	}

	// ------------------------------------------------------------------ reads (every signed-in user)

	/** One draft with its site, author, reviewer and incident. */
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
	 * The rules of the draft screen for the signed-in user:
	 * <ul>
	 * <li>review panel - the draft is open and the user is a SAFETY_SUPERVISOR (the same rule as
	 * {@code @PreAuthorize} on {@link IncidentDraftReviewService});</li>
	 * <li>manual form link - the provider failed and the user is a SITE_MANAGER who manages the
	 * draft's site (the rule of the "report incident" form, {@code @siteAccess.canManageSite}).</li>
	 * </ul>
	 */
	@Transactional(readOnly = true)
	public IncidentDraftScreen screenOf(IncidentDraftView draft) {
		CurrentUser user = currentUser.currentUser();
		boolean canReview = draft.open() && user.hasRole(RoleName.SAFETY_SUPERVISOR);
		boolean manualFormAllowed = draft.providerFailed() && user.hasRole(RoleName.SITE_MANAGER)
				&& sites.existsByIdAndManager_Id(draft.siteId(), user.id());
		return new IncidentDraftScreen(draft, canReview, manualFormAllowed);
	}

	/**
	 * Drafts, newest first.
	 * @param siteId only this site; {@code null} for every site
	 * @param status only this status; {@code null} for the open ones (the review queue)
	 */
	@Transactional(readOnly = true)
	public Page<IncidentDraftListItem> list(Long siteId, IncidentDraftStatus status, Pageable pageable) {
		Set<IncidentDraftStatus> statuses = status == null ? OPEN_STATUSES : EnumSet.of(status);
		ZoneId zone = clock.getZone();
		return drafts.search(siteId, statuses, pageable).map(draft -> IncidentDraftListItem.of(draft, zone));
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
			return validator.validate(extractor.extract(note, crewsOnSite, locale), crewsOnSite);
		}
		catch (IncidentDraftExtractionException ex) {
			LOG.warn("AI extraction failed ({}): {}", ex.getReason(), ex.getMessage());
			return ValidatedProposal.failed(ex.getReason());
		}
		catch (RuntimeException ex) {
			LOG.error("Unexpected error in the AI extractor", ex);
			return ValidatedProposal.failed(ManualInputReason.PROVIDER_UNAVAILABLE);
		}
	}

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
		return new IncidentDraftView(draft.getId(), site.getId(), site.getCode(), site.getName(), draft.getShiftNote(),
				draft.getSeverity(), draft.getCategory(), draft.getAffectedCrewNames(), resolved,
				draft.getImmediateAction(), draft.getRationale(), draft.getStatus(), draft.getManualInputReason(),
				draft.getCreatedBy().getFullName(), draft.getCreatedAt().atZone(zone),
				draft.getReviewedBy() == null ? null : draft.getReviewedBy().getFullName(),
				draft.getReviewedAt() == null ? null : draft.getReviewedAt().atZone(zone),
				draft.getIncident() == null ? null : draft.getIncident().getId());
	}

}
