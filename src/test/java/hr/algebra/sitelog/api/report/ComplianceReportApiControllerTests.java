package hr.algebra.sitelog.api.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.anonymous;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import hr.algebra.sitelog.common.exception.NotFoundException;
import hr.algebra.sitelog.report.service.ActionFilter;
import hr.algebra.sitelog.report.service.ComplianceReportService;
import hr.algebra.sitelog.report.service.InvalidReportPeriodException;
import hr.algebra.sitelog.report.service.ReportSite;
import hr.algebra.sitelog.site.domain.Site;
import hr.algebra.sitelog.support.ComplianceReportFixtures;
import hr.algebra.sitelog.support.WebSliceConfig;
import hr.algebra.sitelog.support.WebSliceTest;

@WebMvcTest(ComplianceReportApiController.class)
@Import(WebSliceConfig.class)
@WithMockUser(roles = "INSPECTOR")
class ComplianceReportApiControllerTests extends WebSliceTest {

	static final LocalDate FROM = LocalDate.parse("2026-10-17");

	static final LocalDate TO = LocalDate.parse("2026-11-15");

	@MockitoBean
	ComplianceReportService reportService;

	@Test
	void report_returnsTheAr3FiguresAsJson() throws Exception {
		when(reportService.report(3L, FROM, TO))
			.thenReturn(ComplianceReportFixtures.report(new ReportSite(3L, "ZG-01", "Lanište")));

		mvc.perform(get("/api/v1/reports/compliance").param("siteId", "3").param("from", "2026-10-17")
				.param("to", "2026-11-15"))
			.andExpect(status().isOk())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
			.andExpect(jsonPath("$.site.code").value("ZG-01"))
			.andExpect(jsonPath("$.from").value("2026-10-17"))
			.andExpect(jsonPath("$.to").value("2026-11-15"))
			.andExpect(jsonPath("$.days").value(30))
			.andExpect(jsonPath("$.dailyLogs.expectedDays").value(22))
			.andExpect(jsonPath("$.dailyLogs.daysWithoutLog").value(4))
			.andExpect(jsonPath("$.sites[0].site.id").value(3))
			.andExpect(jsonPath("$.incidents.total").value(17))
			.andExpect(jsonPath("$.incidents.bySeverity.LOW").value(8))
			.andExpect(jsonPath("$.incidents.bySeverity.CRITICAL").value(1))
			.andExpect(jsonPath("$.incidents.byStatus.CLOSED").value(2))
			.andExpect(jsonPath("$.incidents.byCategory[0].category").value("NEAR_MISS"))
			.andExpect(jsonPath("$.correctiveActions.doneOnTime").value(5))
			.andExpect(jsonPath("$.correctiveActions.done").value(6))
			.andExpect(jsonPath("$.correctiveActions.onTimePercent").value(83));
	}

	@Test
	void report_everySite_hasNoSite() throws Exception {
		when(reportService.report(null, null, null)).thenReturn(ComplianceReportFixtures.report(null));

		mvc.perform(get("/api/v1/reports/compliance"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.site").doesNotExist());
	}

	@Test
	void report_invalidPeriod_is400ProblemWithTheField() throws Exception {
		when(reportService.report(null, TO, FROM))
			.thenThrow(new InvalidReportPeriodException("to", "validation.report.period.order"));

		mvc.perform(get("/api/v1/reports/compliance").param("from", "2026-11-15").param("to", "2026-10-17"))
			.andExpect(status().isBadRequest())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.status").value(400))
			.andExpect(jsonPath("$.code").value("validation.report.period.order"))
			.andExpect(jsonPath("$.detail").value("To must be on or after From"))
			.andExpect(jsonPath("$.errors[0].field").value("to"));
	}

	@Test
	void report_malformedDate_is400() throws Exception {
		mvc.perform(get("/api/v1/reports/compliance").param("from", "17.10.2026"))
			.andExpect(status().isBadRequest())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

		verifyNoInteractions(reportService);
	}

	@Test
	void report_unknownSite_is404() throws Exception {
		when(reportService.report(99L, null, null)).thenThrow(new NotFoundException(Site.class, 99L));

		mvc.perform(get("/api/v1/reports/compliance").param("siteId", "99"))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("error.notFound"));
	}

	@Test
	void correctiveActions_returnsAPageSortedByDueDateByDefault() throws Exception {
		when(reportService.correctiveActions(isNull(), isNull(), isNull(), eq(ActionFilter.DONE), any()))
			.thenAnswer(call -> ComplianceReportFixtures.actions(call.getArgument(4, Pageable.class)));

		mvc.perform(get("/api/v1/reports/compliance/corrective-actions").param("status", "DONE"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.content[0].incidentId").value(1042))
			.andExpect(jsonPath("$.content[0].status").value("OPEN"))
			.andExpect(jsonPath("$.content[1].assigneeName").doesNotExist())
			.andExpect(jsonPath("$.content[1].onTime").value(true))
			.andExpect(jsonPath("$.content[1].completedAt").value("2026-11-09T14:00:00+01:00"))
			.andExpect(jsonPath("$.totalElements").value(2))
			.andExpect(jsonPath("$.sort[0]").value("dueDate,ASC"))
			.andExpect(jsonPath("$.sort[1]").value("id,ASC"));

		ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
		verify(reportService).correctiveActions(isNull(), isNull(), isNull(), eq(ActionFilter.DONE), pageable.capture());
		assertThat(pageable.getValue().getSort()).isEqualTo(Sort.by("dueDate", "id"));
	}

	@Test
	void correctiveActions_unknownStatusOrSort_is400() throws Exception {
		mvc.perform(get("/api/v1/reports/compliance/corrective-actions").param("status", "LATE"))
			.andExpect(status().isBadRequest());
		mvc.perform(get("/api/v1/reports/compliance/corrective-actions").param("sort", "assignee.passwordHash"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("validation.page.invalid"));

		verifyNoInteractions(reportService);
	}

	@Test
	void anonymous_is401() throws Exception {
		mvc.perform(get("/api/v1/reports/compliance").with(anonymous()))
			.andExpect(status().isUnauthorized());
	}

}
