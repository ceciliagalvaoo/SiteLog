package hr.algebra.sitelog.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.anonymous;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.Cookie;

import org.attoparser.config.ParseConfiguration;
import org.attoparser.dom.DOMMarkupParser;
import org.attoparser.dom.Element;
import org.attoparser.dom.INestableNode;
import org.attoparser.dom.INode;
import org.attoparser.dom.Text;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import hr.algebra.sitelog.TestcontainersConfiguration;
import hr.algebra.sitelog.i18n.MessageBundleAuditTests;
import hr.algebra.sitelog.user.service.PasswordPolicy;

/**
 * Rendered i18n audit (LO7): every screen of the application, as every role that opens it, in
 * English and in Croatian - lists, details, forms, empty and filtered states, the AI screens, the
 * compliance report, the revision history, the reopen queue, login, profile, user administration
 * and the 400 / 403 / 404 / 409 / 500 pages - is checked for
 * <ul>
 * <li>no missing key ({@code ??key_locale??}) and {@code <html lang>} set to the chosen language;</li>
 * <li>no text of the OTHER language: a text node or a visible attribute (placeholder, title,
 * aria-label, alt, data-label of the stacked mobile tables) that equals a message of the other
 * bundle which differs from this bundle means a hard-coded or wrongly resolved text.</li>
 * </ul>
 * Plus form validation errors (Bean Validation, business rules, conversion errors) and the REST
 * ProblemDetail in both languages, and the date, time and decimal formats per locale (the percent
 * format is checked in {@code ComplianceReportControllerTests}).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class I18nRenderingAuditTests {

	static final String ADMIN = "admin@sitelog.test";

	static final String MANAGER = "manager@sitelog.test";

	static final String SPLIT_MANAGER = "manager.split@sitelog.test";

	static final String SUPERVISOR = "supervisor@sitelog.test";

	static final String INSPECTOR = "inspector@sitelog.test";

	static Map<String, Map<String, String>> bundles;

	/** Per language: the messages of the OTHER language that must never appear on its pages. */
	static Map<String, Set<String>> foreign;

	@Autowired
	MockMvc mvc;

	@Autowired
	UserDetailsService userDetailsService;

	@Autowired
	JdbcTemplate jdbc;

	@BeforeAll
	static void loadBundles() throws Exception {
		Map<String, String> en = MessageBundleAuditTests.load(MessageBundleAuditTests.RESOURCES.resolve("messages.properties"));
		Map<String, String> hr = MessageBundleAuditTests.load(MessageBundleAuditTests.RESOURCES.resolve("messages_hr.properties"));
		bundles = Map.of("en", en, "hr", hr);
		Set<String> seed = seedTexts();
		foreign = Map.of("en", foreignTexts(hr, en, seed), "hr", foreignTexts(en, hr, seed));
	}

	/**
	 * Strings of the demo data ('Electrical' is the trade of a seed crew and also the English name
	 * of an incident category): what users typed is shown as typed, it is not a UI text.
	 */
	private static Set<String> seedTexts() throws Exception {
		Set<String> texts = new HashSet<>();
		Pattern quoted = Pattern.compile("'([^']*+(?:''[^']*+)*+)'");
		try (Stream<Path> files = Files.list(MessageBundleAuditTests.RESOURCES.resolve("db/migration"))) {
			for (Path file : files.filter(f -> f.toString().endsWith(".sql")).toList()) {
				// without the -- comments, whose apostrophes ("manager's") would pair the quotes wrongly
				String sql = Files.readString(file, StandardCharsets.UTF_8).replaceAll("(?m)--.*$", "");
				Matcher matcher = quoted.matcher(sql);
				while (matcher.find()) {
					texts.add(matcher.group(1).replace("''", "'"));
				}
			}
		}
		return texts;
	}

	/**
	 * Texts of {@code other} that differ from {@code own} for the same key and are not a text of
	 * {@code own} at all (e.g. "Status" is the same word in both). Messages with arguments are
	 * skipped (they never appear verbatim), as are very short ones and the demo data.
	 */
	private static Set<String> foreignTexts(Map<String, String> other, Map<String, String> own, Set<String> seed) {
		Set<String> ownValues = new HashSet<>(own.values());
		Set<String> texts = new HashSet<>();
		other.forEach((key, value) -> {
			if (!value.equals(own.get(key)) && !ownValues.contains(value) && !seed.contains(value) && !value.contains("{")
					&& value.codePoints().filter(Character::isLetter).count() >= 3) {
				texts.add(value);
			}
		});
		return texts;
	}

	private String text(String lang, String key) {
		return bundles.get(lang).get(key);
	}

	// ---------------------------------------------------------------- seed lookups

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

	private long incidentId(String title) {
		return id("select id from incident where title = '" + title + "'");
	}

	private long userId(String email) {
		return id("select id from app_user where email = '" + email + "'");
	}

	private long draftId(String siteCode) {
		return id("select d.id from incident_draft d join site s on s.id = d.site_id where s.code = '" + siteCode + "'");
	}

	record Screen(String email, String url) {
	}

	/** Every GET screen of the application with the role that sees the most on it. */
	private List<Screen> screens() {
		long zg01 = siteId("ZG-01");
		long signed = logId("ZG-01", "2026-10-26");
		long reopened = logId("ZG-01", "2026-10-28");
		long draft = logId("ZG-01", "2026-10-29");
		long pending = logId("ST-01", "2026-10-27");
		long entry = id("select min(id) from work_entry where daily_log_id = " + draft);
		long assignment = id("select min(id) from crew_assignment where work_entry_id = " + entry);
		long crew = id("select id from crew where name = 'Kovač Formwork'");
		long fall = incidentId("Fall from slab edge");
		long scaffold = incidentId("Scaffold tube dropped from level 4");
		long openAction = id("select id from corrective_action where incident_id = " + fall + " and status = 'OPEN'");
		List<Screen> screens = new ArrayList<>();
		for (String url : List.of("/sites", "/sites?status=FINISHED", "/sites?q=nothing-matches", "/sites/" + zg01,
				"/sites/" + zg01 + "?tab=logs", "/sites/" + zg01 + "?tab=incidents", "/sites/" + zg01 + "/compliance",
				"/sites/" + zg01 + "/daily-logs/new", "/daily-logs/" + signed, "/daily-logs/" + reopened,
				"/daily-logs/" + draft, "/daily-logs/" + draft + "/edit", "/daily-logs/" + draft + "/work-entries/new",
				"/daily-logs/" + draft + "/work-entries/" + entry + "/edit",
				"/daily-logs/" + draft + "/work-entries/" + entry + "/crew-assignments/new",
				"/daily-logs/" + draft + "/crew-assignments/" + assignment + "/edit", "/daily-logs/" + reopened + "/history",
				"/daily-logs/" + pending, "/daily-logs/" + pending + "/history", "/crews", "/notifications",
				"/incidents", "/incidents?status=CLOSED&severity=LOW", "/sites/" + zg01 + "/incidents",
				"/sites/" + zg01 + "/incidents/new", "/incidents/" + incidentId("Worker slipped on wet stairs"),
				"/incidents/" + incidentId("Worker slipped on wet stairs") + "/edit", "/incidents/" + fall,
				"/assisted-reporting", "/assisted-reporting/drafts", "/assisted-reporting/drafts?status=REJECTED",
				"/assisted-reporting/drafts/" + draftId("ZG-01"), "/assisted-reporting/drafts/" + draftId("ZG-02"),
				"/profile")) {
			screens.add(new Screen(MANAGER, url));
		}
		for (String url : List.of("/reopen-requests", "/incidents/" + scaffold, "/incidents/" + fall + "/corrective-actions/new",
				"/incidents/" + fall + "/corrective-actions/" + openAction + "/edit", "/daily-logs/" + pending,
				"/assisted-reporting", "/assisted-reporting/drafts/" + draftId("ST-01"), "/profile")) {
			screens.add(new Screen(SUPERVISOR, url));
		}
		for (String url : List.of("/reports/compliance", "/reports/compliance?from=2026-10-01&to=2026-11-15&actions=OVERDUE",
				"/reports/compliance?from=2026-11-10&to=2026-10-01", "/reports/compliance?from=2020-01-01&to=2020-01-31",
				"/sites", "/incidents", "/profile")) {
			screens.add(new Screen(INSPECTOR, url));
		}
		for (String url : List.of("/sites/new", "/sites/" + zg01 + "/edit", "/crews/new", "/crews/" + crew + "/edit",
				"/admin/users", "/admin/users?q=nobody-matches", "/admin/users/new",
				"/admin/users/" + userId(MANAGER) + "/edit", "/admin/users/" + userId(INSPECTOR) + "/edit")) {
			screens.add(new Screen(ADMIN, url));
		}
		screens.add(new Screen(SPLIT_MANAGER, "/assisted-reporting"));
		screens.add(new Screen(null, "/login"));
		screens.add(new Screen(null, "/login?error"));
		screens.add(new Screen(null, "/login?logout"));
		screens.add(new Screen(null, "/login?expired"));
		return screens;
	}

	private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, String email, String lang) {
		request.cookie(new Cookie("lang", lang));
		return email == null ? request.with(anonymous()) : request.with(user(userDetailsService.loadUserByUsername(email)));
	}

	// ---------------------------------------------------------------- every screen

	@ParameterizedTest
	@ValueSource(strings = { "en", "hr" })
	void everyScreenIsEntirelyInTheChosenLanguage(String lang) throws Exception {
		for (Screen screen : screens()) {
			String html = mvc.perform(as(get(screen.url()), screen.email(), lang))
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
			audit(html, lang, screen.url() + " as " + screen.email());
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "en", "hr" })
	void errorPagesAreTranslated(String lang) throws Exception {
		Map<Integer, String> titles = Map.of(400, "error.generic.title", 403, "error.403.title", 404, "error.404.title",
				500, "error.500.title");
		for (Map.Entry<Integer, String> error : titles.entrySet()) {
			String html = mvc.perform(as(get("/error"), MANAGER, lang)
					.requestAttr(RequestDispatcher.ERROR_STATUS_CODE, error.getKey())
					.requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/sites/broken")
					.accept(MediaType.TEXT_HTML))
				.andExpect(status().is(error.getKey()))
				.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
			assertThat(html).contains(text(lang, error.getValue()));
			audit(html, lang, "error " + error.getKey());
		}
		// rendered by the exception handler (MockMvc has no container error dispatch for the 403 of
		// Spring Security, hence the /error requests above): unknown record, stale version
		String notFound = mvc.perform(as(get("/sites/999999"), MANAGER, lang)).andExpect(status().isNotFound())
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		assertThat(notFound).contains(text(lang, "error.404.title"));
		audit(notFound, lang, "404 unknown site");
		String conflict = mvc.perform(as(post("/daily-logs/{id}/sign-off", logId("ZG-01", "2026-10-29")), MANAGER, lang)
				.with(csrf()).param("version", "-1"))
			.andExpect(status().isConflict())
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		assertThat(conflict).contains(text(lang, "error.409.title"));
		audit(conflict, lang, "409 stale version");
	}

	// ---------------------------------------------------------------- validation messages

	private String postForm(MockHttpServletRequestBuilder request, String email, String lang, String... expectedKeys)
			throws Exception {
		String html = mvc.perform(as(request, email, lang).with(csrf()))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		for (String key : expectedKeys) {
			assertThat(html).as("%s (%s)", key, lang).contains(escape(text(lang, key)));
		}
		audit(html, lang, request.toString());
		return html;
	}

	private static String escape(String text) {
		return text.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;");
	}

	@ParameterizedTest
	@ValueSource(strings = { "en", "hr" })
	void formErrorsAreShownInTheChosenLanguage(String lang) throws Exception {
		long crew = id("select id from crew where name = 'Babić Concrete'");
		// Bean Validation (@NotNull / @NotEmpty with message keys)
		postForm(post("/sites/{id}/daily-logs", siteId("ZG-01")).param("action", "save").param("logDate", ""), MANAGER,
				lang, "dailyLog.form.error.title", "validation.dailyLog.date.required",
				"validation.dailyLog.workEntries.required");
		// range check and conversion error (typeMismatch) on the crew rows
		postForm(post("/sites/{id}/daily-logs", siteId("ZG-02")).param("action", "save").param("logDate", "2026-11-02")
			.param("workEntries[0].description", "Slab pour")
			.param("workEntries[0].crewAssignments[0].crewId", String.valueOf(crew))
			.param("workEntries[0].crewAssignments[0].hoursWorked", "30")
			.param("workEntries[0].crewAssignments[0].workerCount", "many"), MANAGER, lang,
				"validation.crewAssignment.hoursWorked.range", "typeMismatch.java.lang.Integer");
		// AR2: the investigation fields of a High incident
		postForm(post("/sites/{id}/incidents", siteId("ZG-01")).param("title", "Fall from ladder")
			.param("occurredAt", "2026-10-29T09:30").param("severity", "HIGH").param("category", "FALL_FROM_HEIGHT")
			.param("description", "A worker fell from a step ladder."), MANAGER, lang,
				"validation.incident.rootCause.required", "validation.incident.witnesses.required",
				"validation.incident.authorityNotified.required");
		// {min} / {max} of the password constraint interpolated in both languages
		String password = postForm(post("/profile/password").param("currentPassword", "whatever-it-is")
			.param("newPassword", "short").param("confirmPassword", "short"), MANAGER, lang);
		assertThat(password).contains(text(lang, "validation.password.size")
			.replace("{min}", String.valueOf(PasswordPolicy.MIN_LENGTH))
			.replace("{max}", String.valueOf(PasswordPolicy.MAX_BYTES)));
		// business rule from the service (InvalidFieldException -> rejectValue)
		postForm(post("/crews").param("name", "Kovač Formwork").param("company", "X d.o.o.").param("trade", "Formwork"),
				ADMIN, lang, "validation.crew.name.duplicate");
		postForm(post("/sites").param("code", "").param("name", "").param("address", ""), ADMIN, lang,
				"validation.site.code.required", "validation.site.name.required", "validation.site.address.required");
		postForm(post("/assisted-reporting").param("siteId", "").param("shiftNote", ""), MANAGER, lang,
				"validation.aiDraft.site.required");
	}

	@ParameterizedTest
	@ValueSource(strings = { "en", "hr" })
	void compliancePeriodErrorIsTranslated(String lang) throws Exception {
		String html = mvc.perform(as(get("/reports/compliance").param("from", "2026-11-10").param("to", "2026-10-01"),
				INSPECTOR, lang))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		assertThat(html).contains(escape(text(lang, "validation.report.period.order")));
	}

	/** The REST API answers in the language of the {@code lang} cookie as well (ProblemDetail errors). */
	@ParameterizedTest
	@ValueSource(strings = { "en", "hr" })
	void restValidationErrorsFollowTheLanguageCookie(String lang) throws Exception {
		ResultActions result = mvc.perform(as(post("/api/v1/sites"), ADMIN, lang).with(csrf())
			.contentType(MediaType.APPLICATION_JSON).content("{}"));
		result.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[*].message", hasItem(text(lang, "validation.site.code.required"))))
			.andExpect(jsonPath("$.errors[*].code", hasItem("validation.site.code.required")));
	}

	// ---------------------------------------------------------------- dates and numbers

	@Test
	void datesTimesAndHoursFollowTheLocale() throws Exception {
		long draft = logId("ZG-01", "2026-10-29");
		long entry = id("select min(id) from work_entry where daily_log_id = " + draft);
		jdbc.update("update crew_assignment set hours_worked = 7.25 where id = (select min(id) from crew_assignment where work_entry_id = ?)", entry);
		String en = mvc.perform(as(get("/daily-logs/{id}", draft), MANAGER, "en")).andReturn().getResponse()
			.getContentAsString(StandardCharsets.UTF_8);
		String hr = mvc.perform(as(get("/daily-logs/{id}", draft), MANAGER, "hr")).andReturn().getResponse()
			.getContentAsString(StandardCharsets.UTF_8);
		assertThat(en).contains("Thursday, 29 October 2026").contains("7.25 hrs").doesNotContain("7,25");
		assertThat(hr).contains("četvrtak, 29. listopada 2026.").contains("7,25 h").doesNotContain("7.25");

		long signed = logId("ZG-01", "2026-10-26");
		String signedEn = mvc.perform(as(get("/daily-logs/{id}", signed), MANAGER, "en")).andReturn().getResponse()
			.getContentAsString(StandardCharsets.UTF_8);
		String signedHr = mvc.perform(as(get("/daily-logs/{id}", signed), MANAGER, "hr")).andReturn().getResponse()
			.getContentAsString(StandardCharsets.UTF_8);
		// format.datetime of the sign-off: "26 Oct 2026, 18:02" / "26. 10. 2026. 18:02"
		assertThat(signedEn).containsPattern(Pattern.compile("\\d{1,2} [A-Z][a-z]{2} \\d{4}, \\d{2}:\\d{2}"));
		assertThat(signedHr).containsPattern(Pattern.compile("\\d{1,2}\\. \\d{1,2}\\. \\d{4}\\. \\d{2}:\\d{2}"));
	}

	// ---------------------------------------------------------------- the audit

	private static final List<String> VISIBLE_ATTRIBUTES = List.of("placeholder", "title", "aria-label", "alt", "data-label");

	private void audit(String html, String lang, String where) throws Exception {
		int missing = html.indexOf("??");
		assertThat(missing).as("missing message key on %s (%s): %s", where, lang,
				missing < 0 ? "" : html.substring(missing, Math.min(html.length(), missing + 80))).isNegative();
		assertThat(html).as("<html lang> on %s", where).containsPattern("<html[^>]* lang=\"" + lang + "\"");
		List<String> texts = new ArrayList<>();
		collectVisibleTexts(new DOMMarkupParser(ParseConfiguration.htmlConfiguration()).parse(html), texts);
		List<String> leaks = texts.stream().filter(foreign.get(lang)::contains).distinct().toList();
		assertThat(leaks).as("texts of the other language on %s (%s)", where, lang).isEmpty();
	}

	private static void collectVisibleTexts(INestableNode parent, List<String> out) {
		for (INode node : parent.getChildren()) {
			if (node instanceof Text text) {
				String content = text.getContent().replaceAll("\\s+", " ").strip();
				if (!content.isEmpty()) {
					out.add(org.springframework.web.util.HtmlUtils.htmlUnescape(content));
				}
			}
			else if (node instanceof Element element) {
				String name = element.getElementName().toLowerCase(Locale.ROOT);
				Map<String, String> attributes = element.getAttributeMap();
				// a language's own name (EN / HR in the switcher) is marked with lang and stays as it is
				if (name.equals("script") || name.equals("style") || (!name.equals("html") && attributes.containsKey("lang"))) {
					continue;
				}
				for (String attribute : VISIBLE_ATTRIBUTES) {
					String value = attributes.get(attribute);
					if (value != null) {
						out.add(org.springframework.web.util.HtmlUtils.htmlUnescape(value.strip()));
					}
				}
				collectVisibleTexts(element, out);
			}
		}
	}

}
