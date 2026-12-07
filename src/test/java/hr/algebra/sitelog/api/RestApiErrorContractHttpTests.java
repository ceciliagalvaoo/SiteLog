package hr.algebra.sitelog.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.CookieManager;
import java.net.CookieStore;
import java.net.HttpCookie;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import hr.algebra.sitelog.TestcontainersConfiguration;

/**
 * The error contract of the REST API over real HTTP, with the real services and the V4 seed:
 * every refusal is an {@code application/problem+json} {@code ProblemDetail} with
 * {@code status}, {@code title}, {@code detail}, {@code instance} and the message {@code code}.
 * The {@code @WebMvcTest} slices check the status mapping with mocked services; this class
 * checks what the real services decide - a child addressed under the wrong parent is a 404 (not
 * the child of another record), a stale {@code version} on a PUT is a 409 that changes nothing,
 * a broken business rule is a 422 with {@code errors[]}.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class RestApiErrorContractHttpTests {

	static final String DEMO_PASSWORD = "SiteLog-demo-2026";

	static final String TEST_INCIDENT = "API contract incident";

	private static final Pattern VERSION = Pattern.compile("\"version\":(\\d+)");

	private static final Pattern TOKEN = Pattern.compile("\"token\"\\s*:\\s*\"([^\"]+)\"");

	@LocalServerPort
	int port;

	@Autowired
	JdbcTemplate jdbc;

	@AfterEach
	void cleanUp() {
		String incidents = "select id from incident where title like '" + TEST_INCIDENT + "%'";
		jdbc.update("delete from notification where link in (select '/incidents/' || id from incident where title like ?)",
				TEST_INCIDENT + "%");
		jdbc.update("delete from corrective_action where incident_id in (" + incidents + ")");
		jdbc.update("delete from incident_affected_crew where incident_id in (" + incidents + ")");
		jdbc.update("delete from incident where title like ?", TEST_INCIDENT + "%");
	}

	// ------------------------------------------------------------------ 404 under the wrong parent

	@Test
	void workEntryAddressedUnderAnotherLog_is404Problem() throws Exception {
		long entryId = jdbc.queryForObject("select id from work_entry order by id limit 1", Long.class);
		long otherLog = jdbc.queryForObject("""
				select id from daily_log where id <> (select daily_log_id from work_entry where id = ?)
				order by id limit 1""", Long.class, entryId);
		String path = "/api/v1/daily-logs/" + otherLog + "/work-entries/" + entryId;

		HttpResponse<String> response = signedIn("inspector@sitelog.test").get(path);

		assertProblem(response, 404, path, "error.notFound");
	}

	@Test
	void correctiveActionAddressedUnderAnotherIncident_is404Problem() throws Exception {
		long actionId = jdbc.queryForObject("select id from corrective_action order by id limit 1", Long.class);
		long otherIncident = jdbc.queryForObject("""
				select id from incident where id <> (select incident_id from corrective_action where id = ?)
				order by id limit 1""", Long.class, actionId);
		String path = "/api/v1/incidents/" + otherIncident + "/corrective-actions/" + actionId;

		assertProblem(signedIn("supervisor@sitelog.test").get(path), 404, path, "error.notFound");
	}

	@Test
	void approvingAReopenRequestUnderAnotherLog_is404_andDecidesNothing() throws Exception {
		var request = jdbc.queryForMap("select id, daily_log_id, status, decided_at from log_reopen_request order by id limit 1");
		long otherLog = jdbc.queryForObject("select id from daily_log where id <> ? order by id limit 1", Long.class,
				request.get("daily_log_id"));
		String path = "/api/v1/daily-logs/" + otherLog + "/reopen-requests/" + request.get("id") + "/approve";

		HttpResponse<String> response = signedIn("supervisor@sitelog.test").send("POST", path, "{}");

		assertProblem(response, 404, path, "error.notFound");
		assertThat(jdbc.queryForMap("select id, daily_log_id, status, decided_at from log_reopen_request where id = ?",
				request.get("id"))).isEqualTo(request);
	}

	@Test
	void unknownIncident_onPut_is404Problem() throws Exception {
		String path = "/api/v1/incidents/999999";

		HttpResponse<String> response = signedIn("supervisor@sitelog.test").send("PUT", path,
				incident(0, "MEDIUM", TEST_INCIDENT, ""));

		assertProblem(response, 404, path, "error.notFound");
	}

	// ------------------------------------------------------------------ 201 / 409 / 422 on one incident

	@Test
	void incidentPut_staleVersionIs409AndChangesNothing_ruleBreakIs422WithErrors_invalidBodyIs400()
			throws Exception {
		Client manager = signedIn("manager@sitelog.test");
		long siteId = jdbc.queryForObject("""
				select s.id from site s join app_user u on u.id = s.manager_id
				where u.email = 'manager@sitelog.test' order by s.id limit 1""", Long.class);

		HttpResponse<String> created = manager.send("POST", "/api/v1/sites/" + siteId + "/incidents",
				report("MEDIUM", TEST_INCIDENT));
		assertThat(created.statusCode()).isEqualTo(201);
		String location = created.headers().firstValue("Location").orElseThrow();
		String path = URI.create(location).getPath();
		assertThat(location).isEqualTo("http://localhost:" + port + path);
		long readVersion = version(created);

		// first writer wins
		HttpResponse<String> first = manager.send("PUT", path, incident(readVersion, "MEDIUM", TEST_INCIDENT + " v2", ""));
		assertThat(first.statusCode()).isEqualTo(200);
		assertThat(version(first)).isGreaterThan(readVersion);

		// second writer still holds the old version
		HttpResponse<String> stale = manager.send("PUT", path, incident(readVersion, "MEDIUM", TEST_INCIDENT + " v3", ""));
		assertProblem(stale, 409, path, "incident.flash.conflict");
		assertThat(jdbc.queryForObject("select title from incident where id = ?", String.class, idOf(path)))
			.as("the stale write changed nothing").isEqualTo(TEST_INCIDENT + " v2");

		// raising to HIGH without the AR2 extra fields: 422 listing each missing field
		HttpResponse<String> high = manager.send("PUT", path, incident(version(first), "HIGH", TEST_INCIDENT, ""));
		assertProblem(high, 422, path, "incident.flash.missingFields");
		assertThat(high.body()).contains("\"errors\":[", "\"field\":\"rootCause\"", "\"field\":\"witnesses\"",
				"\"field\":\"medicalTreatment\"", "\"field\":\"authorityNotified\"");
		assertThat(jdbc.queryForObject("select severity from incident where id = ?", String.class, idOf(path)))
			.isEqualTo("MEDIUM");

		// Bean Validation: 400 with one entry per invalid field, the service is not reached
		HttpResponse<String> invalid = manager.send("PUT", path, """
				{"version":%d,"occurredAt":"%s","title":" ","description":"d","category":"SLIP_TRIP"}"""
			.formatted(version(first), occurredAt()));
		assertProblem(invalid, 400, path, "validation.request.invalid");
		assertThat(invalid.body()).contains("\"field\":\"title\"", "\"field\":\"severity\"");

		HttpResponse<String> deleted = manager.send("DELETE", path + "?version=" + version(first), null);
		assertThat(deleted.statusCode()).isEqualTo(204);
		assertProblem(manager.get(path), 404, path, "error.notFound");
	}

	// ------------------------------------------------------------------ no API controller reached

	@Test
	void unknownApiPath_is404Problem_notBootsDefaultJson() throws Exception {
		String path = "/api/v1/nao-existe";

		HttpResponse<String> response = signedIn("inspector@sitelog.test").get(path);

		assertProblem(response, 404, path, "error.api.routeNotFound");
		assertThat(response.body()).doesNotContain("\"timestamp\"", "\"path\"");
	}

	@Test
	void wrongMethodOnApiPath_is405ProblemWithAllow_inTheCookieLanguage() throws Exception {
		Client client = signedIn("manager@sitelog.test");
		String path = "/api/v1/sites";
		// the login already set the cookie to the manager's preferred language; force each one
		client.language("en");

		HttpResponse<String> english = client.send("PATCH", path, "{}");
		assertProblem(english, 405, path, "error.api.methodNotAllowed");
		assertThat(english.headers().firstValue("Allow")).hasValueSatisfying(
				allow -> assertThat(allow).contains("GET", "POST"));
		assertThat(english.body()).contains("The method PATCH is not supported");

		client.language("hr");
		HttpResponse<String> croatian = client.send("PATCH", path, "{}");
		assertProblem(croatian, 405, path, "error.api.methodNotAllowed");
		assertThat(croatian.body()).contains("Metoda PATCH nije podr");
	}

	@Test
	void malformedJsonAndWrongContentType_areProblemsWithCode_inTheCookieLanguage() throws Exception {
		Client client = signedIn("manager@sitelog.test");
		String path = "/api/v1/sites";

		client.language("en");
		HttpResponse<String> malformed = client.send("POST", path, "{nope");
		assertProblem(malformed, 400, path, "error.api.unreadableBody");
		assertThat(malformed.body()).contains("The request body could not be read");

		client.language("hr");
		assertThat(client.send("POST", path, "{nope").body()).contains("Tijelo zahtjeva nije moguće pročitati");
		HttpResponse<String> wrongType = client.sendAs("POST", path, "text/plain", "name");
		assertProblem(wrongType, 415, path, "error.api.unsupportedMediaType");
		assertThat(wrongType.body()).contains("Vrsta sadržaja text/plain", "nije podržana; pošaljite application/json");
	}

	@Test
	void screens_keepTheHtmlErrorPages() throws Exception {
		Client client = signedIn("manager@sitelog.test");

		HttpResponse<String> unknown = client.html("GET", "/nao-existe");
		assertThat(unknown.statusCode()).isEqualTo(404);
		assertThat(unknown.headers().firstValue("Content-Type")).hasValueSatisfying(
				type -> assertThat(type).startsWith("text/html"));
		assertThat(unknown.body()).contains("<html").doesNotContain("error.api.");

		HttpResponse<String> wrongMethod = client.html("PATCH", "/sites");
		assertThat(wrongMethod.statusCode()).isEqualTo(405);
		assertThat(wrongMethod.headers().firstValue("Content-Type")).hasValueSatisfying(
				type -> assertThat(type).startsWith("text/html"));
	}

	// ------------------------------------------------------------------ helpers

	private static void assertProblem(HttpResponse<String> response, int status, String instance, String code) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
				type -> assertThat(type).startsWith("application/problem+json"));
		assertThat(response.body()).contains("\"status\":" + status, "\"instance\":\"" + instance + "\"",
				"\"code\":\"" + code + "\"", "\"title\":", "\"detail\":").doesNotContain("<html", "Exception");
	}

	private static String occurredAt() {
		return OffsetDateTime.now(ZoneOffset.UTC).minusDays(1).truncatedTo(ChronoUnit.MINUTES).toString();
	}

	private static String report(String severity, String title) {
		return """
				{"occurredAt":"%s","title":"%s","description":"Worker slipped on the wet deck",
				 "severity":"%s","category":"SLIP_TRIP"}""".formatted(occurredAt(), title, severity);
	}

	private static String incident(long version, String severity, String title, String extra) {
		return """
				{"version":%d,"occurredAt":"%s","title":"%s","description":"Worker slipped on the wet deck",
				 "severity":"%s","category":"SLIP_TRIP"%s}""".formatted(version, occurredAt(), title, severity, extra);
	}

	private static long idOf(String path) {
		return Long.parseLong(path.substring(path.lastIndexOf('/') + 1));
	}

	private static long version(HttpResponse<String> response) {
		Matcher matcher = VERSION.matcher(response.body());
		assertThat(matcher.find()).as("version in " + response.body()).isTrue();
		return Long.parseLong(matcher.group(1));
	}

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

	/** Same client as {@code RestApiHttpTests}: session cookie, CSRF token as a header on writes. */
	private final class Client {

		final CookieManager cookieManager = new CookieManager();

		final HttpClient http = HttpClient.newBuilder()
			.cookieHandler(cookieManager)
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

		/** Same as the language switcher: the {@code lang} cookie the CookieLocaleResolver reads. */
		void language(String tag) {
			CookieStore store = cookieManager.getCookieStore();
			// replace the cookie the login set (the user's preferred language)
			store.getCookies().stream().filter(cookie -> "lang".equals(cookie.getName())).toList()
				.forEach(cookie -> store.remove(null, cookie));
			HttpCookie cookie = new HttpCookie("lang", tag);
			cookie.setPath("/");
			cookie.setVersion(0);
			store.add(uri("/"), cookie);
		}

		/** A browser request (HTML accepted), CSRF header included so the filter chain lets it through. */
		HttpResponse<String> html(String method, String path) throws IOException, InterruptedException {
			return http.send(HttpRequest.newBuilder(uri(path))
				.header("Accept", "text/html")
				.header("X-CSRF-TOKEN", csrf)
				.method(method, HttpRequest.BodyPublishers.noBody())
				.build(), HttpResponse.BodyHandlers.ofString());
		}

		HttpResponse<String> get(String path) throws IOException, InterruptedException {
			return http.send(HttpRequest.newBuilder(uri(path)).header("Accept", "application/json").GET().build(),
					HttpResponse.BodyHandlers.ofString());
		}

		HttpResponse<String> sendAs(String method, String path, String contentType, String body)
				throws IOException, InterruptedException {
			return http.send(HttpRequest.newBuilder(uri(path))
				.header("Accept", "application/json")
				.header("Content-Type", contentType)
				.header("X-CSRF-TOKEN", csrf)
				.method(method, HttpRequest.BodyPublishers.ofString(body))
				.build(), HttpResponse.BodyHandlers.ofString());
		}

		HttpResponse<String> send(String method, String path, String json) throws IOException, InterruptedException {
			HttpRequest.Builder request = HttpRequest.newBuilder(uri(path))
				.header("Accept", "application/json")
				.method(method, json == null ? HttpRequest.BodyPublishers.noBody()
						: HttpRequest.BodyPublishers.ofString(json));
			if (json != null) {
				request.header("Content-Type", "application/json");
			}
			request.header("X-CSRF-TOKEN", csrf);
			return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
		}

	}

}
