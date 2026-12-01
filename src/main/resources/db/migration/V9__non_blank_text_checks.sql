-- V9: "not blank" CHECK constraints that refuse ANY whitespace-only text, not only spaces.
--
-- V3, V6 and V7 wrote "not blank" as btrim(x) <> ''. btrim without a second argument removes
-- only the space character, so a value made of tabs or line breaks ('\t\n') passed the check -
-- while the application (@NotBlank, Character.isWhitespace) treats it as blank. The rule is now
-- written as a regular expression: x ~ '\S' is true when the text has at least one
-- non-whitespace character (\S = not space, tab, line feed, carriage return, vertical tab, form
-- feed).
--
-- Every constraint keeps its name (error mapping, tests and docs refer to it): each one is
-- dropped and added again in this transaction (Flyway runs the whole script in one). A CHECK
-- passes when its expression is NULL, so a nullable column is wrapped in coalesce(..., false)
-- where the old expression relied on "nullif(...) IS NOT NULL".
--
-- Recreated: ck_incident_severity_fields (V3), ck_log_reopen_request_reason (V3),
-- ck_incident_draft_shift_note (V3), ck_notification_title (V6),
-- ck_log_reopen_request_decision_note (V7).

-- ===========================================================================
-- 1. Data fix: rows the new rules would refuse
--
-- None are expected (the application refuses blank text, the V4 seed has none). The statements
-- are here so the migration cannot fail half-way on a database that does have such a row; the
-- replacement text says plainly that the value was not recorded.
-- ===========================================================================
UPDATE log_reopen_request
SET reason = '[not recorded - whitespace-only value replaced by V9]'
WHERE reason !~ '\S';

UPDATE log_reopen_request
SET decision_note = '[not recorded - whitespace-only value replaced by V9]'
WHERE status = 'REJECTED' AND decision_note IS NOT NULL AND decision_note !~ '\S';

UPDATE incident_draft
SET shift_note = '[not recorded - whitespace-only value replaced by V9]'
WHERE shift_note !~ '\S';

UPDATE notification
SET title = '[not recorded - whitespace-only value replaced by V9]'
WHERE title !~ '\S';

-- A HIGH/CRITICAL incident past review with a whitespace-only extra field is moved back to
-- UNDER_REVIEW (the four fields are only required from SIGNED_OFF on): inventing a root cause
-- would be worse than asking the supervisor to complete and sign it again.
UPDATE incident
SET status = 'UNDER_REVIEW', signed_off_by = NULL, signed_off_at = NULL, version = version + 1
WHERE severity IN ('HIGH', 'CRITICAL')
  AND status NOT IN ('REPORTED', 'UNDER_REVIEW')
  AND (coalesce(root_cause ~ '\S', false) = false
       OR coalesce(witnesses ~ '\S', false) = false
       OR coalesce(medical_treatment ~ '\S', false) = false);

-- ===========================================================================
-- 2. The constraints, same names, new expression
-- ===========================================================================
ALTER TABLE incident DROP CONSTRAINT ck_incident_severity_fields;
ALTER TABLE incident ADD CONSTRAINT ck_incident_severity_fields CHECK (
    severity IN ('LOW', 'MEDIUM')
    OR status IN ('REPORTED', 'UNDER_REVIEW')
    OR (coalesce(root_cause ~ '\S', false)
        AND coalesce(witnesses ~ '\S', false)
        AND coalesce(medical_treatment ~ '\S', false)
        AND authority_notified IS NOT NULL));

ALTER TABLE log_reopen_request DROP CONSTRAINT ck_log_reopen_request_reason;
ALTER TABLE log_reopen_request ADD CONSTRAINT ck_log_reopen_request_reason CHECK (reason ~ '\S');

ALTER TABLE log_reopen_request DROP CONSTRAINT ck_log_reopen_request_decision_note;
ALTER TABLE log_reopen_request ADD CONSTRAINT ck_log_reopen_request_decision_note CHECK (
    (status = 'PENDING' AND decision_note IS NULL)
    OR status = 'APPROVED'
    OR (status = 'REJECTED' AND coalesce(decision_note ~ '\S', false)));

ALTER TABLE incident_draft DROP CONSTRAINT ck_incident_draft_shift_note;
ALTER TABLE incident_draft ADD CONSTRAINT ck_incident_draft_shift_note CHECK (shift_note ~ '\S');

ALTER TABLE notification DROP CONSTRAINT ck_notification_title;
ALTER TABLE notification ADD CONSTRAINT ck_notification_title CHECK (title ~ '\S');
