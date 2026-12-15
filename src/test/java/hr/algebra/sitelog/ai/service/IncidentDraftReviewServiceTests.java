package hr.algebra.sitelog.ai.service;

import static hr.algebra.sitelog.support.TestEntities.NOW;
import static hr.algebra.sitelog.support.TestEntities.crew;
import static hr.algebra.sitelog.support.TestEntities.manager;
import static hr.algebra.sitelog.support.TestEntities.site;
import static hr.algebra.sitelog.support.TestEntities.user;
import static hr.algebra.sitelog.support.TestEntities.withId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import hr.algebra.sitelog.ai.domain.IncidentDraft;
import hr.algebra.sitelog.ai.domain.IncidentDraftStatus;
import hr.algebra.sitelog.ai.domain.ManualInputReason;
import hr.algebra.sitelog.ai.repository.IncidentDraftRepository;
import hr.algebra.sitelog.common.exception.InvalidFieldException;
import hr.algebra.sitelog.common.exception.InvalidTransitionException;
import hr.algebra.sitelog.common.exception.MissingSeverityFieldsException;
import hr.algebra.sitelog.common.exception.NotFoundException;
import hr.algebra.sitelog.crew.domain.Crew;
import hr.algebra.sitelog.crew.repository.CrewRepository;
import hr.algebra.sitelog.dailylog.repository.DailyLogRepository;
import hr.algebra.sitelog.incident.domain.Incident;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;
import hr.algebra.sitelog.incident.repository.IncidentRepository;
import hr.algebra.sitelog.incident.service.IncidentCommand;
import hr.algebra.sitelog.incident.service.IncidentService;
import hr.algebra.sitelog.notification.domain.NotificationType;
import hr.algebra.sitelog.notification.service.NotificationPublisher;
import hr.algebra.sitelog.site.domain.Site;
import hr.algebra.sitelog.support.TestEntities;
import hr.algebra.sitelog.user.domain.AppUser;
import hr.algebra.sitelog.user.domain.RoleName;
import hr.algebra.sitelog.user.repository.AppUserRepository;
import hr.algebra.sitelog.user.service.CurrentUser;
import hr.algebra.sitelog.user.service.CurrentUserProvider;

/**
 * The two human reviews of a draft (V14). The site manager: save, send (the rules of signing,
 * incl. AR2), discard. The supervisor: edit, reject, sign. The incident is created only by
 * {@code accept}, only through {@link IncidentService#createSignedOffFromDraft} (the AR2 rules),
 * and only from the values the supervisor signed; a refusal leaves the draft open. A draft in the
 * wrong hands is a 409.
 */
@ExtendWith(MockitoExtension.class)
class IncidentDraftReviewServiceTests {

	static final Long DRAFT_ID = 50L;

	static final Long SITE_ID = 1L;

	static final Long INCIDENT_ID = 30L;

	@Mock
	IncidentDraftRepository drafts;

	@Mock
	CrewRepository crews;

	@Mock
	IncidentRepository incidents;

	@Mock
	AppUserRepository users;

	@Mock
	IncidentService incidentService;

	@Mock
	CurrentUserProvider currentUser;

	@Mock
	IncidentDraftService draftService;

	@Mock
	DailyLogRepository dailyLogs;

	@Mock
	NotificationPublisher notifications;

	IncidentDraftReviewService service;

	AppUser manager = manager(7L);

	AppUser supervisor = user(9L, "Ana Horvat", RoleName.SAFETY_SUPERVISOR, true);

	Site site = site(SITE_ID, "ZG-01", manager);

	Crew novak = crew(3L, "Elektro Novak", true);

	@BeforeEach
	void setUp() {
		service = new IncidentDraftReviewService(drafts, crews, dailyLogs, incidents, users, incidentService,
				currentUser, draftService, notifications, TestEntities.fixedClock());
		signedInAsSupervisor();
		lenient().when(users.getReferenceById(9L)).thenReturn(supervisor);
		lenient().when(users.getReferenceById(7L)).thenReturn(manager);
	}

	private void signedInAsSupervisor() {
		lenient().when(currentUser.currentUserId()).thenReturn(9L);
		lenient().when(currentUser.currentUser())
			.thenReturn(new CurrentUser(9L, "s@sitelog.test", "Ana Horvat", RoleName.SAFETY_SUPERVISOR));
	}

	private void signedInAsManager() {
		lenient().when(currentUser.currentUserId()).thenReturn(7L);
		lenient().when(currentUser.currentUser())
			.thenReturn(new CurrentUser(7L, "m@sitelog.test", manager.getFullName(), RoleName.SITE_MANAGER));
	}

	private IncidentDraft stored(IncidentDraftStatus status) {
		IncidentDraft draft = withId(new IncidentDraft(site, "Worker of Elektro Novak fell from the ladder.", manager,
				NOW.minusSeconds(3600)), DRAFT_ID);
		switch (status) {
			case MANAGER_REVIEW -> draft.recordAiProposal(Severity.HIGH, IncidentCategory.FALL_FROM_HEIGHT,
					List.of("Elektro Novak"), "First aid given.", "Fall with injury.", null);
			case PENDING_REVIEW -> {
				draft.recordAiProposal(Severity.HIGH, IncidentCategory.FALL_FROM_HEIGHT, List.of("Elektro Novak"),
						"First aid given.", "Fall with injury.", null);
				draft.submit(manager, NOW.minusSeconds(1800));
			}
			case NEEDS_MANUAL_INPUT -> {
				draft.recordAiProposal(null, null, List.of(), null, null, ManualInputReason.TIMEOUT);
				draft.submit(manager, NOW.minusSeconds(1800));
				draft.refreshSupervisorStatus();
			}
			case REJECTED -> {
				draft.submit(manager, NOW.minusSeconds(1800));
				draft.markRejected(supervisor, NOW);
			}
			case ACCEPTED -> {
				draft.submit(manager, NOW.minusSeconds(1800));
				draft.markAccepted(withId(new Incident(site, NOW, "t", "d", Severity.LOW, IncidentCategory.OTHER,
						manager), 99L), supervisor, NOW);
			}
			case DISCARDED -> draft.discard(manager, NOW);
		}
		lenient().when(drafts.findForReviewById(DRAFT_ID)).thenReturn(Optional.of(draft));
		return draft;
	}

	private static IncidentDraftAcceptance acceptance(Severity severity, boolean ar2Fields) {
		return new IncidentDraftAcceptance(severity, IncidentCategory.FALL_FROM_HEIGHT, List.of(3L),
				"First aid given.", "Fall from ladder", "Worker fell from the ladder.", NOW.minusSeconds(7200), null,
				ar2Fields ? "Ladder not secured" : null, ar2Fields ? "Ivan" : null, ar2Fields ? "First aid" : null,
				ar2Fields ? Boolean.TRUE : null);
	}

	// ------------------------------------------------------------------ update ("Save draft")

	@Test
	void update_completeCorrection_makesTheDraftPendingReview_andKeepsTheRationaleAndTheAiReason() {
		IncidentDraft draft = stored(IncidentDraftStatus.NEEDS_MANUAL_INPUT);
		when(crews.findAllById(any())).thenReturn(List.of(novak));

		service.update(DRAFT_ID, IncidentDraftEdit.proposal(Severity.MEDIUM, IncidentCategory.SLIP_TRIP, List.of(3L),
				"  Area dried. "));

		assertThat(draft.getStatus()).isEqualTo(IncidentDraftStatus.PENDING_REVIEW);
		// the reason is a fact about the AI's answer: kept (V14)
		assertThat(draft.getManualInputReason()).isEqualTo(ManualInputReason.TIMEOUT);
		assertThat(draft.getAiSeverity()).isNull();
		assertThat(draft.getSeverity()).isEqualTo(Severity.MEDIUM);
		assertThat(draft.getAffectedCrewNames()).containsExactly("Elektro Novak");
		assertThat(draft.getImmediateAction()).isEqualTo("Area dried.");
		assertThat(draft.getIncident()).isNull();
		verifyNoInteractions(incidentService);
	}

	@Test
	void update_incompleteCorrection_staysNeedsManualInput_withTheOriginalReason() {
		IncidentDraft draft = stored(IncidentDraftStatus.NEEDS_MANUAL_INPUT);

		service.update(DRAFT_ID, IncidentDraftEdit.proposal(Severity.LOW, null, List.of(), null));

		assertThat(draft.getStatus()).isEqualTo(IncidentDraftStatus.NEEDS_MANUAL_INPUT);
		assertThat(draft.getManualInputReason()).isEqualTo(ManualInputReason.TIMEOUT);
		assertThat(draft.getSeverity()).isEqualTo(Severity.LOW);
	}

	@Test
	void update_clearingAFieldOfAPendingDraft_makesItNeedsManualInput_incompleteOutput() {
		IncidentDraft draft = stored(IncidentDraftStatus.PENDING_REVIEW);

		service.update(DRAFT_ID, IncidentDraftEdit.proposal(Severity.HIGH, IncidentCategory.FALL_FROM_HEIGHT, List.of(), " "));

		assertThat(draft.getStatus()).isEqualTo(IncidentDraftStatus.NEEDS_MANUAL_INPUT);
		assertThat(draft.getManualInputReason()).isEqualTo(ManualInputReason.INCOMPLETE_OUTPUT);
	}

	@Test
	void update_withAnUnknownOrNewlyChosenInactiveCrew_isAFieldError() {
		stored(IncidentDraftStatus.PENDING_REVIEW);
		when(crews.findAllById(any())).thenReturn(List.of(crew(4L, "Old crew", false)));

		assertThatThrownBy(() -> service.update(DRAFT_ID,
				IncidentDraftEdit.proposal(Severity.LOW, IncidentCategory.OTHER, List.of(4L, 5L), "x")))
			.isInstanceOfSatisfying(InvalidFieldException.class, e -> {
				assertThat(e.getField()).isEqualTo("affectedCrewIds");
				assertThat(e.getMessageKey()).isEqualTo(IncidentDraftReviewService.CREWS_INVALID);
			});
	}

	@Test
	void update_keepsACrewTheDraftAlreadyNamed_evenIfDeactivatedSince() {
		IncidentDraft draft = stored(IncidentDraftStatus.PENDING_REVIEW);
		when(crews.findAllById(any())).thenReturn(List.of(crew(3L, "Elektro Novak", false)));

		service.update(DRAFT_ID, IncidentDraftEdit.proposal(Severity.HIGH, IncidentCategory.FALL_FROM_HEIGHT, List.of(3L),
				"First aid given."));

		assertThat(draft.getAffectedCrewNames()).containsExactly("Elektro Novak");
	}

	@Test
	void update_ofADecidedDraft_isAConflict() {
		stored(IncidentDraftStatus.REJECTED);

		assertThatThrownBy(() -> service.update(DRAFT_ID, IncidentDraftEdit.proposal(null, null, List.of(), null)))
			.isInstanceOfSatisfying(InvalidTransitionException.class,
					e -> assertThat(e.getMessageKey()).isEqualTo(IncidentDraftReviewService.ALREADY_DECIDED));
	}

	@Test
	void unknownDraft_isNotFound() {
		when(drafts.findForReviewById(DRAFT_ID)).thenReturn(Optional.empty());

		assertThatThrownBy(() -> service.reject(DRAFT_ID)).isInstanceOf(NotFoundException.class);
	}

	// ------------------------------------------------------------------ reject

	@Test
	void reject_marksTheDraftRejectedByTheSupervisor_andCreatesNoIncident() {
		IncidentDraft draft = stored(IncidentDraftStatus.PENDING_REVIEW);

		service.reject(DRAFT_ID);

		assertThat(draft.getStatus()).isEqualTo(IncidentDraftStatus.REJECTED);
		assertThat(draft.getReviewedBy()).isSameAs(supervisor);
		assertThat(draft.getReviewedAt()).isEqualTo(NOW);
		assertThat(draft.getIncident()).isNull();
		verifyNoInteractions(incidentService);
	}

	@Test
	void reject_ofAnAcceptedDraft_isAConflict() {
		stored(IncidentDraftStatus.ACCEPTED);

		assertThatThrownBy(() -> service.reject(DRAFT_ID)).isInstanceOf(InvalidTransitionException.class);
	}

	// ------------------------------------------------------------------ accept ("Sign and create incident")

	@Test
	void accept_createsTheIncidentThroughTheAr2Rules_fromTheSignedValues_andMarksTheDraftAccepted() {
		IncidentDraft draft = stored(IncidentDraftStatus.PENDING_REVIEW);
		when(crews.findAllById(any())).thenReturn(List.of(novak));
		Incident created = withId(new Incident(site, NOW, "Fall from ladder", "d", Severity.CRITICAL,
				IncidentCategory.FALL_FROM_HEIGHT, manager), INCIDENT_ID);
		when(incidentService.createSignedOffFromDraft(eq(SITE_ID), eq(7L), any())).thenReturn(INCIDENT_ID);
		when(incidents.getReferenceById(INCIDENT_ID)).thenReturn(created);

		Long id = service.accept(DRAFT_ID, acceptance(Severity.CRITICAL, true));

		assertThat(id).isEqualTo(INCIDENT_ID);
		ArgumentCaptor<IncidentCommand> command = ArgumentCaptor.forClass(IncidentCommand.class);
		verify(incidentService).createSignedOffFromDraft(eq(SITE_ID), eq(7L), command.capture());
		assertThat(command.getValue().severity()).isEqualTo(Severity.CRITICAL);
		assertThat(command.getValue().title()).isEqualTo("Fall from ladder");
		assertThat(command.getValue().affectedCrewIds()).containsExactly(3L);
		assertThat(command.getValue().rootCause()).isEqualTo("Ladder not secured");
		assertThat(draft.getStatus()).isEqualTo(IncidentDraftStatus.ACCEPTED);
		assertThat(draft.getIncident()).isSameAs(created);
		assertThat(draft.getReviewedBy()).isSameAs(supervisor);
		// the draft records what was signed, not only what the model proposed
		assertThat(draft.getSeverity()).isEqualTo(Severity.CRITICAL);
	}

	@Test
	void accept_highWithoutTheAr2Fields_propagatesThe422_andTheDraftIsNotAccepted() {
		IncidentDraft draft = stored(IncidentDraftStatus.PENDING_REVIEW);
		when(crews.findAllById(any())).thenReturn(List.of(novak));
		when(incidentService.createSignedOffFromDraft(anyLong(), anyLong(), any()))
			.thenThrow(new MissingSeverityFieldsException((Long) null, List.of("rootCause", "witnesses")));

		assertThatThrownBy(() -> service.accept(DRAFT_ID, acceptance(Severity.HIGH, false)))
			.isInstanceOf(MissingSeverityFieldsException.class);

		assertThat(draft.getStatus()).isNotEqualTo(IncidentDraftStatus.ACCEPTED);
		assertThat(draft.getIncident()).isNull();
	}

	@Test
	void accept_withoutTitle_isAFieldError_beforeAnyIncident() {
		stored(IncidentDraftStatus.PENDING_REVIEW);
		IncidentDraftAcceptance noTitle = new IncidentDraftAcceptance(Severity.LOW, IncidentCategory.OTHER, List.of(),
				"None", " ", "d", NOW, null, null, null, null, null);

		assertThatThrownBy(() -> service.accept(DRAFT_ID, noTitle))
			.isInstanceOfSatisfying(InvalidFieldException.class, e -> assertThat(e.getField()).isEqualTo("title"));
		verifyNoInteractions(incidentService);
	}

	@Test
	void accept_withoutImmediateActionOrSeverity_isAFieldError() {
		stored(IncidentDraftStatus.NEEDS_MANUAL_INPUT);
		Instant at = NOW.minusSeconds(60);

		assertThatThrownBy(() -> service.accept(DRAFT_ID, new IncidentDraftAcceptance(null, IncidentCategory.OTHER,
				List.of(), "None", "t", "d", at, null, null, null, null, null)))
			.isInstanceOfSatisfying(InvalidFieldException.class, e -> assertThat(e.getField()).isEqualTo("severity"));
		assertThatThrownBy(() -> service.accept(DRAFT_ID, new IncidentDraftAcceptance(Severity.LOW,
				IncidentCategory.OTHER, List.of(), null, "t", "d", at, null, null, null, null, null)))
			.isInstanceOfSatisfying(InvalidFieldException.class,
					e -> assertThat(e.getField()).isEqualTo("immediateAction"));
		verifyNoInteractions(incidentService);
	}

	@Test
	void accept_ofADecidedDraft_isAConflict_andCreatesNoSecondIncident() {
		stored(IncidentDraftStatus.ACCEPTED);

		assertThatThrownBy(() -> service.accept(DRAFT_ID, acceptance(Severity.LOW, false)))
			.isInstanceOf(InvalidTransitionException.class);
		verifyNoInteractions(incidentService);
	}

	// ------------------------------------------------------------------ getForReview

	@Test
	void getForReview_ofADecidedDraft_isAConflict() {
		when(draftService.get(DRAFT_ID)).thenReturn(view(IncidentDraftStatus.ACCEPTED));

		assertThatThrownBy(() -> service.getForReview(DRAFT_ID)).isInstanceOf(InvalidTransitionException.class);
	}

	@Test
	void getForReview_ofAnUnsentDraft_isNotSent() {
		when(draftService.get(DRAFT_ID)).thenReturn(view(IncidentDraftStatus.MANAGER_REVIEW));

		assertThatThrownBy(() -> service.getForReview(DRAFT_ID)).isInstanceOfSatisfying(InvalidTransitionException.class,
				e -> assertThat(e.getMessageKey()).isEqualTo(IncidentDraftReviewService.NOT_SENT));
	}

	@Test
	void getForManager_ofASentDraft_isAlreadySent_andOfAnUnsentOne_isTheDraft() {
		when(draftService.get(DRAFT_ID)).thenReturn(view(IncidentDraftStatus.PENDING_REVIEW),
				view(IncidentDraftStatus.MANAGER_REVIEW));

		assertThatThrownBy(() -> service.getForManager(DRAFT_ID)).isInstanceOfSatisfying(
				InvalidTransitionException.class,
				e -> assertThat(e.getMessageKey()).isEqualTo(IncidentDraftReviewService.ALREADY_SENT));
		assertThat(service.getForManager(DRAFT_ID).status()).isEqualTo(IncidentDraftStatus.MANAGER_REVIEW);
	}

	@Test
	void getForUpdate_followsTheRoleOfTheCaller() {
		when(draftService.get(DRAFT_ID)).thenReturn(view(IncidentDraftStatus.MANAGER_REVIEW));
		assertThatThrownBy(() -> service.getForUpdate(DRAFT_ID)).isInstanceOf(InvalidTransitionException.class);

		signedInAsManager();
		assertThat(service.getForUpdate(DRAFT_ID).id()).isEqualTo(DRAFT_ID);
	}

	private static IncidentDraftView view(IncidentDraftStatus status) {
		return new IncidentDraftView(DRAFT_ID, SITE_ID, "ZG-01", "Tower A", "note", Severity.LOW,
				IncidentCategory.OTHER, List.of(), List.of(), "None", null, status, null, "Marko Kovacevic",
				NOW.atZone(TestEntities.ZONE), null, null, null, null, null, null, null);
	}

	// ------------------------------------------------------------------ site manager (V14)

	private static IncidentDraftEdit complete(Severity severity, boolean ar2Fields, Instant occurredAt) {
		return new IncidentDraftEdit(severity, IncidentCategory.FALL_FROM_HEIGHT, List.of(3L), "First aid given.",
				"Fall from ladder", "Worker fell from the ladder.", occurredAt, null,
				ar2Fields ? "Ladder not secured" : null, ar2Fields ? "Ivan" : null, ar2Fields ? "First aid" : null,
				ar2Fields ? Boolean.TRUE : null);
	}

	@Test
	void managerUpdate_storesEveryValue_keepsTheAiProposal_andStaysWithTheManager() {
		signedInAsManager();
		IncidentDraft draft = stored(IncidentDraftStatus.MANAGER_REVIEW);
		when(crews.findAllById(any())).thenReturn(List.of(novak));

		service.update(DRAFT_ID, new IncidentDraftEdit(Severity.MEDIUM, null, List.of(3L), null, " Fall ", null, null,
				null, "Ladder", null, null, null));

		assertThat(draft.getStatus()).isEqualTo(IncidentDraftStatus.MANAGER_REVIEW);
		assertThat(draft.getSeverity()).isEqualTo(Severity.MEDIUM);
		assertThat(draft.getCategory()).isNull();
		assertThat(draft.getTitle()).isEqualTo("Fall");
		assertThat(draft.getRootCause()).isEqualTo("Ladder");
		assertThat(draft.getAiSeverity()).isEqualTo(Severity.HIGH);
		assertThat(draft.getAiCategory()).isEqualTo(IncidentCategory.FALL_FROM_HEIGHT);
		assertThat(draft.getAiImmediateAction()).isEqualTo("First aid given.");
		verifyNoInteractions(notifications, incidentService);
	}

	@Test
	void managerUpdate_ofASentDraft_isAlreadySent() {
		signedInAsManager();
		stored(IncidentDraftStatus.PENDING_REVIEW);

		assertThatThrownBy(() -> service.update(DRAFT_ID, IncidentDraftEdit.proposal(null, null, List.of(), null)))
			.isInstanceOfSatisfying(InvalidTransitionException.class,
					e -> assertThat(e.getMessageKey()).isEqualTo(IncidentDraftReviewService.ALREADY_SENT));
	}

	@Test
	void supervisorUpdate_ofAnUnsentDraft_isNotSent() {
		stored(IncidentDraftStatus.MANAGER_REVIEW);

		assertThatThrownBy(() -> service.update(DRAFT_ID, IncidentDraftEdit.proposal(null, null, List.of(), null)))
			.isInstanceOfSatisfying(InvalidTransitionException.class,
					e -> assertThat(e.getMessageKey()).isEqualTo(IncidentDraftReviewService.NOT_SENT));
	}

	@Test
	void update_withADailyLogOfAnotherSite_isAFieldError() {
		signedInAsManager();
		stored(IncidentDraftStatus.MANAGER_REVIEW);
		when(dailyLogs.existsByIdAndSite_Id(77L, SITE_ID)).thenReturn(false);

		assertThatThrownBy(() -> service.update(DRAFT_ID, new IncidentDraftEdit(null, null, List.of(), null, null, null,
				null, 77L, null, null, null, null)))
			.isInstanceOfSatisfying(InvalidFieldException.class, e -> assertThat(e.getField()).isEqualTo("dailyLogId"));
	}

	@Test
	void submit_complete_sendsTheDraft_recordsTheSender_andNotifiesTheSupervisors() {
		signedInAsManager();
		IncidentDraft draft = stored(IncidentDraftStatus.MANAGER_REVIEW);
		when(crews.findAllById(any())).thenReturn(List.of(novak));
		when(dailyLogs.existsByIdAndSite_Id(5L, SITE_ID)).thenReturn(true);
		IncidentDraftEdit edit = new IncidentDraftEdit(Severity.CRITICAL, IncidentCategory.FALL_FROM_HEIGHT,
				List.of(3L), "Ambulance called.", "Fall from ladder", "Worker fell.", NOW.minusSeconds(7200), 5L,
				"Ladder not secured", "Ivan", "Hospital", true);

		service.submit(DRAFT_ID, edit);

		assertThat(draft.getStatus()).isEqualTo(IncidentDraftStatus.PENDING_REVIEW);
		assertThat(draft.getSubmittedBy()).isSameAs(manager);
		assertThat(draft.getSubmittedAt()).isEqualTo(NOW);
		assertThat(draft.getSeverity()).isEqualTo(Severity.CRITICAL);
		assertThat(draft.getAiSeverity()).isEqualTo(Severity.HIGH);
		assertThat(draft.getDailyLogId()).isEqualTo(5L);
		assertThat(draft.getIncident()).isNull();
		verify(notifications).notifyRole(RoleName.SAFETY_SUPERVISOR, NotificationType.AI_DRAFT_SUBMITTED,
				"/assisted-reporting/drafts/" + DRAFT_ID, "ZG-01", manager.getFullName());
		verifyNoInteractions(incidentService);
	}

	@Test
	void submit_highWithoutTheInvestigationFields_isTheIncidentFormRule_andNothingIsSent() {
		signedInAsManager();
		IncidentDraft draft = stored(IncidentDraftStatus.MANAGER_REVIEW);
		when(crews.findAllById(any())).thenReturn(List.of(novak));

		assertThatThrownBy(() -> service.submit(DRAFT_ID, complete(Severity.HIGH, false, NOW.minusSeconds(60))))
			.isInstanceOfSatisfying(MissingSeverityFieldsException.class, e -> assertThat(e.getFields())
				.containsExactly("rootCause", "witnesses", "medicalTreatment", "authorityNotified"));
		assertThat(draft.getSubmittedBy()).isNull();
		verifyNoInteractions(notifications);
	}

	@Test
	void submit_lowWithoutTheInvestigationFields_isSent() {
		signedInAsManager();
		IncidentDraft draft = stored(IncidentDraftStatus.MANAGER_REVIEW);
		when(crews.findAllById(any())).thenReturn(List.of(novak));

		service.submit(DRAFT_ID, complete(Severity.LOW, false, NOW.minusSeconds(60)));

		assertThat(draft.getStatus()).isEqualTo(IncidentDraftStatus.PENDING_REVIEW);
	}

	@Test
	void submit_withoutTitle_orInTheFuture_isAFieldError() {
		signedInAsManager();
		stored(IncidentDraftStatus.MANAGER_REVIEW);
		when(crews.findAllById(any())).thenReturn(List.of(novak));

		assertThatThrownBy(() -> service.submit(DRAFT_ID, IncidentDraftEdit.proposal(Severity.LOW,
				IncidentCategory.OTHER, List.of(), "None")))
			.isInstanceOfSatisfying(InvalidFieldException.class, e -> assertThat(e.getField()).isEqualTo("title"));
		assertThatThrownBy(() -> service.submit(DRAFT_ID, complete(Severity.LOW, false, NOW.plusSeconds(3600))))
			.isInstanceOfSatisfying(InvalidFieldException.class, e -> {
				assertThat(e.getField()).isEqualTo("occurredAt");
				assertThat(e.getMessageKey()).isEqualTo(IncidentService.OCCURRED_FUTURE);
			});
		verifyNoInteractions(notifications);
	}

	@Test
	void submit_outsideTheSitePeriod_isAFieldError_andNothingIsSent() {
		signedInAsManager();
		IncidentDraft draft = stored(IncidentDraftStatus.MANAGER_REVIEW);
		when(crews.findAllById(any())).thenReturn(List.of(novak));
		LocalDate day = LocalDate.ofInstant(NOW, TestEntities.fixedClock().getZone());

		site.setStartDate(day.plusDays(1));
		assertThatThrownBy(() -> service.submit(DRAFT_ID, complete(Severity.LOW, false, NOW.minusSeconds(60))))
			.isInstanceOfSatisfying(InvalidFieldException.class,
					e -> assertThat(e.getMessageKey()).isEqualTo(IncidentService.OCCURRED_BEFORE_SITE_START));

		site.setStartDate(day.minusDays(30));
		site.setEndDate(day.minusDays(1));
		assertThatThrownBy(() -> service.submit(DRAFT_ID, complete(Severity.LOW, false, NOW.minusSeconds(60))))
			.isInstanceOfSatisfying(InvalidFieldException.class,
					e -> assertThat(e.getMessageKey()).isEqualTo(IncidentService.OCCURRED_AFTER_SITE_END));
		assertThat(draft.getSubmittedBy()).isNull();
		verifyNoInteractions(notifications);
	}

	@Test
	void submit_withoutBody_sendsTheStoredValues() {
		signedInAsManager();
		IncidentDraft draft = stored(IncidentDraftStatus.MANAGER_REVIEW);
		when(crews.findAllById(any())).thenReturn(List.of(novak));
		service.update(DRAFT_ID, complete(Severity.LOW, false, NOW.minusSeconds(60)));

		service.submit(DRAFT_ID, null);

		assertThat(draft.getStatus()).isEqualTo(IncidentDraftStatus.PENDING_REVIEW);
		assertThat(draft.getTitle()).isEqualTo("Fall from ladder");
	}

	@Test
	void submit_twice_theSecondIsAlreadySent_andNotifiesOnce() {
		signedInAsManager();
		stored(IncidentDraftStatus.MANAGER_REVIEW);
		when(crews.findAllById(any())).thenReturn(List.of(novak));
		service.submit(DRAFT_ID, complete(Severity.LOW, false, NOW.minusSeconds(60)));

		assertThatThrownBy(() -> service.submit(DRAFT_ID, complete(Severity.LOW, false, NOW.minusSeconds(60))))
			.isInstanceOfSatisfying(InvalidTransitionException.class,
					e -> assertThat(e.getMessageKey()).isEqualTo(IncidentDraftReviewService.ALREADY_SENT));
		verify(notifications).notifyRole(any(), any(), any(), any(), any());
	}

	@Test
	void discard_closesTheUnsentDraft_byTheManager() {
		signedInAsManager();
		IncidentDraft draft = stored(IncidentDraftStatus.MANAGER_REVIEW);

		service.discard(DRAFT_ID);

		assertThat(draft.getStatus()).isEqualTo(IncidentDraftStatus.DISCARDED);
		assertThat(draft.getReviewedBy()).isSameAs(manager);
		assertThat(draft.getReviewedAt()).isEqualTo(NOW);
		assertThat(draft.getSubmittedBy()).isNull();
		verifyNoInteractions(notifications, incidentService);
	}

	@Test
	void discard_ofASentOrClosedDraft_isAConflict() {
		signedInAsManager();
		stored(IncidentDraftStatus.PENDING_REVIEW);
		assertThatThrownBy(() -> service.discard(DRAFT_ID)).isInstanceOfSatisfying(InvalidTransitionException.class,
				e -> assertThat(e.getMessageKey()).isEqualTo(IncidentDraftReviewService.ALREADY_SENT));

		stored(IncidentDraftStatus.DISCARDED);
		assertThatThrownBy(() -> service.discard(DRAFT_ID)).isInstanceOfSatisfying(InvalidTransitionException.class,
				e -> assertThat(e.getMessageKey()).isEqualTo(IncidentDraftReviewService.ALREADY_DECIDED));
	}

	@Test
	void rejectAndAccept_ofAnUnsentDraft_areNotSent_andCreateNoIncident() {
		stored(IncidentDraftStatus.MANAGER_REVIEW);

		assertThatThrownBy(() -> service.reject(DRAFT_ID)).isInstanceOf(InvalidTransitionException.class);
		assertThatThrownBy(() -> service.accept(DRAFT_ID, acceptance(Severity.LOW, false)))
			.isInstanceOfSatisfying(InvalidTransitionException.class,
					e -> assertThat(e.getMessageKey()).isEqualTo(IncidentDraftReviewService.NOT_SENT));
		verifyNoInteractions(incidentService);
	}

}
