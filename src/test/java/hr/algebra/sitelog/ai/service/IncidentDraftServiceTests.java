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
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.support.TransactionOperations;

import hr.algebra.sitelog.ai.config.AiProperties;
import hr.algebra.sitelog.ai.domain.IncidentDraft;
import hr.algebra.sitelog.ai.domain.IncidentDraftStatus;
import hr.algebra.sitelog.ai.domain.ManualInputReason;
import hr.algebra.sitelog.ai.repository.IncidentDraftRepository;
import hr.algebra.sitelog.common.exception.InvalidFieldException;
import hr.algebra.sitelog.common.exception.NotFoundException;
import hr.algebra.sitelog.crew.domain.Crew;
import hr.algebra.sitelog.crew.repository.CrewRepository;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;
import hr.algebra.sitelog.notification.domain.NotificationType;
import hr.algebra.sitelog.notification.service.NotificationPublisher;
import hr.algebra.sitelog.site.domain.Site;
import hr.algebra.sitelog.site.repository.SiteRepository;
import hr.algebra.sitelog.support.TestEntities;
import hr.algebra.sitelog.user.domain.AppUser;
import hr.algebra.sitelog.user.domain.RoleName;
import hr.algebra.sitelog.user.repository.AppUserRepository;
import hr.algebra.sitelog.user.service.CurrentUser;
import hr.algebra.sitelog.user.service.CurrentUserProvider;

/**
 * Shift note -> draft: only drafts are stored, every extractor failure becomes a
 * NEEDS_MANUAL_INPUT draft, the cap is taken before the call. The service has no dependency on
 * incidents at all, so it cannot create one; {@code IncidentDraftFlowTests} checks the same on
 * the database.
 */
@ExtendWith(MockitoExtension.class)
class IncidentDraftServiceTests {

	static final Long SITE_ID = 1L;

	static final Long USER_ID = 10L;

	static final String NOTE = "Worker of Elektro Novak fell from the ladder, ambulance called.";

	@Mock
	IncidentDraftRepository drafts;

	@Mock
	SiteRepository sites;

	@Mock
	CrewRepository crews;

	@Mock
	AppUserRepository users;

	@Mock
	CurrentUserProvider currentUser;

	@Mock
	IncidentDraftExtractor extractor;

	@Mock
	AiRequestCap requestCap;

	@Mock
	NotificationPublisher notifications;

	IncidentDraftService service;

	AppUser manager = manager(USER_ID);

	Site site = site(SITE_ID, "ZG-01", manager);

	Crew novak = crew(3L, "Elektro Novak", true);

	Crew babic = crew(7L, "Babić Concrete", true);

	@BeforeEach
	void setUp() {
		service = new IncidentDraftService(drafts, sites, crews, users, currentUser, extractor,
				new IncidentDraftProposalValidator(), requestCap, new AiProperties(20, 100, true, "low"),
				TransactionOperations.withoutTransaction(), notifications, TestEntities.fixedClock());
		lenient().when(currentUser.currentUserId()).thenReturn(USER_ID);
		lenient().when(currentUser.currentUser())
			.thenReturn(new CurrentUser(USER_ID, "m@sitelog.test", "Marko Kovacevic", RoleName.SITE_MANAGER));
		lenient().when(sites.existsById(SITE_ID)).thenReturn(true);
		lenient().when(sites.getReferenceById(SITE_ID)).thenReturn(site);
		lenient().when(users.getReferenceById(USER_ID)).thenReturn(manager);
		lenient().when(crews.findByActiveTrueOrderByNameAsc()).thenReturn(List.of(babic, novak));
		lenient().when(drafts.save(any(IncidentDraft.class))).thenAnswer(call -> withId(call.getArgument(0), 50L));
	}

	IncidentDraft savedDraft() {
		ArgumentCaptor<IncidentDraft> draft = ArgumentCaptor.forClass(IncidentDraft.class);
		verify(drafts).save(draft.capture());
		return draft.getValue();
	}

	@Test
	void create_validProposal_storesPendingReviewDraft() {
		when(extractor.extract(eq(NOTE), anyList(), eq(Locale.ENGLISH)))
			.thenReturn(new IncidentDraftProposal(Severity.CRITICAL, ProposedCategory.FALL_FROM_HEIGHT, List.of(3L),
					"Ambulance called.", "Hospital."));

		IncidentDraftView view = service.createFromShiftNote(SITE_ID, "  " + NOTE + "\n", Locale.ENGLISH);

		IncidentDraft draft = savedDraft();
		assertThat(draft.getStatus()).isEqualTo(IncidentDraftStatus.PENDING_REVIEW);
		assertThat(draft.getShiftNote()).isEqualTo(NOTE);
		assertThat(draft.getSite()).isSameAs(site);
		assertThat(draft.getCreatedBy()).isSameAs(manager);
		assertThat(draft.getCreatedAt()).isEqualTo(NOW);
		assertThat(draft.getSeverity()).isEqualTo(Severity.CRITICAL);
		assertThat(draft.getCategory()).isEqualTo(IncidentCategory.FALL_FROM_HEIGHT);
		assertThat(draft.getAffectedCrewNames()).containsExactly("Elektro Novak");
		assertThat(draft.getIncident()).isNull();
		assertThat(view.id()).isEqualTo(50L);
		assertThat(view.siteCode()).isEqualTo("ZG-01");
		assertThat(view.status()).isEqualTo(IncidentDraftStatus.PENDING_REVIEW);
		assertThat(view.affectedCrews()).extracting("id").containsExactly(3L);
		assertThat(view.createdByName()).isEqualTo("Marko Kovacevic");
		assertThat(view.open()).isTrue();
		assertThat(view.providerFailed()).isFalse();
		assertThat(view.manualInputMessageKey()).isNull();
	}

	@Test
	void create_notifiesEverySafetySupervisorWithALinkToTheDraft() {
		when(extractor.extract(anyString(), anyList(), any())).thenReturn(null);

		service.createFromShiftNote(SITE_ID, NOTE, Locale.ENGLISH);

		verify(notifications).notifyRole(RoleName.SAFETY_SUPERVISOR, NotificationType.AI_DRAFT_CREATED,
				"/assisted-reporting/drafts/50", "ZG-01", "Marko Kovacevic");
	}

	@Test
	void create_overTheCap_notifiesNobody() {
		doThrow(new AiRequestLimitExceededException(20)).when(requestCap).reserve(USER_ID);

		assertThatThrownBy(() -> service.createFromShiftNote(SITE_ID, NOTE, Locale.ENGLISH))
			.isInstanceOf(AiRequestLimitExceededException.class);
		verifyNoInteractions(notifications);
	}

	@Test
	void shiftNoteSites_areTheManagersOwnSites_andNoneForOtherRoles() {
		when(sites.findByManager_IdOrderByNameAsc(USER_ID)).thenReturn(List.of(site));

		assertThat(service.shiftNoteSites()).containsExactly(new DraftSiteOption(SITE_ID, "ZG-01", site.getName()));

		when(currentUser.currentUser())
			.thenReturn(new CurrentUser(USER_ID, "s@sitelog.test", "Ana Horvat", RoleName.SAFETY_SUPERVISOR));
		assertThat(service.shiftNoteSites()).isEmpty();
	}

	@Test
	void create_passesTheActiveCrewsToTheExtractor() {
		when(extractor.extract(anyString(), anyList(), any())).thenReturn(null);

		service.createFromShiftNote(SITE_ID, NOTE, null);

		@SuppressWarnings("unchecked")
		ArgumentCaptor<List<CrewSummary>> crewsSent = ArgumentCaptor.forClass(List.class);
		verify(extractor).extract(eq(NOTE), crewsSent.capture(), eq(Locale.ENGLISH));
		assertThat(crewsSent.getValue()).containsExactly(new CrewSummary(7L, "Babić Concrete", "Formwork"),
				new CrewSummary(3L, "Elektro Novak", "Formwork"));
	}

	@Test
	void create_invalidProposal_storesNeedsManualInputWithWhatCouldBeKept() {
		when(extractor.extract(anyString(), anyList(), any()))
			.thenReturn(new IncidentDraftProposal(Severity.MEDIUM, ProposedCategory.MACHINERY, List.of(3L, 404L),
					"Machine stopped.", "r"));

		IncidentDraftView view = service.createFromShiftNote(SITE_ID, NOTE, Locale.ENGLISH);

		IncidentDraft draft = savedDraft();
		assertThat(draft.getStatus()).isEqualTo(IncidentDraftStatus.NEEDS_MANUAL_INPUT);
		assertThat(draft.getManualInputReason()).isEqualTo(ManualInputReason.UNKNOWN_CREW);
		assertThat(draft.getAffectedCrewNames()).containsExactly("Elektro Novak");
		assertThat(draft.getSeverity()).isEqualTo(Severity.MEDIUM);
		assertThat(view.manualInputMessageKey()).isEqualTo("aiDraft.manualReason.UNKNOWN_CREW");
		assertThat(view.providerFailed()).isFalse();
	}

	@Test
	void create_extractorFails_storesNeedsManualInputWithTheReason() {
		when(extractor.extract(anyString(), anyList(), any()))
			.thenThrow(new IncidentDraftExtractionException(ManualInputReason.TIMEOUT, "timeout"));

		IncidentDraftView view = service.createFromShiftNote(SITE_ID, NOTE, Locale.ENGLISH);

		IncidentDraft draft = savedDraft();
		assertThat(draft.getStatus()).isEqualTo(IncidentDraftStatus.NEEDS_MANUAL_INPUT);
		assertThat(draft.getManualInputReason()).isEqualTo(ManualInputReason.TIMEOUT);
		assertThat(draft.getShiftNote()).isEqualTo(NOTE);
		assertThat(draft.getSeverity()).isNull();
		assertThat(view.providerFailed()).isTrue();
	}

	@Test
	void create_unexpectedExtractorException_neverReachesTheUser() {
		when(extractor.extract(anyString(), anyList(), any())).thenThrow(new IllegalStateException("bug"));

		IncidentDraftView view = service.createFromShiftNote(SITE_ID, NOTE, Locale.ENGLISH);

		assertThat(view.status()).isEqualTo(IncidentDraftStatus.NEEDS_MANUAL_INPUT);
		assertThat(view.manualInputReason()).isEqualTo(ManualInputReason.PROVIDER_UNAVAILABLE);
	}

	@Test
	void create_takesOneRequestOfTheCapBeforeCallingTheExtractor() {
		when(extractor.extract(anyString(), anyList(), any())).thenReturn(null);

		service.createFromShiftNote(SITE_ID, NOTE, Locale.ENGLISH);

		var order = org.mockito.Mockito.inOrder(requestCap, extractor);
		order.verify(requestCap).reserve(USER_ID);
		order.verify(extractor).extract(anyString(), anyList(), any());
	}

	@Test
	void create_capReached_throwsAndNeitherCallsTheModelNorStores() {
		doThrow(new AiRequestLimitExceededException(20)).when(requestCap).reserve(USER_ID);

		assertThatThrownBy(() -> service.createFromShiftNote(SITE_ID, NOTE, Locale.ENGLISH))
			.isInstanceOf(AiRequestLimitExceededException.class)
			.satisfies(ex -> {
				AiRequestLimitExceededException limit = (AiRequestLimitExceededException) ex;
				assertThat(limit.getLimit()).isEqualTo(20);
				assertThat(limit.getMessageKey()).isEqualTo(AiRequestLimitExceededException.MESSAGE_KEY);
				assertThat(limit.getArgs()).containsExactly(20);
			});
		verifyNoInteractions(extractor);
		verify(drafts, never()).save(any());
	}

	@Test
	void create_blankNote_isAFieldError_withoutUsingTheCap() {
		assertThatThrownBy(() -> service.createFromShiftNote(SITE_ID, "   ", Locale.ENGLISH))
			.isInstanceOf(InvalidFieldException.class)
			.hasFieldOrPropertyWithValue("field", "shiftNote")
			.hasFieldOrPropertyWithValue("messageKey", IncidentDraftService.SHIFT_NOTE_REQUIRED);
		assertThatThrownBy(() -> service.createFromShiftNote(SITE_ID, null, Locale.ENGLISH))
			.isInstanceOf(InvalidFieldException.class);
		verifyNoInteractions(requestCap, extractor);
	}

	@Test
	void create_noteLongerThanTheLimit_isAFieldError_withoutUsingTheCap() {
		assertThatThrownBy(() -> service.createFromShiftNote(SITE_ID, "x".repeat(101), Locale.ENGLISH))
			.isInstanceOf(InvalidFieldException.class)
			.hasFieldOrPropertyWithValue("messageKey", IncidentDraftService.SHIFT_NOTE_TOO_LONG);
		verifyNoInteractions(requestCap, extractor);
	}

	@Test
	void create_unknownSite_isNotFound_withoutUsingTheCap() {
		when(sites.existsById(99L)).thenReturn(false);

		assertThatThrownBy(() -> service.createFromShiftNote(99L, NOTE, Locale.ENGLISH))
			.isInstanceOf(NotFoundException.class);
		verifyNoInteractions(requestCap, extractor);
	}

	@Test
	void get_returnsTheDraftWithResolvedCrews() {
		IncidentDraft draft = withId(new IncidentDraft(site, NOTE, manager, NOW), 50L);
		draft.propose(Severity.LOW, IncidentCategory.NEAR_MISS, List.of("Elektro Novak", "Renamed Crew"), "x", "r");
		when(drafts.findDetailById(50L)).thenReturn(Optional.of(draft));

		IncidentDraftView view = service.get(50L);

		assertThat(view.affectedCrewNames()).containsExactly("Elektro Novak", "Renamed Crew");
		assertThat(view.affectedCrews()).extracting("name").containsExactly("Elektro Novak");
		assertThat(view.createdAt()).isEqualTo(NOW.atZone(TestEntities.ZONE));
		assertThat(view.reviewedByName()).isNull();
		assertThat(view.incidentId()).isNull();
	}

	@Test
	void get_decidedDraft_showsTheReviewer() {
		IncidentDraft draft = withId(new IncidentDraft(site, NOTE, manager, NOW), 50L);
		draft.markRejected(user(11L, "Ana Supervisor", RoleName.SAFETY_SUPERVISOR, true), NOW);
		when(drafts.findDetailById(50L)).thenReturn(Optional.of(draft));

		IncidentDraftView view = service.get(50L);

		assertThat(view.status()).isEqualTo(IncidentDraftStatus.REJECTED);
		assertThat(view.open()).isFalse();
		assertThat(view.reviewedByName()).isEqualTo("Ana Supervisor");
		assertThat(view.reviewedAt()).isNotNull();
	}

	@Test
	void get_unknownDraft_isNotFound() {
		when(drafts.findDetailById(404L)).thenReturn(Optional.empty());

		assertThatThrownBy(() -> service.get(404L)).isInstanceOf(NotFoundException.class);
	}

	// ------------------------------------------------------------------ draft screen rules

	static IncidentDraftView view(IncidentDraftStatus status, ManualInputReason reason) {
		return new IncidentDraftView(50L, SITE_ID, "ZG-01", "Tower A", NOTE, null, null, List.of(), List.of(), null,
				null, status, reason, "Marko Kovacevic", NOW.atZone(TestEntities.ZONE), null, null, null);
	}

	private void signedInAs(RoleName role) {
		when(currentUser.currentUser()).thenReturn(new CurrentUser(USER_ID, "u@sitelog.test", "User", role));
	}

	@Test
	void screen_openDraft_isReviewableOnlyByASafetySupervisor() {
		IncidentDraftView open = view(IncidentDraftStatus.PENDING_REVIEW, null);

		signedInAs(RoleName.SAFETY_SUPERVISOR);
		assertThat(service.screenOf(open).canReview()).isTrue();
		signedInAs(RoleName.SITE_MANAGER);
		assertThat(service.screenOf(open).canReview()).isFalse();
		signedInAs(RoleName.INSPECTOR);
		assertThat(service.screenOf(open).canReview()).isFalse();
	}

	@Test
	void screen_decidedDraft_isNotReviewable_evenForASupervisor() {
		signedInAs(RoleName.SAFETY_SUPERVISOR);

		assertThat(service.screenOf(view(IncidentDraftStatus.REJECTED, null)).canReview()).isFalse();
	}

	@Test
	void screen_providerFailure_offersTheManualFormOnlyToTheSitesOwnManager() {
		IncidentDraftView failed = view(IncidentDraftStatus.NEEDS_MANUAL_INPUT, ManualInputReason.PROVIDER_UNAVAILABLE);
		when(sites.existsByIdAndManager_Id(SITE_ID, USER_ID)).thenReturn(true, false);

		IncidentDraftScreen own = service.screenOf(failed);
		IncidentDraftScreen other = service.screenOf(failed);

		assertThat(own.manualFormAllowed()).isTrue();
		assertThat(own.canReview()).isFalse();
		assertThat(other.manualFormAllowed()).isFalse();
	}

	@Test
	void screen_noManualFormForAnIncompleteAnswer_orForASupervisor() {
		signedInAs(RoleName.SITE_MANAGER);
		assertThat(service.screenOf(view(IncidentDraftStatus.NEEDS_MANUAL_INPUT, ManualInputReason.INCOMPLETE_OUTPUT))
			.manualFormAllowed()).isFalse();

		signedInAs(RoleName.SAFETY_SUPERVISOR);
		assertThat(service.screenOf(view(IncidentDraftStatus.NEEDS_MANUAL_INPUT, ManualInputReason.TIMEOUT))
			.manualFormAllowed()).isFalse();
		verify(sites, never()).existsByIdAndManager_Id(any(), any());
	}

	@Test
	void getScreen_readsTheDraftAndAppliesTheRules() {
		IncidentDraft draft = withId(new IncidentDraft(site, NOTE, manager, NOW), 50L);
		when(drafts.findDetailById(50L)).thenReturn(Optional.of(draft));
		signedInAs(RoleName.SAFETY_SUPERVISOR);

		IncidentDraftScreen screen = service.getScreen(50L);

		assertThat(screen.draft().id()).isEqualTo(50L);
		assertThat(screen.canReview()).isEqualTo(screen.draft().open());
		assertThat(screen.manualFormAllowed()).isFalse();
	}

	@Test
	void list_withoutStatus_showsTheOpenDrafts() {
		IncidentDraft draft = withId(new IncidentDraft(site, "A long note. ".repeat(20), manager, NOW), 50L);
		PageRequest page = PageRequest.of(0, 20);
		when(drafts.search(null, IncidentDraftService.OPEN_STATUSES, page)).thenReturn(new PageImpl<>(List.of(draft)));

		var result = service.list(null, null, page);

		assertThat(result.getContent()).singleElement().satisfies(item -> {
			assertThat(item.id()).isEqualTo(50L);
			assertThat(item.siteCode()).isEqualTo("ZG-01");
			assertThat(item.shiftNoteExcerpt()).hasSizeLessThanOrEqualTo(IncidentDraftListItem.EXCERPT_LENGTH).endsWith("…");
			assertThat(item.status()).isEqualTo(IncidentDraftStatus.NEEDS_MANUAL_INPUT);
		});
	}

	@Test
	void list_withStatus_filtersByIt() {
		PageRequest page = PageRequest.of(0, 20);
		when(drafts.search(SITE_ID, Set.of(IncidentDraftStatus.ACCEPTED), page)).thenReturn(new PageImpl<>(List.of()));

		assertThat(service.list(SITE_ID, IncidentDraftStatus.ACCEPTED, page)).isEmpty();
	}

	@Test
	void usageToday_isTheCapOfTheSignedInUser() {
		when(requestCap.usageToday(USER_ID)).thenReturn(new AiUsageToday(18, 20));

		AiUsageToday usage = service.usageToday();

		assertThat(usage.remaining()).isEqualTo(2);
		assertThat(usage.exhausted()).isFalse();
		assertThat(new AiUsageToday(25, 20).remaining()).isZero();
		assertThat(new AiUsageToday(20, 20).exhausted()).isTrue();
	}

}
