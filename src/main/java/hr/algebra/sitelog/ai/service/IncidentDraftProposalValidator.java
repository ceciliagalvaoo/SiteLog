package hr.algebra.sitelog.ai.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import hr.algebra.sitelog.ai.domain.ManualInputReason;
import hr.algebra.sitelog.incident.domain.IncidentCategory;

/**
 * Checks the model's answer before anything is stored. The output of a language model is
 * treated like user input: allowed values only, references that exist, required fields present.
 *
 * <p>Rules, checked in this order; the first one that fails gives the
 * {@link ManualInputReason}, and every valid field is still kept for the supervisor:
 * <ol>
 * <li>no proposal at all -> INVALID_OUTPUT;</li>
 * <li>category NONE (no incident in the note) -> NO_INCIDENT_DETECTED;</li>
 * <li>severity or category missing (also: an unknown enum value, read as null) or an empty
 * immediate action -> INCOMPLETE_OUTPUT;</li>
 * <li>a crew id that is not one of the crews given to the model -> UNKNOWN_CREW (the unknown
 * ids are dropped, the known ones kept).</li>
 * </ol>
 * Free text is trimmed and cut to {@link #MAX_TEXT_LENGTH} characters; duplicate crew ids are
 * ignored. The validator never throws: whatever the model answers, the result is a draft.
 */
@Component
public class IncidentDraftProposalValidator {

	static final int MAX_TEXT_LENGTH = 1000;

	// Never trust the model: unknown crews, missing fields or no incident become a reason for manual input.
	public ValidatedProposal validate(IncidentDraftProposal proposal, List<CrewSummary> crewsOnSite) {
		if (proposal == null) {
			return ValidatedProposal.failed(ManualInputReason.INVALID_OUTPUT);
		}
		// The AI category must map to one of our IncidentCategory values.
		IncidentCategory category = proposal.category() == null ? null
				: proposal.category().toIncidentCategory().orElse(null);
		// Texts are trimmed and capped at MAX_TEXT_LENGTH.
		String immediateAction = clean(proposal.immediateAction());
		String rationale = clean(proposal.rationale());

		// Only crews that exist (the ones sent to the AI) are accepted.
		Map<Long, CrewSummary> known = crewsOnSite.stream()
			.collect(Collectors.toMap(CrewSummary::id, Function.identity(), (a, b) -> a, LinkedHashMap::new));
		Set<Long> requested = proposal.affectedCrewIds() == null ? Set.of()
				: proposal.affectedCrewIds().stream().filter(id -> id != null).collect(Collectors.toCollection(LinkedHashSet::new));
		List<CrewSummary> crews = new ArrayList<>();
		boolean unknownCrew = false;
		for (Long id : requested) {
			CrewSummary crew = known.get(id);
			if (crew == null) {
				unknownCrew = true;
			}
			else {
				crews.add(crew);
			}
		}

		// Result: no reason = a usable proposal (PENDING_REVIEW); a reason = the draft needs manual input.
		ManualInputReason reason;
		if (proposal.category() == ProposedCategory.NONE) {
			reason = ManualInputReason.NO_INCIDENT_DETECTED;
		}
		else if (proposal.severity() == null || category == null || immediateAction == null) {
			reason = ManualInputReason.INCOMPLETE_OUTPUT;
		}
		else if (unknownCrew) {
			reason = ManualInputReason.UNKNOWN_CREW;
		}
		else {
			reason = null;
		}
		return new ValidatedProposal(proposal.severity(), category, List.copyOf(crews), immediateAction, rationale,
				reason);
	}

	/** Trimmed text, {@code null} when blank, at most {@link #MAX_TEXT_LENGTH} characters. */
	static String clean(String text) {
		if (text == null || text.isBlank()) {
			return null;
		}
		String trimmed = text.strip();
		return trimmed.length() <= MAX_TEXT_LENGTH ? trimmed : trimmed.substring(0, MAX_TEXT_LENGTH - 1).strip() + "…";
	}

}
