package hr.algebra.sitelog.ai.service;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import hr.algebra.sitelog.ai.repository.IncidentDraftRepository;
import hr.algebra.sitelog.user.service.CurrentUserProvider;

/**
 * Record-level rules of the AI drafts, used in {@code @PreAuthorize} as
 * {@code @incidentDraftAccess}. The role is checked in the expression; this bean only answers
 * questions about the record:
 * <ul>
 * <li>{@link #isOnOwnSite} - the draft is on a site the signed-in user manages (the own-site rule
 * of {@code @siteAccess.canManageSite} and {@code @incidentAccess.isOnOwnSite}): the site manager's
 * actions;</li>
 * <li>{@link #wasSent} - the site manager has sent the draft to the supervisors: a safety
 * supervisor has no right at all on a draft that was never sent (403, the draft is the manager's
 * work in progress). Once sent, a closed draft still passes, so a late second click on "Sign" gets
 * the normal 409 "already closed" from the service.</li>
 * </ul>
 *
 * <p>As in {@code SiteAccess}, an id that does not exist answers {@code true}, so the service
 * reports the normal 404 instead of a misleading 403.
 */
@Component("incidentDraftAccess")
@Transactional(readOnly = true)
public class IncidentDraftAccess {

	private final IncidentDraftRepository drafts;

	private final CurrentUserProvider currentUser;

	public IncidentDraftAccess(IncidentDraftRepository drafts, CurrentUserProvider currentUser) {
		this.drafts = drafts;
		this.currentUser = currentUser;
	}

	public boolean wasSent(Long draftId) {
		if (draftId == null) {
			return false;
		}
		return drafts.existsByIdAndSubmittedByIsNotNull(draftId) || !drafts.existsById(draftId);
	}

	public boolean isOnOwnSite(Long draftId) {
		if (draftId == null) {
			return false;
		}
		return drafts.existsByIdAndSite_Manager_Id(draftId, currentUser.currentUserId()) || !drafts.existsById(draftId);
	}

}
