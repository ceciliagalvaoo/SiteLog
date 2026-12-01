package hr.algebra.sitelog.ai.service;

/**
 * One draft plus what the signed-in user may do with it on the draft screen. The flags are
 * decided by {@link IncidentDraftService#screenOf}; the controller and the template only read them.
 *
 * @param canReview the review panel is shown: the draft is still open and the user is a
 * SAFETY_SUPERVISOR (the POSTs are still guarded by {@code @PreAuthorize} on
 * {@link IncidentDraftReviewService})
 * @param manualFormAllowed the "fill in manually" link is shown: the AI provider gave no answer
 * and the user is the SITE_MANAGER of the draft's site (the only one who may report an incident
 * there)
 */
public record IncidentDraftScreen(IncidentDraftView draft, boolean canReview, boolean manualFormAllowed) {
}
