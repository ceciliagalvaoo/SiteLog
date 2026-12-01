-- V10: what the supervisor's review of AI incident drafts (M3-09, ADR-0002) needs on top of V7/V8.
--
--   1. domain_action - the @AuditedAction aspect also records the review of a draft (edit,
--                      reject, accept) and the incident created from an accepted draft; the
--                      draft is a new kind of audited record (INCIDENT_DRAFT).
--   2. notification  - AI_DRAFT_CREATED: every active safety supervisor is told that a new draft
--                      waits for review.
--
-- Only CHECK constraints change (dropped and recreated with the new values, same names); no
-- column, no data. Values match the Java enums DomainActionType, AuditedEntityType and
-- NotificationType.

-- ===========================================================================
-- 1. Domain actions of the draft review
-- ===========================================================================
ALTER TABLE domain_action DROP CONSTRAINT ck_domain_action_action;
ALTER TABLE domain_action ADD CONSTRAINT ck_domain_action_action CHECK (action IN (
    'LOG_SIGNED_OFF', 'LOG_REOPEN_REQUESTED', 'LOG_REOPEN_APPROVED', 'LOG_REOPEN_REJECTED',
    'INCIDENT_REPORTED', 'INCIDENT_UPDATED', 'INCIDENT_REVIEW_STARTED', 'INCIDENT_SIGNED_OFF',
    'INCIDENT_CLOSED', 'INCIDENT_DELETED', 'INCIDENT_CREATED_FROM_DRAFT',
    'CORRECTIVE_ACTION_ADDED', 'CORRECTIVE_ACTION_UPDATED', 'CORRECTIVE_ACTION_DONE',
    'CORRECTIVE_ACTION_DELETED',
    'INCIDENT_DRAFT_UPDATED', 'INCIDENT_DRAFT_REJECTED', 'INCIDENT_DRAFT_ACCEPTED'));

ALTER TABLE domain_action DROP CONSTRAINT ck_domain_action_entity_type;
ALTER TABLE domain_action ADD CONSTRAINT ck_domain_action_entity_type CHECK (
    entity_type IN ('DAILY_LOG', 'INCIDENT', 'INCIDENT_DRAFT'));

-- ===========================================================================
-- 2. Notification for the supervisors when a draft is created
-- ===========================================================================
ALTER TABLE notification DROP CONSTRAINT ck_notification_type;
ALTER TABLE notification ADD CONSTRAINT ck_notification_type CHECK (type IN (
    'CORRECTIVE_ACTION_OVERDUE', 'DAILY_LOG_UNSIGNED', 'REOPEN_REQUESTED', 'HIGH_SEVERITY_INCIDENT',
    'AI_DRAFT_CREATED'));
