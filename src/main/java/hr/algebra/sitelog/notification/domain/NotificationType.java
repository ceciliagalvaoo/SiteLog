package hr.algebra.sitelog.notification.domain;

/** What produced the notification. Values match {@code ck_notification_type} (V6, extended in V10, V14 and V15). */
public enum NotificationType {
	/** Nightly job: a corrective action passed its due date and became OVERDUE. Sent to the safety supervisors and the assignee. */
	CORRECTIVE_ACTION_OVERDUE,
	/** Morning job: a daily log of an earlier day is still DRAFT or REOPENED. Sent to the site manager, once a day. */
	DAILY_LOG_UNSIGNED,
	/** Domain event: a site manager asked to reopen a signed-off log. Sent to safety supervisors. */
	REOPEN_REQUESTED,
	/**
	 * Domain event: a HIGH or CRITICAL incident was reported, or an incident was raised to HIGH /
	 * CRITICAL. Sent to safety supervisors (except the one who caused it).
	 */
	HIGH_SEVERITY_INCIDENT,
	/**
	 * Before V14: a site manager's shift note became an AI incident draft (the draft went straight
	 * to the supervisors). No longer sent; kept so the notifications written before still show.
	 */
	AI_DRAFT_CREATED,
	/** Domain event: a site manager reviewed an AI incident draft and sent it for sign-off. Sent to safety supervisors (V14). */
	AI_DRAFT_SUBMITTED,
	/**
	 * Domain event: a corrective action was created with an assignee, or its assignee changed.
	 * Sent to the new assignee, unless they assigned it to themselves (V15).
	 */
	CORRECTIVE_ACTION_ASSIGNED,
	/**
	 * Domain event: a LOW or MEDIUM incident was reported (form or API). Sent to every safety
	 * supervisor, who may review it, add corrective actions or raise its severity; HIGH /
	 * CRITICAL reports send {@link #HIGH_SEVERITY_INCIDENT} instead (V15).
	 */
	INCIDENT_REPORTED;

	/** Message key of the title, {@code notification.type.<TYPE>}. */
	public String titleKey() {
		return "notification.type." + name();
	}

	/** Message key of the body of notifications created since V7, {@code notification.body.<TYPE>}. */
	public String bodyKey() {
		return "notification.body." + name();
	}
}
