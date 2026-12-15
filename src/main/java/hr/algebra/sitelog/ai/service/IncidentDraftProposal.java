package hr.algebra.sitelog.ai.service;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;

import hr.algebra.sitelog.incident.domain.Severity;

/**
 * The structured output of an {@link IncidentDraftExtractor}: what the model proposes for one
 * shift note. Spring AI generates the JSON schema sent to the model from this record (field
 * names, enum values and the descriptions below), and maps the answer back to it.
 *
 * <p>Nothing here is trusted: any field may be null, an enum the model invents arrives as null,
 * and crew ids may not exist. {@link IncidentDraftProposalValidator} decides what can be kept.
 *
 * <p>To add a field: add it here (with a description), mention it in
 * {@code prompts/incident-draft.st}, fill it in {@code StubIncidentDraftExtractor}, check it in
 * the validator and store it on {@code IncidentDraft} (new migration for the column).
 */
// Structured output of the model; a new field also needs the prompt, the stub, the validator and IncidentDraft.
public record IncidentDraftProposal(
		@JsonPropertyDescription("LOW, MEDIUM, HIGH or CRITICAL") Severity severity,
		@JsonPropertyDescription("Incident category, or NONE when the note describes no incident") ProposedCategory category,
		@JsonPropertyDescription("Ids of the affected crews, only from the given crew list") List<Long> affectedCrewIds,
		@JsonPropertyDescription("Action taken on site, or the recommended one starting with 'Recommended:'") String immediateAction,
		@JsonPropertyDescription("One or two sentences explaining the choice, for the reviewing supervisor") String rationale) {

}
