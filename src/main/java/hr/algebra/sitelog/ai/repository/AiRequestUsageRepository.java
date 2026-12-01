package hr.algebra.sitelog.ai.repository;

import java.time.LocalDate;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The per-user, per-day counter of the AI request cap (table {@code ai_request_usage}, V8).
 *
 * <p>Plain SQL instead of an entity: the only write is an atomic PostgreSQL upsert that returns
 * the new value, which JPA cannot express. {@link JdbcClient} runs on the connection of the
 * current Spring transaction, so the caller decides the transaction boundary (and a rollback
 * also undoes the increment).
 */
@Repository
public class AiRequestUsageRepository {

	private final JdbcClient jdbc;

	public AiRequestUsageRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/**
	 * Counts one more request of the user on that day and returns the new total. The upsert
	 * locks the row until the transaction ends, so concurrent requests of one user are counted
	 * one after the other.
	 */
	public int incrementAndGet(Long userId, LocalDate day) {
		return jdbc.sql("""
				INSERT INTO ai_request_usage (user_id, usage_date, request_count)
				VALUES (:userId, :day, 1)
				ON CONFLICT (user_id, usage_date)
				DO UPDATE SET request_count = ai_request_usage.request_count + 1
				RETURNING request_count""")
			.param("userId", userId)
			.param("day", day)
			.query(Integer.class)
			.single();
	}

	/** Requests the user made on that day (0 when none). */
	public int countFor(Long userId, LocalDate day) {
		return jdbc.sql("""
				SELECT coalesce(max(request_count), 0)
				FROM ai_request_usage
				WHERE user_id = :userId AND usage_date = :day""")
			.param("userId", userId)
			.param("day", day)
			.query(Integer.class)
			.single();
	}

}
