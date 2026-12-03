package hr.algebra.sitelog.performance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalDate;

import org.hamcrest.Matchers;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.test.context.support.WithUserDetails;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import hr.algebra.sitelog.TestcontainersConfiguration;
import hr.algebra.sitelog.incident.domain.CorrectiveAction;
import hr.algebra.sitelog.incident.domain.Incident;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;
import hr.algebra.sitelog.incident.service.CorrectiveActionView;
import hr.algebra.sitelog.incident.service.IncidentAccess;
import hr.algebra.sitelog.incident.service.IncidentDetails;
import hr.algebra.sitelog.incident.service.IncidentService;
import hr.algebra.sitelog.site.domain.Site;
import hr.algebra.sitelog.support.JpaFixtures;
import hr.algebra.sitelog.user.domain.AppUser;
import jakarta.persistence.EntityManager;

/**
 * N+1 of the incident DETAIL found with Hibernate statistics (docs/performance.md section 3):
 * for a user who is not a safety supervisor, the corrective action table asked
 * {@code @incidentAccess.isAssignee(a.id)} on every row - one or two queries per action, although
 * the detail query had already loaded each action with its assignee.
 * <ul>
 * <li><b>Before</b>: {@code isAssignee(id)} for each of 12 actions = 24 statements (the action is
 * not the viewer's: "assigned to me?" and "does it exist?").</li>
 * <li><b>After</b>: {@code isAssigneeOf(view)} compares the loaded assignee id with the signed-in
 * user: 0 statements; the detail SCREEN costs the same with 2 and with 12 actions.</li>
 * </ul>
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = { "spring.jpa.properties.hibernate.generate_statistics=true",
		"logging.level.org.hibernate.engine.internal.StatisticalLoggingSessionEventListener=warn" })
@AutoConfigureMockMvc
@Transactional
class IncidentDetailQueryCountTests {

	@Autowired
	EntityManager em;

	@Autowired
	IncidentService incidentService;

	@Autowired
	IncidentAccess incidentAccess;

	@Autowired
	MockMvc mvc;

	@Autowired
	UserDetailsService userDetails;

	@Test
	@WithUserDetails(JpaFixtures.MANAGER)
	void theActionTableNoLongerQueriesOncePerRow() throws Exception {
		JpaFixtures fixtures = new JpaFixtures(em);
		AppUser supervisor = fixtures.user(JpaFixtures.SUPERVISOR);
		Long few = seedIncident(fixtures, 2, supervisor);
		Long many = seedIncident(fixtures, 12, supervisor);
		Statistics statistics = em.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
		IncidentDetails details = incidentService.getDetail(many);

		statistics.clear();
		long assigneeRowsBefore = details.correctiveActions().stream()
			.filter(action -> incidentAccess.isAssignee(action.id()))
			.count();
		long before = statistics.getPrepareStatementCount();

		statistics.clear();
		long assigneeRowsAfter = details.correctiveActions().stream()
			.filter(incidentAccess::isAssigneeOf)
			.count();
		long after = statistics.getPrepareStatementCount();

		long screenFew = screenStatements(statistics, few);
		long screenMany = screenStatements(statistics, many);

		System.out.printf("N+1 incident detail (12 actions, viewer = site manager): before = %d statements for the "
				+ "per-row assignee check, after = %d; detail screen = %d statements with 2 actions, %d with 12%n",
				before, after, screenFew, screenMany);
		assertThat(assigneeRowsAfter).as("same answer").isEqualTo(assigneeRowsBefore).isZero();
		assertThat(before).isEqualTo(2L * 12);
		assertThat(after).isZero();
		assertThat(screenMany).as("the screen does not grow with the actions").isEqualTo(screenFew);
	}

	@Test
	@WithUserDetails(JpaFixtures.SUPERVISOR)
	void theAssigneeStillGetsMarkAsDone() throws Exception {
		JpaFixtures fixtures = new JpaFixtures(em);
		Long incidentId = seedIncident(fixtures, 1, fixtures.user(JpaFixtures.MANAGER));
		CorrectiveActionView action = incidentService.getDetail(incidentId).correctiveActions().getFirst();
		UserDetails manager = userDetails.loadUserByUsername(JpaFixtures.MANAGER);

		mvc.perform(get("/incidents/{id}", incidentId).with(user(manager)))
			.andExpect(status().isOk())
			.andExpect(content().string(Matchers.containsString(
					"/incidents/" + incidentId + "/corrective-actions/" + action.id() + "/done")));
	}

	/** Statements of the whole detail request (controller, services, template), as the site manager. */
	private long screenStatements(Statistics statistics, Long incidentId) throws Exception {
		UserDetails manager = userDetails.loadUserByUsername(JpaFixtures.MANAGER);
		em.clear();
		statistics.clear();
		mvc.perform(get("/incidents/{id}", incidentId).with(user(manager))).andExpect(status().isOk());
		return statistics.getPrepareStatementCount();
	}

	/** A LOW incident on a new site of the manager with {@code actions} OPEN actions of {@code assignee}. */
	private Long seedIncident(JpaFixtures fixtures, int actions, AppUser assignee) {
		Site site = fixtures.newSite();
		Incident incident = new Incident(site, Instant.parse("2026-11-20T09:00:00Z"), "Loose guard rail",
				"A guard rail on level 2 was loose.", Severity.LOW, IncidentCategory.NEAR_MISS, site.getManager());
		for (int i = 0; i < actions; i++) {
			CorrectiveAction action = new CorrectiveAction("Action " + i, LocalDate.parse("2026-12-10"));
			action.setAssignee(assignee);
			incident.addCorrectiveAction(action);
		}
		em.persist(incident);
		fixtures.flushAndClear();
		return incident.getId();
	}

}
