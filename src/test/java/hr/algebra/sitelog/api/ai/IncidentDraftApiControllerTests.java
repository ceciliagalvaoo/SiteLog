package hr.algebra.sitelog.api.ai;

import static hr.algebra.sitelog.support.TestEntities.NOW;
import static hr.algebra.sitelog.support.TestEntities.ZONE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import hr.algebra.sitelog.ai.domain.IncidentDraftStatus;
import hr.algebra.sitelog.ai.domain.ManualInputReason;
import hr.algebra.sitelog.ai.service.AiRequestLimitExceededException;
import hr.algebra.sitelog.ai.service.AiUsageToday;
import hr.algebra.sitelog.ai.service.IncidentDraftAcceptance;
import hr.algebra.sitelog.ai.service.IncidentDraftEdit;
import hr.algebra.sitelog.ai.service.IncidentDraftListItem;
import hr.algebra.sitelog.ai.service.IncidentDraftReviewService;
import hr.algebra.sitelog.ai.service.IncidentDraftService;
import hr.algebra.sitelog.ai.service.IncidentDraftView;
import hr.algebra.sitelog.common.exception.InvalidFieldException;
import hr.algebra.sitelog.common.exception.InvalidTransitionException;
import hr.algebra.sitelog.common.exception.MissingSeverityFieldsException;
import hr.algebra.sitelog.crew.service.CrewOption;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.IncidentStatus;
import hr.algebra.sitelog.incident.domain.Severity;
import hr.algebra.sitelog.incident.service.IncidentDetails;
import hr.algebra.sitelog.incident.service.IncidentService;
import hr.algebra.sitelog.support.WebSliceConfig;
import hr.algebra.sitelog.support.WebSliceTest;

/**
 * {@code /api/v1/incident-drafts}: 201 + Location, 429 / 422 / 409 / 403 ProblemDetail, the site
 * manager's save / submit / discard (V14), accept -> the incident.
 */
@WebMvcTest(IncidentDraftApiController.class)
@Import(WebSliceConfig.class)
@WithMockUser(roles = "SITE_MANAGER")
class IncidentDraftApiControllerTests extends WebSliceTest {

	static final Long DRAFT_ID = 50L;

	static final String ACCEPT_LOW = """
			{"severity":"LOW","category":"SLIP_TRIP","affectedCrewIds":[3],"immediateAction":"Stairs dried.",
			 "title":"Slip on wet stairs","description":"Worker slipped.","occurredAt":"2026-11-15T08:30:00+01:00"}""";

	@MockitoBean
	IncidentDraftService draftService;

	@MockitoBean
	IncidentDraftReviewService reviewService;

	@MockitoBean
	IncidentService incidentService;

	static IncidentDraftView draft(IncidentDraftStatus status) {
		return new IncidentDraftView(DRAFT_ID, 1L, "ZG-01", "Tower A", "Worker slipped on the wet stairs.", Severity.LOW,
				IncidentCategory.SLIP_TRIP, List.of("Elektro Novak"),
				List.of(new CrewOption(3L, "Elektro Novak", "Electrical", true)), "Stairs dried.", "No injury.", status,
				null, "Marko Kovacevic", NOW.atZone(ZONE), null, null, null,
				new IncidentDraftView.AiProposal(Severity.LOW, IncidentCategory.SLIP_TRIP, List.of("Elektro Novak"),
						"Stairs dried."),
				null, status == IncidentDraftStatus.MANAGER_REVIEW ? null : "Marko Kovacevic",
				status == IncidentDraftStatus.MANAGER_REVIEW ? null : NOW.atZone(ZONE));
	}

	static IncidentDetails incident() {
		return new IncidentDetails(30L, 1L, "ZG-01", "Tower A", null, null, NOW.atZone(ZONE), "Slip on wet stairs",
				"Worker slipped.", Severity.LOW, IncidentCategory.SLIP_TRIP, IncidentStatus.SIGNED_OFF, null, null, null,
				null, "Marko Kovacevic", "Ana Horvat", NOW.atZone(ZONE), 0L, List.of(), List.of(), List.of(), List.of());
	}

	private static AuthorizationDeniedException denied() {
		return new AuthorizationDeniedException("Access Denied", new AuthorizationDecision(false));
	}

	// ---------------------------------------------------------------- create

	@Test
	void create_is201WithTheLocationOfTheDraft() throws Exception {
		when(draftService.createFromShiftNote(eq(1L), eq("Worker slipped."), any(Locale.class)))
			.thenReturn(draft(IncidentDraftStatus.PENDING_REVIEW));

		mvc.perform(post("/api/v1/incident-drafts").with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content("{\"siteId\":1,\"shiftNote\":\"Worker slipped.\"}"))
			.andExpect(status().isCreated())
			.andExpect(header().string("Location", "http://localhost/api/v1/incident-drafts/50"))
			.andExpect(jsonPath("$.status").value("PENDING_REVIEW"))
			.andExpect(jsonPath("$.affectedCrews[0].id").value(3))
			.andExpect(jsonPath("$.incidentId").doesNotExist());
	}

	@Test
	void create_overTheCap_is429ProblemDetail() throws Exception {
		when(draftService.createFromShiftNote(any(), any(), any())).thenThrow(new AiRequestLimitExceededException(20));

		mvc.perform(post("/api/v1/incident-drafts").with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content("{\"siteId\":1,\"shiftNote\":\"x\"}"))
			.andExpect(status().isTooManyRequests())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.status").value(429))
			.andExpect(jsonPath("$.code").value(AiRequestLimitExceededException.MESSAGE_KEY))
			.andExpect(jsonPath("$.detail").value(
					"You have used all 20 AI drafts for today. Use the manual incident form or try again tomorrow."));
	}

	@Test
	void create_blankNote_is422WithTheField() throws Exception {
		when(draftService.createFromShiftNote(any(), any(), any()))
			.thenThrow(new InvalidFieldException("shiftNote", IncidentDraftService.SHIFT_NOTE_REQUIRED));

		mvc.perform(post("/api/v1/incident-drafts").with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content("{\"siteId\":1,\"shiftNote\":\"  \"}"))
			.andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.errors[0].field").value("shiftNote"));
	}

	@Test
	void create_withoutSite_is400() throws Exception {
		mvc.perform(post("/api/v1/incident-drafts").with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content("{\"shiftNote\":\"x\"}"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("siteId"));
	}

	@Test
	void create_onAnotherSite_is403() throws Exception {
		when(draftService.createFromShiftNote(any(), any(), any())).thenThrow(denied());

		mvc.perform(post("/api/v1/incident-drafts").with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content("{\"siteId\":2,\"shiftNote\":\"x\"}"))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.status").value(403));
	}

	// ---------------------------------------------------------------- read

	@Test
	void list_isTheOpenQueueByDefault_newestFirst() throws Exception {
		IncidentDraftListItem row = new IncidentDraftListItem(DRAFT_ID, 1L, "ZG-01", "Worker slipped", Severity.LOW,
				IncidentCategory.SLIP_TRIP, IncidentDraftStatus.NEEDS_MANUAL_INPUT, ManualInputReason.TIMEOUT,
				"Marko Kovacevic", NOW.atZone(ZONE));
		when(draftService.list(eq(null), eq(null), any()))
			.thenAnswer(call -> new PageImpl<>(List.of(row), call.getArgument(2, Pageable.class), 1));

		mvc.perform(get("/api/v1/incident-drafts"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.content[0].manualInputReason").value("TIMEOUT"))
			.andExpect(jsonPath("$.sort[0]").value("createdAt,DESC"));
	}

	@Test
	void get_returnsTheDraft_andUsageTheCap() throws Exception {
		when(draftService.get(DRAFT_ID)).thenReturn(draft(IncidentDraftStatus.PENDING_REVIEW));
		when(draftService.usageToday()).thenReturn(new AiUsageToday(3, 20));

		mvc.perform(get("/api/v1/incident-drafts/50")).andExpect(jsonPath("$.shiftNote").value("Worker slipped on the wet stairs."));
		mvc.perform(get("/api/v1/incident-drafts/usage"))
			.andExpect(jsonPath("$.used").value(3))
			.andExpect(jsonPath("$.remaining").value(17));
	}

	// ---------------------------------------------------------------- review

	@Test
	@WithMockUser(roles = "SAFETY_SUPERVISOR")
	void update_passesTheCorrection() throws Exception {
		when(draftService.get(DRAFT_ID)).thenReturn(draft(IncidentDraftStatus.PENDING_REVIEW));

		mvc.perform(put("/api/v1/incident-drafts/50").with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content("{\"severity\":\"MEDIUM\",\"category\":\"SLIP_TRIP\",\"affectedCrewIds\":[3],\"immediateAction\":\"Dried\"}"))
			.andExpect(status().isOk());
		ArgumentCaptor<IncidentDraftEdit> edit = ArgumentCaptor.forClass(IncidentDraftEdit.class);
		verify(reviewService).update(eq(DRAFT_ID), edit.capture());
		assertThat(edit.getValue().severity()).isEqualTo(Severity.MEDIUM);
	}

	@Test
	void update_byTheManager_passesEveryField_andAnswersTheDraftWithTheAiProposal() throws Exception {
		when(draftService.get(DRAFT_ID)).thenReturn(draft(IncidentDraftStatus.MANAGER_REVIEW));

		mvc.perform(put("/api/v1/incident-drafts/50").with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"severity":"HIGH","title":"Slip on wet stairs","occurredAt":"2026-11-15T08:30:00+01:00",
					 "rootCause":"Leaking pipe","authorityNotified":false}"""))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("MANAGER_REVIEW"))
			.andExpect(jsonPath("$.aiProposal.severity").value("LOW"))
			.andExpect(jsonPath("$.submittedByName").doesNotExist());
		ArgumentCaptor<IncidentDraftEdit> edit = ArgumentCaptor.forClass(IncidentDraftEdit.class);
		verify(reviewService).update(eq(DRAFT_ID), edit.capture());
		assertThat(edit.getValue().severity()).isEqualTo(Severity.HIGH);
		assertThat(edit.getValue().title()).isEqualTo("Slip on wet stairs");
		assertThat(edit.getValue().occurredAt()).isEqualTo(java.time.Instant.parse("2026-11-15T07:30:00Z"));
		assertThat(edit.getValue().rootCause()).isEqualTo("Leaking pipe");
		assertThat(edit.getValue().authorityNotified()).isFalse();
		assertThat(edit.getValue().category()).isNull();
	}

	@Test
	void submit_is200WithTheSentDraft() throws Exception {
		when(draftService.get(DRAFT_ID)).thenReturn(draft(IncidentDraftStatus.PENDING_REVIEW));

		mvc.perform(post("/api/v1/incident-drafts/50/submit").with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content(ACCEPT_LOW))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("PENDING_REVIEW"))
			.andExpect(jsonPath("$.submittedByName").value("Marko Kovacevic"));
		ArgumentCaptor<IncidentDraftEdit> edit = ArgumentCaptor.forClass(IncidentDraftEdit.class);
		verify(reviewService).submit(eq(DRAFT_ID), edit.capture());
		assertThat(edit.getValue().title()).isEqualTo("Slip on wet stairs");
	}

	@Test
	void submit_withoutBody_sendsTheStoredValues() throws Exception {
		when(draftService.get(DRAFT_ID)).thenReturn(draft(IncidentDraftStatus.PENDING_REVIEW));

		mvc.perform(post("/api/v1/incident-drafts/50/submit").with(csrf())).andExpect(status().isOk());
		verify(reviewService).submit(DRAFT_ID, null);
	}

	@Test
	void submit_highWithoutTheAr2Fields_is422ListingThem() throws Exception {
		doThrow(new MissingSeverityFieldsException("incident draft 50", List.of("rootCause", "witnesses")))
			.when(reviewService).submit(eq(DRAFT_ID), any());

		mvc.perform(post("/api/v1/incident-drafts/50/submit").with(csrf()))
			.andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.errors[0].field").value("rootCause"));
	}

	@Test
	void submit_alreadySent_is409() throws Exception {
		doThrow(new InvalidTransitionException(IncidentDraftReviewService.ALREADY_SENT, "x")).when(reviewService)
			.submit(eq(DRAFT_ID), any());

		mvc.perform(post("/api/v1/incident-drafts/50/submit").with(csrf()))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value(IncidentDraftReviewService.ALREADY_SENT));
	}

	@Test
	void submitOrDiscard_ofAnotherSitesDraft_is403() throws Exception {
		doThrow(denied()).when(reviewService).submit(eq(DRAFT_ID), any());
		doThrow(denied()).when(reviewService).discard(DRAFT_ID);

		mvc.perform(post("/api/v1/incident-drafts/50/submit").with(csrf())).andExpect(status().isForbidden());
		mvc.perform(post("/api/v1/incident-drafts/50/discard").with(csrf())).andExpect(status().isForbidden());
	}

	@Test
	void discard_is200WithTheDiscardedDraft() throws Exception {
		when(draftService.get(DRAFT_ID)).thenReturn(draft(IncidentDraftStatus.DISCARDED));

		mvc.perform(post("/api/v1/incident-drafts/50/discard").with(csrf()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("DISCARDED"));
		verify(reviewService).discard(DRAFT_ID);
	}

	@Test
	@WithMockUser(roles = "SAFETY_SUPERVISOR")
	void accept_ofAnUnsentDraft_is403() throws Exception {
		when(reviewService.accept(eq(DRAFT_ID), any())).thenThrow(denied());

		mvc.perform(post("/api/v1/incident-drafts/50/accept").with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content(ACCEPT_LOW))
			.andExpect(status().isForbidden());
	}

	@Test
	void update_ofAnotherSitesDraft_is403() throws Exception {
		doThrow(denied()).when(reviewService).update(eq(DRAFT_ID), any());

		mvc.perform(put("/api/v1/incident-drafts/50").with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{}"))
			.andExpect(status().isForbidden());
	}

	@Test
	@WithMockUser(roles = "SAFETY_SUPERVISOR")
	void reject_ofADecidedDraft_is409() throws Exception {
		doThrow(new InvalidTransitionException("aiDraft.flash.alreadyDecided", "x")).when(reviewService).reject(DRAFT_ID);

		mvc.perform(post("/api/v1/incident-drafts/50/reject").with(csrf()))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("aiDraft.flash.alreadyDecided"));
	}

	@Test
	@WithMockUser(roles = "SAFETY_SUPERVISOR")
	void accept_is201WithTheLocationOfTheNewIncident_andTheIncidentInTheBody() throws Exception {
		when(reviewService.accept(eq(DRAFT_ID), any())).thenReturn(30L);
		when(incidentService.getDetail(30L)).thenReturn(incident());

		mvc.perform(post("/api/v1/incident-drafts/50/accept").with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content(ACCEPT_LOW))
			.andExpect(status().isCreated())
			.andExpect(header().string("Location", "http://localhost/api/v1/incidents/30"))
			.andExpect(jsonPath("$.status").value("SIGNED_OFF"));
		ArgumentCaptor<IncidentDraftAcceptance> acceptance = ArgumentCaptor.forClass(IncidentDraftAcceptance.class);
		verify(reviewService).accept(eq(DRAFT_ID), acceptance.capture());
		assertThat(acceptance.getValue().occurredAt()).isEqualTo(java.time.Instant.parse("2026-11-15T07:30:00Z"));
	}

	@Test
	@WithMockUser(roles = "SAFETY_SUPERVISOR")
	void accept_highWithoutTheAr2Fields_is422ListingThem() throws Exception {
		when(reviewService.accept(eq(DRAFT_ID), any()))
			.thenThrow(new MissingSeverityFieldsException((Long) null, List.of("rootCause", "witnesses")));

		mvc.perform(post("/api/v1/incident-drafts/50/accept").with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content(ACCEPT_LOW.replace("\"LOW\"", "\"HIGH\"")))
			.andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.errors[0].field").value("rootCause"))
			.andExpect(jsonPath("$.errors[1].field").value("witnesses"));
	}

	@Test
	@WithMockUser(roles = "SAFETY_SUPERVISOR")
	void accept_withoutTitle_is400() throws Exception {
		mvc.perform(post("/api/v1/incident-drafts/50/accept").with(csrf()).contentType(MediaType.APPLICATION_JSON)
			.content(ACCEPT_LOW.replace("\"Slip on wet stairs\"", "\"\"")))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("title"));
	}

}
