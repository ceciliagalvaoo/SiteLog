package hr.algebra.sitelog.ai.service;

import static hr.algebra.sitelog.support.TestEntities.TODAY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionOperations;

import hr.algebra.sitelog.ai.config.AiProperties;
import hr.algebra.sitelog.ai.repository.AiRequestUsageRepository;
import hr.algebra.sitelog.support.TestEntities;

/** The cap counts per user and per day in the sites' time zone; the request over the limit is refused. */
@ExtendWith(MockitoExtension.class)
class AiRequestCapTests {

	static final Long USER_ID = 10L;

	@Mock
	AiRequestUsageRepository usage;

	AiRequestCap cap;

	@BeforeEach
	void setUp() {
		cap = new AiRequestCap(usage, new AiProperties(3, 4000, true, "low"), TransactionOperations.withoutTransaction(),
				TestEntities.fixedClock());
	}

	@Test
	void reserve_upToTheLimit_isAllowed() {
		when(usage.incrementAndGet(USER_ID, TODAY)).thenReturn(1, 2, 3);

		assertThatCode(() -> {
			cap.reserve(USER_ID);
			cap.reserve(USER_ID);
			cap.reserve(USER_ID);
		}).doesNotThrowAnyException();
	}

	@Test
	void reserve_overTheLimit_throwsWithTheLimit() {
		when(usage.incrementAndGet(USER_ID, TODAY)).thenReturn(4);

		assertThatThrownBy(() -> cap.reserve(USER_ID)).isInstanceOf(AiRequestLimitExceededException.class)
			.hasFieldOrPropertyWithValue("limit", 3);
	}

	@Test
	void reserve_limitZero_refusesEveryRequest() {
		cap = new AiRequestCap(usage, new AiProperties(0, 4000, true, "low"), TransactionOperations.withoutTransaction(),
				TestEntities.fixedClock());
		when(usage.incrementAndGet(USER_ID, TODAY)).thenReturn(1);

		assertThatThrownBy(() -> cap.reserve(USER_ID)).isInstanceOf(AiRequestLimitExceededException.class);
	}

	@Test
	void usageToday_readsTodaysCounter() {
		when(usage.countFor(USER_ID, TODAY)).thenReturn(2);

		AiUsageToday today = cap.usageToday(USER_ID);

		assertThat(today).isEqualTo(new AiUsageToday(2, 3));
		assertThat(today.remaining()).isEqualTo(1);
		verify(usage).countFor(USER_ID, TODAY);
	}

}
