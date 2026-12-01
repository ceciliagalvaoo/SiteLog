package hr.algebra.sitelog.user.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.session.SessionRegistryImpl;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import hr.algebra.sitelog.user.domain.RoleName;

/** {@link UserSessionExpirer} against a real in-memory {@link SessionRegistryImpl}. */
class UserSessionExpirerTests {

	SessionRegistryImpl registry;

	UserSessionExpirer expirer;

	@BeforeEach
	void setUp() {
		registry = new SessionRegistryImpl();
		expirer = new UserSessionExpirer(registry);
		registry.registerNewSession("inspector-laptop", principal(5L));
		registry.registerNewSession("inspector-phone", principal(5L));
		registry.registerNewSession("admin", principal(1L));
	}

	@AfterEach
	void clearSynchronization() {
		if (TransactionSynchronizationManager.isSynchronizationActive()) {
			TransactionSynchronizationManager.clearSynchronization();
		}
	}

	private static AppUserPrincipal principal(Long id) {
		return new AppUserPrincipal(id, "user" + id + "@sitelog.test", null, "User " + id, RoleName.INSPECTOR, "en",
				true);
	}

	private boolean expired(String sessionId) {
		return registry.getSessionInformation(sessionId).isExpired();
	}

	@Test
	void expireNow_marksEverySessionOfTheUser_andOnlyThose() {
		assertThat(expirer.expireNow(5L)).isEqualTo(2);

		assertThat(expired("inspector-laptop")).isTrue();
		assertThat(expired("inspector-phone")).isTrue();
		assertThat(expired("admin")).isFalse();
	}

	@Test
	void expireNow_userWithoutSessions_doesNothing() {
		assertThat(expirer.expireNow(99L)).isZero();
		assertThat(expired("admin")).isFalse();
	}

	@Test
	void expireAfterCommit_withoutTransaction_expiresAtOnce() {
		expirer.expireAfterCommit(5L);

		assertThat(expired("inspector-laptop")).isTrue();
	}

	@Test
	void expireAfterCommit_insideTransaction_waitsForTheCommit() {
		TransactionSynchronizationManager.initSynchronization();

		expirer.expireAfterCommit(5L);
		assertThat(expired("inspector-laptop")).isFalse();

		TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
		assertThat(expired("inspector-laptop")).isTrue();
		assertThat(expired("inspector-phone")).isTrue();
	}

	@Test
	void expireAfterCommit_rolledBack_expiresNothing() {
		TransactionSynchronizationManager.initSynchronization();

		expirer.expireAfterCommit(5L);
		TransactionSynchronizationManager.getSynchronizations()
			.forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

		assertThat(expired("inspector-laptop")).isFalse();
	}

}
