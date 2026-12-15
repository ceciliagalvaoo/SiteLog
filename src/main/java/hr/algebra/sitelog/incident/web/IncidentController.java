package hr.algebra.sitelog.incident.web;

import java.time.Clock;
import java.util.List;
import java.util.Set;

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

import hr.algebra.sitelog.common.exception.DeletionNotAllowedException;
import hr.algebra.sitelog.common.exception.InvalidFieldException;
import hr.algebra.sitelog.common.exception.MissingSeverityFieldsException;
import hr.algebra.sitelog.common.web.Flash;
import hr.algebra.sitelog.common.web.Pages;
import hr.algebra.sitelog.crew.service.CrewService;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.IncidentStatus;
import hr.algebra.sitelog.incident.domain.Severity;
import hr.algebra.sitelog.incident.service.DailyLogOption;
import hr.algebra.sitelog.incident.service.IncidentDetails;
import hr.algebra.sitelog.incident.service.IncidentFilter;
import hr.algebra.sitelog.incident.service.IncidentService;
import hr.algebra.sitelog.site.service.SiteListItem;
import hr.algebra.sitelog.site.service.SiteService;

// Incident screens: lists (all sites and per site), report form, detail, edit and the AR2 workflow buttons.
/**
 * Incident screens (AR2): list (all sites and per site, with status / severity filters), report
 * form, detail with the workflow buttons the caller's role allows and the timeline, edit form,
 * and the workflow POSTs (start review, sign-off, close, delete). Every POST ends in a redirect
 * with a flash (PRG); the rules themselves are in {@link IncidentService}.
 *
 * <p>Validation: the default constraints of {@link IncidentForm} always; the {@link HighSeverity}
 * group (root cause, witnesses, medical treatment, authority notified) only for HIGH / CRITICAL.
 */
@Controller
public class IncidentController {

	static final String LIST_VIEW = "incident/list";

	static final String FORM_VIEW = "incident/form";

	static final String DETAIL_VIEW = "incident/detail";

	// Model name of the form; must match th:object="${incidentForm}" in incident/form.html.
	static final String FORM = "incidentForm";

	// Sort whitelist of the incident lists; default newest first.
	static final Set<String> SORTABLE = Set.of("occurredAt", "severity", "status", "title");

	static final Sort DEFAULT_SORT = Sort.by(Sort.Direction.DESC, "occurredAt");

	private final IncidentService incidentService;

	private final SiteService siteService;

	private final CrewService crewService;

	// SmartValidator: Spring's validator, injected so this class can validate with a chosen group (HighSeverity).
	private final SmartValidator validator;

	private final Clock clock;

	public IncidentController(IncidentService incidentService, SiteService siteService, CrewService crewService,
			SmartValidator validator, Clock clock) {
		this.incidentService = incidentService;
		this.siteService = siteService;
		this.crewService = crewService;
		this.validator = validator;
		this.clock = clock;
	}

	// ------------------------------------------------------------------ lists

	// GET /incidents?status=&severity=: enum parameters are converted from text by Spring (unknown value -> 400).
	@GetMapping("/incidents")
	public String list(@RequestParam(required = false) IncidentStatus status,
			@RequestParam(required = false) Severity severity, @PageableDefault(size = 20) Pageable pageable,
			Model model) {
		return list(null, status, severity, pageable, model);
	}

	// GET /sites/{siteId}/incidents: same list filtered to one site, inside the site tabs.
	@GetMapping("/sites/{siteId}/incidents")
	public String listForSite(@PathVariable Long siteId, @RequestParam(required = false) IncidentStatus status,
			@RequestParam(required = false) Severity severity, @PageableDefault(size = 20) Pageable pageable,
			Model model) {
		SiteListItem site = siteService.getSummary(siteId);
		model.addAttribute("site", site);
		model.addAttribute("tabCounts", siteService.tabCounts(siteId));
		model.addAttribute("contextTitle", site.name());
		return list(siteId, status, severity, pageable, model);
	}

	private String list(Long siteId, IncidentStatus status, Severity severity, Pageable pageable, Model model) {
		// The filter record goes to the service; the service builds the query.
		model.addAttribute("page", incidentService.list(new IncidentFilter(siteId, status, severity),
				Pages.restrict(pageable, SORTABLE, DEFAULT_SORT)));
		model.addAttribute("status", status);
		model.addAttribute("severity", severity);
		model.addAttribute("statuses", IncidentStatus.values());
		model.addAttribute("severities", Severity.values());
		// The filter form posts back to the URL it came from.
		model.addAttribute("listUrl", siteId == null ? "/incidents" : "/sites/" + siteId + "/incidents");
		return LIST_VIEW;
	}

	// ------------------------------------------------------------------ report (create)

	// GET .../incidents/new: the daily-log options come first, so a refused user gets 403 before the form.
	@GetMapping("/sites/{siteId}/incidents/new")
	public String newForm(@PathVariable Long siteId, Model model) {
		List<DailyLogOption> logs = incidentService.dailyLogOptionsForReport(siteId);
		// blank(clock): occurredAt pre-filled with 'now' from the injected Clock.
		model.addAttribute(FORM, IncidentForm.blank(clock));
		return form(model, siteService.getSummary(siteId), logs, null);
	}

	// No @Validated here: validate() picks the validation groups from the chosen severity.
	@PostMapping("/sites/{siteId}/incidents")
	public String create(@PathVariable Long siteId, @ModelAttribute(FORM) IncidentForm form, BindingResult result,
			Model model, RedirectAttributes redirect) {
		// protected read first: a refused caller gets 403 before any validation detail
		List<DailyLogOption> logs = incidentService.dailyLogOptionsForReport(siteId);
		// Manual validation instead of @Validated: the groups depend on the severity the user picked.
		validate(form, result);
		if (!result.hasErrors()) {
			try {
				// The service repeats AR2 (MissingSeverityFieldsException) and adds the rules that need the database.
				Long id = incidentService.report(siteId, form.toCommand(clock.getZone()));
				// HIGH/CRITICAL get a different message: the supervisors were notified.
				Flash.success(redirect, form.requiresExtendedFields() ? "incident.flash.reported.high"
						: "incident.flash.reported", form.getTitle());
				return "redirect:/incidents/" + id;
			}
			catch (InvalidFieldException e) {
				result.rejectValue(e.getField(), e.getMessageKey());
			}
			// AR2 failed in the service: show each missing field like a form error.
			catch (MissingSeverityFieldsException e) {
				rejectMissing(result, e);
			}
		}
		return form(model, siteService.getSummary(siteId), logs, null);
	}

	// ------------------------------------------------------------------ detail and edit

	@GetMapping("/incidents/{id}")
	public String detail(@PathVariable Long id, Model model) {
		return detail(model, incidentService, id);
	}

	/**
	 * The incident detail page. Also used by {@code CorrectiveActionController} to show the page
	 * again with the "Mark as done" modal open when its completion note is invalid (no redirect,
	 * so the field error and the typed text stay; {@code doneActionId} says which modal).
	 */
	static String detail(Model model, IncidentService incidentService, Long id) {
		IncidentDetails incident = incidentService.getDetail(id);
		model.addAttribute("incident", incident);
		model.addAttribute("contextTitle", incident.siteName());
		return DETAIL_VIEW;
	}

	// GET /incidents/{id}/edit: only while the incident is still REPORTED (the service refuses otherwise).
	@GetMapping("/incidents/{id}/edit")
	public String editForm(@PathVariable Long id, Model model) {
		IncidentDetails incident = incidentService.getForEdit(id);
		model.addAttribute(FORM, IncidentForm.from(incident));
		return editForm(model, incident);
	}

	// POST /incidents/{id}: same flow as create(), plus the version for the optimistic-lock check.
	@PostMapping("/incidents/{id}")
	public String update(@PathVariable Long id, @ModelAttribute(FORM) IncidentForm form, BindingResult result,
			Model model, RedirectAttributes redirect) {
		IncidentDetails incident = incidentService.getForEdit(id);
		validate(form, result);
		if (!result.hasErrors()) {
			try {
				incidentService.update(id, form.getVersion(), form.toCommand(clock.getZone()));
				Flash.success(redirect, "incident.flash.updated", form.getTitle());
				return "redirect:/incidents/" + id;
			}
			catch (InvalidFieldException e) {
				result.rejectValue(e.getField(), e.getMessageKey());
			}
			catch (MissingSeverityFieldsException e) {
				rejectMissing(result, e);
			}
		}
		return editForm(model, incident);
	}

	// ------------------------------------------------------------------ workflow (version = the one on the page)

	// Workflow (AR2): REPORTED -> UNDER_REVIEW -> SIGNED_OFF -> CLOSED. Each button posts the version shown
	// on the page; who may press it is the service's @PreAuthorize; a wrong step is InvalidTransitionException.
	@PostMapping("/incidents/{id}/start-review")
	public String startReview(@PathVariable Long id, @RequestParam Long version, RedirectAttributes redirect) {
		incidentService.startReview(id, version);
		Flash.success(redirect, "incident.flash.reviewStarted");
		return "redirect:/incidents/" + id;
	}

	@PostMapping("/incidents/{id}/sign-off")
	public String signOff(@PathVariable Long id, @RequestParam Long version, RedirectAttributes redirect) {
		incidentService.signOff(id, version);
		Flash.success(redirect, "incident.flash.signedOff");
		return "redirect:/incidents/" + id;
	}

	@PostMapping("/incidents/{id}/close")
	public String close(@PathVariable Long id, @RequestParam Long version, RedirectAttributes redirect) {
		incidentService.close(id, version);
		Flash.success(redirect, "incident.flash.closed");
		return "redirect:/incidents/" + id;
	}

	// Delete: only a REPORTED incident without corrective actions; otherwise a red message.
	@PostMapping("/incidents/{id}/delete")
	public String delete(@PathVariable Long id, @RequestParam Long version, RedirectAttributes redirect) {
		try {
			Long siteId = incidentService.delete(id, version);
			Flash.success(redirect, "incident.flash.deleted");
			return "redirect:/sites/" + siteId + "/incidents";
		}
		catch (DeletionNotAllowedException e) {
			Flash.error(redirect, e.getMessageKey());
			return "redirect:/incidents/" + id;
		}
	}

	// ------------------------------------------------------------------ helpers

	/** Default constraints always, the {@link HighSeverity} group only for HIGH / CRITICAL. */
	// AR2 on the form: default constraints, plus the HighSeverity group for HIGH/CRITICAL.
	private void validate(IncidentForm form, BindingResult result) {
		// Default group: the annotations without groups (title, severity, occurredAt...).
		validator.validate(form, result);
		// HIGH/CRITICAL: also the HighSeverity group (immediate actions, injured count, crews...).
		if (form.requiresExtendedFields()) {
			validator.validate(form, result, HighSeverity.class);
		}
	}

	/** The service's AR2 check, shown on the same fields as the form validation would. */
	private static void rejectMissing(BindingResult result, MissingSeverityFieldsException e) {
		// Message key built from the field name: validation.incident.<field>.required.
		e.getFields().forEach(field -> result.rejectValue(field, "validation.incident." + field + ".required"));
	}

	private String editForm(Model model, IncidentDetails incident) {
		model.addAttribute("incident", incident);
		return form(model, siteService.getSummary(incident.siteId()), incidentService.dailyLogOptions(incident.siteId()),
				incident.id());
	}

	// Shared by new/edit and the error paths: everything the form template needs.
	private String form(Model model, SiteListItem site, List<DailyLogOption> logs, Long incidentId) {
		IncidentForm form = (IncidentForm) model.getAttribute(FORM);
		model.addAttribute("site", site);
		model.addAttribute("incidentId", incidentId);
		model.addAttribute("formAction", incidentId == null ? "/sites/" + site.id() + "/incidents" : "/incidents/" + incidentId);
		model.addAttribute("dailyLogs", logs);
		// Crew options (inactive crews already chosen stay available).
		model.addAttribute("crews", crewService.optionsIncluding(form == null ? List.of() : form.getAffectedCrewIds()));
		model.addAttribute("severities", Severity.values());
		model.addAttribute("categories", IncidentCategory.values());
		model.addAttribute("contextTitle", site.name());
		return FORM_VIEW;
	}

}
