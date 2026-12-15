package hr.algebra.sitelog.ai.service;

import java.util.List;
import java.util.Locale;

/**
 * Port of the AI feature: turns a free-text shift note into a proposed incident draft. The
 * service depends only on this interface; the adapters are chosen by Spring profile:
 * <ul>
 * <li>{@code AnthropicIncidentDraftExtractor} ({@code ai}) - Claude through Spring AI, with
 * structured output;</li>
 * <li>{@code StubIncidentDraftExtractor} (every other profile) - deterministic keyword rules,
 * no network, no cost; tests and CI always run with it.</li>
 * </ul>
 */
// Port of the AI feature: the service depends on this interface; the adapter is chosen by profile.
public interface IncidentDraftExtractor {

	/**
	 * Proposes severity, category, affected crews and immediate action for the note.
	 * @param shiftNote the note as written by the site manager (Croatian or English)
	 * @param crewsOnSite the only crews the proposal may refer to (by id)
	 * @param locale language for the free-text fields of the answer
	 * @return the proposal, never validated (the caller validates it)
	 * @throws IncidentDraftExtractionException when there is no usable answer (provider down,
	 * rate limited, timeout, unreadable output)
	 */
	IncidentDraftProposal extract(String shiftNote, List<CrewSummary> crewsOnSite, Locale locale);

}
