package hr.algebra.sitelog.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import jakarta.persistence.EntityManager;

import hr.algebra.sitelog.TestcontainersConfiguration;
import hr.algebra.sitelog.config.SecurityConfig;
import hr.algebra.sitelog.user.service.UserService;

/**
 * The life of a real HTTP session against the seed users: sign in, work, sign out, and what a
 * password change or a deactivation does to the next sign-in. Unlike {@code @WithUserDetails},
 * every request here carries the session the form login created, so logout really has a
 * session to invalidate. Each test is rolled back, except the ones that need the admin's change
 * to be committed (the sessions are expired after the commit): those run without the test
 * transaction and put the inspector's account back in {@code finally}.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class SessionLifecycleTests {

	static final String DEMO_PASSWORD = LoginFlowTests.DEMO_PASSWORD;

	static final String INSPECTOR = "inspector@sitelog.test";

	static final String NEW_PASSWORD = "a-much-longer-passphrase";

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	UserDetailsService userDetailsService;

	@Autowired
	EntityManager entityManager;

	private MockHttpSession signIn(String email, String password) throws Exception {
		MockHttpSession session = (MockHttpSession) mvc
			.perform(formLogin("/login").userParameter("email").user(email).password(password))
			.andExpect(authenticated().withUsername(email))
			.andReturn()
			.getRequest()
			.getSession(false);
		assertThat(session).isNotNull();
		return session;
	}

	private RequestPostProcessor admin() {
		return user(userDetailsService.loadUserByUsername("admin@sitelog.test"));
	}

	private long inspectorId() {
		return jdbc.queryForObject("select id from app_user where email = ?", Long.class, INSPECTOR);
	}

	private long inspectorRoleId() {
		return jdbc.queryForObject("select role_id from app_user where email = ?", Long.class, INSPECTOR);
	}

	/** Undoes a committed change of the seed inspector, so the other tests see the V4 account. */
	private void restoreInspector(long roleId) {
		jdbc.update("update app_user set active = true, role_id = ? where email = ?", roleId, INSPECTOR);
	}

	private String passwordHash(String email) {
		return jdbc.queryForObject("select password_hash from app_user where email = ?", String.class, email);
	}

	@Test
	void logout_invalidatesTheSession_andTheOldSessionIsSentBackToTheLogin() throws Exception {
		MockHttpSession session = signIn(INSPECTOR, DEMO_PASSWORD);
		mvc.perform(get("/sites").session(session)).andExpect(status().isOk());

		mvc.perform(post("/logout").with(csrf()).session(session))
			.andExpect(redirectedUrl("/login?logout"))
			.andExpect(unauthenticated());

		assertThat(session.isInvalid()).isTrue();
		mvc.perform(get("/sites").session(session)).andExpect(redirectedUrl("/login"));
	}

	@Test
	void signInAfterLogout_startsANewSession() throws Exception {
		MockHttpSession first = signIn(INSPECTOR, DEMO_PASSWORD);
		mvc.perform(post("/logout").with(csrf()).session(first)).andExpect(redirectedUrl("/login?logout"));

		MockHttpSession second = signIn(INSPECTOR, DEMO_PASSWORD);

		assertThat(second.getId()).isNotEqualTo(first.getId());
		mvc.perform(get("/sites").session(second)).andExpect(status().isOk());
	}

	@Test
	void passwordChange_withAWrongCurrentPassword_isRefused_andTheOldPasswordStillWorks() throws Exception {
		MockHttpSession session = signIn(INSPECTOR, DEMO_PASSWORD);
		String hashBefore = passwordHash(INSPECTOR);

		mvc.perform(post("/profile/password").with(csrf()).session(session)
				.param("currentPassword", "not-my-password-at-all").param("newPassword", NEW_PASSWORD)
				.param("confirmPassword", NEW_PASSWORD))
			.andExpect(status().isOk())
			.andExpect(model().attributeHasFieldErrorCode("passwordForm", "currentPassword",
					UserService.CURRENT_PASSWORD_WRONG));

		assertThat(passwordHash(INSPECTOR)).isEqualTo(hashBefore);
		mvc.perform(post("/logout").with(csrf()).session(session));
		signIn(INSPECTOR, DEMO_PASSWORD);
	}

	@Test
	void passwordChange_withADifferentConfirmation_isRefused_andNothingIsStored() throws Exception {
		MockHttpSession session = signIn(INSPECTOR, DEMO_PASSWORD);
		String hashBefore = passwordHash(INSPECTOR);

		mvc.perform(post("/profile/password").with(csrf()).session(session)
				.param("currentPassword", DEMO_PASSWORD).param("newPassword", NEW_PASSWORD)
				.param("confirmPassword", NEW_PASSWORD + "-typo"))
			.andExpect(status().isOk())
			.andExpect(model().attributeHasErrors("passwordForm"));

		assertThat(passwordHash(INSPECTOR)).isEqualTo(hashBefore);
	}

	@Test
	void passwordChange_success_keepsTheSession_andOnlyTheNewPasswordSignsInAfterwards() throws Exception {
		MockHttpSession session = signIn(INSPECTOR, DEMO_PASSWORD);

		mvc.perform(post("/profile/password").with(csrf()).session(session)
				.param("currentPassword", DEMO_PASSWORD).param("newPassword", NEW_PASSWORD)
				.param("confirmPassword", NEW_PASSWORD))
			.andExpect(redirectedUrl("/profile"));
		mvc.perform(get("/profile").session(session)).andExpect(status().isOk());
		assertThat(passwordHash(INSPECTOR)).startsWith("$2").doesNotContain(NEW_PASSWORD);

		mvc.perform(post("/logout").with(csrf()).session(session)).andExpect(redirectedUrl("/login?logout"));
		mvc.perform(formLogin("/login").userParameter("email").user(INSPECTOR).password(DEMO_PASSWORD))
			.andExpect(unauthenticated());
		signIn(INSPECTOR, NEW_PASSWORD);
	}

	@Test
	void userDeactivatedWhileSignedIn_cannotSignInAgainAfterTheSessionEnds() throws Exception {
		MockHttpSession session = signIn(INSPECTOR, DEMO_PASSWORD);
		long inspectorId = jdbc.queryForObject("select id from app_user where email = ?", Long.class, INSPECTOR);

		mvc.perform(post("/admin/users/{id}/deactivate", inspectorId).with(csrf())
				.with(user(userDetailsService.loadUserByUsername("admin@sitelog.test"))))
			.andExpect(redirectedUrl("/admin/users"));
		entityManager.flush(); // the test transaction is still open: push the change before reading it with JDBC
		assertThat(jdbc.queryForObject("select active from app_user where id = ?", Boolean.class, inspectorId))
			.isFalse();

		mvc.perform(post("/logout").with(csrf()).session(session)).andExpect(redirectedUrl("/login?logout"));
		mvc.perform(formLogin("/login").userParameter("email").user(INSPECTOR).password(DEMO_PASSWORD))
			.andExpect(unauthenticated())
			.andExpect(redirectedUrl("/login?error"));
	}

	@Test
	@Transactional(propagation = Propagation.NOT_SUPPORTED)
	void userDeactivatedWhileSignedIn_isSignedOutOnTheNextRequest_screensAndApi() throws Exception {
		long roleId = inspectorRoleId();
		MockHttpSession browser = signIn(INSPECTOR, DEMO_PASSWORD);
		MockHttpSession apiClient = signIn(INSPECTOR, DEMO_PASSWORD);
		mvc.perform(get("/sites").session(browser)).andExpect(status().isOk());
		mvc.perform(get("/api/v1/sites").session(apiClient)).andExpect(status().isOk());
		try {
			mvc.perform(post("/admin/users/{id}/deactivate", inspectorId()).with(csrf()).with(admin()))
				.andExpect(redirectedUrl("/admin/users"));

			mvc.perform(get("/sites").session(browser))
				.andExpect(redirectedUrl(SecurityConfig.SESSION_EXPIRED_URL))
				.andExpect(unauthenticated());
			assertThat(browser.isInvalid()).isTrue();
			mvc.perform(get("/api/v1/sites").session(apiClient))
				.andExpect(status().isUnauthorized())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.status").value(401))
				.andExpect(jsonPath("$.code").value("login.expired.body"))
				.andExpect(jsonPath("$.instance").value("/api/v1/sites"));
			assertThat(apiClient.isInvalid()).isTrue();
			mvc.perform(formLogin("/login").userParameter("email").user(INSPECTOR).password(DEMO_PASSWORD))
				.andExpect(unauthenticated());
		}
		finally {
			restoreInspector(roleId);
		}
	}

	@Test
	@Transactional(propagation = Propagation.NOT_SUPPORTED)
	void roleChangedWhileSignedIn_endsTheSession_andTheNextSignInHasTheNewRole() throws Exception {
		long roleId = inspectorRoleId();
		MockHttpSession session = signIn(INSPECTOR, DEMO_PASSWORD);
		String fullName = jdbc.queryForObject("select full_name from app_user where email = ?", String.class, INSPECTOR);
		String language = jdbc.queryForObject("select preferred_language from app_user where email = ?", String.class,
				INSPECTOR);
		try {
			mvc.perform(post("/admin/users/{id}", inspectorId()).with(csrf()).with(admin())
					.param("email", INSPECTOR).param("fullName", fullName).param("role", "SAFETY_SUPERVISOR")
					.param("preferredLanguage", language).param("active", "true"))
				.andExpect(redirectedUrl("/admin/users"));

			mvc.perform(get("/sites").session(session)).andExpect(redirectedUrl(SecurityConfig.SESSION_EXPIRED_URL));
			mvc.perform(formLogin("/login").userParameter("email").user(INSPECTOR).password(DEMO_PASSWORD))
				.andExpect(authenticated().withRoles("SAFETY_SUPERVISOR"));
		}
		finally {
			restoreInspector(roleId);
		}
	}

	@Test
	void expiredSessionMessage_isShownOnTheLoginPage() throws Exception {
		mvc.perform(get(SecurityConfig.SESSION_EXPIRED_URL))
			.andExpect(status().isOk())
			.andExpect(content().string(org.hamcrest.Matchers.containsString("Your session has ended")));
		mvc.perform(get(SecurityConfig.SESSION_EXPIRED_URL).param("lang", "hr"))
			.andExpect(content().string(org.hamcrest.Matchers.containsString("Vaša sesija je završena")));
	}

}
