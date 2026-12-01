package hr.algebra.sitelog.audit.aspect;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import hr.algebra.sitelog.TestcontainersConfiguration;
import hr.algebra.sitelog.common.exception.InvalidTransitionException;
import hr.algebra.sitelog.crew.service.CrewService;
import hr.algebra.sitelog.dailylog.domain.Weather;
import hr.algebra.sitelog.dailylog.service.CrewAssignmentCommand;
import hr.algebra.sitelog.dailylog.service.DailyLogCommand;
import hr.algebra.sitelog.dailylog.service.DailyLogService;
import hr.algebra.sitelog.dailylog.service.WorkEntryCommand;
import hr.algebra.sitelog.site.service.SiteCommand;
import hr.algebra.sitelog.site.service.SiteService;
import hr.algebra.sitelog.support.RunAs;

/**
 * {@link DomainActionAspect} woven by the real Spring context around the real
 * {@code DailyLogService} proxy (method security, transaction, PostgreSQL): one
 * {@code domain_action} row per audited call, with the right outcome for each way the call can
 * end - SUCCESS, REJECTED (business rule), DENIED ({@code @PreAuthorize}, the 403) and FAILED
 * (version conflict) - and no row for a call whose surrounding transaction rolls back.
 * {@code DomainActionAspectTests} covers the same rules on a hand-made proxy; this class proves
 * the pointcut, the order and the recorder's transaction in the running application.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class DomainActionAspectIntegrationTests {

	static final String ADMIN = "admin@sitelog.test";

	static final String MANAGER = "manager@sitelog.test";

	static final String INSPECTOR = "inspector@sitelog.test";

	@Autowired
	UserDetailsService users;

	@Autowired
	SiteService siteService;

	@Autowired
	CrewService crewService;

	@Autowired
	DailyLogService dailyLogService;

	@Autowired
	PlatformTransactionManager transactionManager;

	@Autowired
	JdbcTemplate jdbc;

	Long logId;

	@BeforeEach
	void draftLog() {
		Long managerId = id(MANAGER);
		String code = "AS-" + System.nanoTime() % 1_000_000;
		Long siteId = RunAs.user(users, ADMIN, () -> siteService.create(new SiteCommand(code, "Aspect site",
				"Test street 3", null, LocalDate.now().minusYears(1), null, managerId)));
		Long crewId = RunAs.user(users, MANAGER, () -> crewService.activeOptions().getFirst().id());
		logId = RunAs.user(users, MANAGER, () -> dailyLogService.create(siteId, new DailyLogCommand(
				LocalDate.now().minusDays(1), Weather.SUNNY, "notes", List.of(new WorkEntryCommand(null, "Formwork",
						"Level 1", LocalTime.of(7, 0), LocalTime.of(15, 0),
						List.of(new CrewAssignmentCommand(null, crewId, new BigDecimal("8"), 3, "task")))))));
	}

	@Test
	void serviceBean_isAProxy_soTheAspectCanWrapIt() {
		assertThat(AopUtils.isAopProxy(dailyLogService)).isTrue();
	}

	@Test
	void successfulSignOff_isRecordedOnce_withActorRecordAndNoDetail() {
		RunAs.user(users, MANAGER, () -> dailyLogService.signOff(logId, version()));

		assertThat(actions()).singleElement().satisfies(row -> {
			assertThat(row).containsEntry("outcome", "SUCCESS")
				.containsEntry("entity_type", "DAILY_LOG")
				.containsEntry("actor_id", id(MANAGER))
				.containsEntry("actor_email", MANAGER)
				.containsEntry("detail", null);
			assertThat((Integer) row.get("duration_ms")).isNotNegative();
			assertThat(row.get("occurred_at")).isNotNull();
		});
	}

	@Test
	void signOffOfAnAlreadySignedLog_isRecordedAsRejectedWithTheMessageKey() {
		RunAs.user(users, MANAGER, () -> dailyLogService.signOff(logId, version()));

		assertThatThrownBy(() -> RunAs.user(users, MANAGER, () -> dailyLogService.signOff(logId, version())))
			.isInstanceOf(InvalidTransitionException.class);

		assertThat(actions()).extracting(row -> row.get("outcome") + " " + row.get("detail"))
			.containsExactly("SUCCESS null", "REJECTED " + DailyLogService.ALREADY_SIGNED_OFF);
	}

	@Test
	void signOffByAnInspector_isRefusedWith403_andRecordedAsDeniedWithTheCaller() {
		assertThatThrownBy(() -> RunAs.user(users, INSPECTOR, () -> dailyLogService.signOff(logId, version())))
			.isInstanceOf(AccessDeniedException.class);

		assertThat(actions()).singleElement().satisfies(row -> {
			assertThat(row).containsEntry("outcome", "DENIED").containsEntry("actor_email", INSPECTOR)
				.containsEntry("actor_id", id(INSPECTOR));
			// only the exception class: never a message that could carry data
			assertThat((String) row.get("detail")).endsWith("DeniedException");
		});
		assertThat(status()).as("the refused call changed nothing").isEqualTo("DRAFT");
	}

	@Test
	void signOffWithAStaleVersion_isRecordedAsFailedWithTheExceptionClass() {
		Long stale = version() - 1;

		assertThatThrownBy(() -> RunAs.user(users, MANAGER, () -> dailyLogService.signOff(logId, stale)))
			.isInstanceOf(ObjectOptimisticLockingFailureException.class);

		assertThat(actions()).extracting(row -> row.get("outcome") + " " + row.get("detail"))
			.containsExactly("FAILED ObjectOptimisticLockingFailureException");
	}

	@Test
	void signOffInsideATransactionThatRollsBack_leavesNoActionRow() {
		TransactionTemplate outer = new TransactionTemplate(transactionManager);

		outer.executeWithoutResult(tx -> {
			RunAs.user(users, MANAGER, () -> dailyLogService.signOff(logId, version()));
			tx.setRollbackOnly();
		});

		// the recorder joined the caller's transaction: the log never claims an undone action
		assertThat(actions()).isEmpty();
		assertThat(status()).isEqualTo("DRAFT");
	}

	@Test
	void readOnlyMethodWithoutTheAnnotation_isNotRecorded() {
		long before = jdbc.queryForObject("select count(*) from domain_action", Long.class);

		RunAs.user(users, INSPECTOR, () -> dailyLogService.getDetail(logId));

		assertThat(jdbc.queryForObject("select count(*) from domain_action", Long.class)).isEqualTo(before);
	}

	// ------------------------------------------------------------------ helpers

	private Long version() {
		return RunAs.user(users, MANAGER, () -> dailyLogService.getDetail(logId)).version();
	}

	private String status() {
		return jdbc.queryForObject("select status from daily_log where id = ?", String.class, logId);
	}

	private List<Map<String, Object>> actions() {
		return jdbc.queryForList("""
				select outcome, entity_type, actor_id, actor_email, detail, duration_ms, occurred_at
				from domain_action where action = 'LOG_SIGNED_OFF' and entity_id = ? order by id""", logId);
	}

	private Long id(String email) {
		return jdbc.queryForObject("select id from app_user where email = ?", Long.class, email);
	}

}
