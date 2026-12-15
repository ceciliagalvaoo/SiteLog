package hr.algebra.sitelog.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.session.SessionRegistryImpl;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.session.HttpSessionEventPublisher;
import org.springframework.web.servlet.LocaleResolver;

import hr.algebra.sitelog.api.security.ApiRequests;
import hr.algebra.sitelog.api.security.ApiSecurityHandlers;
import hr.algebra.sitelog.user.security.PreferredLanguageLoginSuccessHandler;

// @Configuration: a class whose @Bean methods create objects Spring manages (here: the security setup).
/**
 * Web security (URL level). The fine-grained rules - which role may call which operation, and
 * "only on the manager's own site" - are {@code @PreAuthorize} annotations on the services
 * ({@code MethodSecurityConfig}), so they also protect the REST API and any other caller.
 *
 * <ul>
 * <li><b>Public</b>: the login page, static assets of the layout, {@code /actuator/health}
 * (Docker and Render health checks) and {@code /error}.</li>
 * <li><b>{@code /admin/**}</b>: ADMIN only (user administration) - a second line of defence
 * next to the service annotations.</li>
 * <li><b>Crew forms</b> ({@code GET /crews/new}, {@code /crews/{id}/edit}) and every crew POST:
 * ADMIN only. The crew list stays readable by everyone.</li>
 * <li><b>Everything else</b>: any signed-in user.</li>
 * <li><b>Form login</b> on our own page {@code GET /login}; the form posts e-mail + password to
 * {@code POST /login}. Users come from {@code app_user} ({@code AppUserDetailsService}),
 * passwords are BCrypt hashes. A failed or inactive login goes back to {@code /login?error}.</li>
 * <li><b>Logout</b> is {@code POST /logout} with the CSRF token (a GET link cannot log anyone
 * out); it invalidates the session and goes to {@code /login?logout}.</li>
 * <li><b>CSRF</b> stays on (default): every Thymeleaf form with {@code th:action} gets the
 * hidden {@code _csrf} field automatically.</li>
 * <li><b>Session registry</b>: every login is recorded in the {@link SessionRegistry}, so
 * {@code UserSessionExpirer} can end the sessions of a user the admin deactivated or gave
 * another role. The {@code ConcurrentSessionFilter} checks the mark on each request: a screen
 * goes to {@code /login?expired}, {@code /api/**} gets 401 ProblemDetail. No limit on the
 * number of sessions per user ({@code maximumSessions(-1)}).</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

	public static final String LOGIN_PAGE = "/login";

	/** Where a screen request on a session ended by the admin goes (the page shows why). */
	public static final String SESSION_EXPIRED_URL = LOGIN_PAGE + "?expired";

	// The filter chain: every HTTP request passes these rules before reaching a controller.
	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http, LocaleResolver localeResolver,
			SessionRegistry sessionRegistry) throws Exception {
		// Rules are checked top to bottom; the first matching requestMatchers wins.
		http
			.authorizeHttpRequests(auth -> auth
				// Public: health check for Render, static files, login page, error page.
				.requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
				// static assets of the layout (also needed by the login page)
				.requestMatchers("/css/**", "/js/**", "/img/**", "/favicon.ico").permitAll()
				.requestMatchers(LOGIN_PAGE, "/error").permitAll()
				// REST clients need a CSRF token before they can POST /login
				.requestMatchers(HttpMethod.GET, ApiRequests.CSRF_TOKEN_PATH).permitAll()
				// URL rules are a first filter; the real rules are @PreAuthorize on the services.
				.requestMatchers("/admin/**").hasRole("ADMIN")
				// crew forms and crew writes: refused before binding/validation, so a non-admin never
				// sees the form (not even re-rendered with errors); the service checks the writes again
				.requestMatchers(HttpMethod.GET, "/crews/new", "/crews/*/edit").hasRole("ADMIN")
				.requestMatchers(HttpMethod.POST, "/crews", "/crews/**").hasRole("ADMIN")
				// Everything else: logged in (otherwise redirect to /login, or 401 for /api/**).
				.anyRequest().authenticated())
			// Form login with our own page; CSRF stays on (Spring Security default).
			.formLogin(form -> form
				.loginPage(LOGIN_PAGE)
				// The login form fields are named email and password (see templates/login.html).
				.usernameParameter("email")
				.passwordParameter("password")
				// After login: apply the user's preferred language (cookie lang).
				.successHandler(new PreferredLanguageLoginSuccessHandler(localeResolver))
				.failureUrl(LOGIN_PAGE + "?error")
				.permitAll())
			// Logout is a POST with the CSRF token; the session and its cookie are removed.
			.logout(logout -> logout
				.logoutUrl("/logout")
				.logoutSuccessUrl(LOGIN_PAGE + "?logout")
				.invalidateHttpSession(true)
				.deleteCookies("JSESSIONID")
				.permitAll())
			// Sessions: no limit per user; the registry lets the admin end a deactivated user's sessions.
			.sessionManagement(session -> session
				.sessionConcurrency(concurrency -> concurrency
					.maximumSessions(-1)
					.sessionRegistry(sessionRegistry)
					.expiredSessionStrategy(ApiSecurityHandlers.expiredSessionStrategy(SESSION_EXPIRED_URL))))
			// /api/**: 401 / 403 as ProblemDetail instead of the login redirect and the HTML error page
			.exceptionHandling(ex -> ex
				.authenticationEntryPoint(ApiSecurityHandlers.authenticationEntryPoint(LOGIN_PAGE))
				.accessDeniedHandler(ApiSecurityHandlers.accessDeniedHandler()));
		return http.build();
	}

	// The open sessions, kept in memory (one instance on Render).
	/**
	 * In-memory registry of the open sessions (principal -> session ids). It lives in the same JVM
	 * as the sessions themselves (Tomcat keeps them in memory, one Render instance), so it never
	 * knows less than the server does. Several instances would need a shared store (Spring
	 * Session JDBC / Redis) for both.
	 */
	@Bean
	SessionRegistry sessionRegistry() {
		return new SessionRegistryImpl();
	}

	/**
	 * Turns the servlet container's session events into Spring events. Without it the registry
	 * never hears that a session timed out or was invalidated by a logout and keeps the entry
	 * forever (a memory leak); it also follows the session id change of the session-fixation
	 * protection at login. Spring Boot registers a {@code HttpSessionListener} bean with the
	 * embedded Tomcat.
	 */
	@Bean
	HttpSessionEventPublisher httpSessionEventPublisher() {
		return new HttpSessionEventPublisher();
	}

	/**
	 * BCrypt with the default strength (10, about 2^10 hashing rounds): slow enough to make
	 * guessing expensive, fast enough for a login. The seed users in V4 use the same algorithm.
	 */
	@Bean
	PasswordEncoder passwordEncoder() {
		// Passwords are stored as BCrypt hashes, never in plain text.
		return new BCryptPasswordEncoder();
	}

}
