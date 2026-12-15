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
 * {@code incident_draft}, V3 + V8 + V14). It is <b>not</b> an incident: the AI output is only
 * stored here, two people review it ({@link IncidentDraftStatus}) and only a SAFETY_SUPERVISOR who
 * signs it turns it into an {@link Incident} ({@link #markAccepted}).
 *
 * <p><b>Two sets of values</b> (V14):
 * <ul>
 * <li>the AI's original proposal - {@code ai_severity}, {@code ai_category},
 * {@code ai_affected_crews}, {@code ai_immediate_action} and {@code rationale} - written once by
 * {@link #recordAiProposal} and never changed afterwards, so any screen can show what the model
 * said;</li>
 * <li>the working values - severity, category, crews, immediate action and the incident fields
 * (title, description, occurred at, daily log, the four AR2 fields) - which the site manager and
 * then the supervisor edit ({@link #edit}). They start as a copy of the AI's proposal.</li>
 * </ul>
 * Any value may be empty while the draft is open; a {@link ManualInputReason} says why the AI
 * could not give a complete proposal. The database checks the state rules
 * ({@code ck_incident_draft_review}, {@code ck_incident_draft_incident},
 * {@code ck_incident_draft_manual_input}, {@code ck_incident_draft_submitted}).
 *
 * <p>No {@code @Version}: every change goes through a {@code SELECT ... FOR UPDATE} of the row
 * ({@code IncidentDraftRepository.findForReviewById}), so two clicks on "Send" or "Sign" run one
 * after the other and the second one finds the draft already moved on.
 */
@Entity
@Table(name = "incident_draft")
public class IncidentDraft extends BaseEntity {

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "site_id", nullable = false)
	private Site site;

	@Column(name = "shift_note", nullable = false)
	private String shiftNote;

	// ------------------------------------------------------------ the AI's original proposal (V14)

	@Enumerated(EnumType.STRING)
	@Column(name = "ai_severity", length = 10)
	private Severity aiSeverity;

	@Enumerated(EnumType.STRING)
	@Column(name = "ai_category", length = 30)
	private IncidentCategory aiCategory;

	@Convert(converter = CrewNamesConverter.class)
	@Column(name = "ai_affected_crews")
	private List<String> aiAffectedCrewNames = new ArrayList<>();

	@Column(name = "ai_immediate_action")
	private String aiImmediateAction;

	/** The model's short explanation of its choice (V8); part of the AI's proposal, never edited. */
	@Column(name = "rationale")
	private String rationale;

	// ------------------------------------------------------------ the working (human-edited) values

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

	@Column(name = "title", length = 200)
	private String title;

	@Column(name = "description")
	private String description;

	@Column(name = "occurred_at")
	private Instant occurredAt;

	/**
	 * Optional daily log of the same site (checked by the service). A plain id, not a relation:
	 * the draft only proposes the link, the incident created from it holds the real one, and
	 * deleting a DRAFT daily log clears it ({@code ON DELETE SET NULL}, V14).
	 */
	@Column(name = "daily_log_id")
	private Long dailyLogId;

	@Column(name = "root_cause")
	private String rootCause;

	@Column(name = "witnesses")
	private String witnesses;

	@Column(name = "medical_treatment")
	private String medicalTreatment;

	@Column(name = "authority_notified")
	private Boolean authorityNotified;

	// ------------------------------------------------------------ state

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

	/** The site manager who sent it to the supervisors (V14). */
	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "submitted_by")
	private AppUser submittedBy;

	@Column(name = "submitted_at")
	private Instant submittedAt;

	/** Who closed the draft: the supervisor (ACCEPTED / REJECTED) or the site manager (DISCARDED). */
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

	/** A new draft is the site manager's: MANAGER_REVIEW, no proposal yet ({@link #recordAiProposal}). */
	public IncidentDraft(Site site, String shiftNote, AppUser createdBy, Instant createdAt) {
		this.site = site;
		this.shiftNote = shiftNote;
		this.createdBy = createdBy;
		this.createdAt = createdAt;
		this.status = IncidentDraftStatus.MANAGER_REVIEW;
	}

	/**
	 * Stores what the model proposed - in the AI columns, never changed again, and as the first
	 * working values. {@code reason} is null for a complete, valid proposal, otherwise it says why
	 * the manager must complete it (any value may then be null).
	 */
	public void recordAiProposal(Severity severity, IncidentCategory category, List<String> crewNames,
			String immediateAction, String rationale, ManualInputReason reason) {
		requireWithManager();
		List<String> crews = crewNames == null ? List.of() : List.copyOf(crewNames);
		this.aiSeverity = severity;
		this.aiCategory = category;
		this.aiAffectedCrewNames = new ArrayList<>(crews);
		this.aiImmediateAction = immediateAction;
		this.rationale = rationale;
		this.severity = severity;
		this.category = category;
		this.affectedCrewNames = new ArrayList<>(crews);
		this.immediateAction = immediateAction;
		this.manualInputReason = reason;
	}

	/** Replaces every working value (the AI's proposal stays as it is). Only while the draft is open. */
	public void edit(DraftContent content) {
		requireOpen();
		this.severity = content.severity();
		this.category = content.category();
		this.affectedCrewNames = new ArrayList<>(content.affectedCrewNames());
		this.immediateAction = content.immediateAction();
		this.title = content.title();
		this.description = content.description();
		this.occurredAt = content.occurredAt();
		this.dailyLogId = content.dailyLogId();
		this.rootCause = content.rootCause();
		this.witnesses = content.witnesses();
		this.medicalTreatment = content.medicalTreatment();
		this.authorityNotified = content.authorityNotified();
	}

	/** Severity, category and immediate action are all there. */
	public boolean hasCompleteProposal() {
		return severity != null && category != null && immediateAction != null;
	}

	/**
	 * After a supervisor's edit: PENDING_REVIEW when the proposal fields are complete, otherwise
	 * NEEDS_MANUAL_INPUT with the AI's reason (INCOMPLETE_OUTPUT when the AI's answer was fine).
	 */
	public void refreshSupervisorStatus() {
		requireWithSupervisor();
		if (hasCompleteProposal()) {
			this.status = IncidentDraftStatus.PENDING_REVIEW;
		}
		else {
			this.status = IncidentDraftStatus.NEEDS_MANUAL_INPUT;
			if (manualInputReason == null) {
				this.manualInputReason = ManualInputReason.INCOMPLETE_OUTPUT;
			}
		}
	}

	/** "Send to supervisor": MANAGER_REVIEW -> PENDING_REVIEW (the service has checked every field). */
	public void submit(AppUser manager, Instant at) {
		requireWithManager();
		this.submittedBy = manager;
		this.submittedAt = at;
		this.status = IncidentDraftStatus.PENDING_REVIEW;
	}

	/** The site manager withdrew the unsent draft: DISCARDED. */
	public void discard(AppUser manager, Instant at) {
		requireWithManager();
		this.reviewedBy = manager;
		this.reviewedAt = at;
		this.status = IncidentDraftStatus.DISCARDED;
	}

	/** The supervisor signed the draft and the incident was created. */
	public void markAccepted(Incident createdIncident, AppUser reviewer, Instant at) {
		requireWithSupervisor();
		this.incident = createdIncident;
		this.reviewedBy = reviewer;
		this.reviewedAt = at;
		this.status = IncidentDraftStatus.ACCEPTED;
	}

	/** The supervisor discarded the draft. */
	public void markRejected(AppUser reviewer, Instant at) {
		requireWithSupervisor();
		this.reviewedBy = reviewer;
		this.reviewedAt = at;
		this.status = IncidentDraftStatus.REJECTED;
	}

	private void requireOpen() {
		if (!status.isOpen()) {
			throw new IllegalStateException("incident draft " + getId() + " is already " + status);
		}
	}

	private void requireWithManager() {
		if (!status.isWithManager()) {
			throw new IllegalStateException("incident draft " + getId() + " is " + status + ", not with the manager");
		}
	}

	private void requireWithSupervisor() {
		if (!status.isWithSupervisor()) {
			throw new IllegalStateException("incident draft " + getId() + " is " + status + ", not with the supervisor");
		}
	}

	public Site getSite() {
		return site;
	}

	public String getShiftNote() {
		return shiftNote;
	}

	public Severity getAiSeverity() {
		return aiSeverity;
	}

	public IncidentCategory getAiCategory() {
		return aiCategory;
	}

	public List<String> getAiAffectedCrewNames() {
		return List.copyOf(aiAffectedCrewNames);
	}

	public String getAiImmediateAction() {
		return aiImmediateAction;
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

	public String getTitle() {
		return title;
	}

	public String getDescription() {
		return description;
	}

	public Instant getOccurredAt() {
		return occurredAt;
	}

	public Long getDailyLogId() {
		return dailyLogId;
	}

	public String getRootCause() {
		return rootCause;
	}

	public String getWitnesses() {
		return witnesses;
	}

	public String getMedicalTreatment() {
		return medicalTreatment;
	}

	public Boolean getAuthorityNotified() {
		return authorityNotified;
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

	public AppUser getSubmittedBy() {
		return submittedBy;
	}

	public Instant getSubmittedAt() {
		return submittedAt;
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
