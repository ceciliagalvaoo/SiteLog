package hr.algebra.sitelog.ai.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import hr.algebra.sitelog.ai.domain.ManualInputReason;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;

/** The model's answer is checked like user input: every invalid answer becomes NEEDS_MANUAL_INPUT, never an exception. */
class IncidentDraftProposalValidatorTests {

	static final CrewSummary NOVAK = new CrewSummary(3L, "Elektro Novak", "Electrical");

	static final CrewSummary BABIC = new CrewSummary(7L, "Babić Concrete", "Concrete");

	static final List<CrewSummary> CREWS = List.of(NOVAK, BABIC);

	final IncidentDraftProposalValidator validator = new IncidentDraftProposalValidator();

	static IncidentDraftProposal proposal(Severity severity, ProposedCategory category, List<Long> crews,
			String action) {
		return new IncidentDraftProposal(severity, category, crews, action, "because");
	}

	@Test
	void completeProposal_isPendingReviewWithTheKnownCrews() {
		ValidatedProposal result = validator.validate(
				proposal(Severity.HIGH, ProposedCategory.FALL_FROM_HEIGHT, List.of(7L, 3L), "  Area closed.  "), CREWS);

		assertThat(result.complete()).isTrue();
		assertThat(result.reason()).isNull();
		assertThat(result.severity()).isEqualTo(Severity.HIGH);
		assertThat(result.category()).isEqualTo(IncidentCategory.FALL_FROM_HEIGHT);
		assertThat(result.crews()).containsExactly(BABIC, NOVAK);
		assertThat(result.immediateAction()).isEqualTo("Area closed.");
		assertThat(result.rationale()).isEqualTo("because");
	}

	@Test
	void noProposal_isInvalidOutput() {
		ValidatedProposal result = validator.validate(null, CREWS);

		assertThat(result.reason()).isEqualTo(ManualInputReason.INVALID_OUTPUT);
		assertThat(result.crews()).isEmpty();
	}

	@Test
	void categoryNone_isNoIncidentDetected_andNoCategoryIsKept() {
		ValidatedProposal result = validator.validate(proposal(Severity.LOW, ProposedCategory.NONE, List.of(), "x"),
				CREWS);

		assertThat(result.reason()).isEqualTo(ManualInputReason.NO_INCIDENT_DETECTED);
		assertThat(result.category()).isNull();
	}

	@Test
	void missingSeverity_isIncompleteOutput_andKeepsTheRest() {
		ValidatedProposal result = validator.validate(
				proposal(null, ProposedCategory.ELECTRICAL, List.of(3L), "Power switched off."), CREWS);

		assertThat(result.reason()).isEqualTo(ManualInputReason.INCOMPLETE_OUTPUT);
		assertThat(result.category()).isEqualTo(IncidentCategory.ELECTRICAL);
		assertThat(result.crews()).containsExactly(NOVAK);
		assertThat(result.immediateAction()).isEqualTo("Power switched off.");
	}

	@Test
	void unknownCategory_readAsNull_isIncompleteOutput() {
		assertThat(validator.validate(proposal(Severity.LOW, null, List.of(), "x"), CREWS).reason())
			.isEqualTo(ManualInputReason.INCOMPLETE_OUTPUT);
	}

	@Test
	void blankImmediateAction_isIncompleteOutput() {
		ValidatedProposal result = validator.validate(
				proposal(Severity.LOW, ProposedCategory.SLIP_TRIP, List.of(), "   "), CREWS);

		assertThat(result.reason()).isEqualTo(ManualInputReason.INCOMPLETE_OUTPUT);
		assertThat(result.immediateAction()).isNull();
	}

	@Test
	void crewIdNotGivenToTheModel_isUnknownCrew_dropsOnlyThatId() {
		ValidatedProposal result = validator.validate(
				proposal(Severity.MEDIUM, ProposedCategory.MACHINERY, List.of(3L, 99L), "Machine stopped."), CREWS);

		assertThat(result.reason()).isEqualTo(ManualInputReason.UNKNOWN_CREW);
		assertThat(result.crews()).containsExactly(NOVAK);
		assertThat(result.severity()).isEqualTo(Severity.MEDIUM);
	}

	@Test
	void duplicateAndNullCrewIds_areIgnored() {
		ValidatedProposal result = validator.validate(
				proposal(Severity.LOW, ProposedCategory.NEAR_MISS, Arrays.asList(3L, null, 3L), "x"), CREWS);

		assertThat(result.complete()).isTrue();
		assertThat(result.crews()).containsExactly(NOVAK);
	}

	@Test
	void nullCrewList_isNoCrews() {
		ValidatedProposal result = validator.validate(proposal(Severity.LOW, ProposedCategory.NEAR_MISS, null, "x"),
				CREWS);

		assertThat(result.complete()).isTrue();
		assertThat(result.crews()).isEmpty();
	}

	@Test
	void incompleteWinsOverUnknownCrew() {
		assertThat(validator.validate(proposal(null, ProposedCategory.OTHER, List.of(99L), "x"), CREWS).reason())
			.isEqualTo(ManualInputReason.INCOMPLETE_OUTPUT);
	}

	@Test
	void longText_isCutToTheMaximum() {
		String longAction = "a".repeat(5000);

		ValidatedProposal result = validator.validate(
				proposal(Severity.LOW, ProposedCategory.OTHER, List.of(), longAction), CREWS);

		assertThat(result.immediateAction()).hasSize(IncidentDraftProposalValidator.MAX_TEXT_LENGTH).endsWith("…");
	}

	@Test
	void everyIncidentCategory_hasAProposedCategory() {
		for (IncidentCategory category : IncidentCategory.values()) {
			assertThat(ProposedCategory.valueOf(category.name()).toIncidentCategory()).contains(category);
		}
		assertThat(ProposedCategory.NONE.toIncidentCategory()).isEmpty();
	}

}
