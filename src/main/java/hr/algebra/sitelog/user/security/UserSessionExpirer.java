package hr.algebra.sitelog.user.security;

import org.springframework.security.core.session.SessionInformation;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Ends the open sessions of one user, so a change of the account that matters for security
 * (deactivated, new role) is effective on the user's next request, not only at the next sign-in.
 *
 * <p>The sessions come from the {@link SessionRegistry} that {@code SecurityConfig} fills at
 * every login. {@link SessionInformation#expireNow()} only marks the session; the
 * {@code ConcurrentSessionFilter} sees the mark on the user's next request, invalidates the
 * session and sends the user to {@code /login?expired} (screens) or answers 401 ProblemDetail
 * ({@code /api/**}).
 *
 * <p>The sessions are expired <b>after the commit</b> of the admin's transaction. Expiring
 * earlier leaves a gap: the user could sign in again between the expiry and the commit, the
 * login would still read {@code active = true}, and that new session would survive. After the
 * commit every new login reads the new state, and a login that happened just before the commit
 * is already in the registry and is expired with the others. A rolled-back change expires
 * nothing.
 */
@Component
public class UserSessionExpirer {

	private final SessionRegistry sessionRegistry;

	public UserSessionExpirer(SessionRegistry sessionRegistry) {
		this.sessionRegistry = sessionRegistry;
	}

	/** Expires the user's sessions when the current transaction commits (at once if there is none). */
	public void expireAfterCommit(Long userId) {
		if (!TransactionSynchronizationManager.isSynchronizationActive()) {
			expireNow(userId);
			return;
		}
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCommit() {
				expireNow(userId);
			}
		});
	}

	/** Marks every open session of the user as expired; returns how many there were. */
	public int expireNow(Long userId) {
		int expired = 0;
		for (Object principal : sessionRegistry.getAllPrincipals()) {
			if (principal instanceof AppUserPrincipal user && userId.equals(user.getId())) {
				for (SessionInformation session : sessionRegistry.getAllSessions(principal, false)) {
					session.expireNow();
					expired++;
				}
			}
		}
		return expired;
	}

}
