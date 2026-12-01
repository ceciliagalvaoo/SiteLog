package hr.algebra.sitelog.ai.service;

import hr.algebra.sitelog.crew.domain.Crew;

/**
 * A crew as the extractor sees it: the only crews the model may name are the ones in this list,
 * and it names them by {@code id}.
 */
public record CrewSummary(Long id, String name, String trade) {

	public static CrewSummary of(Crew crew) {
		return new CrewSummary(crew.getId(), crew.getName(), crew.getTrade());
	}

}
