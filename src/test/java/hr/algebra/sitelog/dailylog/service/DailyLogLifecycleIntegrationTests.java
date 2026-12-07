package hr.algebra.sitelog.dailylog.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.annotation.DirtiesContext;

import hr.algebra.sitelog.TestcontainersConfiguration;
import hr.algebra.sitelog.audit.domain.DomainActionType;
import hr.algebra.sitelog.audit.service.DomainActionView;
import hr.algebra.sitelog.common.exception.LogLockedException;
import hr.algebra.sitelog.crew.service.CrewOption;
import hr.algebra.sitelog.crew.service.CrewService;
import hr.algebra.sitelog.dailylog.domain.LogStatus;
import hr.algebra.sitelog.dailylog.domain.ReopenStatus;
import hr.algebra.sitelog.dailylog.domain.Weather;
import hr.algebra.sitelog.site.service.SiteCommand;
import hr.algebra.sitelog.site.service.SiteService;
import hr.algebra.sitelog.support.RunAs;

/**
 * The whole life of one daily log, end to end, on a real PostgreSQL (Testcontainers) with the real
 * Flyway migrations, security, aspect, V3 lock trigger and Envers:
 *
 * <ol>
 * <li>the site manager creates a draft log, then adds a work entry and a crew row through the
 * child services (each child change bumps the log version: {@code OPTIMISTIC_FORCE_INCREMENT});</li>
 * <li>signs it off: the log is locked - the services refuse a change ({@code LogLockedException})
 * and so does the database for a direct SQL write (trigger, SQLSTATE {@code P0001});</li>
 * <li>asks for a reopen, the safety supervisor approves it: REOPENED, revision 1;</li>
 * <li>the manager corrects a crew row and removes a work entry, signs off again (locked again);</li>
 * <li>the revision history shows every committed change (Envers) and every domain action.</li>
 * </ol>
 *
 * Not {@code @Transactional}: the trigger, {@code @Version} and Envers only act on real commits.
 * {@code @DirtiesContext} discards the container and the committed rows afterwards.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class DailyLogLifecycleIntegrationTests {

	static final String ADMIN = "admin@sitelog.test";

	static final String MANAGER = "manager@sitelog.test";

	static final String SUPERVISOR = "supervisor@sitelog.test";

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
	WorkEntryService workEntryService;

	@Autowired
	CrewAssignmentService crewAssignmentService;

	@Autowired
	LogReopenService reopenService;

	@Autowired
	DailyLogHistoryService historyService;

	@Autowired
	JdbcTemplate jdbc;

	Long siteId;

	Long crewA;

	Long crewB;

	@BeforeEach
	void site() {
		Long managerId = jdbc.queryForObject("select id from app_user where email = ?", Long.class, MANAGER);
		String code = "LC-" + System.nanoTime() % 100000;
		siteId = as(ADMIN, () -> siteService.create(new SiteCommand(code, "Lifecycle site", "Test street 3", null,
				LocalDate.now().minusYears(1), null, managerId)));
		List<CrewOption> crews = as(MANAGER, () -> crewService.activeOptions());
		assertThat(crews).as("the seed has at least two active crews").hasSizeGreaterThanOrEqualTo(2);
		crewA = crews.get(0).id();
		crewB = crews.get(1).id();
	}

	@Test
	void dailyLog_createdEditedSignedOffReopenedCorrectedAndSignedOffAgain_withLockAndFullHistory() {
		// 1) create the draft with one work entry / one crew row
		Long logId = as(MANAGER, () -> dailyLogService.create(siteId, new DailyLogCommand(
				LocalDate.now().minusDays(1), Weather.SUNNY, "Pouring day",
				List.of(new WorkEntryCommand(null, "Formwork", "Level 1", LocalTime.of(7, 0), LocalTime.of(15, 0),
						List.of(new CrewAssignmentCommand(null, crewA, new BigDecimal("8"), 3, "Shuttering")))))));
		DailyLogDetails created = detail(logId);
		assertThat(created.status()).isEqualTo(LogStatus.DRAFT);
		assertThat(created.editable()).isTrue();
		Long firstEntryId = created.workEntries().getFirst().id();
		Long firstRowId = created.workEntries().getFirst().crewAssignments().getFirst().id();

		// 2) child changes through the child services, each one bumps the root version
		Long secondEntryId = as(MANAGER, () -> workEntryService.create(logId, created.version(),
				new WorkEntryCommand(null, "Rebar", "Level 2", LocalTime.of(8, 0), LocalTime.of(12, 0),
						List.of(new CrewAssignmentCommand(null, crewB, new BigDecimal("4"), 2, null)))));
		DailyLogDetails withSecondEntry = detail(logId);
		assertThat(withSecondEntry.version()).isEqualTo(created.version() + 1);

		as(MANAGER, () -> crewAssignmentService.create(logId, firstEntryId, withSecondEntry.version(),
				new CrewAssignmentCommand(null, crewB, new BigDecimal("2"), 1, "Cleanup")));
		DailyLogDetails draft = detail(logId);
		assertThat(draft.version()).isEqualTo(created.version() + 2);
		assertThat(draft.workEntries()).hasSize(2);
		assertThat(draft.totalHours()).isEqualByComparingTo("14");
		assertThat(draft.crewCount()).isEqualTo(2);

		// 3) sign-off locks the log
		as(MANAGER, () -> dailyLogService.signOff(logId, draft.version()));
		DailyLogDetails signed = detail(logId);
		assertThat(signed.status()).isEqualTo(LogStatus.SIGNED_OFF);
		assertThat(signed.editable()).isFalse();
		assertThat(signed.signedOffByName()).isEqualTo("Marko Kovačević");
		assertThat(signed.signedOffAt()).isNotNull();

		// 4a) AR1 layer 1: the services refuse any change of the log or its children
		assertThatThrownBy(() -> as(MANAGER, () -> crewAssignmentService.update(logId, firstRowId, signed.version(),
				new CrewAssignmentCommand(null, crewA, new BigDecimal("6.5"), 3, "Shuttering"))))
			.isInstanceOf(LogLockedException.class);
		assertThatThrownBy(() -> as(MANAGER, () -> workEntryService.delete(logId, secondEntryId, signed.version())))
			.isInstanceOf(LogLockedException.class);

		// 4b) AR1 layer 2: the V3 trigger refuses a direct SQL write that skips the services
		assertLockedByTrigger(() -> jdbc.update("update crew_assignment set hours_worked = 1 where id = ?", firstRowId));
		assertLockedByTrigger(() -> jdbc.update("update work_entry set description = 'Hacked' where id = ?", firstEntryId));
		assertLockedByTrigger(() -> jdbc.update("update daily_log set notes = 'Hacked' where id = ?", logId));
		assertLockedByTrigger(() -> jdbc.update("delete from work_entry where id = ?", secondEntryId));
		assertThat(row("select status, notes, version from daily_log where id = ?", logId))
			.as("nothing changed").containsEntry("status", "SIGNED_OFF").containsEntry("notes", "Pouring day");
		assertThat(detail(logId).totalHours()).isEqualByComparingTo("14");

		// 5) reopen request (still locked while pending), approved by the safety supervisor
		Long requestId = as(MANAGER, () -> reopenService.request(logId, signed.version(), "Crew A worked 6.5 h"));
		assertThatThrownBy(() -> as(MANAGER, () -> workEntryService.delete(logId, secondEntryId, signed.version())))
			.isInstanceOf(LogLockedException.class);
		as(SUPERVISOR, () -> reopenService.approve(logId, requestId, null));

		DailyLogDetails reopened = detail(logId);
		assertThat(reopened.status()).isEqualTo(LogStatus.REOPENED);
		assertThat(reopened.revision()).isEqualTo(1);
		assertThat(reopened.editable()).isTrue();

		// 6) the correction, through the child services again
		as(MANAGER, () -> crewAssignmentService.update(logId, firstRowId, reopened.version(),
				new CrewAssignmentCommand(null, crewA, new BigDecimal("6.5"), 3, "Shuttering")));
		as(MANAGER, () -> workEntryService.delete(logId, secondEntryId, reopened.version() + 1));
		DailyLogDetails corrected = detail(logId);
		assertThat(corrected.version()).isEqualTo(reopened.version() + 2);
		assertThat(corrected.workEntries()).singleElement().extracting(WorkEntryView::id).isEqualTo(firstEntryId);
		assertThat(corrected.totalHours()).isEqualByComparingTo("8.5");

		// 7) second sign-off locks the log again, at revision 1
		as(MANAGER, () -> dailyLogService.signOff(logId, corrected.version()));
		DailyLogDetails signedAgain = detail(logId);
		assertThat(signedAgain.status()).isEqualTo(LogStatus.SIGNED_OFF);
		assertThat(signedAgain.revision()).isEqualTo(1);
		assertLockedByTrigger(() -> jdbc.update("update crew_assignment set hours_worked = 8 where id = ?", firstRowId));

		// 8) history: Envers rows, reopen request and domain actions
		assertThat(jdbc.queryForList("select status from daily_log_aud where id = ? order by rev", String.class, logId))
			.as("status of the log in each Envers revision")
			.containsSubsequence("DRAFT", "SIGNED_OFF", "REOPENED", "SIGNED_OFF")
			.endsWith("SIGNED_OFF");
		assertThat(jdbc.queryForObject("select revtype from work_entry_aud where id = ? order by rev desc limit 1",
				Integer.class, secondEntryId))
			.as("the removed work entry has a DEL revision").isEqualTo(2);
		assertThat(jdbc.queryForList("select hours_worked from crew_assignment_aud where id = ? order by rev",
				BigDecimal.class, firstRowId))
			.extracting(BigDecimal::stripTrailingZeros)
			.containsExactly(new BigDecimal("8"), new BigDecimal("6.5"));

		DailyLogHistory history = as(INSPECTOR, () -> historyService.history(logId));
		assertThat(history.revision()).isEqualTo(1);
		assertThat(history.revisions()).as("one Envers revision per committed change, newest first")
			.hasSizeGreaterThanOrEqualTo(7)
			.isSortedAccordingTo((a, b) -> Long.compare(b.revision(), a.revision()));
		assertThat(history.revisions().getLast().changes()).extracting(EntityChange::changeType).containsOnly("ADDED");
		assertThat(history.revisions()).anySatisfy(rev -> {
			assertThat(rev.username()).isEqualTo(MANAGER);
			assertThat(rev.changes()).anySatisfy(change -> {
				assertThat(change.entity()).isEqualTo("CREW_ASSIGNMENT");
				assertThat(change.entityId()).isEqualTo(firstRowId);
				assertThat(change.changeType()).isEqualTo("MODIFIED");
				assertThat(change.fields()).anySatisfy(f -> {
					assertThat(f.labelKey()).isEqualTo("history.field.hoursWorked");
					assertThat((BigDecimal) f.before()).isEqualByComparingTo("8");
					assertThat((BigDecimal) f.after()).isEqualByComparingTo("6.5");
				});
			});
		});
		assertThat(history.revisions()).anySatisfy(rev -> assertThat(rev.changes()).anySatisfy(change -> {
			assertThat(change.entity()).isEqualTo("WORK_ENTRY");
			assertThat(change.entityId()).isEqualTo(secondEntryId);
			assertThat(change.changeType()).isEqualTo("DELETED");
		}));
		assertThat(history.revisions()).anySatisfy(rev -> {
			assertThat(rev.username()).isEqualTo(SUPERVISOR);
			assertThat(rev.changes()).anySatisfy(change -> assertThat(change.fields())
				.extracting(FieldChange::labelKey).contains("history.field.status", "history.field.revision"));
		});
		assertThat(history.reopenRequests()).singleElement().satisfies(r -> {
			assertThat(r.id()).isEqualTo(requestId);
			assertThat(r.status()).isEqualTo(ReopenStatus.APPROVED);
			assertThat(r.reason()).isEqualTo("Crew A worked 6.5 h");
		});
		assertThat(history.actions()).extracting(DomainActionView::action).containsExactly(
				DomainActionType.LOG_SIGNED_OFF, DomainActionType.LOG_REOPEN_REQUESTED,
				DomainActionType.LOG_REOPEN_APPROVED, DomainActionType.LOG_SIGNED_OFF);
	}

	// ------------------------------------------------------------------ helpers

	private DailyLogDetails detail(Long logId) {
		return as(MANAGER, () -> dailyLogService.getDetail(logId));
	}

	private <T> T as(String email, Supplier<T> action) {
		return RunAs.user(users, email, action);
	}

	private void as(String email, Runnable action) {
		RunAs.user(users, email, action);
	}

	private Map<String, Object> row(String sql, Object... args) {
		return jdbc.queryForMap(sql, args);
	}

	/** The V3 trigger raises {@code daily_log_locked} with the default SQLSTATE of RAISE EXCEPTION. */
	private static void assertLockedByTrigger(ThrowingCallable statement) {
		assertThatThrownBy(statement).isInstanceOf(DataAccessException.class)
			.hasMessageContaining("daily_log_locked")
			.satisfies(ex -> assertThat(sqlState(ex)).isEqualTo("P0001"));
	}

	private static String sqlState(Throwable ex) {
		for (Throwable t = ex; t != null; t = t.getCause()) {
			if (t instanceof SQLException sql) {
				return sql.getSQLState();
			}
		}
		return null;
	}

}
