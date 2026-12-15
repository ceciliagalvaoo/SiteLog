package hr.algebra.sitelog.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

import java.time.LocalDate;
import java.util.List;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.Cookie;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.test.context.support.WithAnonymousUser;
import org.springframework.security.test.context.support.WithUserDetails;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import hr.algebra.sitelog.TestcontainersConfiguration;

/**
 * Renders every screen of the daily log aggregate with the seed data, in English and Croatian:
 * status 200, no template or expression error, the texts of the prototype on the page. Also the
 * states the prototype draws: empty list, validation errors, locked log, blocked delete.
 *
 * <p>Requests run as the seed site manager of ZG-01 / ZG-02 ({@code @WithUserDetails}, loaded by
 * the real {@code AppUserDetailsService}); the Admin-only pages and actions run as the seed admin,
 * the corrective action form and the reopen decision as the seed safety supervisor. The incident,
 * reopen and history screens (M3-06) are checked in the same way, plus their states: High severity
 * with the required investigation, missing AR2 fields, reopen pending / reopened. The assisted
 * reporting screens (M3-09, Figma 22-26) add their states: idle with the loading state, pending
 * review, needs manual input, provider unavailable, accepted, the AR2 rule on signing, the list.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@WithUserDetails(ScreenRenderingTests.MANAGER)
@Transactional
class ScreenRenderingTests {

	static final String MANAGER = "manager@sitelog.test";

	static final String ADMIN = "admin@sitelog.test";

	@Autowired
	MockMvc mvc;

	@Autowired
	UserDetailsService userDetailsService;

	@Autowired
	JdbcTemplate jdbc;

	private long id(String sql) {
		return jdbc.queryForObject(sql, Long.class);
	}

	private long siteId(String code) {
		return id("select id from site where code = '" + code + "'");
	}

	private long logId(String code, String date) {
		return id("select dl.id from daily_log dl join site s on s.id = dl.site_id where s.code = '" + code
				+ "' and dl.log_date = date '" + date + "'");
	}

	private List<String> pages() {
		long zg01 = siteId("ZG-01");
		long signed = logId("ZG-01", "2026-10-26");
		long reopened = logId("ZG-01", "2026-10-28");
		long draft = logId("ZG-01", "2026-10-29");
		long entry = id("select min(id) from work_entry where daily_log_id = " + draft);
		long assignment = id("select min(id) from crew_assignment where work_entry_id = " + entry);
		return List.of("/sites", "/sites?status=ACTIVE", "/sites?status=FINISHED", "/sites?q=nothing-matches",
				"/sites/" + zg01, "/sites/" + zg01 + "?tab=logs", "/sites/" + zg01 + "?tab=incidents",
				"/sites/" + zg01 + "/compliance",
				"/sites/" + zg01 + "/compliance?from=2026-10-01&to=2026-11-15&actions=DONE", "/reports/compliance",
				"/reports/compliance?siteId=" + zg01 + "&from=2026-10-01&to=2026-11-15&actions=OVERDUE",
				"/reports/compliance?from=2026-11-10&to=2026-10-01", "/reports/compliance?from=2024-01-01&to=2026-11-15", "/sites/" + zg01 + "/daily-logs/new", "/daily-logs/" + signed, "/daily-logs/" + reopened,
				"/daily-logs/" + draft, "/daily-logs/" + draft + "/edit", "/daily-logs/" + draft + "/work-entries/new",
				"/daily-logs/" + draft + "/work-entries/" + entry + "/edit",
				"/daily-logs/" + draft + "/work-entries/" + entry + "/crew-assignments/new",
				"/daily-logs/" + draft + "/crew-assignments/" + assignment + "/edit", "/crews", "/notifications");
	}

	/** Pages only the Admin may open (site and crew forms). */
	private List<String> adminPages() {
		long zg01 = siteId("ZG-01");
		long crew = id("select id from crew where name = 'Kovač Formwork'");
		return List.of("/sites/new", "/sites/" + zg01 + "/edit", "/crews/new", "/crews/" + crew + "/edit");
	}

	@ParameterizedTest
	@ValueSource(strings = { "en", "hr" })
	void everyScreenRendersInBothLanguages(String lang) throws Exception {
		for (String page : pages()) {
			assertRendersWithoutMissingKeys(page, lang, MANAGER);
		}
		for (String page : adminPages()) {
			assertRendersWithoutMissingKeys(page, lang, ADMIN);
		}
	}

	// ------------------------------------------------------------------ M3-06: incidents, reopen, history

	static final String SUPERVISOR = "supervisor@sitelog.test";

	private long incidentId(String title) {
		return id("select id from incident where title = '" + title + "'");
	}

	/** Incident, reopen and history screens every signed-in user can read (as the ZG manager). */
	private List<String> incidentPages() {
		long zg01 = siteId("ZG-01");
		long reopened = logId("ZG-01", "2026-10-28");
		long pending = logId("ST-01", "2026-10-27");
		long reported = incidentId("Worker slipped on wet stairs");
		return List.of("/incidents", "/incidents?status=UNDER_REVIEW", "/incidents?severity=CRITICAL",
				"/incidents?status=CLOSED&severity=LOW", "/sites/" + zg01 + "/incidents",
				"/sites/" + zg01 + "/incidents?severity=HIGH", "/sites/" + zg01 + "/incidents/new",
				"/incidents/" + reported, "/incidents/" + reported + "/edit",
				"/incidents/" + incidentId("Back strain while unloading blocks"),
				"/incidents/" + incidentId("Fall from slab edge"),
				"/incidents/" + incidentId("Electric shock from distribution board"),
				"/incidents/" + incidentId("Scaffold tube dropped from level 4"),
				"/incidents/" + incidentId("Crane load swung near workers"), "/daily-logs/" + reopened + "/history",
				"/daily-logs/" + pending, "/daily-logs/" + pending + "/history");
	}

	/** Pages of the safety supervisor: corrective action form, reopen decision, sign-off. */
	private List<String> supervisorPages() {
		long fall = incidentId("Fall from slab edge");
		long open = id("select id from corrective_action where incident_id = " + fall + " and status = 'OPEN'");
		return List.of("/incidents/" + fall + "/corrective-actions/new",
				"/incidents/" + fall + "/corrective-actions/" + open + "/edit",
				"/incidents/" + incidentId("Scaffold tube dropped from level 4"),
				"/daily-logs/" + logId("ST-01", "2026-10-27"), "/reopen-requests");
	}

	@ParameterizedTest
	@ValueSource(strings = { "en", "hr" })
	void incidentReopenAndHistoryScreensRenderInBothLanguages(String lang) throws Exception {
		for (String page : incidentPages()) {
			assertRendersWithoutMissingKeys(page, lang, MANAGER);
		}
		for (String page : supervisorPages()) {
			assertRendersWithoutMissingKeys(page, lang, SUPERVISOR);
		}
	}

	@Test
	void incidentListFiltersBySeverity() throws Exception {
		mvc.perform(get("/incidents").param("severity", "CRITICAL"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("Electric shock from distribution board")))
			.andExpect(content().string(containsString("chip--severity-critical")))
			.andExpect(content().string(not(containsString("Fall from slab edge"))));
	}

	@Test
	void siteIncidentListHasTheSiteTabsAndTheEmptyFilterState() throws Exception {
		long zg01 = siteId("ZG-01");
		mvc.perform(get("/sites/{id}/incidents", zg01).param("status", "CLOSED"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("class=\"tabs\"")))
			.andExpect(content().string(containsString("No incident matches these filters.")))
			.andExpect(content().string(containsString("href=\"/sites/" + zg01 + "/incidents\"")));
	}

	@Test
	void highSeverityReportShowsTheRequiredInvestigationAndItsErrors() throws Exception {
		mvc.perform(post("/sites/{id}/incidents", siteId("ZG-01")).with(csrf())
				.param("title", "Fall from ladder").param("occurredAt", "2026-10-29T09:30")
				.param("severity", "HIGH").param("category", "FALL_FROM_HEIGHT")
				.param("description", "A worker fell from a step ladder."))
			.andExpect(status().isOk())
			.andExpect(view().name("incident/form"))
			.andExpect(content().string(containsString("investigation--required")))
			.andExpect(content().string(containsString("Investigation required")))
			.andExpect(content().string(containsString("Root cause is required")))
			.andExpect(content().string(containsString("Select Yes or No")));
	}

	@Test
	void lowSeverityFormKeepsTheInvestigationOptional() throws Exception {
		mvc.perform(get("/sites/{id}/incidents/new", siteId("ZG-01")))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("data-investigation")))
			.andExpect(content().string(not(containsString("investigation--required"))));
	}

	@Test
	@WithUserDetails(SUPERVISOR)
	void highIncidentWithMissingFieldsListsThemAndDisablesSignOff() throws Exception {
		long scaffold = incidentId("Scaffold tube dropped from level 4");
		String html = mvc.perform(get("/incidents/{id}", scaffold))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("Complete the investigation before sign-off")))
			.andExpect(content().string(containsString("Missing – required for High and Critical")))
			.andReturn().getResponse().getContentAsString();
		String form = html.substring(html.indexOf("/incidents/" + scaffold + "/sign-off"));
		assertThat(form.substring(0, form.indexOf("</form>"))).contains("disabled");
	}

	@Test
	void incidentDetailShowsTheStatusTimelineAndCorrectiveActions() throws Exception {
		mvc.perform(get("/incidents/{id}", incidentId("Fall from slab edge")))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("Status timeline")))
			.andExpect(content().string(containsString("Reinstall edge protection")))
			.andExpect(content().string(containsString("chip--action-done")))
			.andExpect(content().string(containsString("Corrective actions are still open")));
	}

	@Test
	void reopenedLogShowsTheApprovedRequest() throws Exception {
		mvc.perform(get("/daily-logs/{id}", logId("ZG-01", "2026-10-28")))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("Reopened for correction")))
			.andExpect(content().string(containsString("Concrete pour hours were recorded for the wrong crew.")))
			.andExpect(content().string(containsString("chip--reopen-approved")));
	}

	@Test
	void pendingReopenIsShownToEveryoneAndTheLogStaysLocked() throws Exception {
		mvc.perform(get("/daily-logs/{id}", logId("ST-01", "2026-10-27")))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("The signed record remains locked until this request is reviewed.")))
			.andExpect(content().string(containsString("chip--reopen-pending")));
	}

	@Test
	void emptyReopenReasonReopensTheModalWithTheError() throws Exception {
		long signed = logId("ZG-01", "2026-10-26");
		String version = String.valueOf(id("select version from daily_log where id = " + signed));
		mvc.perform(post("/daily-logs/{id}/reopen-requests", signed).with(csrf())
				.param("version", version).param("reason", ""))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("id=\"reopen-modal\"")))
			.andExpect(content().string(containsString("data-open-on-load=\"true\"")))
			.andExpect(content().string(containsString("Request to reopen log")));
	}

	// ------------------------------------------------------------------ M3-09: assisted reporting (Figma 22-26)

	static final String SPLIT_MANAGER = "manager.split@sitelog.test";

	private long draftId(String siteCode) {
		return id("select d.id from incident_draft d join site s on s.id = d.site_id where s.code = '" + siteCode + "'");
	}

	/** A seed draft moved back to the site manager (V14: MANAGER_REVIEW, not sent), in the rolled-back transaction. */
	private long unsentDraft(String siteCode) {
		long draft = draftId(siteCode);
		jdbc.update("update incident_draft set status = 'MANAGER_REVIEW', submitted_by = null, submitted_at = null "
				+ "where id = ?", draft);
		return draft;
	}

	/** The ST-01 seed draft, not sent, as the provider would have left it: no answer at all (Figma 26). */
	private long providerFailedDraft() {
		long draft = unsentDraft("ST-01");
		jdbc.update("update incident_draft set manual_input_reason = 'TIMEOUT' where id = ?", draft);
		return draft;
	}

	@ParameterizedTest
	@ValueSource(strings = { "en", "hr" })
	void assistedReportingScreensRenderInBothLanguages(String lang) throws Exception {
		long accepted = draftId("ZG-01");
		long pending = draftId("ZG-02");
		long manual = draftId("ST-01");
		for (String page : List.of("/assisted-reporting", "/assisted-reporting?siteId=" + siteId("ZG-01"),
				"/assisted-reporting/drafts", "/assisted-reporting/drafts?status=ACCEPTED",
				"/assisted-reporting/drafts?status=REJECTED", "/assisted-reporting/drafts?status=DISCARDED",
				"/assisted-reporting/drafts/" + accepted, "/assisted-reporting/drafts/" + pending)) {
			assertRendersWithoutMissingKeys(page, lang, MANAGER);
		}
		for (String page : List.of("/assisted-reporting", "/assisted-reporting/drafts",
				"/assisted-reporting/drafts/" + accepted, "/assisted-reporting/drafts/" + pending,
				"/assisted-reporting/drafts/" + manual)) {
			assertRendersWithoutMissingKeys(page, lang, SUPERVISOR);
		}
		// V14: the manager's form on his unsent draft, read-only for the supervisor
		long unsent = unsentDraft("ZG-02");
		assertRendersWithoutMissingKeys("/assisted-reporting/drafts/" + unsent, lang, MANAGER);
		assertRendersWithoutMissingKeys("/assisted-reporting/drafts/" + unsent, lang, SUPERVISOR);
		long failed = providerFailedDraft();
		assertRendersWithoutMissingKeys("/assisted-reporting/drafts/" + failed, lang, SPLIT_MANAGER);
		assertRendersWithoutMissingKeys("/assisted-reporting/drafts/" + failed, lang, SUPERVISOR);
	}

	@ParameterizedTest
	@ValueSource(strings = { "en", "hr" })
	void shiftNoteIdleStateFollowsThePrototype(String lang) throws Exception {
		boolean en = "en".equals(lang);
		mvc.perform(get("/assisted-reporting").cookie(new Cookie("lang", lang)))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString(en ? "Shift note to incident draft" : "Od bilješke smjene do nacrta incidenta")))
			.andExpect(content().string(containsString(en ? "Human review required" : "Potreban pregled odgovorne osobe")))
			.andExpect(content().string(containsString(en ? "Add a shift note" : "Dodajte bilješku smjene")))
			.andExpect(content().string(containsString(en ? "Review incident draft" : "Pregled nacrta incidenta")))
			.andExpect(content().string(containsString(en ? "No analysis yet" : "Još nema analize")))
			.andExpect(content().string(containsString(en ? "AI drafts left today" : "Preostalo AI nacrta danas")))
			// loading state (Figma 23) is in the page, shown by app.js through aria-busy
			.andExpect(content().string(containsString("data-loading-target=\"ai-panel\"")))
			.andExpect(content().string(containsString("ai-state--loading")))
			.andExpect(content().string(containsString(en ? "Analysing note…" : "Analiza bilješke…")))
			.andExpect(content().string(containsString("name=\"shiftNote\"")))
			.andExpect(content().string(containsString("name=\"_csrf\"")));
	}

	@Test
	void emptyShiftNoteKeepsTheFormWithTheFieldErrors() throws Exception {
		mvc.perform(post("/assisted-reporting").with(csrf()).param("siteId", "").param("shiftNote", ""))
			.andExpect(status().isOk())
			.andExpect(view().name("ai/shift-note"))
			.andExpect(content().string(containsString("siteId-error")))
			.andExpect(content().string(containsString("field--error")));
	}

	@Test
	void sentDraftShowsWhoSentItAndTheAiSuggestionAsNotYetAnIncident() throws Exception {
		mvc.perform(get("/assisted-reporting/drafts/{id}", draftId("ZG-02")))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("AI suggestion")))
			.andExpect(content().string(containsString("kept unchanged")))
			.andExpect(content().string(containsString("Sent by Marko")))
			.andExpect(content().string(containsString("Needs supervisor signature")))
			.andExpect(content().string(containsString("chip--draft-pending_review")))
			.andExpect(content().string(containsString("chip--severity-medium")))
			.andExpect(content().string(containsString("Babić Concrete")))
			.andExpect(content().string(containsString("Area closed and pallet restacked.")))
			.andExpect(content().string(containsString("Waiting for a safety supervisor")))
			// already sent: the site manager has no form any more
			.andExpect(content().string(not(containsString("id=\"draft-review-form\""))));
	}

	@Test
	void unsentDraftGivesTheSiteManagerTheFormWithTheSeverityGuideAndTheInvestigation() throws Exception {
		long draft = unsentDraft("ZG-02");
		mvc.perform(get("/assisted-reporting/drafts/{id}", draft))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("chip--draft-manager_review")))
			.andExpect(content().string(containsString("id=\"draft-review-form\"")))
			.andExpect(content().string(containsString("Send to supervisor")))
			.andExpect(content().string(containsString("/assisted-reporting/drafts/" + draft + "/submit")))
			.andExpect(content().string(containsString("/assisted-reporting/drafts/" + draft + "/discard")))
			.andExpect(content().string(containsString("Not sent yet")))
			.andExpect(content().string(containsString("aria-describedby=\"severity-guide\"")))
			.andExpect(content().string(containsString("An injury that needs medical treatment beyond first aid")))
			.andExpect(content().string(containsString("data-investigation")))
			.andExpect(content().string(not(containsString("Sign and create incident"))));
	}

	@Test
	@WithUserDetails(SUPERVISOR)
	void unsentDraftIsReadOnlyForTheSupervisor() throws Exception {
		mvc.perform(get("/assisted-reporting/drafts/{id}", unsentDraft("ZG-02")))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("With the site manager")))
			.andExpect(content().string(not(containsString("id=\"draft-review-form\""))))
			.andExpect(content().string(not(containsString("Sign and create incident"))));
	}

	@Test
	@WithUserDetails(SUPERVISOR)
	void sentDraftIsPreFilledForTheSupervisor_withWhatTheManagerChanged() throws Exception {
		long draft = draftId("ZG-02");
		jdbc.update("update incident_draft set severity = 'HIGH', title = 'Blocks fell next to the crew', "
				+ "root_cause = 'Pallet not strapped' where id = ?", draft);
		mvc.perform(get("/assisted-reporting/drafts/{id}", draft))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("Sent by Marko")))
			.andExpect(content().string(containsString("Changed to: High")))
			.andExpect(content().string(containsString("value=\"Blocks fell next to the crew\"")))
			.andExpect(content().string(containsString("Pallet not strapped")))
			.andExpect(content().string(containsString("investigation--required")))
			.andExpect(content().string(containsString("Sign and create incident")));
	}

	@Test
	@WithUserDetails(SPLIT_MANAGER)
	void needsManualInputMarksTheFieldsTheModelDidNotGive() throws Exception {
		mvc.perform(get("/assisted-reporting/drafts/{id}", unsentDraft("ST-01")))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("Needs manual input")))
			.andExpect(content().string(containsString("The AI could not fill in every field.")))
			.andExpect(content().string(containsString("The assistant could not extract this field")))
			.andExpect(content().string(containsString("data-investigation")))
			.andExpect(content().string(not(containsString("investigation--required"))));
	}

	@Test
	@WithUserDetails(SPLIT_MANAGER)
	void providerUnavailableOffersTheManualIncidentForm() throws Exception {
		long draft = providerFailedDraft();
		mvc.perform(get("/assisted-reporting/drafts/{id}", draft))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("AI service unavailable")))
			.andExpect(content().string(containsString("The AI service did not answer in time.")))
			.andExpect(content().string(containsString("href=\"/sites/" + siteId("ST-01") + "/incidents/new\"")))
			.andExpect(content().string(containsString("id=\"draft-review-form\"")))
			.andExpect(content().string(not(containsString("AI suggestion"))));
	}

	@Test
	@WithUserDetails(SUPERVISOR)
	void providerUnavailableUnsentDraftIsReadOnlyForTheSupervisor() throws Exception {
		long draft = providerFailedDraft();
		mvc.perform(get("/assisted-reporting/drafts/{id}", draft))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("ai-state--error")))
			.andExpect(content().string(containsString("AI service unavailable")))
			.andExpect(content().string(not(containsString("id=\"draft-review-form\""))))
			.andExpect(content().string(not(containsString("/incidents/new\""))));
	}

	@Test
	@WithUserDetails(SUPERVISOR)
	void signingAHighDraftWithoutInvestigationShowsTheIncidentFormRule() throws Exception {
		long draft = draftId("ZG-02");
		mvc.perform(post("/assisted-reporting/drafts/{id}/accept", draft).with(csrf())
				.param("severity", "HIGH").param("category", "STRUCK_BY_OBJECT")
				.param("immediateAction", "Area closed.").param("title", "Blocks fell from a pallet")
				.param("occurredAt", "2026-10-28T15:00").param("description", "Pallet tipped."))
			.andExpect(status().isOk())
			.andExpect(view().name("ai/shift-note"))
			.andExpect(content().string(containsString("The draft could not be signed")))
			.andExpect(content().string(containsString("investigation--required")))
			.andExpect(content().string(containsString("Investigation required")))
			.andExpect(content().string(containsString("Root cause is required")))
			.andExpect(content().string(containsString("Select Yes or No")));
		assertThat(jdbc.queryForObject("select status from incident_draft where id = ?", String.class, draft))
			.isEqualTo("PENDING_REVIEW");
	}

	@Test
	void acceptedDraftLinksToItsIncident() throws Exception {
		long incident = incidentId("Worker slipped on wet stairs");
		mvc.perform(get("/assisted-reporting/drafts/{id}", draftId("ZG-01")))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("Incident created")))
			.andExpect(content().string(containsString("href=\"/incidents/" + incident + "\"")))
			.andExpect(content().string(containsString("chip--draft-accepted")))
			.andExpect(content().string(not(containsString("Needs supervisor signature"))));
	}

	@Test
	@WithUserDetails(SUPERVISOR)
	void draftListShowsTheSentDraftsAndTheEmptyFilterState() throws Exception {
		mvc.perform(get("/assisted-reporting/drafts"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("table--drafts")))
			.andExpect(content().string(containsString("Pallet of blocks tipped")))
			.andExpect(content().string(containsString("Something happened near the hoist")))
			.andExpect(content().string(not(containsString("electricians slipped"))));
		mvc.perform(get("/assisted-reporting/drafts").param("status", "REJECTED"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("No drafts to show.")))
			.andExpect(content().string(containsString("No draft has this status.")));
	}

	@Test
	void draftListOfTheSiteManagerShowsHisUnsentDrafts_andTheSupervisorsQueueDoesNot() throws Exception {
		mvc.perform(get("/assisted-reporting/drafts"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("My drafts to send")))
			.andExpect(content().string(not(containsString("Pallet of blocks tipped"))));
		unsentDraft("ZG-02");
		mvc.perform(get("/assisted-reporting/drafts"))
			.andExpect(content().string(containsString("Pallet of blocks tipped")))
			.andExpect(content().string(containsString("chip--draft-manager_review")));
		mvc.perform(get("/assisted-reporting/drafts").with(user(userDetailsService.loadUserByUsername(SUPERVISOR))))
			.andExpect(content().string(not(containsString("Pallet of blocks tipped"))));
	}

	@Test
	void incidentFormShowsWhatEachSeverityMeans() throws Exception {
		mvc.perform(get("/sites/{id}/incidents/new", siteId("ZG-01")).cookie(new Cookie("lang", "hr")))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("data-severity-select")))
			.andExpect(content().string(containsString("aria-describedby=\"severity-guide\"")))
			.andExpect(content().string(containsString("Što znače razine")))
			.andExpect(content().string(containsString("Ako niste sigurni između dvije razine, odaberite višu.")));
	}

	// ------------------------------------------------------------------ M4-01: compliance report (Figma 27, 33)

	private static final String PERIOD = "from=2026-10-01&to=2026-11-15";

	@ParameterizedTest
	@ValueSource(strings = { "en", "hr" })
	void complianceReportFollowsThePrototypeInBothLanguages(String lang) throws Exception {
		boolean en = "en".equals(lang);
		mvc.perform(get("/reports/compliance?" + PERIOD).cookie(new Cookie("lang", lang)))
			.andExpect(status().isOk())
			.andExpect(view().name("report/compliance"))
			.andExpect(content().string(not(containsString("??"))))
			.andExpect(content().string(containsString(en ? "Compliance report" : "Izvješće o usklađenosti")))
			// filter card: Site | From | To | Apply filters, a GET form
			.andExpect(content().string(containsString("name=\"siteId\"")))
			.andExpect(content().string(containsString("value=\"2026-10-01\"")))
			// the four KPI cards, the bars and the "X of Y actions" caption
			.andExpect(content().string(containsString("class=\"report-kpis\"")))
			.andExpect(content().string(containsString(en ? "Incidents by severity" : "Incidenti po ozbiljnosti")))
			.andExpect(content().string(containsString("bars__fill")))
			.andExpect(content().string(containsString("kpi kpi--purple")))
			// daily logs per site, the current segment, export of the same filter
			.andExpect(content().string(containsString(en ? "Daily logs by site" : "Dnevnici po gradilištu")))
			.andExpect(content().string(containsString("table--report-sites")))
			.andExpect(content().string(containsString("href=\"/reports/compliance?from=2026-10-01&amp;to=2026-11-15&amp;actions=ALL#actions\" aria-current=\"page\"")))
			.andExpect(content().string(containsString("href=\"/api/v1/reports/compliance?from=2026-10-01&amp;to=2026-11-15\"")))
			.andExpect(content().string(containsString("download=\"compliance-report-2026-10-01-2026-11-15.json\"")))
			.andExpect(content().string(containsString(en ? "Export report" : "Izvezi izvješće")));
	}

	@Test
	void siteComplianceTabRepeatsTheSiteHeaderAndExportsTheSiteReport() throws Exception {
		long zg01 = siteId("ZG-01");
		mvc.perform(get("/sites/{id}/compliance?" + PERIOD, zg01))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("class=\"tabs\"")))
			.andExpect(content().string(containsString("href=\"/sites/" + zg01 + "/compliance\" aria-current=\"page\"")))
			.andExpect(content().string(containsString("ZG-01 · Safety intelligence")))
			.andExpect(content().string(containsString("href=\"/api/v1/reports/compliance?siteId=" + zg01 + "&amp;from=2026-10-01&amp;to=2026-11-15\"")))
			.andExpect(content().string(containsString("download=\"compliance-report-ZG-01-2026-10-01-2026-11-15.json\"")))
			// one site: the figures, no per-site table and no Site select
			.andExpect(content().string(containsString("class=\"report-stats\"")))
			.andExpect(content().string(not(containsString("table--report-sites"))))
			.andExpect(content().string(not(containsString("name=\"siteId\""))));
	}

	@ParameterizedTest
	@ValueSource(strings = { "en", "hr" })
	void invalidPeriodShowsTheErrorOnTheFieldAndNoFigures(String lang) throws Exception {
		boolean en = "en".equals(lang);
		mvc.perform(get("/reports/compliance?from=2026-11-10&to=2026-10-01").cookie(new Cookie("lang", lang)))
			.andExpect(status().isOk())
			.andExpect(content().string(not(containsString("??"))))
			.andExpect(content().string(containsString(en ? "Check the period" : "Provjerite razdoblje")))
			.andExpect(content().string(containsString("role=\"alert\"")))
			.andExpect(content().string(containsString("id=\"to-error\"")))
			.andExpect(content().string(containsString("field--error")))
			.andExpect(content().string(not(containsString("class=\"report-kpis\""))))
			.andExpect(content().string(not(containsString("/api/v1/reports/compliance"))));
	}

	@ParameterizedTest
	@ValueSource(strings = { "en", "hr" })
	void periodWithoutActivityShowsTheEmptyStates(String lang) throws Exception {
		boolean en = "en".equals(lang);
		// every seed site starts in 2026: nothing to report for January 2025
		mvc.perform(get("/reports/compliance?from=2025-01-01&to=2025-01-31").cookie(new Cookie("lang", lang)))
			.andExpect(status().isOk())
			.andExpect(content().string(not(containsString("??"))))
			.andExpect(content().string(containsString(en ? "No site was active in this period." : "Nijedno gradilište nije bilo aktivno u ovom razdoblju.")))
			.andExpect(content().string(containsString(en ? "No incidents in this period." : "Nema incidenata u ovom razdoblju.")))
			.andExpect(content().string(containsString(en ? "No action closed yet" : "Još nijedna mjera nije zatvorena")))
			.andExpect(content().string(containsString(en ? "No corrective actions match this filter." : "Nijedna korektivna mjera ne odgovara ovom filtru.")))
			.andExpect(content().string(not(containsString("progress__fill"))));
	}

	@Test
	void doneSegmentShowsWhenEachActionWasClosed() throws Exception {
		mvc.perform(get("/reports/compliance?" + PERIOD + "&actions=DONE"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("chip--action-done")))
			.andExpect(content().string(containsString("Closed 30 Oct 2026, on time")))
			.andExpect(content().string(not(containsString("chip--action-open"))))
			.andExpect(content().string(containsString("actions=DONE#actions\" aria-current=\"page\"")));
	}

	@ParameterizedTest
	@ValueSource(strings = { "en", "hr" })
	@WithAnonymousUser
	void loginPageRendersInBothLanguages(String lang) throws Exception {
		MvcResult result = mvc.perform(get("/login").param("error", "").cookie(new Cookie("lang", lang)))
			.andExpect(status().isOk())
			.andReturn();
		if (result.getResponse().getContentAsString().contains("??")) {
			throw new AssertionError("Missing message key on /login (" + lang + ")");
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "en", "hr" })
	@WithAnonymousUser
	void loginPageFollowsThePrototypeInBothLanguages(String lang) throws Exception {
		boolean en = "en".equals(lang);
		mvc.perform(get("/login").param("logout", "").cookie(new Cookie("lang", lang)))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString(en ? "Sign in to SiteLog" : "Prijava u SiteLog")))
			.andExpect(content().string(containsString(en ? "Every shift." : "Svaka smjena.")))
			.andExpect(content().string(containsString(en ? "You have been signed out" : "Odjavljeni ste")))
			.andExpect(content().string(containsString("name=\"_csrf\"")))
			.andExpect(content().string(containsString("name=\"email\"")))
			.andExpect(content().string(containsString("name=\"password\"")))
			// anonymous page: no navigation, no user menu
			.andExpect(content().string(not(containsString("class=\"sidebar\""))))
			.andExpect(content().string(not(containsString("action=\"/logout\""))));
	}

	private void assertRendersWithoutMissingKeys(String page, String lang, String email) throws Exception {
		MvcResult result = mvc.perform(get(page).cookie(new Cookie("lang", lang))
				.with(user(userDetailsService.loadUserByUsername(email))))
			.andExpect(status().isOk())
			.andReturn();
		String html = result.getResponse().getContentAsString();
		// a missing key renders as ??key_locale??
		if (html.contains("??")) {
			throw new AssertionError("Missing message key on " + page + " (" + lang + "): "
					+ html.substring(html.indexOf("??"), Math.min(html.length(), html.indexOf("??") + 80)));
		}
	}

	@Test
	@WithUserDetails(ADMIN) // "New site" and "Delete site" are Admin actions
	void croatianIsUsedWhenChosen() throws Exception {
		mvc.perform(get("/sites").cookie(new Cookie("lang", "hr")))
			.andExpect(content().string(containsString("Novo gradilište")))
			.andExpect(content().string(containsString("Residential Complex Lanište")));
	}

	@Test
	void finishedFilterShowsTheEmptyFilterState() throws Exception {
		mvc.perform(get("/sites").param("status", "FINISHED"))
			.andExpect(content().string(containsString("No sites match the filter")))
			.andExpect(content().string(not(containsString("Residential Complex Lanište"))));
	}

	@Test
	void signedOffLogIsReadOnly() throws Exception {
		long signed = logId("ZG-01", "2026-10-26");
		mvc.perform(get("/daily-logs/{id}", signed))
			.andExpect(content().string(containsString("Signed off and locked")))
			.andExpect(content().string(not(containsString("/daily-logs/" + signed + "/edit"))))
			.andExpect(content().string(not(containsString("Remove entry"))))
			.andExpect(content().string(not(containsString("sign-off-form"))));
	}

	@Test
	void draftLogOffersEditSignOffAndDelete() throws Exception {
		long draft = logId("ZG-02", "2026-10-28");
		mvc.perform(get("/daily-logs/{id}", draft))
			.andExpect(content().string(containsString("/daily-logs/" + draft + "/edit")))
			.andExpect(content().string(containsString("/daily-logs/" + draft + "/sign-off")))
			.andExpect(content().string(containsString("/daily-logs/" + draft + "/delete")));
	}

	@Test
	void draftLinkedToAnIncidentHasNoDeleteButton() throws Exception {
		long linked = logId("ZG-01", "2026-10-29");
		mvc.perform(get("/daily-logs/{id}", linked))
			.andExpect(content().string(containsString("/daily-logs/" + linked + "/sign-off")))
			.andExpect(content().string(not(containsString("/daily-logs/" + linked + "/delete"))));
	}

	@Test
	@WithUserDetails(ADMIN) // "New site" and "Delete site" are Admin actions
	void siteWithRecordsExplainsWhyItCannotBeDeleted() throws Exception {
		mvc.perform(get("/sites/{id}", siteId("ZG-01")))
			.andExpect(content().string(containsString("This site cannot be deleted")))
			.andExpect(content().string(not(containsString("/delete\""))));
	}

	@Test
	@WithUserDetails(ADMIN)
	void newSiteHasTheEmptyDailyLogState() throws Exception {
		long manager = id("select id from app_user where email = 'manager@sitelog.test'");
		MvcResult created = mvc.perform(post("/sites").with(csrf())
				.param("code", "ZG-99").param("name", "Empty test site").param("address", "Ilica 1, Zagreb")
				.param("startDate", "2026-11-01").param("managerId", String.valueOf(manager)))
			.andExpect(status().is3xxRedirection())
			.andReturn();
		String detail = created.getResponse().getRedirectedUrl();
		mvc.perform(get(detail).param("tab", "logs"))
			.andExpect(content().string(containsString("No daily logs yet")))
			.andExpect(content().string(containsString("Delete this site?")));
	}

	@Test
	void emptyDailyLogShowsThePrototypeMessages() throws Exception {
		mvc.perform(post("/sites/{id}/daily-logs", siteId("ZG-01")).with(csrf())
				.param("action", "save").param("logDate", ""))
			.andExpect(status().isOk())
			.andExpect(view().name("dailylog/form"))
			.andExpect(content().string(containsString("Daily log could not be saved")))
			.andExpect(content().string(containsString("Date is required")))
			.andExpect(content().string(containsString("Add at least one work entry")));
	}

	@Test
	void hoursOutOfRangeShowTheMessageOnTheCrewRow() throws Exception {
		long crew = id("select id from crew where name = 'Babić Concrete'");
		mvc.perform(post("/sites/{id}/daily-logs", siteId("ZG-02")).with(csrf())
				.param("action", "save").param("logDate", LocalDate.now().toString())
				.param("workEntries[0].description", "Slab pour")
				.param("workEntries[0].crewAssignments[0].crewId", String.valueOf(crew))
				.param("workEntries[0].crewAssignments[0].hoursWorked", "30")
				.param("workEntries[0].crewAssignments[0].workerCount", "4"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("Hours worked must be between 0 and 24")))
			.andExpect(content().string(containsString("workEntries0.crewAssignments0.hoursWorked-error")));
	}

	@Test
	void rowButtonsAddAWorkEntryWithoutSaving() throws Exception {
		mvc.perform(post("/sites/{id}/daily-logs", siteId("ZG-02")).with(csrf())
				.param("action", "addEntry").param("logDate", "2026-11-02")
				.param("workEntries[0].description", "First"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("workEntries[1].description")))
			.andExpect(content().string(containsString("value=\"removeEntry-1\"")))
			.andExpect(content().string(not(containsString("Date is required"))));
	}

	@Test
	void createLogWithTwoEntriesAndCrewsThenShowIt() throws Exception {
		long siteId = siteId("ZG-02");
		long babic = id("select id from crew where name = 'Babić Concrete'");
		long kovac = id("select id from crew where name = 'Kovač Formwork'");
		long novak = id("select id from crew where name = 'Elektro Novak'");
		mvc.perform(post("/sites/{id}/daily-logs", siteId).with(csrf())
				.param("action", "save").param("logDate", "2026-11-03").param("weather", "CLOUDY")
				.param("notes", "Two activities")
				.param("workEntries[0].description", "Slab pour level 4")
				.param("workEntries[0].startTime", "07:00").param("workEntries[0].endTime", "15:00")
				.param("workEntries[0].crewAssignments[0].crewId", String.valueOf(babic))
				.param("workEntries[0].crewAssignments[0].hoursWorked", "7.5")
				.param("workEntries[0].crewAssignments[0].workerCount", "6")
				.param("workEntries[0].crewAssignments[1].crewId", String.valueOf(kovac))
				.param("workEntries[0].crewAssignments[1].hoursWorked", "4")
				.param("workEntries[0].crewAssignments[1].workerCount", "2")
				.param("workEntries[1].description", "Cable trays")
				.param("workEntries[1].crewAssignments[0].crewId", String.valueOf(novak))
				.param("workEntries[1].crewAssignments[0].hoursWorked", "8")
				.param("workEntries[1].crewAssignments[0].workerCount", "3"))
			.andExpect(redirectedUrl("/sites/" + siteId));
		long created = logId("ZG-02", "2026-11-03");
		mvc.perform(get("/daily-logs/{id}", created))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("2 work entries")))
			.andExpect(content().string(containsString("Slab pour level 4")))
			.andExpect(content().string(containsString("Elektro Novak")))
			.andExpect(content().string(containsString("7.5 hrs")));
	}

	@Test
	@WithUserDetails(ADMIN)
	void duplicateCrewNameIsShownOnTheField() throws Exception {
		mvc.perform(post("/crews").with(csrf())
				.param("name", "Kovač Formwork").param("company", "X d.o.o.").param("trade", "Formwork"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("Crew could not be created")))
			.andExpect(content().string(containsString("Name is already used")));
	}

	@Test
	void unknownRecordGivesTheOwn404Page() throws Exception {
		mvc.perform(get("/sites/{id}", 999_999))
			.andExpect(status().isNotFound())
			.andExpect(view().name("error/404"))
			.andExpect(content().string(containsString("Page not found")))
			.andExpect(content().string(containsString("does not exist")));
	}

	/** The error dispatch of the servlet container, as Spring Boot's BasicErrorController receives it. */
	@ParameterizedTest
	@ValueSource(ints = { 403, 404, 500, 400 })
	void containerErrorsUseTheOwnPagesWithoutDetails(int code) throws Exception {
		String expected = switch (code) {
			case 403 -> "Access denied";
			case 404 -> "Page not found";
			case 500 -> "Something went wrong";
			default -> "The request could not be processed";
		};
		mvc.perform(get("/error")
				.requestAttr(RequestDispatcher.ERROR_STATUS_CODE, code)
				.requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/sites/broken")
				.requestAttr(RequestDispatcher.ERROR_EXCEPTION, new IllegalStateException("secret internal detail"))
				.accept(MediaType.TEXT_HTML))
			.andExpect(status().is(code))
			.andExpect(content().string(containsString(expected)))
			.andExpect(content().string(not(containsString("secret internal detail"))))
			.andExpect(content().string(not(containsString("IllegalStateException"))));
	}

	@Test
	void staleVersionGivesTheOwn409Page() throws Exception {
		long draft = logId("ZG-01", "2026-10-29");
		mvc.perform(post("/daily-logs/{id}/sign-off", draft).with(csrf()).param("version", "-1"))
			.andExpect(status().isConflict())
			.andExpect(view().name("error/409"))
			.andExpect(content().string(containsString("changed by someone else")))
			.andExpect(content().string(containsString("Reload the page")));
	}

}
