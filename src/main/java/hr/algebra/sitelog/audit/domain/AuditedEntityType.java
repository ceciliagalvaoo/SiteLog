package hr.algebra.sitelog.audit.domain;

/** Kind of record a domain action is about. Values match {@code ck_domain_action_entity_type} (V7, V10). */
public enum AuditedEntityType {
	DAILY_LOG,
	INCIDENT,
	/** An AI incident draft ({@code incident_draft}) under review. */
	INCIDENT_DRAFT
}
