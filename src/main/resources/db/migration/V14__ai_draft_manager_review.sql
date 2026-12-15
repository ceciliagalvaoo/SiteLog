-- V14: the site manager reviews an AI incident draft before the safety supervisor
-- (decision of 14 Dec 2026, ADR-0002).
--
-- Before V14 "Analyse note" stored the draft directly in the supervisor's queue (PENDING_REVIEW /
-- NEEDS_MANUAL_INPUT) and the supervisor had to type the AR2 investigation fields although she
-- was not on site. From V14 on the draft first belongs to the site manager who was there:
--
--   MANAGER_REVIEW --(manager: "Send to supervisor")--> PENDING_REVIEW --> ACCEPTED / REJECTED
--         |                                                  ^
--         +--(manager: "Discard")--> DISCARDED                | (supervisor "Save draft" may
--                                                     NEEDS_MANUAL_INPUT  clear a field)
--
--   1. incident_draft - the AI's ORIGINAL proposal (ai_*), kept unchanged next to the
--                       human-edited values, so every screen can show "AI proposed X -> set to Y";
--                     - the incident fields the manager fills in (title, description, occurred_at,
--                       daily_log_id and the four AR2 fields), so the supervisor gets a pre-filled
--                       form;
--                     - who sent it to the supervisor and when (submitted_by / submitted_at);
--                     - the new statuses MANAGER_REVIEW and DISCARDED.
--   2. domain_action  - INCIDENT_DRAFT_SUBMITTED and INCIDENT_DRAFT_DISCARDED.
--   3. notification   - AI_DRAFT_SUBMITTED: the supervisors are told when a draft is SENT, not when
--                       it is created. AI_DRAFT_CREATED stays allowed for the rows written before.
--
-- Existing rows (PENDING_REVIEW, NEEDS_MANUAL_INPUT, ACCEPTED, REJECTED) stay valid: in the old
-- flow the analysis itself sent the draft to the supervisors, so they are backfilled as sent by
-- their author at their creation time. Same conventions as V2-V13.

-- ===========================================================================
-- 1. Incident draft
-- ===========================================================================
ALTER TABLE incident_draft
    -- the model's proposal as it was stored at creation; never updated afterwards
    ADD COLUMN ai_severity         varchar(10),
    ADD COLUMN ai_category         varchar(30),
    ADD COLUMN ai_affected_crews   text,
    ADD COLUMN ai_immediate_action text,
    -- the incident fields a person fills in (same types as the incident table)
    ADD COLUMN title               varchar(200),
    ADD COLUMN description         text,
    ADD COLUMN occurred_at         timestamptz,
    ADD COLUMN daily_log_id        bigint,
    ADD COLUMN root_cause          text,
    ADD COLUMN witnesses           text,
    ADD COLUMN medical_treatment   text,
    ADD COLUMN authority_notified  boolean,
    -- "Send to supervisor"
    ADD COLUMN submitted_by        bigint,
    ADD COLUMN submitted_at        timestamptz;

-- The AI columns of an old row: the closest record of the proposal is the current value (a
-- supervisor may have corrected it before V14; that history is in domain_action).
UPDATE incident_draft
SET ai_severity = severity,
    ai_category = category,
    ai_affected_crews = affected_crews,
    ai_immediate_action = immediate_action;

-- Old rows were in the supervisor's hands from the start: sent by their author when created.
UPDATE incident_draft
SET submitted_by = created_by,
    submitted_at = created_at;

-- An ACCEPTED draft records what was signed: the incident fields of the incident it created.
UPDATE incident_draft d
SET title = i.title,
    description = i.description,
    occurred_at = i.occurred_at,
    daily_log_id = i.daily_log_id,
    root_cause = i.root_cause,
    witnesses = i.witnesses,
    medical_treatment = i.medical_treatment,
    authority_notified = i.authority_notified
FROM incident i
WHERE d.incident_id = i.id;

-- Values match hr.algebra.sitelog.ai.domain.IncidentDraftStatus.
ALTER TABLE incident_draft DROP CONSTRAINT ck_incident_draft_status;
ALTER TABLE incident_draft ADD CONSTRAINT ck_incident_draft_status CHECK (status IN (
    'MANAGER_REVIEW', 'PENDING_REVIEW', 'NEEDS_MANUAL_INPUT', 'ACCEPTED', 'REJECTED', 'DISCARDED'));

-- A closed draft records who closed it: the supervisor (ACCEPTED / REJECTED) or the site manager
-- who discarded his unsent draft (DISCARDED).
ALTER TABLE incident_draft DROP CONSTRAINT ck_incident_draft_review;
ALTER TABLE incident_draft ADD CONSTRAINT ck_incident_draft_review CHECK (
    status IN ('MANAGER_REVIEW', 'PENDING_REVIEW', 'NEEDS_MANUAL_INPUT')
    OR (reviewed_by IS NOT NULL AND reviewed_at IS NOT NULL));

-- The reason now describes the AI's answer and is kept for the whole life of the draft (the
-- manager and the supervisor both see why the AI could not complete it). Only the
-- NEEDS_MANUAL_INPUT status still requires one.
ALTER TABLE incident_draft DROP CONSTRAINT ck_incident_draft_manual_input;
ALTER TABLE incident_draft ADD CONSTRAINT ck_incident_draft_manual_input CHECK (
    status <> 'NEEDS_MANUAL_INPUT' OR manual_input_reason IS NOT NULL);

-- Sent <=> it reached the supervisor: never for MANAGER_REVIEW / DISCARDED, always for the rest.
ALTER TABLE incident_draft ADD CONSTRAINT ck_incident_draft_submitted CHECK (
    (submitted_by IS NULL) = (submitted_at IS NULL)
    AND (status IN ('MANAGER_REVIEW', 'DISCARDED')) = (submitted_by IS NULL));

ALTER TABLE incident_draft
    ADD CONSTRAINT ck_incident_draft_ai_severity CHECK (ai_severity IN ('LOW', 'MEDIUM', 'HIGH', 'CRITICAL')),
    ADD CONSTRAINT ck_incident_draft_ai_category CHECK (ai_category IN (
        'FALL_FROM_HEIGHT', 'STRUCK_BY_OBJECT', 'MACHINERY', 'ELECTRICAL', 'MANUAL_HANDLING',
        'SLIP_TRIP', 'FIRE_EXPLOSION', 'ENVIRONMENTAL', 'NEAR_MISS', 'OTHER')),
    ADD CONSTRAINT ck_incident_draft_title CHECK (title ~ '\S'),
    ADD CONSTRAINT fk_incident_draft_submitted_by FOREIGN KEY (submitted_by) REFERENCES app_user (id),
    -- the link is only a proposal: deleting a DRAFT daily log clears it instead of being refused
    ADD CONSTRAINT fk_incident_draft_daily_log FOREIGN KEY (daily_log_id) REFERENCES daily_log (id)
        ON DELETE SET NULL;

CREATE INDEX ix_incident_draft_submitted_by ON incident_draft (submitted_by);
CREATE INDEX ix_incident_draft_daily_log ON incident_draft (daily_log_id);

-- ===========================================================================
-- 2. Domain actions of the manager's review
-- ===========================================================================
ALTER TABLE domain_action DROP CONSTRAINT ck_domain_action_action;
ALTER TABLE domain_action ADD CONSTRAINT ck_domain_action_action CHECK (action IN (
    'LOG_SIGNED_OFF', 'LOG_REOPEN_REQUESTED', 'LOG_REOPEN_APPROVED', 'LOG_REOPEN_REJECTED',
    'INCIDENT_REPORTED', 'INCIDENT_UPDATED', 'INCIDENT_REVIEW_STARTED', 'INCIDENT_SIGNED_OFF',
    'INCIDENT_CLOSED', 'INCIDENT_DELETED', 'INCIDENT_CREATED_FROM_DRAFT',
    'CORRECTIVE_ACTION_ADDED', 'CORRECTIVE_ACTION_UPDATED', 'CORRECTIVE_ACTION_DONE',
    'CORRECTIVE_ACTION_DELETED', 'CORRECTIVE_ACTION_OVERDUE',
    'INCIDENT_DRAFT_UPDATED', 'INCIDENT_DRAFT_REJECTED', 'INCIDENT_DRAFT_ACCEPTED',
    'INCIDENT_DRAFT_SUBMITTED', 'INCIDENT_DRAFT_DISCARDED'));

-- ===========================================================================
-- 3. Notification when a draft is sent to the supervisors
-- ===========================================================================
ALTER TABLE notification DROP CONSTRAINT ck_notification_type;
ALTER TABLE notification ADD CONSTRAINT ck_notification_type CHECK (type IN (
    'CORRECTIVE_ACTION_OVERDUE', 'DAILY_LOG_UNSIGNED', 'REOPEN_REQUESTED', 'HIGH_SEVERITY_INCIDENT',
    'AI_DRAFT_CREATED', 'AI_DRAFT_SUBMITTED'));
