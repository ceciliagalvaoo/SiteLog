package hr.algebra.sitelog.ai.web;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import org.springframework.format.annotation.DateTimeFormat;

import hr.algebra.sitelog.ai.service.IncidentDraftAcceptance;
import hr.algebra.sitelog.ai.service.IncidentDraftEdit;
import hr.algebra.sitelog.ai.service.IncidentDraftView;
import hr.algebra.sitelog.crew.service.CrewOption;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;
import hr.algebra.sitelog.incident.web.HighSeverity;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * The supervisor's review panel: one form, two submit buttons.
 * <ul>
 * <li><b>Save draft</b> ({@code POST /assisted-reporting/drafts/{id}}) - only the four draft
 * fields are used; none is required (default group: sizes only).</li>
 * <li><b>Sign and create incident</b> ({@code .../accept}) - also the {@link Accept} group
 * (what an incident cannot exist without) and, for HIGH / CRITICAL, the {@link HighSeverity}
 * group of the incident form (AR2), in the same {@code BindingResult}, so every missing field
 * shows at once.</li>
 * </ul>
 * Field names = {@code IncidentDraftAcceptance} / {@code IncidentCommand} names, so a service
 * {@code InvalidFieldException} or {@code MissingSeverityFieldsException} lands on the field.
 */
public class DraftReviewForm {

	/** Validation group of the fields required to sign the draft. */
	public interface Accept {
	}

	static final int TITLE_EXCERPT = 120;

	@NotNull(groups = Accept.class, message = "{validation.incident.severity.required}")
	private Severity severity;

	@NotNull(groups = Accept.class, message = "{validation.incident.category.required}")
	private IncidentCategory category;

	private List<Long> affectedCrewIds = new ArrayList<>();

	@NotBlank(groups = Accept.class, message = "{validation.aiDraft.immediateAction.required}")
	@Size(max = 2000, message = "{validation.size.max}")
	private String immediateAction;

	@NotBlank(groups = Accept.class, message = "{validation.incident.title.required}")
	@Size(max = 200, message = "{validation.size.max}")
	private String title;

	@NotNull(groups = Accept.class, message = "{validation.incident.occurredAt.required}")
	@DateTimeFormat(pattern = "yyyy-MM-dd'T'HH:mm")
	private LocalDateTime occurredAt;

	@NotBlank(groups = Accept.class, message = "{validation.incident.description.required}")
	@Size(max = 5000, message = "{validation.size.max}")
	private String description;

	private Long dailyLogId;

	@NotBlank(groups = HighSeverity.class, message = "{validation.incident.rootCause.required}")
	@Size(max = 5000, message = "{validation.size.max}")
	private String rootCause;

	@NotBlank(groups = HighSeverity.class, message = "{validation.incident.witnesses.required}")
	@Size(max = 2000, message = "{validation.size.max}")
	private String witnesses;

	@NotBlank(groups = HighSeverity.class, message = "{validation.incident.medicalTreatment.required}")
	@Size(max = 2000, message = "{validation.size.max}")
	private String medicalTreatment;

	@NotNull(groups = HighSeverity.class, message = "{validation.incident.authorityNotified.required}")
	private Boolean authorityNotified;

	/**
	 * The form as the supervisor first sees it: the proposal, and incident fields pre-filled from
	 * the note (title = its beginning, description = the note, then the immediate action;
	 * occurred = when the note was written). The supervisor checks and corrects every value
	 * before signing.
	 * @param immediateActionLine localized "Immediate action: ..." line, or null when there is none
	 */
	public static DraftReviewForm from(IncidentDraftView draft, String immediateActionLine) {
		DraftReviewForm form = new DraftReviewForm();
		form.severity = draft.severity();
		form.category = draft.category();
		form.affectedCrewIds = new ArrayList<>(draft.affectedCrews().stream().map(CrewOption::id).toList());
		form.immediateAction = draft.immediateAction();
		form.title = titleFrom(draft.shiftNote());
		form.occurredAt = draft.createdAt().toLocalDateTime().truncatedTo(ChronoUnit.MINUTES);
		form.description = immediateActionLine == null ? draft.shiftNote()
				: draft.shiftNote() + "\n\n" + immediateActionLine;
		return form;
	}

	/** First sentence (or line) of the note, at most 120 characters. */
	static String titleFrom(String note) {
		String flat = note.strip().replaceAll("\\s+", " ");
		int end = flat.length();
		for (String stop : new String[] { ". ", "! ", "? " }) {
			int at = flat.indexOf(stop);
			if (at > 0 && at < end) {
				end = at;
			}
		}
		String sentence = flat.substring(0, end).replaceAll("[.!?]+$", "");
		return sentence.length() <= TITLE_EXCERPT ? sentence : sentence.substring(0, TITLE_EXCERPT - 1).strip() + "…";
	}

	public boolean requiresExtendedFields() {
		return severity != null && severity.requiresExtendedFields();
	}

	public IncidentDraftEdit toEdit() {
		return new IncidentDraftEdit(severity, category, affectedCrewIds, immediateAction);
	}

	public IncidentDraftAcceptance toAcceptance(ZoneId zone) {
		return new IncidentDraftAcceptance(severity, category, affectedCrewIds, immediateAction, title, description,
				occurredAt == null ? null : occurredAt.atZone(zone).toInstant(), dailyLogId, rootCause, witnesses,
				medicalTreatment, authorityNotified);
	}

	public Severity getSeverity() {
		return severity;
	}

	public void setSeverity(Severity severity) {
		this.severity = severity;
	}

	public IncidentCategory getCategory() {
		return category;
	}

	public void setCategory(IncidentCategory category) {
		this.category = category;
	}

	public List<Long> getAffectedCrewIds() {
		return affectedCrewIds;
	}

	public void setAffectedCrewIds(List<Long> affectedCrewIds) {
		this.affectedCrewIds = affectedCrewIds == null ? new ArrayList<>() : affectedCrewIds;
	}

	public String getImmediateAction() {
		return immediateAction;
	}

	public void setImmediateAction(String immediateAction) {
		this.immediateAction = immediateAction;
	}

	public String getTitle() {
		return title;
	}

	public void setTitle(String title) {
		this.title = title;
	}

	public LocalDateTime getOccurredAt() {
		return occurredAt;
	}

	public void setOccurredAt(LocalDateTime occurredAt) {
		this.occurredAt = occurredAt;
	}

	public String getDescription() {
		return description;
	}

	public void setDescription(String description) {
		this.description = description;
	}

	public Long getDailyLogId() {
		return dailyLogId;
	}

	public void setDailyLogId(Long dailyLogId) {
		this.dailyLogId = dailyLogId;
	}

	public String getRootCause() {
		return rootCause;
	}

	public void setRootCause(String rootCause) {
		this.rootCause = rootCause;
	}

	public String getWitnesses() {
		return witnesses;
	}

	public void setWitnesses(String witnesses) {
		this.witnesses = witnesses;
	}

	public String getMedicalTreatment() {
		return medicalTreatment;
	}

	public void setMedicalTreatment(String medicalTreatment) {
		this.medicalTreatment = medicalTreatment;
	}

	public Boolean getAuthorityNotified() {
		return authorityNotified;
	}

	public void setAuthorityNotified(Boolean authorityNotified) {
		this.authorityNotified = authorityNotified;
	}

}
