package hr.algebra.sitelog.ai.web;

import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.springframework.context.MessageSource;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.validation.SmartValidator;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import hr.algebra.sitelog.ai.domain.IncidentDraftStatus;
import hr.algebra.sitelog.ai.service.AiRequestLimitExceededException;
import hr.algebra.sitelog.ai.service.IncidentDraftReviewService;
import hr.algebra.sitelog.ai.service.IncidentDraftScreen;
import hr.algebra.sitelog.ai.service.IncidentDraftService;
import hr.algebra.sitelog.ai.service.IncidentDraftView;
import hr.algebra.sitelog.common.exception.InvalidFieldException;
import hr.algebra.sitelog.common.exception.MissingSeverityFieldsException;
import hr.algebra.sitelog.common.web.Flash;
import hr.algebra.sitelog.common.web.Pages;
import hr.algebra.sitelog.crew.service.CrewService;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;
import hr.algebra.sitelog.incident.service.IncidentService;
import hr.algebra.sitelog.incident.web.HighSeverity;

/**
 * "Assisted reporting" screens (Figma 22-26): shift note -> AI draft -> site manager's review ->
 * supervisor's review.
 *
 * <ul>
 * <li>{@code GET /assisted-reporting} - the shift note form (site managers: their sites, the
 * daily AI usage); other roles see the page without the form and a link to the drafts.</li>
 * <li>{@code POST /assisted-reporting} - "Analyse note": stores a draft in MANAGER_REVIEW (never an
 * incident) and redirects to it. Cap reached: error flash, back to the form, nothing stored.</li>
 * <li>{@code GET /assisted-reporting/drafts} - the caller's to-do list by default (a manager's
 * unsent drafts, the supervisors' review queue), any status with the filter.</li>
 * <li>{@code GET /assisted-reporting/drafts/{id}} - note, AI proposal and, depending on the status
 * and the caller, the site manager's form or the supervisor's review form.</li>
 * <li>{@code POST .../drafts/{id}} "Save draft" - the site manager (unsent) or a supervisor (sent).</li>
 * <li>{@code POST .../submit} "Send to supervisor", {@code .../discard} "Discard" - the site
 * manager of the draft's site only.</li>
 * <li>{@code POST .../accept} "Sign and create incident", {@code .../reject} "Reject" - safety
 * supervisor only.</li>
 * </ul>
 * Thin controller: every rule is in {@link IncidentDraftService} and
 * {@link IncidentDraftReviewService} - including who sees which form ({@link IncidentDraftScreen});
 * POSTs end in a redirect with a flash (PRG), a refused form is re-rendered with its field errors.
 */
@Controller
public class AssistedReportingController {

	static final String SHIFT_NOTE_VIEW = "ai/shift-note";

	static final String DRAFTS_VIEW = "ai/drafts";

	static final String NOTE_FORM = "shiftNoteForm";

	static final String REVIEW_FORM = "reviewForm";

	static final Set<String> SORTABLE = Set.of("createdAt", "status");

	static final Sort DEFAULT_SORT = Sort.by(Sort.Direction.DESC, "createdAt");

	private final IncidentDraftService draftService;

	private final IncidentDraftReviewService reviewService;

	private final IncidentService incidentService;

	private final CrewService crewService;

	private final MessageSource messages;

	private final SmartValidator validator;

	private final Clock clock;

	public AssistedReportingController(IncidentDraftService draftService, IncidentDraftReviewService reviewService,
			IncidentService incidentService, CrewService crewService, MessageSource messages, SmartValidator validator, Clock clock) {
		this.draftService = draftService;
		this.reviewService = reviewService;
		this.incidentService = incidentService;
		this.crewService = crewService;
		this.messages = messages;
		this.validator = validator;
		this.clock = clock;
	}

	// ------------------------------------------------------------------ shift note (site manager)

	@GetMapping("/assisted-reporting")
	public String shiftNoteForm(@RequestParam(required = false) Long siteId, Model model) {
		ShiftNoteForm form = new ShiftNoteForm();
		form.setSiteId(siteId);
		model.addAttribute(NOTE_FORM, form);
		return shiftNotePage(model);
	}

	@PostMapping("/assisted-reporting")
	public String analyse(@ModelAttribute(NOTE_FORM) ShiftNoteForm form, BindingResult result, Model model,
			Locale locale, RedirectAttributes redirect) {
		validator.validate(form, result);
		if (!result.hasErrors()) {
			try {
				IncidentDraftView draft = draftService.createFromShiftNote(form.getSiteId(), form.getShiftNote(),
						locale);
				Flash.success(redirect, draft.manualInputReason() == null ? "aiDraft.flash.created"
						: "aiDraft.flash.createdManual");
				return "redirect:/assisted-reporting/drafts/" + draft.id();
			}
			catch (InvalidFieldException e) {
				result.rejectValue(e.getField(), e.getMessageKey());
			}
			catch (AiRequestLimitExceededException e) {
				Flash.error(redirect, e.getMessageKey(), e.getLimit());
				return "redirect:/assisted-reporting";
			}
		}
		return shiftNotePage(model);
	}

	// ------------------------------------------------------------------ drafts (every signed-in user)

	@GetMapping("/assisted-reporting/drafts")
	public String drafts(@RequestParam(required = false) Long siteId,
			@RequestParam(required = false) IncidentDraftStatus status, @PageableDefault(size = 20) Pageable pageable,
			Model model) {
		model.addAttribute("page", draftService.list(siteId, status, Pages.restrict(pageable, SORTABLE, DEFAULT_SORT)));
		model.addAttribute("status", status);
		model.addAttribute("siteId", siteId);
		model.addAttribute("statuses", IncidentDraftStatus.values());
		return DRAFTS_VIEW;
	}

	@GetMapping("/assisted-reporting/drafts/{id}")
	public String draft(@PathVariable Long id, Model model, Locale locale) {
		IncidentDraftScreen screen = draftService.getScreen(id);
		if (screen.canEdit() || screen.canReview()) {
			IncidentDraftView draft = screen.draft();
			model.addAttribute(REVIEW_FORM, DraftReviewForm.from(draft, immediateActionLine(draft, locale)));
		}
		return draftPage(model, screen);
	}

	// ------------------------------------------------------------------ both reviews: "Save draft"

	@PostMapping("/assisted-reporting/drafts/{id}")
	public String save(@PathVariable Long id, @ModelAttribute(REVIEW_FORM) DraftReviewForm form, BindingResult result,
			Model model, RedirectAttributes redirect) {
		// protected read first: a refused caller gets 403 before any validation detail
		IncidentDraftView draft = reviewService.getForUpdate(id);
		validator.validate(form, result);
		if (!result.hasErrors()) {
			try {
				reviewService.update(id, form.toEdit(clock.getZone()));
				Flash.success(redirect, "aiDraft.flash.saved");
				return "redirect:/assisted-reporting/drafts/" + id;
			}
			catch (InvalidFieldException e) {
				result.rejectValue(e.getField(), e.getMessageKey());
			}
		}
		return draftPage(model, draftService.screenOf(draft));
	}

	// ------------------------------------------------------------------ site manager

	@PostMapping("/assisted-reporting/drafts/{id}/submit")
	public String submit(@PathVariable Long id, @ModelAttribute(REVIEW_FORM) DraftReviewForm form,
			BindingResult result, Model model, RedirectAttributes redirect) {
		IncidentDraftView draft = reviewService.getForManager(id);
		validateComplete(form, result);
		if (!result.hasErrors()) {
			try {
				reviewService.submit(id, form.toEdit(clock.getZone()));
				Flash.success(redirect, "aiDraft.flash.submitted");
				return "redirect:/assisted-reporting/drafts/" + id;
			}
			catch (InvalidFieldException e) {
				result.rejectValue(e.getField(), e.getMessageKey());
			}
			catch (MissingSeverityFieldsException e) {
				e.getFields().forEach(field -> result.rejectValue(field, "validation.incident." + field + ".required"));
			}
		}
		return draftPage(model, draftService.screenOf(draft));
	}

	@PostMapping("/assisted-reporting/drafts/{id}/discard")
	public String discard(@PathVariable Long id, RedirectAttributes redirect) {
		reviewService.discard(id);
		Flash.success(redirect, "aiDraft.flash.discarded");
		return "redirect:/assisted-reporting/drafts";
	}

	// ------------------------------------------------------------------ safety supervisor

	@PostMapping("/assisted-reporting/drafts/{id}/accept")
	public String accept(@PathVariable Long id, @ModelAttribute(REVIEW_FORM) DraftReviewForm form,
			BindingResult result, Model model, RedirectAttributes redirect) {
		IncidentDraftView draft = reviewService.getForReview(id);
		validateComplete(form, result);
		if (!result.hasErrors()) {
			try {
				Long incidentId = reviewService.accept(id, form.toAcceptance(clock.getZone()));
				Flash.success(redirect, "aiDraft.flash.accepted", form.getTitle());
				return "redirect:/incidents/" + incidentId;
			}
			catch (InvalidFieldException e) {
				result.rejectValue(e.getField(), e.getMessageKey());
			}
			catch (MissingSeverityFieldsException e) {
				e.getFields().forEach(field -> result.rejectValue(field, "validation.incident." + field + ".required"));
			}
		}
		return draftPage(model, draftService.screenOf(draft));
	}

	@PostMapping("/assisted-reporting/drafts/{id}/reject")
	public String reject(@PathVariable Long id, RedirectAttributes redirect) {
		reviewService.reject(id);
		Flash.success(redirect, "aiDraft.flash.rejected");
		return "redirect:/assisted-reporting/drafts";
	}

	// ------------------------------------------------------------------ helpers

	/** "Send" and "Sign": every required field, and the AR2 fields for HIGH / CRITICAL (incident form rule). */
	private void validateComplete(DraftReviewForm form, BindingResult result) {
		validator.validate(form, result);
		validator.validate(form, result, DraftReviewForm.Accept.class);
		if (form.requiresExtendedFields()) {
			validator.validate(form, result, HighSeverity.class);
		}
	}

	private String shiftNotePage(Model model) {
		model.addAttribute("sites", draftService.shiftNoteSites());
		model.addAttribute("usage", draftService.usageToday());
		return SHIFT_NOTE_VIEW;
	}

	/** The draft screen; who sees which form and the manual form link is decided by the service. */
	private String draftPage(Model model, IncidentDraftScreen screen) {
		IncidentDraftView draft = screen.draft();
		model.addAttribute("draft", draft);
		model.addAttribute("contextTitle", draft.siteName());
		model.addAttribute("canEdit", screen.canEdit());
		model.addAttribute("canReview", screen.canReview());
		model.addAttribute("manualFormAllowed", screen.manualFormAllowed());
		DraftReviewForm form = (DraftReviewForm) model.getAttribute(REVIEW_FORM);
		if (form != null) {
			model.addAttribute("crews", crewService.optionsIncluding(form.getAffectedCrewIds()));
			model.addAttribute("dailyLogs", incidentService.dailyLogOptions(draft.siteId()));
			model.addAttribute("severities", Severity.values());
			model.addAttribute("categories", IncidentCategory.values());
		}
		else {
			model.addAttribute("crews", List.of());
		}
		return SHIFT_NOTE_VIEW;
	}

	private String immediateActionLine(IncidentDraftView draft, Locale locale) {
		return draft.immediateAction() == null ? null
				: messages.getMessage("aiDraft.review.description.immediateAction",
						new Object[] { draft.immediateAction() }, locale);
	}

}
