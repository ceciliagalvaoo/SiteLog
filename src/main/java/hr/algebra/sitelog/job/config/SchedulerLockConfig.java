package hr.algebra.sitelog.job.config;

import javax.sql.DataSource;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.provider.jdbctemplate.JdbcTemplateLockProvider;
import net.javacrumbs.shedlock.spring.annotation.EnableSchedulerLock;

/**
 * Locking strategy of the scheduled jobs (ADR-0004): ShedLock with the lock in the
 * {@code shedlock} table (V12) of the application's own PostgreSQL.
 *
 * <p>{@code @EnableSchedulerLock} wraps every method annotated with {@code @SchedulerLock} in an
 * AOP proxy (mode PROXY_METHOD, the default): before the method runs, the proxy tries to take the
 * row of the lock name ({@code UPDATE ... WHERE lock_until <= now()}, or an INSERT the first time);
 * if another instance holds it, the call is skipped. Each instance fires its own cron trigger,
 * only one of them gets the lock.
 *
 * <p>{@code defaultLockAtMostFor} = 10 min is the safety net for a lock whose instance died
 * mid-run (the row then frees itself after 10 min); each job also states its own values.
 *
 * <p>{@code usingDbTime()}: lock times are computed by PostgreSQL ({@code now()} in UTC), not by
 * each instance's clock, so two instances with slightly different clocks still agree on whether
 * the lock has expired. The lock statements run in their own short transactions on the same
 * DataSource (HikariCP), outside the job's transaction.
 *
 * <p>Always on, also in the tests (only the triggers are switched off, {@link SchedulingConfig}):
 * a test that calls a job through its bean goes through the lock exactly as production does.
 */
@Configuration(proxyBeanMethods = false)
@EnableSchedulerLock(defaultLockAtMostFor = "PT10M")
public class SchedulerLockConfig {

	@Bean
	LockProvider lockProvider(DataSource dataSource) {
		return new JdbcTemplateLockProvider(JdbcTemplateLockProvider.Configuration.builder()
			.withJdbcTemplate(new JdbcTemplate(dataSource))
			.usingDbTime()
			.build());
	}

}
