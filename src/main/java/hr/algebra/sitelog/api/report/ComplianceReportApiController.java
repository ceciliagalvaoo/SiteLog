package hr.algebra.sitelog.api.report;

import java.time.LocalDate;

import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import hr.algebra.sitelog.api.common.ApiPaging;
import hr.algebra.sitelog.api.common.PageResponse;
import hr.algebra.sitelog.api.docs.ApiDocs;
import hr.algebra.sitelog.report.service.ActionFilter;
import hr.algebra.sitelog.report.service.ComplianceReportService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * {@code /api/v1/reports/compliance}: the compliance report (AR3) as JSON, the same figures as the
 * screen ({@link ComplianceReportService}). Read-only, every role (403 cannot happen for a signed-in
 * user; 401 without a session). An invalid period is a malformed request: 400 with the field in
 * {@code errors} ({@code InvalidReportPeriodException}).
 */
@RestController
@RequestMapping("/api/v1/reports/compliance")
@Tag(name = "Reports", description = "Compliance report per site and period (AR3). Reading: any signed-in user.")
public class ComplianceReportApiController {

	private final ComplianceReportService reportService;

	public ComplianceReportApiController(ComplianceReportService reportService) {
		this.reportService = reportService;
	}

	@GetMapping
	@Operation(summary = "Compliance report", description = """
			Daily log compliance (expected working days, logs by status, days without a log), incidents \
			by severity / status / category and corrective actions (open, done on time, done late, \
			overdue, % closed on time) for one site (`siteId`) or every site active in the period. \
			Dates are ISO (`2026-11-01`), both included, in the sites' time zone (Europe/Zagreb). \
			Defaults: `to` = today, `from` = 29 days before `to`; at most 366 days.""")
	@ApiResponse(responseCode = "200", description = "The report")
	@ApiResponse(responseCode = "400", description = "from after to, period longer than 366 days, or a malformed date",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON,
					examples = @ExampleObject(value = ApiDocs.BAD_REQUEST_PERIOD)))
	@ApiResponse(responseCode = "404", description = "No site with this id",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON, examples = @ExampleObject(value = ApiDocs.NOT_FOUND)))
	public ComplianceReportResponse report(
			@Parameter(description = "Site id; omit for every site") @RequestParam(required = false) Long siteId,
			@Parameter(description = "First day (ISO date)") @RequestParam(required = false)
			@DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
			@Parameter(description = "Last day, included (ISO date)") @RequestParam(required = false)
			@DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
		return ComplianceReportResponse.of(reportService.report(siteId, from, to));
	}

	@GetMapping("/corrective-actions")
	@Operation(summary = "Corrective actions of the compliance report", description = """
			The action table of the report: corrective actions of the incidents that occurred in the \
			period, filtered by their status as of today (`status` = ALL, OPEN, DONE, OVERDUE; an OPEN \
			action past its due date counts as OVERDUE). Same `siteId` / `from` / `to` rules as the \
			report. Paged and sorted (`?page=0&size=20&sort=dueDate,asc`; sortable: dueDate, status, \
			description, id; default dueDate, id).""")
	@ApiResponse(responseCode = "200", description = "One page of corrective actions")
	@ApiResponse(responseCode = "400", description = "Invalid period, status or sort property",
			content = @Content(mediaType = ApiDocs.PROBLEM_JSON,
					examples = @ExampleObject(value = ApiDocs.BAD_REQUEST_PERIOD)))
	public PageResponse<ComplianceActionResponse> correctiveActions(
			@Parameter(description = "Site id; omit for every site") @RequestParam(required = false) Long siteId,
			@Parameter(description = "First day (ISO date)") @RequestParam(required = false)
			@DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
			@Parameter(description = "Last day, included (ISO date)") @RequestParam(required = false)
			@DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
			@Parameter(description = "Status as of today") @RequestParam(defaultValue = "ALL") ActionFilter status,
			@ParameterObject @PageableDefault(size = 20) Pageable pageable) {
		Pageable page = ApiPaging.restrict(pageable, ComplianceReportService.ACTION_SORT,
				ComplianceReportService.DEFAULT_ACTION_SORT);
		return PageResponse.of(reportService.correctiveActions(siteId, from, to, status, page),
				ComplianceActionResponse::of);
	}

}
