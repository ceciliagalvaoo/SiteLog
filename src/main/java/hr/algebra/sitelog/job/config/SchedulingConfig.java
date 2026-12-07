package hr.algebra.sitelog.job.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Turns on {@code @Scheduled} (the jobs in {@code hr.algebra.sitelog.job}) only when
 * {@code sitelog.jobs.enabled=true} - the default in application.yml, overridable with
 * {@code SITELOG_JOBS_ENABLED}. The tests set it to false (src/test/resources/config), so no
 * cron trigger fires during a test; the job beans still exist and the tests call them directly.
 * Without this switch, {@code @EnableScheduling} would sit on a class that every test context loads.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnBooleanProperty(name = "sitelog.jobs.enabled")
@EnableScheduling
public class SchedulingConfig {

}
