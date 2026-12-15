package hr.algebra.sitelog.report.web;

import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.util.UriComponentsBuilder;

import hr.algebra.sitelog.common.exception.InvalidFieldException;
import hr.algebra.sitelog.common.web.Pages;
import hr.algebra.sitelog.report.service.ActionFilter;
import hr.algebra.sitelog.report.service.ComplianceReport;
import hr.algebra.sitelog.report.service.ComplianceReportService;
import hr.algebra.sitelog.site.service.SiteListItem;
import hr.algebra.sitelog.site.service.SiteService;

/**
 * Compliance report screens (AR3): every site ({@code /reports/compliance}, Figma 27, the sidebar's
 * "Compliance") and the Compliance tab of a site ({@code /sites/{id}/compliance}, Figma 33; the
 * old {@code /sites/{id}?tab=compliance} redirects here). Read-only GET pages: the filter is a GET
 * form, so there is no POST and no PRG; an invalid period re-renders the page with the error next
 * to the date and no figures.
 */
@Controller
public class ComplianceReportController {

	static final String VIEW = "report/compliance";

	static final String FILTER = "filter";

	private final ComplianceReportService reportService;

	private final SiteService siteService;

	public ComplianceReportController(ComplianceReportService reportService, SiteService siteService) {
		this.reportService = reportService;
		this.siteService = siteService;
	}

	@GetMapping("/reports/compliance")
	public String report(@Validated @ModelAttribute(FILTER) ComplianceFilterForm filter, BindingResult result,
			@RequestParam(name = "actions", required = false) String actions,
			@PageableDefault(size = 20) Pageable pageable, Model model) {
		model.addAttribute("sites", reportService.siteOptions());
		return render(filter, result, ActionFilter.fromParam(actions), pageable, "/reports/compliance", model);
	}

	@GetMapping("/sites/{siteId}/compliance")
	public String siteReport(@PathVariable Long siteId, @Validated @ModelAttribute(FILTER) ComplianceFilterForm filter,
			BindingResult result, @RequestParam(name = "actions", required = false) String actions,
			@PageableDefault(size = 20) Pageable pageable, Model model) {
		SiteListItem site = siteService.getSummary(siteId);
		filter.setSiteId(siteId);
		model.addAttribute("site", site);
		model.addAttribute("tabCounts", siteService.tabCounts(siteId));
		model.addAttribute("contextTitle", site.name());
		return render(filter, result, ActionFilter.fromParam(actions), pageable, "/sites/" + siteId + "/compliance",
				model);
	}

	private String render(ComplianceFilterForm filter, BindingResult result, ActionFilter actionFilter,
			Pageable pageable, String path, Model model) {
		model.addAttribute("actionFilter", actionFilter);
		model.addAttribute("actionFilters", ActionFilter.values());
		if (!result.hasErrors()) {
			try {
				ComplianceReport report = reportService.report(filter.getSiteId(), filter.getFrom(), filter.getTo());
				model.addAttribute("report", report);
				model.addAttribute("actions", reportService.correctiveActions(filter.getSiteId(),
						report.period().from(), report.period().to(), actionFilter,
						Pages.restrict(pageable, ComplianceReportService.ACTION_SORT,
								ComplianceReportService.DEFAULT_ACTION_SORT)));
				model.addAttribute("filterUrl", filterUrl(path, filter.getSiteId(), report, null));
				model.addAttribute("pageUrl", filterUrl(path, filter.getSiteId(), report, actionFilter));
			}
			catch (InvalidFieldException e) {
				result.rejectValue(e.getField(), e.getMessageKey());
			}
		}
		return VIEW;
	}

	/**
	 * URL of this page with the applied period (and site on the global page): the base of the
	 * All / Open / Done / Overdue links ({@code actions == null}) and of the pager (with
	 * {@code actions}). The resolved dates are used, so a link keeps the period even when the
	 * user left the dates empty.
	 */
	private static String filterUrl(String path, Long siteId, ComplianceReport report, ActionFilter actions) {
		UriComponentsBuilder url = UriComponentsBuilder.fromPath(path);
		if (siteId != null && path.startsWith("/reports")) {
			url.queryParam("siteId", siteId);
		}
		url.queryParam("from", report.period().from()).queryParam("to", report.period().to());
		if (actions != null) {
			url.queryParam("actions", actions);
		}
		return url.build().toUriString();
	}

}
