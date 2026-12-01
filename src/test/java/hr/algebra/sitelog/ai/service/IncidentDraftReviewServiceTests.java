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
import hr.algebra.sitelog.incident.domain.Incident;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;
import hr.algebra.sitelog.incident.repository.IncidentRepository;
import hr.algebra.sitelog.incident.service.IncidentCommand;
import hr.algebra.sitelog.incident.service.IncidentService;
import hr.algebra.sitelog.site.domain.Site;
import hr.algebra.sitelog.support.TestEntities;
import hr.algebra.sitelog.user.domain.AppUser;
import hr.algebra.sitelog.user.domain.RoleName;
import hr.algebra.sitelog.user.repository.AppUserRepository;
import hr.algebra.sitelog.user.service.CurrentUserProvider;

/**
 * The supervisor's review of a draft: edit, reject, sign. The incident is created only by
 * {@code accept}, only through {@link IncidentService#createSignedOffFromDraft} (the AR2 rules),
 * and only from the values the supervisor signed; a refusal leaves the draft open.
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

	IncidentDraftReviewService service;

	AppUser manager = manager(7L);

	AppUser supervisor = user(9L, "Ana Horvat", RoleName.SAFETY_SUPERVISOR, true);

	Site site = site(SITE_ID, "ZG-01", manager);

	Crew novak = crew(3L, "Elektro Novak", true);

	@BeforeEach
	void setUp() {
		service = new IncidentDraftReviewService(drafts, crews, incidents, users, incidentService, currentUser,
				draftService, TestEntities.fixedClock());
		lenient().when(currentUser.currentUserId()).thenReturn(9L);
		lenient().when(users.getReferenceById(9L)).thenReturn(supervisor);
	}

	private IncidentDraft stored(IncidentDraftStatus status) {
		IncidentDraft draft = withId(new IncidentDraft(site, "Worker of Elektro Novak fell from the ladder.", manager,
				NOW.minusSeconds(3600)), DRAFT_ID);
		switch (status) {
			case PENDING_REVIEW -> draft.propose(Severity.HIGH, IncidentCategory.FALL_FROM_HEIGHT,
					List.of("Elektro Novak"), "First aid given.", "Fall with injury.");
			case NEEDS_MANUAL_INPUT -> draft.needsManualInput(ManualInputReason.TIMEOUT, null, null, List.of(), null,
					null);
			case REJECTED -> draft.markRejected(supervisor, NOW);
			case ACCEPTED -> draft.markAccepted(withId(new Incident(site, NOW, "t", "d", Severity.LOW,
					IncidentCategory.OTHER, manager), 99L), supervisor, NOW);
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
	void update_completeCorrection_makesTheDraftPendingReview_andKeepsTheRationale() {
		IncidentDraft draft = stored(IncidentDraftStatus.NEEDS_MANUAL_INPUT);
		when(crews.findAllById(any())).thenReturn(List.of(novak));

		service.update(DRAFT_ID, new IncidentDraftEdit(Severity.MEDIUM, IncidentCategory.SLIP_TRIP, List.of(3L),
				"  Area dried. "));

		assertThat(draft.getStatus()).isEqualTo(IncidentDraftStatus.PENDING_REVIEW);
		assertThat(draft.getManualInputReason()).isNull();
		assertThat(draft.getSeverity()).isEqualTo(Severity.MEDIUM);
		assertThat(draft.getAffectedCrewNames()).containsExactly("Elektro Novak");
		assertThat(draft.getImmediateAction()).isEqualTo("Area dried.");
		assertThat(draft.getIncident()).isNull();
		verifyNoInteractions(incidentService);
	}

	@Test
	void update_incompleteCorrection_staysNeedsManualInput_withTheOriginalReason() {
		IncidentDraft draft = stored(IncidentDraftStatus.NEEDS_MANUAL_INPUT);

		service.update(DRAFT_ID, new IncidentDraftEdit(Severity.LOW, null, List.of(), null));

		assertThat(draft.getStatus()).isEqualTo(IncidentDraftStatus.NEEDS_MANUAL_INPUT);
		assertThat(draft.getManualInputReason()).isEqualTo(ManualInputReason.TIMEOUT);
		assertThat(draft.getSeverity()).isEqualTo(Severity.LOW);
	}

	@Test
	void update_clearingAFieldOfAPendingDraft_makesItNeedsManualInput_incompleteOutput() {
		IncidentDraft draft = stored(IncidentDraftStatus.PENDING_REVIEW);

		service.update(DRAFT_ID, new IncidentDraftEdit(Severity.HIGH, IncidentCategory.FALL_FROM_HEIGHT, List.of(), " "));

		assertThat(draft.getStatus()).isEqualTo(IncidentDraftStatus.NEEDS_MANUAL_INPUT);
		assertThat(draft.getManualInputReason()).isEqualTo(ManualInputReason.INCOMPLETE_OUTPUT);
	}

	@Test
	void update_withAnUnknownOrNewlyChosenInactiveCrew_isAFieldError() {
		stored(IncidentDraftStatus.PENDING_REVIEW);
		when(crews.findAllById(any())).thenReturn(List.of(crew(4L, "Old crew", false)));

		assertThatThrownBy(() -> service.update(DRAFT_ID,
				new IncidentDraftEdit(Severity.LOW, IncidentCategory.OTHER, List.of(4L, 5L), "x")))
			.isInstanceOfSatisfying(InvalidFieldException.class, e -> {
				assertThat(e.getField()).isEqualTo("affectedCrewIds");
				assertThat(e.getMessageKey()).isEqualTo(IncidentDraftReviewService.CREWS_INVALID);
			});
	}

	@Test
	void update_keepsACrewTheDraftAlreadyNamed_evenIfDeactivatedSince() {
		IncidentDraft draft = stored(IncidentDraftStatus.PENDING_REVIEW);
		when(crews.findAllById(any())).thenReturn(List.of(crew(3L, "Elektro Novak", false)));

		service.update(DRAFT_ID, new IncidentDraftEdit(Severity.HIGH, IncidentCategory.FALL_FROM_HEIGHT, List.of(3L),
				"First aid given."));

		assertThat(draft.getAffectedCrewNames()).containsExactly("Elektro Novak");
	}

	@Test
	void update_ofADecidedDraft_isAConflict() {
		stored(IncidentDraftStatus.REJECTED);

		assertThatThrownBy(() -> service.update(DRAFT_ID, new IncidentDraftEdit(null, null, List.of(), null)))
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
			.thenThrow(new MissingSeverityFieldsException(null, List.of("rootCause", "witnesses")));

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
		IncidentDraftView view = new IncidentDraftView(DRAFT_ID, SITE_ID, "ZG-01", "Tower A", "note", Severity.LOW,
				IncidentCategory.OTHER, List.of(), List.of(), "None", null, IncidentDraftStatus.ACCEPTED, null,
				"Marko Kovacevic", NOW.atZone(TestEntities.ZONE), "Ana Horvat", NOW.atZone(TestEntities.ZONE),
				INCIDENT_ID);
		when(draftService.get(DRAFT_ID)).thenReturn(view);

		assertThatThrownBy(() -> service.getForReview(DRAFT_ID)).isInstanceOf(InvalidTransitionException.class);
	}

}
