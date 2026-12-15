package hr.algebra.sitelog.report.web;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.anonymous;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Pageable;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import hr.algebra.sitelog.common.exception.NotFoundException;
import hr.algebra.sitelog.report.repository.ReportSiteOption;
import hr.algebra.sitelog.report.service.ActionFilter;
import hr.algebra.sitelog.report.service.ComplianceReportService;
import hr.algebra.sitelog.report.service.InvalidReportPeriodException;
import hr.algebra.sitelog.report.service.ReportSite;
import hr.algebra.sitelog.site.domain.Site;
import hr.algebra.sitelog.site.service.SiteListItem;
import hr.algebra.sitelog.site.service.SiteService;
import hr.algebra.sitelog.site.service.SiteTabCounts;
import hr.algebra.sitelog.support.ComplianceReportFixtures;
import hr.algebra.sitelog.support.WebSliceConfig;
import hr.algebra.sitelog.support.WebSliceTest;

@WebMvcTest(ComplianceReportController.class)
@Import(WebSliceConfig.class)
@WithMockUser(roles = "INSPECTOR")
class ComplianceReportControllerTests extends WebSliceTest {

	static final LocalDate FROM = LocalDate.parse("2026-10-17");

	static final LocalDate TO = LocalDate.parse("2026-11-15");

	@MockitoBean
	ComplianceReportService reportService;

	@MockitoBean
	SiteService siteService;

	/** Totals of the shared site tab bar (fragments/site-tabs.html). */
	@BeforeEach
	void siteTabCounts() {
		when(siteService.tabCounts(anyLong())).thenReturn(new SiteTabCounts(4, 7));
	}

	@Test
	void everySite_rendersTheAr3FiguresOfTheDefaultPeriod() throws Exception {
		when(reportService.siteOptions()).thenReturn(List.of(new ReportSiteOption(3L, "ZG-01", "Lanište")));
		when(reportService.report(null, null, null)).thenReturn(ComplianceReportFixtures.report(null));
		when(reportService.correctiveActions(isNull(), eq(FROM), eq(TO), eq(ActionFilter.ALL), any()))
			.thenAnswer(call -> ComplianceReportFixtures.actions(call.getArgument(4, Pageable.class)));

		mvc.perform(get("/reports/compliance"))
			.andExpect(status().isOk())
			.andExpect(view().name(ComplianceReportController.VIEW))
			.andExpect(model().attribute("actionFilter", ActionFilter.ALL))
			.andExpect(content().string(containsString("Compliance report")))
			.andExpect(content().string(containsString("All sites")))
			.andExpect(content().string(containsString("Incidents by severity")))
			.andExpect(content().string(containsString(">83%<")))
			.andExpect(content().string(containsString("5 of 6 actions")))
			.andExpect(content().string(containsString("Overdue 3")))
			.andExpect(content().string(containsString("INC-1042 · Fall from slab edge")))
			.andExpect(content().string(containsString("Replace damaged edge protection")))
			.andExpect(content().string(containsString("Days without log")))
			// the segment links keep the applied period
			.andExpect(content().string(containsString("/reports/compliance?from=2026-10-17&amp;to=2026-11-15&amp;actions=DONE")))
			.andExpect(content().string(not(containsString("class=\"tabs\""))));
	}

	/** format.percent: "83%" in English, "83 %" in Croatian (space before the sign, as Croatian writes it). */
	@Test
	void everySite_percentFollowsTheLanguage() throws Exception {
		when(reportService.siteOptions()).thenReturn(List.of(new ReportSiteOption(3L, "ZG-01", "Lanište")));
		when(reportService.report(null, null, null)).thenReturn(ComplianceReportFixtures.report(null));
		when(reportService.correctiveActions(isNull(), eq(FROM), eq(TO), eq(ActionFilter.ALL), any()))
			.thenAnswer(call -> ComplianceReportFixtures.actions(call.getArgument(4, Pageable.class)));

		mvc.perform(get("/reports/compliance").cookie(new jakarta.servlet.http.Cookie("lang", "hr")))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString(">83 %<")))
			.andExpect(content().string(containsString("5 od 6 mjera")));
	}

	@Test
	void everySite_passesTheSiteDatesAndActionFilter() throws Exception {
		when(reportService.report(3L, FROM, TO)).thenReturn(ComplianceReportFixtures.report(new ReportSite(3L, "ZG-01", "Lanište")));
		when(reportService.correctiveActions(eq(3L), eq(FROM), eq(TO), eq(ActionFilter.OVERDUE), any()))
			.thenAnswer(call -> ComplianceReportFixtures.actions(call.getArgument(4, Pageable.class)));

		mvc.perform(get("/reports/compliance").param("siteId", "3").param("from", "2026-10-17")
				.param("to", "2026-11-15").param("actions", "overdue"))
			.andExpect(status().isOk())
			.andExpect(model().attribute("actionFilter", ActionFilter.OVERDUE))
			.andExpect(content().string(containsString("/reports/compliance?siteId=3&amp;from=2026-10-17")));
	}

	@Test
	void fromAfterTo_isAFieldErrorAndTheServiceIsNotCalled() throws Exception {
		mvc.perform(get("/reports/compliance").param("from", "2026-11-15").param("to", "2026-11-01"))
			.andExpect(status().isOk())
			.andExpect(model().attributeHasFieldErrorCode("filter", "to", "Chronological"))
			.andExpect(model().attributeDoesNotExist("report"))
			.andExpect(content().string(containsString("To must be on or after From")))
			.andExpect(content().string(containsString("Check the period")));

		verify(reportService, never()).report(any(), any(), any());
	}

	@Test
	void periodTooLong_isShownNextToFrom() throws Exception {
		when(reportService.report(null, LocalDate.parse("2024-01-01"), TO))
			.thenThrow(new InvalidReportPeriodException("from", "validation.report.period.tooLong"));

		mvc.perform(get("/reports/compliance").param("from", "2024-01-01").param("to", "2026-11-15"))
			.andExpect(status().isOk())
			.andExpect(model().attributeHasFieldErrorCode("filter", "from", "validation.report.period.tooLong"))
			.andExpect(model().attributeDoesNotExist("report"))
			.andExpect(content().string(containsString("The period can be at most one year (366 days)")));
	}

	@Test
	void malformedDate_isAFieldError() throws Exception {
		mvc.perform(get("/reports/compliance").param("from", "yesterday"))
			.andExpect(status().isOk())
			.andExpect(model().attributeHasFieldErrorCode("filter", "from", "typeMismatch"))
			.andExpect(content().string(containsString("Enter a valid date")));

		verify(reportService, never()).report(any(), any(), any());
	}

	@Test
	void siteTab_showsTheSiteHeaderTabsAndItsReport() throws Exception {
		when(siteService.getSummary(3L)).thenReturn(new SiteListItem(3L, "ZG-01", "Residential Complex Lanište",
				"Lanište 12", LocalDate.parse("2026-03-02"), null, "Marko Kovacevic", false));
		when(reportService.report(3L, null, null)).thenReturn(ComplianceReportFixtures.report(new ReportSite(3L, "ZG-01", "Lanište")));
		when(reportService.correctiveActions(eq(3L), eq(FROM), eq(TO), eq(ActionFilter.ALL), any()))
			.thenAnswer(call -> ComplianceReportFixtures.actions(call.getArgument(4, Pageable.class)));

		mvc.perform(get("/sites/3/compliance").param("siteId", "99"))
			.andExpect(status().isOk())
			.andExpect(model().attributeExists("site", "report", "actions"))
			.andExpect(content().string(containsString("class=\"tabs\"")))
			.andExpect(content().string(containsString("<span class=\"tabs__count\">4</span>")))
			.andExpect(content().string(containsString("<span class=\"tabs__count\">7</span>")))
			.andExpect(content().string(containsString("ZG-01 · Safety intelligence")))
			.andExpect(content().string(containsString("/sites/3/compliance?from=2026-10-17&amp;to=2026-11-15&amp;actions=OPEN")));
		// the site comes from the URL, never from the query string
		verify(reportService).report(3L, null, null);
	}

	@Test
	void siteTab_unknownSite_is404() throws Exception {
		when(siteService.getSummary(99L)).thenThrow(new NotFoundException(Site.class, 99L));

		mvc.perform(get("/sites/99/compliance")).andExpect(status().isNotFound());
	}

	@Test
	void anonymous_isSentToTheLoginPage() throws Exception {
		mvc.perform(get("/reports/compliance").with(anonymous()))
			.andExpect(status().isFound())
			.andExpect(redirectedUrl("/login"));
	}

}
