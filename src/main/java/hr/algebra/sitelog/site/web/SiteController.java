package hr.algebra.sitelog.site.web;

import java.util.Set;

import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import hr.algebra.sitelog.common.exception.DeletionNotAllowedException;
import hr.algebra.sitelog.common.exception.InvalidFieldException;
import hr.algebra.sitelog.common.web.Flash;
import hr.algebra.sitelog.common.web.Pages;
import hr.algebra.sitelog.dailylog.service.DailyLogService;
import hr.algebra.sitelog.site.service.SiteDetails;
import hr.algebra.sitelog.site.service.SiteService;
import hr.algebra.sitelog.site.service.SiteStatusFilter;

/**
 * Site screens: list with filter, detail (overview KPIs and the daily logs tab; the Compliance tab
 * redirects to {@code /sites/{id}/compliance}), New site /
 * Site settings form and delete. Thin: form -> service -> redirect with flash (PRG).
 */
// Web layer only: binds forms, calls SiteService, picks the view or redirects (PRG).
// @Controller: Spring creates one instance (a bean) and maps its methods to URLs; methods return a view name.
// @RequestMapping("/sites"): prefix of every route below (/sites, /sites/{id}, /sites/new, ...).
@Controller
@RequestMapping("/sites")
public class SiteController {

	// View names = template paths: "site/list" -> src/main/resources/templates/site/list.html.
	static final String LIST_VIEW = "site/list";

	static final String DETAIL_VIEW = "site/detail";

	static final String FORM_VIEW = "site/form";

	// Allowed values of ?tab= on the detail page; anything else falls back to "overview".
	/** Tabs of the site detail (prototype pp. 29-33). */
	static final Set<String> TABS = Set.of("overview", "logs", "incidents", "compliance");

	// Sort whitelist for ?sort= on the list; add a property here to make it sortable.
	private static final Set<String> SITE_SORT = Set.of("code", "name", "startDate");

	// Sort whitelist of the daily-log table on the detail page.
	private static final Set<String> LOG_SORT = Set.of("logDate", "status");

	// Dependencies: final, set once in the constructor. The controller never touches a repository.
	private final SiteService siteService;

	private final DailyLogService dailyLogService;

	// Constructor injection: Spring passes the services in; the fields stay final.
	public SiteController(SiteService siteService, DailyLogService dailyLogService) {
		this.siteService = siteService;
		this.dailyLogService = dailyLogService;
	}

	// GET /sites: page size comes from @PageableDefault, the sort is restricted by Pages.restrict.
	// ?q= free-text search and ?status= ACTIVE/FINISHED/ALL, both optional (unknown status -> ALL);
	// ?page=&size=&sort= become the Pageable; Model is the data handed to the template.
	@GetMapping
	public String list(@RequestParam(name = "q", required = false) String filter,
			@RequestParam(name = "status", required = false) String status,
			@PageableDefault(size = 20) Pageable pageable, Model model) {
		SiteStatusFilter statusFilter = SiteStatusFilter.fromParam(status);
		// The service returns a Page of DTOs; Pages.restrict caps the size at 100 and drops non-whitelisted sorts.
		model.addAttribute("sites", siteService.list(filter, statusFilter,
				Pages.restrict(pageable, SITE_SORT, Sort.by("name"))));
		// The filter values go back to the template so the form shows what was searched.
		model.addAttribute("q", filter);
		model.addAttribute("status", statusFilter);
		model.addAttribute("statuses", SiteStatusFilter.values());
		// Render templates/site/list.html (HTTP 200).
		return LIST_VIEW;
	}

	// GET /sites/{id}?tab=...: {id} arrives through @PathVariable, the tab through @RequestParam.
	@GetMapping("/{id}")
	public String detail(@PathVariable Long id, @RequestParam(name = "tab", defaultValue = "overview") String tab,
			@PageableDefault(size = 20) Pageable pageable, Model model) {
		if ("compliance".equals(tab)) {
			// the Compliance tab is the site's compliance report (ComplianceReportController)
			return "redirect:/sites/" + id + "/compliance";
		}
		// Throws NotFoundException for an unknown id -> WebExceptionHandler renders the 404 page.
		SiteDetails site = siteService.get(id);
		model.addAttribute("site", site);
		// Counters shown on the tab bar.
		model.addAttribute("tabCounts", siteService.tabCounts(id));
		// Unknown tab names fall back to the overview instead of failing.
		model.addAttribute("tab", TABS.contains(tab) ? tab : "overview");
		// Daily logs of the site, newest first, paged.
		model.addAttribute("logs", dailyLogService.listForSite(id,
				Pages.restrict(pageable, LOG_SORT, Sort.by(Sort.Direction.DESC, "logDate"))));
		// Site name shown in the top bar of the layout.
		model.addAttribute("contextTitle", site.name());
		return DETAIL_VIEW;
	}

	// GET /sites/new: empty form. Only ADMIN gets through (managerOptions() in form() is @PreAuthorize ADMIN).
	@GetMapping("/new")
	public String newForm(Model model) {
		// "siteForm" must match th:object="${siteForm}" in site/form.html.
		model.addAttribute("siteForm", new SiteForm());
		// null siteId = new site: the template posts to /sites instead of /sites/{id}.
		return form(model, null);
	}

	// POST /sites: BindingResult must follow the validated form, or a validation error becomes a 400.
	// @ModelAttribute: Spring creates a SiteForm and fills it from the request parameters (form binding);
	// @Validated runs the SiteForm annotations first and stores the errors in BindingResult;
	// RedirectAttributes carries the flash message across the redirect.
	@PostMapping
	public String create(@Validated @ModelAttribute("siteForm") SiteForm form, BindingResult result, Model model,
			RedirectAttributes redirect) {
		// 1) Annotation errors (blank name, end before start...) skip the service entirely.
		if (!result.hasErrors()) {
			try {
				// 2) toCommand() normalises the input; the service checks the rules (ADMIN only, unique code) and saves.
				Long id = siteService.create(form.toCommand());
				// 3) Success: green message stored as a message KEY, translated when the next page renders.
				Flash.success(redirect, "site.flash.created", form.getName());
				// 4) PRG: redirect (HTTP 302) so a browser refresh does not submit the form again.
				return "redirect:/sites/" + id;
			}
			catch (InvalidFieldException e) {
				// A rule the service checked (e.g. duplicate code) shown on the matching form field.
				result.rejectValue(e.getField(), e.getMessageKey());
			}
		}
		// Errors: re-render the same view (no redirect) so the user keeps what was typed.
		return form(model, null);
	}

	// GET /sites/{id}/edit: same form, pre-filled from the service DTO.
	@GetMapping("/{id}/edit")
	public String editForm(@PathVariable Long id, Model model) {
		model.addAttribute("siteForm", SiteForm.from(siteService.get(id)));
		return form(model, id);
	}

	// POST /sites/{id}: same flow as create(), on an existing site.
	@PostMapping("/{id}")
	public String update(@PathVariable Long id, @Validated @ModelAttribute("siteForm") SiteForm form,
			BindingResult result, Model model, RedirectAttributes redirect) {
		if (!result.hasErrors()) {
			try {
				siteService.update(id, form.toCommand());
				Flash.success(redirect, "site.flash.updated", form.getName());
				return "redirect:/sites/" + id;
			}
			catch (InvalidFieldException e) {
				// Same as in create(): the service's field error is shown next to the field.
				result.rejectValue(e.getField(), e.getMessageKey());
			}
		}
		// Errors: same view again, keeping the site id so the form still posts to /sites/{id}.
		return form(model, id);
	}

	/** Delete (confirmed in a modal). A site with records stays; the user is told to set an end date. */
	// Deletion is POST only (never a link); a site with records is refused by the service.
	@PostMapping("/{id}/delete")
	public String delete(@PathVariable Long id, RedirectAttributes redirect) {
		try {
			// The service refuses (DeletionNotAllowedException) when the site already has logs or incidents.
			siteService.delete(id);
			Flash.success(redirect, "site.flash.deleted");
			// Deleted: back to the list with a green message.
			return "redirect:/sites";
		}
		catch (DeletionNotAllowedException e) {
			// Not deleted: back to the site with a red message (the records stay; the site gets an end date instead).
			Flash.error(redirect, e.getMessageKey());
			return "redirect:/sites/" + id;
		}
	}

	// Shared by newForm, editForm and the error paths of create/update: fills what the form needs and picks the view.
	private String form(Model model, Long siteId) {
		model.addAttribute("siteId", siteId);
		// Options of the site-manager <select>.
		model.addAttribute("managers", siteService.managerOptions());
		return FORM_VIEW;
	}

}
