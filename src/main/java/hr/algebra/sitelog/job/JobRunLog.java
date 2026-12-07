package hr.algebra.sitelog.job;

import java.time.LocalDate;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One structured line per job run in the {@code sitelog.jobs} log - which job, for which day,
 * how it ended, what it did and how long it took - in the same key=value style as the
 * {@code sitelog.audit} lines of the domain actions:
 *
 * <pre>
 * job_run job=overdue-corrective-actions day=2026-12-07 outcome=SUCCESS updated=3 notified=8 durationMs=41
 * </pre>
 *
 * A failed run is logged with {@code outcome=FAILED} and the exception class, and the exception
 * is re-thrown (the scheduler logs it too, and ShedLock releases the lock). A run skipped
 * because another instance holds the lock never reaches the job method, so it has no line here
 * (ShedLock logs it at debug level).
 */
final class JobRunLog {

	static final Logger LOG = LoggerFactory.getLogger("sitelog.jobs");

	private JobRunLog() {
	}

	/**
	 * Runs {@code work} and logs its outcome.
	 * @param fields the run's result as {@code key=value} pairs for the log line
	 */
	static <T> T run(String job, LocalDate day, Supplier<T> work, Function<T, String> fields) {
		long start = System.nanoTime();
		try {
			T result = work.get();
			LOG.info("job_run job={} day={} outcome=SUCCESS {} durationMs={}", job, day, fields.apply(result),
					elapsedMs(start));
			return result;
		}
		catch (RuntimeException ex) {
			LOG.error("job_run job={} day={} outcome=FAILED error={} durationMs={}", job, day,
					ex.getClass().getSimpleName(), elapsedMs(start), ex);
			throw ex;
		}
	}

	private static long elapsedMs(long start) {
		return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
	}

}
