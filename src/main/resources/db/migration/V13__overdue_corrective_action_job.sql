-- V13: nightly job "corrective actions past their due date -> OVERDUE" (M4, ADR-0004).

-- ===========================================================================
-- 1. Domain action written by the job on the incident's timeline (actor = system)
-- ===========================================================================
ALTER TABLE domain_action DROP CONSTRAINT ck_domain_action_action;
ALTER TABLE domain_action ADD CONSTRAINT ck_domain_action_action CHECK (action IN (
    'LOG_SIGNED_OFF', 'LOG_REOPEN_REQUESTED', 'LOG_REOPEN_APPROVED', 'LOG_REOPEN_REJECTED',
    'INCIDENT_REPORTED', 'INCIDENT_UPDATED', 'INCIDENT_REVIEW_STARTED', 'INCIDENT_SIGNED_OFF',
    'INCIDENT_CLOSED', 'INCIDENT_DELETED', 'INCIDENT_CREATED_FROM_DRAFT',
    'CORRECTIVE_ACTION_ADDED', 'CORRECTIVE_ACTION_UPDATED', 'CORRECTIVE_ACTION_DONE',
    'CORRECTIVE_ACTION_DELETED', 'CORRECTIVE_ACTION_OVERDUE',
    'INCIDENT_DRAFT_UPDATED', 'INCIDENT_DRAFT_REJECTED', 'INCIDENT_DRAFT_ACCEPTED'));

-- ===========================================================================
-- 2. Partial index for the job's statement
--      UPDATE corrective_action SET status = 'OVERDUE'
--      WHERE status = 'OPEN' AND due_date < :today RETURNING id
-- ===========================================================================
-- Measured with EXPLAIN (ANALYZE, BUFFERS) on the measurement dataset (scripts/perf,
-- 150 000 corrective actions, 429 of them OPEN, 368 past due):
--   without the index: Seq Scan, 2 000 pages read, scan ~13-15 ms (whole UPDATE 15-20 ms);
--   with the index:    Index Scan on ix_corrective_action_open_due, 17 pages, scan ~0.1-0.25 ms
--                      (whole UPDATE 4-7 ms, the rest is writing the 368 rows).
-- Only OPEN rows are in the index (16 kB against 16 MB of table), so it stays small while DONE
-- actions pile up over the years, and only inserts of OPEN actions and status changes maintain
-- it. Without it the job's cost grows with the whole history; with it, with the open actions only.
CREATE INDEX ix_corrective_action_open_due ON corrective_action (due_date) WHERE status = 'OPEN';
