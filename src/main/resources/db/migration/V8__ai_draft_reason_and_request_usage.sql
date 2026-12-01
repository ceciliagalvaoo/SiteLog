-- V8: what the AI incident draft feature (M3, ADR-0002) needs on top of V3.
--
--   1. incident_draft      - rationale (the model's short explanation, shown to the reviewing
--                            supervisor) and manual_input_reason (why a draft is
--                            NEEDS_MANUAL_INPUT: provider down, timeout, invalid output...).
--   2. ai_request_usage    - the per-user, per-day counter of the AI request cap: one row per
--                            user and day, incremented atomically before every call to the model.
--
-- Same conventions as V2-V7: singular snake_case, enumerations as varchar + CHECK matching the
-- Java enum, no ON DELETE CASCADE.

-- ===========================================================================
-- 1. Incident draft: rationale and the reason for manual input
-- ===========================================================================
ALTER TABLE incident_draft
    ADD COLUMN rationale           text,
    ADD COLUMN manual_input_reason varchar(30);

-- Values match hr.algebra.sitelog.ai.domain.ManualInputReason.
ALTER TABLE incident_draft
    ADD CONSTRAINT ck_incident_draft_manual_input_reason CHECK (manual_input_reason IN (
        'PROVIDER_UNAVAILABLE', 'RATE_LIMITED', 'TIMEOUT', 'INVALID_OUTPUT', 'INCOMPLETE_OUTPUT',
        'UNKNOWN_CREW', 'NO_INCIDENT_DETECTED'));

-- A draft created as NEEDS_MANUAL_INPUT by the application always says why; a PENDING_REVIEW
-- draft never has a reason. Decided drafts (ACCEPTED / REJECTED) keep the reason they had.
-- The V4 demo row in NEEDS_MANUAL_INPUT predates the column: it gets INCOMPLETE_OUTPUT below so
-- the constraint holds for every row.
UPDATE incident_draft SET manual_input_reason = 'INCOMPLETE_OUTPUT'
WHERE status = 'NEEDS_MANUAL_INPUT' AND manual_input_reason IS NULL;

ALTER TABLE incident_draft
    ADD CONSTRAINT ck_incident_draft_manual_input CHECK (
        (status = 'NEEDS_MANUAL_INPUT' AND manual_input_reason IS NOT NULL)
        OR (status = 'PENDING_REVIEW' AND manual_input_reason IS NULL)
        OR status IN ('ACCEPTED', 'REJECTED'));

-- the supervisor's review queue lists drafts by status (PENDING_REVIEW / NEEDS_MANUAL_INPUT)
CREATE INDEX ix_incident_draft_status ON incident_draft (status);

-- ===========================================================================
-- 2. AI request cap: calls per user per day
--
-- The service runs, in its own short transaction, BEFORE calling the model:
--   INSERT ... ON CONFLICT (user_id, usage_date) DO UPDATE SET request_count = request_count + 1
--   RETURNING request_count
-- The upsert locks the row, so two concurrent requests of the same user are counted one after
-- the other and the limit is never exceeded. A request over the limit rolls its increment back.
-- usage_date is the day in the sites' time zone (sitelog.time-zone), not the server's.
-- ===========================================================================
CREATE TABLE ai_request_usage (
    user_id       bigint  NOT NULL,
    usage_date    date    NOT NULL,
    request_count integer NOT NULL,
    CONSTRAINT pk_ai_request_usage PRIMARY KEY (user_id, usage_date),
    CONSTRAINT ck_ai_request_usage_count CHECK (request_count > 0),
    CONSTRAINT fk_ai_request_usage_user FOREIGN KEY (user_id) REFERENCES app_user (id)
);
