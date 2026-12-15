package hr.algebra.sitelog.dailylog.web;

import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.List;
import java.util.Locale;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import hr.algebra.sitelog.common.exception.DeletionNotAllowedException;
import hr.algebra.sitelog.common.exception.InvalidFieldException;
import hr.algebra.sitelog.common.web.Flash;
import hr.algebra.sitelog.crew.service.CrewService;
import hr.algebra.sitelog.dailylog.domain.Weather;
import hr.algebra.sitelog.dailylog.service.DailyLogDetails;
import hr.algebra.sitelog.dailylog.service.DailyLogService;
import hr.algebra.sitelog.dailylog.service.LogReopenService;
import hr.algebra.sitelog.site.service.SiteListItem;
import hr.algebra.sitelog.site.service.SiteService;

// No class-level @RequestMapping: routes live under /sites/{siteId}/daily-logs (new) and /daily-logs/{id}.
/**
 * Daily log screens: the nested form (log + work entries + crew rows, as in the prototype),
 * the detail (read-only when signed off), sign-off and delete.
 *
 * <p>The form's {@code action} button either saves ({@code save}) or changes the rows
 * ({@code addEntry}, {@code removeEntry-i}, {@code addCrew-i}, {@code removeCrew-i-j}); a row
 * change re-renders the form without saving and without showing validation errors yet.
 */
@Controller
public class DailyLogController {

	static final String FORM_VIEW = "dailylog/form";

	static final String DETAIL_VIEW = "dailylog/detail";

	// Model name of the form; must match th:object="${dailyLogForm}" in dailylog/form.html.
	static final String FORM = "dailyLogForm";

	/** Model name of the "request reopen" modal form (also used by {@link LogReopenController}). */
	static final String REOPEN_FORM = "reopenForm";

	/** Model name of the supervisor's "reject reopen" modal form. */
	static final String REJECT_FORM = "rejectForm";

	private final DailyLogService dailyLogService;

	private final SiteService siteService;

	private final CrewService crewService;

	private final LogReopenService reopenService;

	private final Clock clock;

	// Constructor injection; Clock is injected (not LocalDate.now()) so tests can fix 'today'.
	public DailyLogController(DailyLogService dailyLogService, SiteService siteService, CrewService crewService,
			LogReopenService reopenService, Clock clock) {
		this.dailyLogService = dailyLogService;
		this.siteService = siteService;
		this.crewService = crewService;
		this.reopenService = reopenService;
		this.clock = clock;
	}

	// GET /daily-logs/{id}: read-only detail (the edit buttons disappear once the log is signed off).
	@GetMapping("/daily-logs/{id}")
	public String detail(@PathVariable Long id, Model model) {
		return detail(model, dailyLogService, reopenService, id);
	}

	/**
	 * Model of the detail page: {@code log}, {@code reopen} (pending request + history, AR1) and the
	 * two modal forms. Shared with {@link LogReopenController}, which re-renders this page when a
	 * modal was submitted with errors (the form already in the model, with its errors, is kept).
	 */
	static String detail(Model model, DailyLogService dailyLogService, LogReopenService reopenService, Long id) {
		// Unknown id -> NotFoundException -> 404 page (WebExceptionHandler).
		DailyLogDetails log = dailyLogService.getDetail(id);
		model.addAttribute("log", log);
		model.addAttribute("reopen", reopenService.panel(id));
		// Keep a form that is already in the model (re-render with errors from LogReopenController).
		if (!model.containsAttribute(REOPEN_FORM)) {
			model.addAttribute(REOPEN_FORM, ReopenRequestForm.forVersion(log.version()));
		}
		if (!model.containsAttribute(REJECT_FORM)) {
			model.addAttribute(REJECT_FORM, new ReopenRejectForm());
		}
		model.addAttribute("contextTitle", log.siteName());
		return DETAIL_VIEW;
	}

	// GET /sites/{siteId}/daily-logs/new: today's date and one empty work entry; only the site's own manager (403 otherwise).
	@GetMapping("/sites/{siteId}/daily-logs/new")
	public String newForm(@PathVariable Long siteId, Model model) {
		model.addAttribute(FORM, DailyLogForm.blank(LocalDate.now(clock)));
		return form(model, siteService.getSummaryForNewLog(siteId), null);
	}

	// Same skeleton as SiteController.create, plus the row actions of the nested form.
	@PostMapping("/sites/{siteId}/daily-logs")
	public String create(@PathVariable Long siteId, @Validated @ModelAttribute(FORM) DailyLogForm form,
			BindingResult result, @RequestParam(name = "action", required = false) String action, Model model,
			RedirectAttributes redirect, Locale locale) {
		// Removes the holes left by rows deleted in the browser before anything else looks at the lists.
		form.compact();
		// protected read: a row action re-renders the form, so it needs the same check as the save
		SiteListItem site = siteService.getSummaryForNewLog(siteId);
		// Not 'save': apply the row action and re-render; nothing is stored.
		if (!RowActions.isSave(action)) {
			return rowAction(form, action, model, site, null);
		}
		// From here on: the same validate -> service -> flash -> redirect flow as SiteController.create.
		if (!result.hasErrors()) {
			try {
				// The service checks the rules (date not in the future, inside the site period, one log per day).
				dailyLogService.create(siteId, form.toCommand());
				Flash.successWithDetail(redirect, "dailyLog.flash.saved", "dailyLog.flash.saved.detail",
						longDate(form.getLogDate(), locale));
				// PRG: back to the site page, where the new log appears in the list.
				return "redirect:/sites/" + siteId;
			}
			catch (InvalidFieldException e) {
				result.rejectValue(e.getField(), e.getMessageKey());
			}
		}
		return form(model, site, null);
	}

	// GET /daily-logs/{id}/edit: only the manager of the site, and only while the log is not signed off.
	@GetMapping("/daily-logs/{id}/edit")
	public String editForm(@PathVariable Long id, Model model) {
		DailyLogDetails log = dailyLogService.getForEdit(id);
		model.addAttribute(FORM, DailyLogForm.from(log));
		model.addAttribute("log", log);
		return form(model, siteService.getSummary(log.siteId()), id);
	}

	// POST /daily-logs/{id}: same flow as create(); form.getVersion() is the version the page was loaded with.
	@PostMapping("/daily-logs/{id}")
	public String update(@PathVariable Long id, @Validated @ModelAttribute(FORM) DailyLogForm form,
			BindingResult result, @RequestParam(name = "action", required = false) String action, Model model,
			RedirectAttributes redirect, Locale locale) {
		form.compact();
		DailyLogDetails log = dailyLogService.getForEdit(id);
		model.addAttribute("log", log);
		SiteListItem site = siteService.getSummary(log.siteId());
		if (!RowActions.isSave(action)) {
			return rowAction(form, action, model, site, id);
		}
		if (!result.hasErrors()) {
			try {
				// A different current version -> optimistic-lock conflict -> 409 page.
				dailyLogService.update(id, form.getVersion(), form.toCommand());
				Flash.success(redirect, "dailyLog.flash.updated", longDate(form.getLogDate(), locale));
				return "redirect:/daily-logs/" + id;
			}
			catch (InvalidFieldException e) {
				result.rejectValue(e.getField(), e.getMessageKey());
			}
		}
		return form(model, site, id);
	}

	/** Sign-off (AR1): from now on the log is locked; {@code version} is the one shown on the page. */
	// Sign-off (AR1): sends the version the page showed; the service locks the log.
	@PostMapping("/daily-logs/{id}/sign-off")
	public String signOff(@PathVariable Long id, @RequestParam Long version, RedirectAttributes redirect) {
		dailyLogService.signOff(id, version);
		Flash.success(redirect, "dailyLog.flash.signedOff");
		return "redirect:/daily-logs/" + id;
	}

	// Only a DRAFT log can be deleted; the version guards against deleting a log someone else just changed.
	/** Delete a DRAFT log (confirmed in a modal) with its work entries and crew rows. */
	@PostMapping("/daily-logs/{id}/delete")
	public String delete(@PathVariable Long id, @RequestParam Long version, RedirectAttributes redirect) {
		try {
			Long siteId = dailyLogService.delete(id, version);
			Flash.success(redirect, "dailyLog.flash.deleted");
			return "redirect:/sites/" + siteId + "?tab=logs";
		}
		catch (DeletionNotAllowedException e) {
			Flash.error(redirect, e.getMessageKey());
			return "redirect:/daily-logs/" + id;
		}
	}

	// Drops the validation errors: the user has not pressed save yet.
	private String rowAction(DailyLogForm form, String action, Model model, SiteListItem site, Long logId) {
		form.applyRowAction(action);
		// nothing was saved: drop the errors of this half-filled form (indexes may have shifted, too)
		model.asMap().remove(BindingResult.MODEL_KEY_PREFIX + FORM);
		model.addAttribute(FORM, form);
		return form(model, site, logId);
	}

	// Shared by new/edit and every re-render: what the form template needs besides the form itself.
	private String form(Model model, SiteListItem site, Long logId) {
		DailyLogForm form = (DailyLogForm) model.getAttribute(FORM);
		model.addAttribute("site", site);
		model.addAttribute("logId", logId);
		// Where the form posts: /sites/{siteId}/daily-logs for a new log, /daily-logs/{id} for an edit.
		model.addAttribute("formAction", logId == null ? "/sites/" + site.id() + "/daily-logs" : "/daily-logs/" + logId);
		// Crew options of the selects (inactive crews already chosen on this log stay selectable).
		model.addAttribute("crews", crewService.optionsIncluding(form == null ? List.of() : form.selectedCrewIds()));
		model.addAttribute("weathers", Weather.values());
		model.addAttribute("contextTitle", site.name());
		return FORM_VIEW;
	}

	/** "Saturday, 7 November 2026" in the UI language, for the flash text. */
	static String longDate(LocalDate date, Locale locale) {
		return date == null ? "" : DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale).format(date);
	}

}
