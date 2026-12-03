-- Removes the measurement dataset of large-dataset.sql (every row hangs off a site whose code
-- starts with 'PERF-'). Run by large-dataset.sql before it inserts, so loading twice gives the
-- same data (idempotent); run it alone to undo the load.
--
-- ONLY for the disposable database of scripts/perf/measure.sh. The V3 lock trigger refuses to
-- delete a SIGNED_OFF daily log, so this script switches triggers off for its own transaction
-- (session_replication_role = replica, superuser only). It deletes children before parents, so
-- the foreign keys it skips are never left dangling.

\set ON_ERROR_STOP on

SELECT coalesce(current_setting('sitelog.disposable', true), '') = 'on' AS disposable \gset
\if :disposable
\else
    \echo 'Refusing to run: this script is for the disposable database of scripts/perf/measure.sh only.'
    \echo 'Set sitelog.disposable=on for the session (PGOPTIONS) if this really is a throwaway database.'
    \quit
\endif

BEGIN;
SET LOCAL session_replication_role = replica;

DELETE FROM corrective_action ca
USING incident i, site s
WHERE ca.incident_id = i.id AND i.site_id = s.id AND s.code LIKE 'PERF-%';

DELETE FROM incident i USING site s WHERE i.site_id = s.id AND s.code LIKE 'PERF-%';

DELETE FROM daily_log d USING site s WHERE d.site_id = s.id AND s.code LIKE 'PERF-%';

DELETE FROM site WHERE code LIKE 'PERF-%';

COMMIT;
