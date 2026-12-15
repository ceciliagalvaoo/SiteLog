package hr.algebra.sitelog.ai.service;

/**
 * One draft plus what the signed-in user may do with it on the draft screen. The flags are
 * decided by {@link IncidentDraftService#screenOf}; the controller and the template only read them
 * (the POSTs are still guarded by {@code @PreAuthorize} on {@link IncidentDraftReviewService}).
 *
 * @param canEdit the site manager's form is shown (Save draft / Send to supervisor / Discard): the
 * draft is MANAGER_REVIEW and the user is the SITE_MANAGER of its site
 * @param canReview the supervisor's review form is shown (Save draft / Reject / Sign): the draft
 * has been sent and the user is a SAFETY_SUPERVISOR
 * @param manualFormAllowed the "fill in manually" link is shown: the AI provider gave no answer,
 * the draft is not sent yet and the user is the SITE_MANAGER of the draft's site (the only one who
 * may report an incident there)
 */
public record IncidentDraftScreen(IncidentDraftView draft, boolean canEdit, boolean canReview,
		boolean manualFormAllowed) {
}
