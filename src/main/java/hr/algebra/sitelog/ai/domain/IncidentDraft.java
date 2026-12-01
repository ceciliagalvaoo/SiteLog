package hr.algebra.sitelog.ai.domain;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import hr.algebra.sitelog.common.domain.BaseEntity;
import hr.algebra.sitelog.incident.domain.Incident;
import hr.algebra.sitelog.incident.domain.IncidentCategory;
import hr.algebra.sitelog.incident.domain.Severity;
import hr.algebra.sitelog.site.domain.Site;
import hr.algebra.sitelog.user.domain.AppUser;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;

/**
 * A structured incident proposal made from a site manager's free-text shift note (table
 * {@code incident_draft}, V3 + V8). It is <b>not</b> an incident: the AI output is only stored
 * here, and only a SAFETY_SUPERVISOR who reviews and signs it turns it into an {@link Incident}
 * (then {@link #markAccepted}); the other way out is {@link #markRejected}.
 *
 * <p>Severity, category, crews and immediate action are nullable: they are empty when the model
 * gave no usable value, and the draft is then {@link IncidentDraftStatus#NEEDS_MANUAL_INPUT}
 * with a {@link ManualInputReason}. The database checks the same rules
 * ({@code ck_incident_draft_review}, {@code ck_incident_draft_incident},
 * {@code ck_incident_draft_manual_input}).
 */
@Entity
@Table(name = "incident_draft")
public class IncidentDraft extends BaseEntity {

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "site_id", nullable = false)
	private Site site;

	@Column(name = "shift_note", nullable = false)
	private String shiftNote;

	@Enumerated(EnumType.STRING)
	@Column(name = "severity", length = 10)
	private Severity severity;

	@Enumerated(EnumType.STRING)
	@Column(name = "category", length = 30)
	private IncidentCategory category;

	/** Names of the affected crews, see {@link CrewNamesConverter}. */
	@Convert(converter = CrewNamesConverter.class)
	@Column(name = "affected_crews")
	private List<String> affectedCrewNames = new ArrayList<>();

	@Column(name = "immediate_action")
	private String immediateAction;

	/** The model's short explanation of its choice, for the reviewer (V8). */
	@Column(name = "rationale")
	private String rationale;

	@Enumerated(EnumType.STRING)
	@Column(name = "status", nullable = false, length = 20)
	private IncidentDraftStatus status;

	@Enumerated(EnumType.STRING)
	@Column(name = "manual_input_reason", length = 30)
	private ManualInputReason manualInputReason;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "created_by", nullable = false)
	private AppUser createdBy;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "reviewed_by")
	private AppUser reviewedBy;

	@Column(name = "reviewed_at")
	private Instant reviewedAt;

	/** Set only when ACCEPTED: the incident the supervisor created from this draft. */
	@OneToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "incident_id", unique = true)
	private Incident incident;

	protected IncidentDraft() {
	}

	/** A new draft starts without a proposal; {@link #propose} or {@link #needsManualInput} completes it. */
	public IncidentDraft(Site site, String shiftNote, AppUser createdBy, Instant createdAt) {
		this.site = site;
		this.shiftNote = shiftNote;
		this.createdBy = createdBy;
		this.createdAt = createdAt;
		this.status = IncidentDraftStatus.NEEDS_MANUAL_INPUT;
		this.manualInputReason = ManualInputReason.INVALID_OUTPUT;
	}

	/** A complete, validated proposal: the draft waits for review. */
	public void propose(Severity severity, IncidentCategory category, List<String> crewNames, String immediateAction,
			String rationale) {
		fill(severity, category, crewNames, immediateAction, rationale);
		this.status = IncidentDraftStatus.PENDING_REVIEW;
		this.manualInputReason = null;
	}

	/** What could be salvaged (any value may be null) plus the reason the supervisor must complete it. */
	public void needsManualInput(ManualInputReason reason, Severity severity, IncidentCategory category,
			List<String> crewNames, String immediateAction, String rationale) {
		if (reason == null) {
			throw new IllegalArgumentException("a NEEDS_MANUAL_INPUT draft needs a reason");
		}
		fill(severity, category, crewNames, immediateAction, rationale);
		this.status = IncidentDraftStatus.NEEDS_MANUAL_INPUT;
		this.manualInputReason = reason;
	}

	/** The supervisor signed the draft and the incident was created (M3-09). */
	public void markAccepted(Incident createdIncident, AppUser reviewer, Instant at) {
		requireOpen();
		this.incident = createdIncident;
		this.reviewedBy = reviewer;
		this.reviewedAt = at;
		this.status = IncidentDraftStatus.ACCEPTED;
	}

	/** The supervisor discarded the draft (M3-09). */
	public void markRejected(AppUser reviewer, Instant at) {
		requireOpen();
		this.reviewedBy = reviewer;
		this.reviewedAt = at;
		this.status = IncidentDraftStatus.REJECTED;
	}

	private void fill(Severity severity, IncidentCategory category, List<String> crewNames, String immediateAction,
			String rationale) {
		requireOpen();
		this.severity = severity;
		this.category = category;
		this.affectedCrewNames = crewNames == null ? new ArrayList<>() : new ArrayList<>(crewNames);
		this.immediateAction = immediateAction;
		this.rationale = rationale;
	}

	private void requireOpen() {
		if (!status.isOpen()) {
			throw new IllegalStateException("incident draft " + getId() + " is already " + status);
		}
	}

	public Site getSite() {
		return site;
	}

	public String getShiftNote() {
		return shiftNote;
	}

	public Severity getSeverity() {
		return severity;
	}

	public IncidentCategory getCategory() {
		return category;
	}

	public List<String> getAffectedCrewNames() {
		return List.copyOf(affectedCrewNames);
	}

	public String getImmediateAction() {
		return immediateAction;
	}

	public String getRationale() {
		return rationale;
	}

	public IncidentDraftStatus getStatus() {
		return status;
	}

	public ManualInputReason getManualInputReason() {
		return manualInputReason;
	}

	public AppUser getCreatedBy() {
		return createdBy;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public AppUser getReviewedBy() {
		return reviewedBy;
	}

	public Instant getReviewedAt() {
		return reviewedAt;
	}

	public Incident getIncident() {
		return incident;
	}

}
