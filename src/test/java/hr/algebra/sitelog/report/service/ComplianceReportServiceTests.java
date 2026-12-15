package hr.algebra.sitelog.report.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import hr.algebra.sitelog.common.exception.NotFoundException;
import hr.algebra.sitelog.incident.domain.CorrectiveActionStatus;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.IncidentStatus;
import hr.algebra.sitelog.incident.domain.Severity;
import hr.algebra.sitelog.report.repository.ComplianceActionRow;
import hr.algebra.sitelog.report.repository.ComplianceReportRepository;
import hr.algebra.sitelog.report.repository.CorrectiveActionCounts;
import hr.algebra.sitelog.report.repository.IncidentCount;
import hr.algebra.sitelog.report.repository.SiteLogCounts;
import hr.algebra.sitelog.support.TestEntities;

/**
 * {@link ComplianceReportService} with a mocked repository: the period rules, the expected days of
 * each site, adding the per-site rows up and turning the grouped counts into the report. "Today" is
 * Sunday 15 Nov 2026 in Zagreb ({@link TestEntities#fixedClock()}).
 */
@ExtendWith(MockitoExtension.class)
class ComplianceReportServiceTests {

	static final LocalDate TODAY = TestEntities.TODAY;

	static final CorrectiveActionCounts NO_ACTIONS = new CorrectiveActionCounts(0, 0, 0, 0, 0);

	@Mock
	ComplianceReportRepository reports;

	ComplianceReportService service;

	@BeforeEach
	void setUp() {
		service = new ComplianceReportService(reports, TestEntities.fixedClock());
	}

	private static SiteLogCounts row(long id, String start, String end, long total, long workingDayLogs) {
		return new SiteLogCounts(id, "S-" + id, "Site " + id, LocalDate.parse(start),
				end == null ? null : LocalDate.parse(end), total, total - 1, 1, 0, 0, workingDayLogs);
	}

	private void noIncidentsOrActions() {
		when(reports.incidentCounts(any(), any(), any())).thenReturn(List.of());
		when(reports.correctiveActionCounts(any(), any(), any(), any(), anyString())).thenReturn(NO_ACTIONS);
	}

	// ---------------------------------------------------------------- period

	@Test
	void withoutDatesTheReportCoversTheLast30DaysEndingToday() {
		when(reports.dailyLogCountsBySite(null, LocalDate.parse("2026-10-17"), TODAY, TODAY)).thenReturn(List.of());
		noIncidentsOrActions();

		ComplianceReport report = service.report(null, null, null);

		assertThat(report.period()).isEqualTo(new CompliancePeriod(LocalDate.parse("2026-10-17"), TODAY));
		assertThat(report.period().days()).isEqualTo(30);
		assertThat(report.global()).isTrue();
		assertThat(report.logs()).isEqualTo(LogCompliance.EMPTY);
	}

	@Test
	void periodBoundariesAreMidnightInTheSitesTimeZone() {
		when(reports.dailyLogCountsBySite(3L, LocalDate.parse("2026-11-02"), LocalDate.parse("2026-11-08"), TODAY))
			.thenReturn(List.of(row(3, "2026-01-01", null, 0, 0)));
		noIncidentsOrActions();

		service.report(3L, LocalDate.parse("2026-11-02"), LocalDate.parse("2026-11-08"));

		// Zagreb is UTC+1 in November
		verify(reports).incidentCounts(3L, Instant.parse("2026-11-01T23:00:00Z"), Instant.parse("2026-11-08T23:00:00Z"));
		verify(reports).correctiveActionCounts(3L, Instant.parse("2026-11-01T23:00:00Z"),
				Instant.parse("2026-11-08T23:00:00Z"), TODAY, "Europe/Zagreb");
	}

	@Test
	void fromAfterToIsRejectedOnTheToField() {
		assertThatThrownBy(() -> service.report(null, LocalDate.parse("2026-11-10"), LocalDate.parse("2026-11-01")))
			.isInstanceOfSatisfying(InvalidReportPeriodException.class, e -> {
				assertThat(e.getField()).isEqualTo("to");
				assertThat(e.getMessageKey()).isEqualTo("validation.report.period.order");
			});
		verifyNoInteractions(reports);
	}

	@Test
	void aFromInTheFutureWithoutToIsRejectedBecauseToDefaultsToToday() {
		assertThatThrownBy(() -> service.report(null, TODAY.plusDays(1), null))
			.isInstanceOf(InvalidReportPeriodException.class);
	}

	@Test
	void aPeriodOfMoreThan366DaysIsRejectedOnTheFromField() {
		assertThatThrownBy(() -> service.report(null, LocalDate.parse("2025-01-01"), LocalDate.parse("2026-01-02")))
			.isInstanceOfSatisfying(InvalidReportPeriodException.class, e -> {
				assertThat(e.getField()).isEqualTo("from");
				assertThat(e.getMessageKey()).isEqualTo("validation.report.period.tooLong");
			});
	}

	@Test
	void exactly366DaysIsAccepted() {
		when(reports.dailyLogCountsBySite(any(), any(), any(), any())).thenReturn(List.of());
		noIncidentsOrActions();

		ComplianceReport report = service.report(null, LocalDate.parse("2024-01-01"), LocalDate.parse("2024-12-31"));

		assertThat(report.period().days()).isEqualTo(366);
	}

	// ---------------------------------------------------------------- daily logs

	@Test
	void unknownSiteIsNotFound() {
		when(reports.dailyLogCountsBySite(eq(99L), any(), any(), any())).thenReturn(List.of());

		assertThatThrownBy(() -> service.report(99L, null, null)).isInstanceOf(NotFoundException.class);
	}

	@Test
	void expectedDaysAreTheWorkingDaysOfThePeriodTheSiteWasActiveUpToToday() {
		// period Mon 2 Nov - Sun 22 Nov, today Sun 15 Nov: 2-13 Nov has 10 working days
		LocalDate from = LocalDate.parse("2026-11-02");
		LocalDate to = LocalDate.parse("2026-11-22");
		when(reports.dailyLogCountsBySite(5L, from, to, TODAY)).thenReturn(List.of(row(5, "2026-01-01", null, 8, 7)));
		noIncidentsOrActions();

		ComplianceReport report = service.report(5L, from, to);

		assertThat(report.site()).isEqualTo(new ReportSite(5L, "S-5", "Site 5"));
		assertThat(report.logs()).isEqualTo(new LogCompliance(10, 8, 7, 1, 0, 0, 3));
		assertThat(report.sites()).singleElement().extracting(SiteLogCompliance::logs).isEqualTo(report.logs());
	}

	@Test
	void expectedDaysStartAtTheSiteStartAndEndAtItsEndDate() {
		LocalDate from = LocalDate.parse("2026-11-02");
		LocalDate to = LocalDate.parse("2026-11-13");
		// started Wed 4 Nov, finished Tue 10 Nov: 4, 5, 6, 9, 10 Nov
		when(reports.dailyLogCountsBySite(null, from, to, TODAY)).thenReturn(List.of(
				row(1, "2026-11-04", "2026-11-10", 5, 5),
				// started after the period: nothing expected, and never a negative number of missing days
				row(2, "2026-11-20", null, 1, 1)));
		noIncidentsOrActions();

		ComplianceReport report = service.report(null, from, to);

		assertThat(report.sites()).extracting(s -> s.logs().expectedDays()).containsExactly(5L, 0L);
		assertThat(report.sites()).extracting(s -> s.logs().daysWithoutLog()).containsExactly(0L, 0L);
		assertThat(report.logs()).isEqualTo(new LogCompliance(5, 6, 4, 2, 0, 0, 0));
		assertThat(report.site()).isNull();
	}

	@Test
	void workingDaysSkipWeekendsAndAreZeroForAnEmptyRange() {
		assertThat(CompliancePeriod.workingDays(LocalDate.parse("2026-11-02"), LocalDate.parse("2026-11-15")))
			.isEqualTo(10);
		assertThat(CompliancePeriod.workingDays(LocalDate.parse("2026-11-14"), LocalDate.parse("2026-11-15")))
			.isZero();
		assertThat(CompliancePeriod.workingDays(LocalDate.parse("2026-11-15"), LocalDate.parse("2026-11-02")))
			.isZero();
	}

	// ---------------------------------------------------------------- incidents and actions

	@Test
	void groupedIncidentCountsAreAddedUpPerSeverityStatusAndCategory() {
		when(reports.dailyLogCountsBySite(any(), any(), any(), any())).thenReturn(List.of());
		when(reports.incidentCounts(any(), any(), any())).thenReturn(List.of(
				new IncidentCount(Severity.LOW, IncidentCategory.NEAR_MISS, IncidentStatus.REPORTED, 4),
				new IncidentCount(Severity.LOW, IncidentCategory.SLIP_TRIP, IncidentStatus.CLOSED, 1),
				new IncidentCount(Severity.HIGH, IncidentCategory.FALL_FROM_HEIGHT, IncidentStatus.UNDER_REVIEW, 2),
				new IncidentCount(Severity.HIGH, IncidentCategory.NEAR_MISS, IncidentStatus.SIGNED_OFF, 1)));
		when(reports.correctiveActionCounts(any(), any(), any(), any(), anyString())).thenReturn(NO_ACTIONS);

		IncidentSummary incidents = service.report(null, null, null).incidents();

		assertThat(incidents.total()).isEqualTo(8);
		assertThat(incidents.open()).isEqualTo(6);
		assertThat(incidents.bySeverity()).containsExactly(java.util.Map.entry(Severity.LOW, 5L),
				java.util.Map.entry(Severity.MEDIUM, 0L), java.util.Map.entry(Severity.HIGH, 3L),
				java.util.Map.entry(Severity.CRITICAL, 0L));
		assertThat(incidents.byStatus()).containsEntry(IncidentStatus.REPORTED, 4L)
			.containsEntry(IncidentStatus.UNDER_REVIEW, 2L).containsEntry(IncidentStatus.SIGNED_OFF, 1L)
			.containsEntry(IncidentStatus.CLOSED, 1L);
		assertThat(incidents.byCategory()).containsExactly(new CategoryCount(IncidentCategory.NEAR_MISS, 5),
				new CategoryCount(IncidentCategory.FALL_FROM_HEIGHT, 2), new CategoryCount(IncidentCategory.SLIP_TRIP, 1));
	}

	@Test
	void closedOnTimeIsDoneOnTimeOfDoneActionsRounded() {
		when(reports.dailyLogCountsBySite(any(), any(), any(), any())).thenReturn(List.of());
		when(reports.incidentCounts(any(), any(), any())).thenReturn(List.of());
		when(reports.correctiveActionCounts(any(), any(), any(), any(), anyString()))
			.thenReturn(new CorrectiveActionCounts(21, 12, 6, 5, 3));

		ActionSummary actions = service.report(null, null, null).actions();

		assertThat(actions).isEqualTo(new ActionSummary(21, 12, 6, 5, 1, 3, 83));
	}

	@Test
	void closedOnTimeIsUnknownWhileNoActionIsDone() {
		assertThat(ActionSummary.of(new CorrectiveActionCounts(2, 2, 0, 0, 0)).onTimePercent()).isNull();
		assertThat(ActionSummary.of(new CorrectiveActionCounts(3, 0, 3, 2, 0)).onTimePercent()).isEqualTo(67);
	}

	@Test
	void actionTableDefaultsToEarliestDueDateAndShowsTheStatusAsOfToday() {
		ComplianceActionRow late = new ComplianceActionRow(1L, "Edge protection", 10L, "Fall", 3L, "ZG-01", null,
				LocalDate.parse("2026-11-10"), CorrectiveActionStatus.OPEN, null, null, null);
		ComplianceActionRow doneLate = new ComplianceActionRow(2L, "Toolbox talk", 10L, "Fall", 3L, "ZG-01", "Ana",
				LocalDate.parse("2026-11-09"), CorrectiveActionStatus.DONE, Instant.parse("2026-11-09T23:30:00Z"),
				"Talk held with the whole crew", "Ana");
		when(reports.correctiveActions(eq(3L), any(), any(), eq(TODAY), eq("ALL"), any()))
			.thenAnswer(call -> new PageImpl<>(List.of(late, doneLate), call.getArgument(5, Pageable.class), 2));

		Page<ComplianceActionItem> page = service.correctiveActions(3L, null, null, null, PageRequest.of(0, 20));

		ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
		verify(reports).correctiveActions(eq(3L), any(), any(), eq(TODAY), eq("ALL"), pageable.capture());
		assertThat(pageable.getValue().getSort()).isEqualTo(Sort.by("dueDate", "id"));
		assertThat(page.getContent().get(0).status()).isEqualTo(CorrectiveActionStatus.OVERDUE);
		assertThat(page.getContent().get(0).onTime()).isNull();
		// 23:30 UTC on 9 Nov is 00:30 on 10 Nov in Zagreb: after the due date
		assertThat(page.getContent().get(1).onTime()).isFalse();
		assertThat(page.getContent().get(1).completedAt().toLocalDate()).isEqualTo(LocalDate.parse("2026-11-10"));
	}

	@Test
	void actionTableKeepsARequestedSortAndPassesTheFilter() {
		PageRequest sorted = PageRequest.of(1, 5, Sort.by(Sort.Direction.DESC, "status"));
		when(reports.correctiveActions(any(), any(), any(), any(), eq("OVERDUE"), eq(sorted)))
			.thenReturn(Page.empty(sorted));

		assertThat(service.correctiveActions(null, null, null, ActionFilter.OVERDUE, sorted)).isEmpty();
	}

	@Test
	void actionFilterParsesLeniently() {
		assertThat(ActionFilter.fromParam(" done ")).isEqualTo(ActionFilter.DONE);
		assertThat(ActionFilter.fromParam("nonsense")).isEqualTo(ActionFilter.ALL);
		assertThat(ActionFilter.fromParam(null)).isEqualTo(ActionFilter.ALL);
	}

}
