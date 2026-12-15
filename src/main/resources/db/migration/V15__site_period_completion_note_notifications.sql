-- V15: fixes found in end-to-end testing (week 16).
--
--   1. daily_log / site    - a daily log must be dated inside its site's period
--                            (start_date <= log_date <= end_date when the site has one). The
--                            service checks it first (422 / field error); these triggers are the
--                            second layer, like the AR1 lock triggers of V3.
--   2. corrective_action   - "Mark as done" records a completion note and who completed it.
--   3. notification        - CORRECTIVE_ACTION_ASSIGNED (to the assignee) and INCIDENT_REPORTED
--                            (LOW / MEDIUM incident, to every safety supervisor).
--
-- Same conventions as V2-V14.

-- ===========================================================================
-- 1. Daily logs inside the site's period
--
-- Why: the compliance report (AR3) counts the expected days of a site from its period. A log
-- dated before the start date made the all-sites report skip the site and the site report show
-- "0 expected days, 2 logs".
--
-- Only the date columns are compared, both are plain dates: no time zone is involved (the
-- incident rule, on a timestamptz, needs the application's zone and stays in the service).
--
-- Rows written before V15 are not re-checked: the triggers only look at a row when its date
-- (or its site) changes and at a site when its period changes, so an old out-of-period log can
-- still be signed off, and the admin fixes it by widening the site period (which these triggers
-- accept) or the manager by correcting the log date. Violations raise SQLSTATE 23514
-- (check_violation), like a CHECK constraint.
-- ===========================================================================

CREATE FUNCTION daily_log_site_period_guard() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    v_start date;
    v_end   date;
BEGIN
    IF TG_OP = 'UPDATE' AND NEW.log_date = OLD.log_date AND NEW.site_id = OLD.site_id THEN
        RETURN NEW;
    END IF;
    SELECT start_date, end_date INTO v_start, v_end FROM site WHERE id = NEW.site_id;
    -- a missing site (v_start IS NULL) is left to the foreign key to report
    IF NEW.log_date < v_start OR (v_end IS NOT NULL AND NEW.log_date > v_end) THEN
        RAISE EXCEPTION USING
            ERRCODE = '23514',
            MESSAGE = 'daily_log_outside_site_period',
            DETAIL  = format('log date %s is outside site %s period %s - %s',
                             NEW.log_date, NEW.site_id, v_start, coalesce(v_end::text, 'open')),
            HINT    = 'Date the log inside the site period or change the site period first.';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_daily_log_site_period
    BEFORE INSERT OR UPDATE OF log_date, site_id ON daily_log
    FOR EACH ROW EXECUTE FUNCTION daily_log_site_period_guard();

-- A changed period must still contain every daily log of the site. Hibernate writes every
-- column on update, so the dates are compared with the old row: renaming a site does not check.
CREATE FUNCTION site_period_guard() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.start_date = OLD.start_date AND NEW.end_date IS NOT DISTINCT FROM OLD.end_date THEN
        RETURN NEW;
    END IF;
    IF EXISTS (SELECT 1 FROM daily_log d
               WHERE d.site_id = NEW.id
                 AND (d.log_date < NEW.start_date
                      OR (NEW.end_date IS NOT NULL AND d.log_date > NEW.end_date))) THEN
        RAISE EXCEPTION USING
            ERRCODE = '23514',
            MESSAGE = 'site_period_excludes_daily_logs',
            DETAIL  = format('site %s period %s - %s leaves out existing daily logs',
                             NEW.id, NEW.start_date, coalesce(NEW.end_date::text, 'open')),
            HINT    = 'The period must contain every daily log of the site.';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_site_period
    BEFORE UPDATE OF start_date, end_date ON site
    FOR EACH ROW EXECUTE FUNCTION site_period_guard();

-- ===========================================================================
-- 2. Completion note of a corrective action
--
-- completion_note: what was done, mandatory when the action is DONE (and only then; a DONE
--                  action is final, so the note never changes afterwards).
-- completed_by:    who marked it as done (the supervisor or the assignee).
--
-- Rows completed before V15 have no note. Decision: backfill them with a neutral, clearly
-- system-written text instead of allowing NULL for "old" rows. So one rule holds for every row
-- ("DONE <=> a note"), the API and the report never meet a DONE action without a note, and the
-- CHECK needs no cut-off date. completed_by stays NULL for those rows: it was never recorded
-- per action (domain_action stores the incident id, not the action id), and guessing would be
-- worse than "unknown" - the screens then show only the completion time.
-- ===========================================================================
ALTER TABLE corrective_action
    ADD COLUMN completion_note varchar(2000),
    ADD COLUMN completed_by    bigint;

UPDATE corrective_action
SET completion_note = 'Completed before completion notes were recorded.'
WHERE status = 'DONE';

ALTER TABLE corrective_action
    ADD CONSTRAINT ck_corrective_action_completion_note CHECK ((status = 'DONE') = (completion_note IS NOT NULL)),
    ADD CONSTRAINT ck_corrective_action_completion_note_text CHECK (completion_note ~ '\S'),
    ADD CONSTRAINT ck_corrective_action_completed_by CHECK (completed_by IS NULL OR status = 'DONE'),
    ADD CONSTRAINT fk_corrective_action_completed_by FOREIGN KEY (completed_by) REFERENCES app_user (id);

CREATE INDEX ix_corrective_action_completed_by ON corrective_action (completed_by);

-- ===========================================================================
-- 3. New notification types (values match NotificationType)
--
-- CORRECTIVE_ACTION_ASSIGNED - to the assignee, when an action is created with an assignee or
--                              its assignee changes (not when users assign themselves).
-- INCIDENT_REPORTED          - to every safety supervisor, when a LOW / MEDIUM incident is
--                              reported (HIGH / CRITICAL keep HIGH_SEVERITY_INCIDENT).
-- ===========================================================================
ALTER TABLE notification DROP CONSTRAINT ck_notification_type;
ALTER TABLE notification ADD CONSTRAINT ck_notification_type CHECK (type IN (
    'CORRECTIVE_ACTION_OVERDUE', 'DAILY_LOG_UNSIGNED', 'REOPEN_REQUESTED', 'HIGH_SEVERITY_INCIDENT',
    'AI_DRAFT_CREATED', 'AI_DRAFT_SUBMITTED', 'CORRECTIVE_ACTION_ASSIGNED', 'INCIDENT_REPORTED'));
