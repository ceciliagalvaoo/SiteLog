package hr.algebra.sitelog.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import hr.algebra.sitelog.TestcontainersConfiguration;

/**
 * The AI draft flow end to end over real HTTP with the {@code stub} profile (never the real
 * model): the site manager turns a shift note into a draft, reviews and sends it (V14), the
 * safety supervisor signs it. Proves over the wire that
 * <ul>
 * <li>a draft is all the shift note produces - no incident until the supervisor acts;</li>
 * <li>an unsent draft is the manager's only: no notification yet, 403 for the supervisor;
 * sending it checks the rules of signing (422) and then notifies the supervisors;</li>
 * <li>signing a HIGH draft without the AR2 fields is a 422 listing them, and stores nothing;</li>
 * <li>completing them creates the incident (201 + Location), SIGNED_OFF by the supervisor and
 * reported by the manager, and the draft becomes ACCEPTED;</li>
 * <li>only the supervisor may sign (403 for the manager);</li>
 * <li>the daily cap answers 429 ProblemDetail and stores nothing.</li>
 * </ul>
 * The cap is lowered to 2 for this class; its own context (and so its own database).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "sitelog.ai.daily-request-limit=2")
@ActiveProfiles("stub")
class IncidentDraftHttpFlowTests {

	static final String DEMO_PASSWORD = "SiteLog-demo-2026";

	static final String MANAGER = "manager@sitelog.test";

	static final String SUPERVISOR = "supervisor@sitelog.test";

	static final String NOTE_MARK = "HTTP flow note";

	static final String TITLE = "HTTP flow incident";

	private static final Pattern TOKEN = Pattern.compile("\"token\"\\s*:\\s*\"([^\"]+)\"");


	@LocalServerPort
	int port;

	@Autowired
	JdbcTemplate jdbc;

	@BeforeEach
	@AfterEach
	void cleanUp() {
		String drafts = "select id from incident_draft where shift_note like '" + NOTE_MARK + "%'";
		String incidents = "select id from incident where title like '" + TITLE + "%'";
		jdbc.update("delete from notification where link in (select '/assisted-reporting/drafts/' || id from incident_draft "
				+ "where shift_note like ?) or link in (select '/incidents/' || id from incident where title like ?)",
				NOTE_MARK + "%", TITLE + "%");
		jdbc.update("delete from incident_draft where id in (" + drafts + ")");
		jdbc.update("delete from incident_affected_crew where incident_id in (" + incidents + ")");
		jdbc.update("delete from incident where id in (" + incidents + ")");
		jdbc.update("delete from ai_request_usage");
	}

	long count(String sql) {
		return jdbc.queryForObject(sql, Long.class);
	}

	long siteId(String code) {
		return jdbc.queryForObject("select id from site where code = ?", Long.class, code);
	}

	@Test
	void shiftNoteBecomesADraft_andOnlyTheSupervisorsSignatureMakesItAnIncident() throws Exception {
		Client manager = signedIn(MANAGER);
		Client supervisor = signedIn(SUPERVISOR);
		long incidentsBefore = count("select count(*) from incident");

		// 1. the site manager writes the note: 201 + Location of the draft, MANAGER_REVIEW, no incident, nobody told
		HttpResponse<String> created = manager.send("POST", "/api/v1/incident-drafts", """
				{"siteId":%d,"shiftNote":"%s: a worker fell from the scaffold on level 3 and was injured, first aid given."}"""
			.formatted(siteId("ZG-01"), NOTE_MARK));
		assertThat(created.statusCode()).isEqualTo(201);
		String draftPath = URI.create(created.headers().firstValue("Location").orElseThrow()).getPath();
		assertThat(draftPath).matches("/api/v1/incident-drafts/\\d+");
		assertThat(created.body()).contains("\"status\":\"MANAGER_REVIEW\"", "\"severity\":\"HIGH\"",
				"\"category\":\"FALL_FROM_HEIGHT\"", "\"incidentId\":null", "\"aiProposal\":{\"severity\":\"HIGH\"");
		long draftId = Long.parseLong(draftPath.substring(draftPath.lastIndexOf('/') + 1));
		assertThat(count("select count(*) from incident")).isEqualTo(incidentsBefore);
		String supervisorNotified = "select count(*) from notification n join app_user u on u.id = n.recipient_id "
				+ "where n.type = 'AI_DRAFT_SUBMITTED' and u.email = '" + SUPERVISOR + "' and n.link = "
				+ "'/assisted-reporting/drafts/" + draftId + "'";
		assertThat(count(supervisorNotified)).isZero();

		// 2. not sent yet: the supervisor has no right on it (403); the manager cannot sign his own draft
		String highWithoutFields = acceptBody("HIGH", false);
		assertThat(supervisor.send("POST", draftPath + "/accept", acceptBody("HIGH", true)).statusCode()).isEqualTo(403);
		assertThat(supervisor.send("POST", draftPath + "/reject", null).statusCode()).isEqualTo(403);
		assertThat(manager.send("POST", draftPath + "/accept", highWithoutFields).statusCode()).isEqualTo(403);

		// 2b. the manager sends HIGH without the investigation: 422 listing the fields, still with him
		HttpResponse<String> notSent = manager.send("POST", draftPath + "/submit", highWithoutFields);
		assertThat(notSent.statusCode()).isEqualTo(422);
		assertThat(notSent.body()).contains("\"field\":\"rootCause\"", "\"field\":\"authorityNotified\"");
		assertThat(count(supervisorNotified)).isZero();

		// 2c. completed and sent: PENDING_REVIEW, who sent it, the AI's proposal unchanged, supervisors told
		HttpResponse<String> sent = manager.send("POST", draftPath + "/submit",
				acceptBody("HIGH", true).replace("\"FALL_FROM_HEIGHT\"", "\"STRUCK_BY_OBJECT\""));
		assertThat(sent.statusCode()).isEqualTo(200);
		assertThat(sent.body()).contains("\"status\":\"PENDING_REVIEW\"", "\"category\":\"STRUCK_BY_OBJECT\"",
				"\"aiProposal\":{\"severity\":\"HIGH\",\"category\":\"FALL_FROM_HEIGHT\"",
				"\"submittedByName\":\"Marko");
		assertThat(count(supervisorNotified)).isEqualTo(1);
		assertThat(count("select count(*) from domain_action where action = 'INCIDENT_DRAFT_SUBMITTED' "
				+ "and entity_id = " + draftId + " and outcome = 'SUCCESS'")).isEqualTo(1);
		assertThat(manager.send("POST", draftPath + "/submit", null).statusCode()).isEqualTo(409);

		// 3. the supervisor signs HIGH without the AR2 fields: 422 listing them, nothing stored
		HttpResponse<String> refused = supervisor.send("POST", draftPath + "/accept", highWithoutFields);
		assertThat(refused.statusCode()).isEqualTo(422);
		assertThat(refused.body()).contains("\"code\":\"incident.flash.missingFields\"", "\"field\":\"rootCause\"",
				"\"field\":\"witnesses\"", "\"field\":\"medicalTreatment\"", "\"field\":\"authorityNotified\"");
		assertThat(count("select count(*) from incident")).isEqualTo(incidentsBefore);
		assertThat(supervisor.get(draftPath).body()).contains("\"status\":\"PENDING_REVIEW\"");

		// 4. completed: 201 + Location of the incident, SIGNED_OFF by the supervisor, reported by the manager
		HttpResponse<String> accepted = supervisor.send("POST", draftPath + "/accept", acceptBody("HIGH", true));
		assertThat(accepted.statusCode()).isEqualTo(201);
		String incidentPath = URI.create(accepted.headers().firstValue("Location").orElseThrow()).getPath();
		assertThat(incidentPath).matches("/api/v1/incidents/\\d+");
		assertThat(accepted.body()).contains("\"status\":\"SIGNED_OFF\"", "\"title\":\"" + TITLE + "\"");
		long incidentId = Long.parseLong(incidentPath.substring(incidentPath.lastIndexOf('/') + 1));
		assertThat(jdbc.queryForObject("select u.email from incident i join app_user u on u.id = i.signed_off_by "
				+ "where i.id = ?", String.class, incidentId)).isEqualTo(SUPERVISOR);
		assertThat(jdbc.queryForObject("select u.email from incident i join app_user u on u.id = i.reported_by "
				+ "where i.id = ?", String.class, incidentId)).isEqualTo(MANAGER);
		assertThat(supervisor.get(draftPath).body()).contains("\"status\":\"ACCEPTED\"",
				"\"incidentId\":" + incidentId, "\"reviewedByName\":");

		// 5. the audit trail: who signed the draft, and the incident's own timeline entry
		assertThat(count("select count(*) from domain_action where action = 'INCIDENT_DRAFT_ACCEPTED' "
				+ "and entity_type = 'INCIDENT_DRAFT' and entity_id = " + draftId + " and outcome = 'SUCCESS'"))
			.isEqualTo(1);
		assertThat(count("select count(*) from domain_action where action = 'INCIDENT_CREATED_FROM_DRAFT' "
				+ "and entity_id = " + incidentId)).isEqualTo(1);

		// 6. a decided draft cannot be signed again: 409, still one incident
		assertThat(supervisor.send("POST", draftPath + "/accept", acceptBody("HIGH", true)).statusCode()).isEqualTo(409);
		assertThat(count("select count(*) from incident where title = '" + TITLE + "'")).isEqualTo(1);
	}

	@Test
	void rejectedDraft_neverBecomesAnIncident() throws Exception {
		Client manager = signedIn(MANAGER);
		Client supervisor = signedIn(SUPERVISOR);
		long incidentsBefore = count("select count(*) from incident");

		HttpResponse<String> created = manager.send("POST", "/api/v1/incident-drafts", """
				{"siteId":%d,"shiftNote":"%s: forklift nearly hit a worker, nobody hurt."}""".formatted(siteId("ZG-01"),
				NOTE_MARK));
		String draftPath = URI.create(created.headers().firstValue("Location").orElseThrow()).getPath();
		assertThat(manager.send("POST", draftPath + "/submit", acceptBody("LOW", false)).statusCode()).isEqualTo(200);

		HttpResponse<String> rejected = supervisor.send("POST", draftPath + "/reject", null);
		assertThat(rejected.statusCode()).isEqualTo(200);
		assertThat(rejected.body()).contains("\"status\":\"REJECTED\"", "\"incidentId\":null");
		assertThat(count("select count(*) from incident")).isEqualTo(incidentsBefore);
	}

	@Test
	void discardedDraft_neverReachesTheSupervisor() throws Exception {
		Client manager = signedIn(MANAGER);
		Client supervisor = signedIn(SUPERVISOR);

		HttpResponse<String> created = manager.send("POST", "/api/v1/incident-drafts", """
				{"siteId":%d,"shiftNote":"%s: pallet tipped over, nobody near it."}""".formatted(siteId("ZG-01"),
				NOTE_MARK));
		String draftPath = URI.create(created.headers().firstValue("Location").orElseThrow()).getPath();

		HttpResponse<String> discarded = manager.send("POST", draftPath + "/discard", null);
		assertThat(discarded.statusCode()).isEqualTo(200);
		assertThat(discarded.body()).contains("\"status\":\"DISCARDED\"", "\"submittedByName\":null");
		assertThat(manager.send("POST", draftPath + "/discard", null).statusCode()).isEqualTo(409);
		assertThat(supervisor.send("POST", draftPath + "/reject", null).statusCode()).isEqualTo(403);
		assertThat(supervisor.get("/api/v1/incident-drafts").body()).doesNotContain(NOTE_MARK);
	}

	@Test
	void dailyCap_thirdNoteOfTheDay_is429ProblemDetail_andNothingIsStored() throws Exception {
		Client manager = signedIn(MANAGER);
		String body = """
				{"siteId":%d,"shiftNote":"%s: worker slipped on the stairs."}""".formatted(siteId("ZG-01"), NOTE_MARK);
		assertThat(manager.send("POST", "/api/v1/incident-drafts", body).statusCode()).isEqualTo(201);
		assertThat(manager.send("POST", "/api/v1/incident-drafts", body).statusCode()).isEqualTo(201);
		long draftsBefore = count("select count(*) from incident_draft");

		HttpResponse<String> third = manager.send("POST", "/api/v1/incident-drafts", body);

		assertThat(third.statusCode()).isEqualTo(429);
		assertThat(third.headers().firstValue("Content-Type")).hasValueSatisfying(
				type -> assertThat(type).startsWith("application/problem+json"));
		assertThat(third.body()).contains("\"status\":429", "\"code\":\"aiDraft.flash.limitReached\"");
		assertThat(count("select count(*) from incident_draft")).isEqualTo(draftsBefore);
		assertThat(manager.get("/api/v1/incident-drafts/usage").body()).contains("\"used\":2", "\"remaining\":0");
	}

	@Test
	void blankNote_is422_andIsNotCounted() throws Exception {
		Client manager = signedIn(MANAGER);

		HttpResponse<String> response = manager.send("POST", "/api/v1/incident-drafts",
				"{\"siteId\":%d,\"shiftNote\":\"   \"}".formatted(siteId("ZG-01")));

		assertThat(response.statusCode()).isEqualTo(422);
		assertThat(response.body()).contains("\"field\":\"shiftNote\"");
		assertThat(manager.get("/api/v1/incident-drafts/usage").body()).contains("\"used\":0");
	}

	private static String acceptBody(String severity, boolean ar2Fields) {
		String extra = ar2Fields
				? ",\"rootCause\":\"Guard rail missing\",\"witnesses\":\"Ivan Perić\",\"medicalTreatment\":\"First aid\",\"authorityNotified\":true"
				: "";
		return """
				{"severity":"%s","category":"FALL_FROM_HEIGHT","affectedCrewIds":[],"immediateAction":"First aid given.",
				 "title":"%s","description":"Worker fell from the scaffold.","occurredAt":"2026-11-02T10:20:00+01:00"%s}"""
			.formatted(severity, TITLE, extra);
	}

	// ---------------------------------------------------------------- client (same flow as RestApiHttpTests)

	private Client signedIn(String email) throws Exception {
		Client client = new Client();
		client.refreshCsrf();
		HttpResponse<String> login = client.http.send(HttpRequest.newBuilder(client.uri("/login"))
			.header("Content-Type", "application/x-www-form-urlencoded")
			.POST(HttpRequest.BodyPublishers.ofString("email=" + encode(email) + "&password=" + encode(DEMO_PASSWORD)
					+ "&_csrf=" + encode(client.csrf)))
			.build(), HttpResponse.BodyHandlers.ofString());
		assertThat(login.statusCode()).as("login of " + email).isEqualTo(302);
		client.refreshCsrf();
		return client;
	}

	private static String encode(String value) {
		return URLEncoder.encode(value, StandardCharsets.UTF_8);
	}

	private final class Client {

		final HttpClient http = HttpClient.newBuilder()
			.cookieHandler(new CookieManager())
			.followRedirects(HttpClient.Redirect.NEVER)
			.build();

		String csrf;

		URI uri(String path) {
			return URI.create("http://localhost:" + port + path);
		}

		void refreshCsrf() throws IOException, InterruptedException {
			Matcher matcher = TOKEN.matcher(get("/api/v1/csrf").body());
			assertThat(matcher.find()).isTrue();
			csrf = matcher.group(1);
		}

		HttpResponse<String> get(String path) throws IOException, InterruptedException {
			return http.send(HttpRequest.newBuilder(uri(path)).header("Accept", "application/json").GET().build(),
					HttpResponse.BodyHandlers.ofString());
		}

		HttpResponse<String> send(String method, String path, String json) throws IOException, InterruptedException {
			HttpRequest.Builder request = HttpRequest.newBuilder(uri(path))
				.header("Accept", "application/json")
				.method(method, json == null ? HttpRequest.BodyPublishers.noBody()
						: HttpRequest.BodyPublishers.ofString(json));
			if (json != null) {
				request.header("Content-Type", "application/json");
			}
			if (csrf != null) {
				request.header("X-CSRF-TOKEN", csrf);
			}
			return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
		}

	}

}
