package hr.algebra.sitelog.ai.web;

import static hr.algebra.sitelog.support.TestEntities.NOW;
import static hr.algebra.sitelog.support.TestEntities.ZONE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import hr.algebra.sitelog.ai.domain.IncidentDraftStatus;
import hr.algebra.sitelog.ai.domain.ManualInputReason;
import hr.algebra.sitelog.ai.service.AiRequestLimitExceededException;
import hr.algebra.sitelog.ai.service.AiUsageToday;
import hr.algebra.sitelog.ai.service.DraftSiteOption;
import hr.algebra.sitelog.ai.service.IncidentDraftAcceptance;
import hr.algebra.sitelog.ai.service.IncidentDraftEdit;
import hr.algebra.sitelog.ai.service.IncidentDraftListItem;
import hr.algebra.sitelog.ai.service.IncidentDraftReviewService;
import hr.algebra.sitelog.ai.service.IncidentDraftScreen;
import hr.algebra.sitelog.ai.service.IncidentDraftService;
import hr.algebra.sitelog.ai.service.IncidentDraftView;
import hr.algebra.sitelog.common.exception.InvalidFieldException;
import hr.algebra.sitelog.common.exception.MissingSeverityFieldsException;
import hr.algebra.sitelog.crew.service.CrewOption;
import hr.algebra.sitelog.crew.service.CrewService;
import hr.algebra.sitelog.dailylog.domain.LogStatus;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;
import hr.algebra.sitelog.incident.service.DailyLogOption;
import hr.algebra.sitelog.incident.service.IncidentService;
import hr.algebra.sitelog.support.WebSliceConfig;
import hr.algebra.sitelog.support.WebSliceTest;
import hr.algebra.sitelog.user.domain.RoleName;
import hr.algebra.sitelog.user.service.CurrentUser;

/**
 * Assisted reporting screens: shift note form (usage, field errors, cap), draft page (the site
 * manager's form while unsent, read-only once sent, review panel for the supervisor), and the POSTs
 * (PRG, field errors from the AR2 rule, 403 before any validation for the wrong user, the 409 rule
 * as a flash).
 */
@WebMvcTest(AssistedReportingController.class)
@Import(WebSliceConfig.class)
@WithMockUser
class AssistedReportingControllerTests extends WebSliceTest {

	static final Long DRAFT_ID = 50L;

	static final Long SITE_ID = 1L;

	@MockitoBean
	IncidentDraftService draftService;

	@MockitoBean
	IncidentDraftReviewService reviewService;

	@MockitoBean
	IncidentService incidentService;

	@MockitoBean
	CrewService crewService;

	@BeforeEach
	void defaults() {
		when(draftService.usageToday()).thenReturn(new AiUsageToday(3, 20));
		// re-rendered form: the caller passed the service check (flags from the service)
		when(draftService.screenOf(any())).thenAnswer(call -> {
			IncidentDraftView view = call.getArgument(0);
			return new IncidentDraftScreen(view, view.withManager(), view.withSupervisor(), false);
		});
		when(draftService.shiftNoteSites()).thenReturn(List.of(new DraftSiteOption(SITE_ID, "ZG-01", "Tower A")));
		when(crewService.optionsIncluding(any())).thenReturn(List.of(new CrewOption(3L, "Elektro Novak", "Electrical", true)));
		when(incidentService.dailyLogOptions(SITE_ID))
			.thenReturn(List.of(new DailyLogOption(12L, LocalDate.of(2026, 11, 14), LogStatus.DRAFT)));
	}

	static IncidentDraftView draft(IncidentDraftStatus status, ManualInputReason reason, Severity severity) {
		return new IncidentDraftView(DRAFT_ID, SITE_ID, "ZG-01", "Tower A",
				"Worker of Elektro Novak fell from the ladder. First aid given.", severity,
				severity == null ? null : IncidentCategory.FALL_FROM_HEIGHT, List.of("Elektro Novak"),
				List.of(new CrewOption(3L, "Elektro Novak", "Electrical", true)),
				severity == null ? null : "First aid given.", "Fall with injury.", status, reason, "Marko Kovacevic",
				NOW.atZone(ZONE), null, null, null,
				new IncidentDraftView.AiProposal(severity, severity == null ? null : IncidentCategory.FALL_FROM_HEIGHT,
						List.of("Elektro Novak"), severity == null ? null : "First aid given."),
				null, status == IncidentDraftStatus.MANAGER_REVIEW ? null : "Marko Kovacevic",
				status == IncidentDraftStatus.MANAGER_REVIEW ? null : NOW.atZone(ZONE));
	}

	private void signedInAsManager() {
		CurrentUser manager = new CurrentUser(7L, "manager@sitelog.test", "Marko Kovacevic", RoleName.SITE_MANAGER);
		when(currentUserProvider.findCurrentUser()).thenReturn(Optional.of(manager));
		when(currentUserProvider.currentUser()).thenReturn(manager);
	}

	private void signedInAsSupervisor() {
		CurrentUser supervisor = new CurrentUser(9L, "supervisor@sitelog.test", "Ana Horvat", RoleName.SAFETY_SUPERVISOR);
		when(currentUserProvider.findCurrentUser()).thenReturn(Optional.of(supervisor));
		when(currentUserProvider.currentUser()).thenReturn(supervisor);
	}

	private static AuthorizationDeniedException denied() {
		return new AuthorizationDeniedException("Access Denied", new AuthorizationDecision(false));
	}

	private static MockHttpServletRequestBuilder reviewForm(MockHttpServletRequestBuilder request, String severity) {
		return request.with(csrf()).param("severity", severity).param("category", "FALL_FROM_HEIGHT")
			.param("affectedCrewIds", "3").param("immediateAction", "First aid given.")
			.param("title", "Fall from ladder").param("occurredAt", "2026-11-15T08:30")
			.param("description", "Worker fell from the ladder.");
	}

	// ------------------------------------------------------------------ shift note

	@Test
	void shiftNoteForm_showsTheManagersSitesAndTodaysUsage() throws Exception {
		mvc.perform(get("/assisted-reporting"))
			.andExpect(status().isOk())
			.andExpect(view().name("ai/shift-note"))
			.andExpect(model().attributeExists("shiftNoteForm"))
			.andExpect(content().string(containsString("17 of 20 AI drafts left today")))
			.andExpect(content().string(containsString("ZG-01 · Tower A")))
			.andExpect(content().string(containsString("data-loading-form")))
			.andExpect(content().string(containsString("No analysis yet")));
	}

	@Test
	void shiftNoteForm_capUsedUp_disablesTheSubmit() throws Exception {
		when(draftService.usageToday()).thenReturn(new AiUsageToday(20, 20));

		mvc.perform(get("/assisted-reporting"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("All 20 AI drafts of today are used")))
			.andExpect(content().string(containsString("disabled")));
	}

	@Test
	void shiftNoteForm_forOtherRoles_hasNoForm() throws Exception {
		when(draftService.shiftNoteSites()).thenReturn(List.of());

		mvc.perform(get("/assisted-reporting"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("Shift notes are written by the site manager")))
			.andExpect(content().string(not(containsString("data-loading-form"))));
	}

	@Test
	void analyse_storesADraftAndRedirectsToIt() throws Exception {
		when(draftService.createFromShiftNote(eq(SITE_ID), eq("Worker slipped."), any(Locale.class)))
			.thenReturn(draft(IncidentDraftStatus.MANAGER_REVIEW, null, Severity.LOW));

		mvc.perform(post("/assisted-reporting").with(csrf()).param("siteId", "1").param("shiftNote", "Worker slipped."))
			.andExpect(status().is3xxRedirection())
			.andExpect(redirectedUrl("/assisted-reporting/drafts/50"))
			.andExpect(flash().attribute("flashSuccess", "aiDraft.flash.created"));
	}

	@Test
	void analyse_needsManualInput_saysSoInTheFlash() throws Exception {
		when(draftService.createFromShiftNote(any(), any(), any()))
			.thenReturn(draft(IncidentDraftStatus.MANAGER_REVIEW, ManualInputReason.TIMEOUT, null));

		mvc.perform(post("/assisted-reporting").with(csrf()).param("siteId", "1").param("shiftNote", "x"))
			.andExpect(flash().attribute("flashSuccess", "aiDraft.flash.createdManual"));
	}

	@Test
	void analyse_withoutSite_isAFieldError_andCallsNothing() throws Exception {
		mvc.perform(post("/assisted-reporting").with(csrf()).param("shiftNote", "Worker slipped."))
			.andExpect(status().isOk())
			.andExpect(model().attributeHasFieldErrors("shiftNoteForm", "siteId"));
		verify(draftService, never()).createFromShiftNote(any(), any(), any());
	}

	@Test
	void analyse_blankNote_showsTheServicesFieldError() throws Exception {
		when(draftService.createFromShiftNote(any(), any(), any()))
			.thenThrow(new InvalidFieldException("shiftNote", IncidentDraftService.SHIFT_NOTE_REQUIRED));

		mvc.perform(post("/assisted-reporting").with(csrf()).param("siteId", "1").param("shiftNote", " "))
			.andExpect(status().isOk())
			.andExpect(model().attributeHasFieldErrorCode("shiftNoteForm", "shiftNote",
					IncidentDraftService.SHIFT_NOTE_REQUIRED))
			.andExpect(content().string(containsString("Shift note is required")));
	}

	@Test
	void analyse_overTheCap_flashesTheLimitAndGoesBackToTheForm() throws Exception {
		when(draftService.createFromShiftNote(any(), any(), any())).thenThrow(new AiRequestLimitExceededException(20));

		mvc.perform(post("/assisted-reporting").with(csrf()).param("siteId", "1").param("shiftNote", "x"))
			.andExpect(redirectedUrl("/assisted-reporting"))
			.andExpect(flash().attribute("flashError", AiRequestLimitExceededException.MESSAGE_KEY));
	}

	@Test
	void analyse_onAnotherManagersSite_is403() throws Exception {
		when(draftService.createFromShiftNote(any(), any(), any())).thenThrow(denied());

		mvc.perform(post("/assisted-reporting").with(csrf()).param("siteId", "2").param("shiftNote", "x"))
			.andExpect(status().isForbidden());
	}

	// ------------------------------------------------------------------ list and draft page

	@Test
	void drafts_listsTheOpenDraftsByDefault() throws Exception {
		IncidentDraftListItem row = new IncidentDraftListItem(DRAFT_ID, SITE_ID, "ZG-01", "Worker fell from the ladder",
				Severity.HIGH, IncidentCategory.FALL_FROM_HEIGHT, IncidentDraftStatus.PENDING_REVIEW, null,
				"Marko Kovacevic", NOW.atZone(ZONE));
		when(draftService.list(eq(null), eq(null), any()))
			.thenAnswer(call -> new PageImpl<>(List.of(row), call.getArgument(2, Pageable.class), 1));

		mvc.perform(get("/assisted-reporting/drafts"))
			.andExpect(status().isOk())
			.andExpect(view().name("ai/drafts"))
			.andExpect(content().string(containsString("Worker fell from the ladder")))
			.andExpect(content().string(containsString("/assisted-reporting/drafts/50")));
	}

	@Test
	void draft_sentDraftForTheManager_isReadOnly_withoutForm() throws Exception {
		when(draftService.getScreen(DRAFT_ID))
			.thenReturn(new IncidentDraftScreen(draft(IncidentDraftStatus.PENDING_REVIEW, null, Severity.HIGH), false,
					false, false));

		mvc.perform(get("/assisted-reporting/drafts/50"))
			.andExpect(status().isOk())
			.andExpect(model().attributeDoesNotExist("reviewForm"))
			.andExpect(content().string(containsString("Sent by Marko Kovacevic")))
			.andExpect(content().string(not(containsString("Send to supervisor"))))
			.andExpect(content().string(containsString("Waiting for a safety supervisor")))
			.andExpect(content().string(containsString("Needs supervisor signature")))
			.andExpect(content().string(not(containsString("Sign and create incident"))));
	}

	@Test
	void draft_providerUnavailable_offersTheManualFormToTheSitesManager() throws Exception {
		when(draftService.getScreen(DRAFT_ID)).thenReturn(new IncidentDraftScreen(
				draft(IncidentDraftStatus.MANAGER_REVIEW, ManualInputReason.PROVIDER_UNAVAILABLE, null), true, false,
				true));

		mvc.perform(get("/assisted-reporting/drafts/50"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("AI service unavailable")))
			.andExpect(content().string(containsString("/sites/1/incidents/new")))
			.andExpect(model().attributeExists("reviewForm"));
	}

	@Test
	@WithMockUser(roles = "SITE_MANAGER") // the buttons are behind sec:authorize
	void draft_unsentForItsManager_showsTheEditableFormWithSaveSendAndDiscard() throws Exception {
		signedInAsManager();
		when(draftService.getScreen(DRAFT_ID)).thenReturn(new IncidentDraftScreen(
				draft(IncidentDraftStatus.MANAGER_REVIEW, null, Severity.HIGH), true, false, false));

		mvc.perform(get("/assisted-reporting/drafts/50"))
			.andExpect(status().isOk())
			.andExpect(model().attributeExists("reviewForm"))
			.andExpect(content().string(containsString("Send to supervisor")))
			.andExpect(content().string(containsString("/assisted-reporting/drafts/50/submit")))
			.andExpect(content().string(containsString("/assisted-reporting/drafts/50/discard")))
			.andExpect(content().string(containsString("aria-describedby=\"severity-guide\"")))
			.andExpect(content().string(containsString("investigation--required")))
			.andExpect(content().string(not(containsString("Sign and create incident"))));
	}

	@Test
	@WithMockUser(roles = "SAFETY_SUPERVISOR") // the buttons are behind sec:authorize
	void draft_forTheSupervisor_prefillsTheReviewForm() throws Exception {
		signedInAsSupervisor();
		when(draftService.getScreen(DRAFT_ID))
			.thenReturn(new IncidentDraftScreen(draft(IncidentDraftStatus.PENDING_REVIEW, null, Severity.HIGH), false,
					true, false));

		mvc.perform(get("/assisted-reporting/drafts/50"))
			.andExpect(status().isOk())
			.andExpect(model().attributeExists("reviewForm"))
			.andExpect(content().string(containsString("Sign and create incident")))
			.andExpect(content().string(containsString("/assisted-reporting/drafts/50/accept")))
			.andExpect(content().string(containsString("Sent by Marko Kovacevic")))
			.andExpect(content().string(containsString("value=\"Worker of Elektro Novak fell from the ladder\"")));
	}

	// ------------------------------------------------------------------ review POSTs

	@Test
	void save_correctsTheDraftAndRedirectsBackToIt() throws Exception {
		signedInAsSupervisor();
		when(reviewService.getForUpdate(DRAFT_ID)).thenReturn(draft(IncidentDraftStatus.PENDING_REVIEW, null, Severity.HIGH));

		mvc.perform(reviewForm(post("/assisted-reporting/drafts/50"), "MEDIUM"))
			.andExpect(redirectedUrl("/assisted-reporting/drafts/50"))
			.andExpect(flash().attribute("flashSuccess", "aiDraft.flash.saved"));
		ArgumentCaptor<IncidentDraftEdit> edit = ArgumentCaptor.forClass(IncidentDraftEdit.class);
		verify(reviewService).update(eq(DRAFT_ID), edit.capture());
		assertThat(edit.getValue().severity()).isEqualTo(Severity.MEDIUM);
		assertThat(edit.getValue().affectedCrewIds()).containsExactly(3L);
		assertThat(edit.getValue().title()).isEqualTo("Fall from ladder");
	}

	// ------------------------------------------------------------------ site manager (V14)

	@Test
	void save_byTheManager_partialValuesAreKept_withoutTheSendRules() throws Exception {
		signedInAsManager();
		when(reviewService.getForUpdate(DRAFT_ID)).thenReturn(draft(IncidentDraftStatus.MANAGER_REVIEW, null, Severity.HIGH));

		mvc.perform(post("/assisted-reporting/drafts/50").with(csrf()).param("severity", "HIGH"))
			.andExpect(redirectedUrl("/assisted-reporting/drafts/50"));
		ArgumentCaptor<IncidentDraftEdit> edit = ArgumentCaptor.forClass(IncidentDraftEdit.class);
		verify(reviewService).update(eq(DRAFT_ID), edit.capture());
		assertThat(edit.getValue().title()).isNull();
		assertThat(edit.getValue().rootCause()).isNull();
	}

	@Test
	void save_ofAnotherSitesDraft_is403() throws Exception {
		when(reviewService.getForUpdate(DRAFT_ID)).thenThrow(denied());

		mvc.perform(reviewForm(post("/assisted-reporting/drafts/50"), "LOW")).andExpect(status().isForbidden());
		verify(reviewService, never()).update(anyLong(), any());
	}

	@Test
	void submit_sendsTheDraftAndRedirectsBackToIt() throws Exception {
		signedInAsManager();
		when(reviewService.getForManager(DRAFT_ID)).thenReturn(draft(IncidentDraftStatus.MANAGER_REVIEW, null, Severity.LOW));

		mvc.perform(reviewForm(post("/assisted-reporting/drafts/50/submit"), "LOW"))
			.andExpect(redirectedUrl("/assisted-reporting/drafts/50"))
			.andExpect(flash().attribute("flashSuccess", "aiDraft.flash.submitted"));
		ArgumentCaptor<IncidentDraftEdit> edit = ArgumentCaptor.forClass(IncidentDraftEdit.class);
		verify(reviewService).submit(eq(DRAFT_ID), edit.capture());
		assertThat(edit.getValue().occurredAt()).isEqualTo(java.time.Instant.parse("2026-11-15T07:30:00Z"));
	}

	@Test
	@WithMockUser(roles = "SITE_MANAGER") // the buttons are behind sec:authorize
	void submit_highWithoutInvestigationFields_reRendersTheManagersForm_andSendsNothing() throws Exception {
		signedInAsManager();
		when(reviewService.getForManager(DRAFT_ID)).thenReturn(draft(IncidentDraftStatus.MANAGER_REVIEW, null, Severity.HIGH));

		mvc.perform(reviewForm(post("/assisted-reporting/drafts/50/submit"), "HIGH"))
			.andExpect(status().isOk())
			.andExpect(view().name("ai/shift-note"))
			.andExpect(model().attributeHasFieldErrors("reviewForm", "rootCause", "witnesses", "medicalTreatment",
					"authorityNotified"))
			.andExpect(content().string(containsString("Send to supervisor")));
		verify(reviewService, never()).submit(anyLong(), any());
	}

	@Test
	void submit_serviceAr2Refusal_marksTheMissingFields() throws Exception {
		signedInAsManager();
		when(reviewService.getForManager(DRAFT_ID)).thenReturn(draft(IncidentDraftStatus.MANAGER_REVIEW, null, Severity.LOW));
		doThrow(new MissingSeverityFieldsException("incident draft 50", List.of("witnesses"))).when(reviewService)
			.submit(eq(DRAFT_ID), any());

		mvc.perform(reviewForm(post("/assisted-reporting/drafts/50/submit"), "LOW"))
			.andExpect(status().isOk())
			.andExpect(model().attributeHasFieldErrors("reviewForm", "witnesses"));
	}

	@Test
	void submit_byAnotherSitesManagerOrASupervisor_is403() throws Exception {
		when(reviewService.getForManager(DRAFT_ID)).thenThrow(denied());

		mvc.perform(reviewForm(post("/assisted-reporting/drafts/50/submit"), "LOW")).andExpect(status().isForbidden());
		verify(reviewService, never()).submit(anyLong(), any());
	}

	@Test
	void discard_redirectsToTheDraftList() throws Exception {
		mvc.perform(post("/assisted-reporting/drafts/50/discard").with(csrf()))
			.andExpect(redirectedUrl("/assisted-reporting/drafts"))
			.andExpect(flash().attribute("flashSuccess", "aiDraft.flash.discarded"));
		verify(reviewService).discard(DRAFT_ID);
	}

	@Test
	void discard_ofAnotherSitesDraft_is403() throws Exception {
		doThrow(denied()).when(reviewService).discard(DRAFT_ID);

		mvc.perform(post("/assisted-reporting/drafts/50/discard").with(csrf())).andExpect(status().isForbidden());
	}

	@Test
	void accept_ofAnUnsentDraftBySupervisor_is403() throws Exception {
		signedInAsSupervisor();
		when(reviewService.getForReview(DRAFT_ID)).thenThrow(denied());

		mvc.perform(reviewForm(post("/assisted-reporting/drafts/50/accept"), "LOW")).andExpect(status().isForbidden());
		verify(reviewService, never()).accept(anyLong(), any());
	}

	@Test
	void accept_createsTheIncidentAndRedirectsToIt() throws Exception {
		signedInAsSupervisor();
		when(reviewService.getForReview(DRAFT_ID)).thenReturn(draft(IncidentDraftStatus.PENDING_REVIEW, null, Severity.LOW));
		when(reviewService.accept(eq(DRAFT_ID), any())).thenReturn(30L);

		mvc.perform(reviewForm(post("/assisted-reporting/drafts/50/accept"), "LOW"))
			.andExpect(redirectedUrl("/incidents/30"))
			.andExpect(flash().attribute("flashSuccess", "aiDraft.flash.accepted"));
		ArgumentCaptor<IncidentDraftAcceptance> acceptance = ArgumentCaptor.forClass(IncidentDraftAcceptance.class);
		verify(reviewService).accept(eq(DRAFT_ID), acceptance.capture());
		assertThat(acceptance.getValue().title()).isEqualTo("Fall from ladder");
		// 08:30 in Zagreb (UTC+1 in November)
		assertThat(acceptance.getValue().occurredAt()).isEqualTo(java.time.Instant.parse("2026-11-15T07:30:00Z"));
	}

	@Test
	void accept_highWithoutInvestigationFields_isRejectedByTheFormGroup_andCallsNothing() throws Exception {
		signedInAsSupervisor();
		when(reviewService.getForReview(DRAFT_ID)).thenReturn(draft(IncidentDraftStatus.PENDING_REVIEW, null, Severity.HIGH));

		mvc.perform(reviewForm(post("/assisted-reporting/drafts/50/accept"), "HIGH"))
			.andExpect(status().isOk())
			.andExpect(model().attributeHasFieldErrors("reviewForm", "rootCause", "witnesses", "medicalTreatment",
					"authorityNotified"))
			.andExpect(content().string(containsString("The draft could not be signed")));
		verify(reviewService, never()).accept(anyLong(), any());
	}

	@Test
	void accept_missingIncidentFields_areFieldErrors() throws Exception {
		signedInAsSupervisor();
		when(reviewService.getForReview(DRAFT_ID)).thenReturn(draft(IncidentDraftStatus.PENDING_REVIEW, null, Severity.HIGH));

		mvc.perform(post("/assisted-reporting/drafts/50/accept").with(csrf()).param("severity", "LOW"))
			.andExpect(status().isOk())
			.andExpect(model().attributeHasFieldErrors("reviewForm", "category", "immediateAction", "title",
					"occurredAt", "description"));
		verify(reviewService, never()).accept(anyLong(), any());
	}

	@Test
	void accept_serviceAr2Refusal_marksTheMissingFields() throws Exception {
		signedInAsSupervisor();
		when(reviewService.getForReview(DRAFT_ID)).thenReturn(draft(IncidentDraftStatus.PENDING_REVIEW, null, Severity.LOW));
		when(reviewService.accept(eq(DRAFT_ID), any()))
			.thenThrow(new MissingSeverityFieldsException((Long) null, List.of("rootCause")));

		mvc.perform(reviewForm(post("/assisted-reporting/drafts/50/accept"), "LOW"))
			.andExpect(status().isOk())
			.andExpect(model().attributeHasFieldErrorCode("reviewForm", "rootCause", "validation.incident.rootCause.required"));
	}

	@Test
	void accept_asAManager_is403BeforeAnyValidation() throws Exception {
		when(reviewService.getForReview(DRAFT_ID)).thenThrow(denied());

		mvc.perform(post("/assisted-reporting/drafts/50/accept").with(csrf()))
			.andExpect(status().isForbidden());
		verify(reviewService, never()).accept(anyLong(), any());
	}

	@Test
	void reject_redirectsToTheDraftList() throws Exception {
		mvc.perform(post("/assisted-reporting/drafts/50/reject").with(csrf()))
			.andExpect(redirectedUrl("/assisted-reporting/drafts"))
			.andExpect(flash().attribute("flashSuccess", "aiDraft.flash.rejected"));
		verify(reviewService).reject(DRAFT_ID);
	}

	@Test
	void reject_asAManager_is403() throws Exception {
		doThrow(denied()).when(reviewService).reject(DRAFT_ID);

		mvc.perform(post("/assisted-reporting/drafts/50/reject").with(csrf())).andExpect(status().isForbidden());
	}

}
