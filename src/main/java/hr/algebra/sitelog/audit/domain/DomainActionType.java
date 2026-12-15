package hr.algebra.sitelog.audit.domain;

/**
 * The domain actions recorded by the {@code @AuditedAction} aspect, each tied to the kind of
 * record it changes. Values match {@code ck_domain_action_action} (V7, extended in V10, V13 and V14). Corrective action
 * changes are recorded on their incident, so they appear in the incident's timeline.
 */
public enum DomainActionType {

	LOG_SIGNED_OFF(AuditedEntityType.DAILY_LOG),
	LOG_REOPEN_REQUESTED(AuditedEntityType.DAILY_LOG),
	LOG_REOPEN_APPROVED(AuditedEntityType.DAILY_LOG),
	LOG_REOPEN_REJECTED(AuditedEntityType.DAILY_LOG),

	INCIDENT_REPORTED(AuditedEntityType.INCIDENT),
	INCIDENT_UPDATED(AuditedEntityType.INCIDENT),
	INCIDENT_REVIEW_STARTED(AuditedEntityType.INCIDENT),
	INCIDENT_SIGNED_OFF(AuditedEntityType.INCIDENT),
	INCIDENT_CLOSED(AuditedEntityType.INCIDENT),
	INCIDENT_DELETED(AuditedEntityType.INCIDENT),
	/** A safety supervisor signed an AI draft: the incident is created already SIGNED_OFF (V10). */
	INCIDENT_CREATED_FROM_DRAFT(AuditedEntityType.INCIDENT),

	CORRECTIVE_ACTION_ADDED(AuditedEntityType.INCIDENT),
	CORRECTIVE_ACTION_UPDATED(AuditedEntityType.INCIDENT),
	CORRECTIVE_ACTION_DONE(AuditedEntityType.INCIDENT),
	CORRECTIVE_ACTION_DELETED(AuditedEntityType.INCIDENT),
	/** The nightly job marked an action OVERDUE (V13); actor = system, detail = the action's id. */
	CORRECTIVE_ACTION_OVERDUE(AuditedEntityType.INCIDENT),

	/** Review of an AI incident draft (V10): "Save draft" by the site manager (V14) or the safety supervisor. */
	INCIDENT_DRAFT_UPDATED(AuditedEntityType.INCIDENT_DRAFT),
	INCIDENT_DRAFT_REJECTED(AuditedEntityType.INCIDENT_DRAFT),
	INCIDENT_DRAFT_ACCEPTED(AuditedEntityType.INCIDENT_DRAFT),
	/** The site manager sent his reviewed draft to the safety supervisors (V14). */
	INCIDENT_DRAFT_SUBMITTED(AuditedEntityType.INCIDENT_DRAFT),
	/** The site manager discarded his draft before sending it (V14). */
	INCIDENT_DRAFT_DISCARDED(AuditedEntityType.INCIDENT_DRAFT);

	private final AuditedEntityType entityType;

	DomainActionType(AuditedEntityType entityType) {
		this.entityType = entityType;
	}

	public AuditedEntityType entityType() {
		return entityType;
	}

	/** Message key of the timeline label, {@code audit.action.<NAME>}. */
	public String messageKey() {
		return "audit.action." + name();
	}

}
