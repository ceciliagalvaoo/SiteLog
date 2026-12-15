package hr.algebra.sitelog.ai.service;

import java.time.Clock;
import java.time.LocalDate;

import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionOperations;

import hr.algebra.sitelog.ai.config.AiProperties;
import hr.algebra.sitelog.ai.repository.AiRequestUsageRepository;

/**
 * Request cap of the AI feature: at most {@code sitelog.ai.daily-request-limit} calls to the
 * extractor per user per day (default 20), so the cost of the paid API is bounded even if an
 * account is misused.
 *
 * <p>The counter is persisted ({@code ai_request_usage}, V8), not kept in memory: it survives a
 * restart or a redeploy on Render and would also hold with two instances. {@link #reserve} runs
 * in its own short transaction <b>before</b> the call: increment, compare, and on a request over
 * the limit throw, which rolls the increment back. A request is counted even when the provider
 * then fails, because a failed call may still have been billed. The day is the sites' time zone
 * ({@link Clock}).
 */
@Component
public class AiRequestCap {

	private final AiRequestUsageRepository usage;

	private final AiProperties properties;

	private final TransactionOperations transactions;

	private final Clock clock;

	public AiRequestCap(AiRequestUsageRepository usage, AiProperties properties, TransactionOperations transactions,
			Clock clock) {
		this.usage = usage;
		this.properties = properties;
		this.transactions = transactions;
		this.clock = clock;
	}

	/**
	 * Takes one request of today's quota.
	 * @throws AiRequestLimitExceededException when the user has none left (nothing is counted)
	 */
	// Daily request cap per user, stored in the database (survives restarts).
	public void reserve(Long userId) {
		int limit = properties.dailyRequestLimit();
		transactions.executeWithoutResult(status -> {
			int used = usage.incrementAndGet(userId, LocalDate.now(clock));
			if (used > limit) {
				throw new AiRequestLimitExceededException(limit);
			}
		});
	}

	/** Today's usage of the user. */
	public AiUsageToday usageToday(Long userId) {
		Integer used = transactions.execute(status -> usage.countFor(userId, LocalDate.now(clock)));
		return new AiUsageToday(used == null ? 0 : used, properties.dailyRequestLimit());
	}

}
