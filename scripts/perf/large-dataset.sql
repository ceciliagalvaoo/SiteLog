-- Large dataset for the performance measurement of the compliance report (docs/performance.md,
-- section 2). NOT a Flyway migration and not on the classpath: it lives next to measure.sh so
-- that neither the application nor the test suite can ever load it.
--
-- Volume (defaults; override with psql -v sites=... -v incidents_per_site=... -v actions_per_incident=...):
--   200 sites                    started over 2024, one in ten already finished
--   ~118 000 daily logs          one per working day and site, ~5 % of the days missing
--    50 000 incidents            250 per site, spread over the site's whole life
--   150 000 corrective actions   3 per incident, due 7 / 14 / 21 days after it
-- The history runs from 2024-01-01 to :today (default 2026-11-30), so the report's default
-- period (the last 30 days) selects about 3 % of the incidents - the situation an index is for.
--
-- Realism that matters for the plans:
--   * rows are inserted in time order across all sites (as the application writes them), so the
--     incidents of one site are spread over the whole table, not stored next to each other;
--   * statuses follow the domain rules and the CHECK constraints (signed-off rows have a signer,
--     HIGH/CRITICAL past review have the four extra fields, DONE actions have completed_at);
--   * random() is seeded, so two loads produce the same data.
-- Work entries and crew rows are not generated: no query of the report reads them.
--
-- Idempotent: it first removes the previous load (large-dataset-remove.sql), identified by the
-- site code prefix 'PERF-'. Reversible: run large-dataset-remove.sql alone.
-- Refuses to run unless the session says the database is disposable (set by measure.sh).

\set ON_ERROR_STOP on

\if :{?sites}
\else
    \set sites 200
\endif
\if :{?incidents_per_site}
\else
    \set incidents_per_site 250
\endif
\if :{?actions_per_incident}
\else
    \set actions_per_incident 3
\endif
\if :{?today}
\else
    \set today 2026-11-30
\endif

SELECT coalesce(current_setting('sitelog.disposable', true), '') = 'on' AS disposable \gset
\if :disposable
\else
    \echo 'Refusing to run: this script is for the disposable database of scripts/perf/measure.sh only.'
    \quit
\endif

\ir large-dataset-remove.sql

\echo 'Loading' :sites 'sites,' :incidents_per_site 'incidents per site,' :actions_per_incident 'actions per incident (today =' :today ')'

BEGIN;

SELECT setseed(0.42) \gset

-- ---------------------------------------------------------------------------
-- Sites: PERF-001 ... PERF-200, start dates spread over 2024, every tenth one finished
-- ---------------------------------------------------------------------------
INSERT INTO site (code, name, address, description, start_date, end_date, manager_id)
SELECT format('PERF-%s', lpad(g::text, 3, '0')),
       format('Performance site %s', g),
       format('Test street %s, 10000 Zagreb', g),
       NULL,
       DATE '2024-01-01' + ((g - 1) % 12) * 30,
       CASE WHEN g % 10 = 0 THEN DATE '2024-01-01' + ((g - 1) % 12) * 30 + 540 END,
       CASE WHEN g % 2 = 0 THEN m.manager_a ELSE m.manager_b END
FROM generate_series(1, :sites) AS g
CROSS JOIN (SELECT (SELECT id FROM app_user WHERE email = 'manager@sitelog.test')       AS manager_a,
                   (SELECT id FROM app_user WHERE email = 'manager.split@sitelog.test') AS manager_b) AS m;

-- ---------------------------------------------------------------------------
-- Daily logs: one per working day of each site's active period, ~5 % of the days missing.
-- Recent ones are DRAFT, ~3 % were reopened once, the rest are signed off by the manager.
-- ---------------------------------------------------------------------------
INSERT INTO daily_log (site_id, log_date, status, revision, weather, notes, signed_off_by, signed_off_at)
SELECT x.site_id, x.log_date,
       x.status,
       CASE WHEN x.status = 'REOPENED' THEN 1 ELSE 0 END,
       (ARRAY['SUNNY', 'CLOUDY', 'RAIN', 'SNOW', 'WIND', 'FOG'])[1 + floor(x.r2 * 6)::int],
       NULL,
       CASE WHEN x.status = 'SIGNED_OFF' THEN x.manager_id END,
       CASE WHEN x.status = 'SIGNED_OFF' THEN (x.log_date + TIME '17:00') AT TIME ZONE 'Europe/Zagreb' END
FROM (
    SELECT s.id AS site_id, s.manager_id, d::date AS log_date, random() AS r2,
           CASE
               WHEN d::date > DATE :'today' - 2 THEN 'DRAFT'
               WHEN r.r1 < 0.03 THEN 'REOPENED'
               WHEN r.r1 < 0.07 THEN 'DRAFT'
               ELSE 'SIGNED_OFF'
           END AS status,
           r.r0
    FROM site s
    CROSS JOIN LATERAL generate_series(s.start_date, coalesce(s.end_date, DATE :'today'), INTERVAL '1 day') AS d
    CROSS JOIN LATERAL (SELECT random() AS r0, random() AS r1, d AS same_row) AS r
    WHERE s.code LIKE 'PERF-%'
      AND extract(isodow FROM d) < 6
) AS x
WHERE x.r0 >= 0.05
ORDER BY x.log_date, x.site_id;

-- ---------------------------------------------------------------------------
-- Incidents: :incidents_per_site per site, at a random moment of the site's life (06:00-18:00
-- local time). Severity LOW 50 % / MEDIUM 30 % / HIGH 15 % / CRITICAL 5 %. Older than 30 days:
-- CLOSED or SIGNED_OFF; newer: still REPORTED / UNDER_REVIEW for the most part.
-- ---------------------------------------------------------------------------
INSERT INTO incident (site_id, daily_log_id, occurred_at, title, description, severity, category, status,
                      root_cause, witnesses, medical_treatment, authority_notified,
                      reported_by, signed_off_by, signed_off_at)
SELECT y.site_id, NULL, y.occurred_at,
       format('Incident %s on %s', y.n, y.code),
       'Generated for the performance measurement.',
       y.severity, y.category, y.status,
       CASE WHEN y.signed THEN 'Root cause recorded during review.' END,
       CASE WHEN y.signed THEN 'Foreman on duty.' END,
       CASE WHEN y.signed THEN 'First aid on site.' END,
       CASE WHEN y.signed THEN y.severity IN ('HIGH', 'CRITICAL') END,
       y.manager_id,
       CASE WHEN y.signed THEN y.supervisor_id END,
       CASE WHEN y.signed THEN y.occurred_at + INTERVAL '2 days' END
FROM (
    SELECT x.*, x.status IN ('SIGNED_OFF', 'CLOSED') AS signed
    FROM (
        SELECT s.id AS site_id, s.code, s.manager_id, g AS n, sup.id AS supervisor_id,
               ((s.start_date + floor(random() * (coalesce(s.end_date, DATE :'today') - s.start_date + 1))::int)
                   + TIME '06:00' + random() * INTERVAL '12 hours') AT TIME ZONE 'Europe/Zagreb' AS occurred_at,
               CASE WHEN r.r1 < 0.50 THEN 'LOW' WHEN r.r1 < 0.80 THEN 'MEDIUM'
                    WHEN r.r1 < 0.95 THEN 'HIGH' ELSE 'CRITICAL' END AS severity,
               (ARRAY['FALL_FROM_HEIGHT', 'STRUCK_BY_OBJECT', 'MACHINERY', 'ELECTRICAL', 'MANUAL_HANDLING',
                      'SLIP_TRIP', 'FIRE_EXPLOSION', 'ENVIRONMENTAL', 'NEAR_MISS', 'OTHER'])[1 + floor(r.r2 * 10)::int]
                   AS category,
               r.r3
        FROM site s
        CROSS JOIN generate_series(1, :incidents_per_site) AS g
        CROSS JOIN (SELECT id FROM app_user WHERE email = 'supervisor@sitelog.test') AS sup
        CROSS JOIN LATERAL (SELECT random() AS r1, random() AS r2, random() AS r3, g AS same_row) AS r
        WHERE s.code LIKE 'PERF-%'
    ) AS x0
    CROSS JOIN LATERAL (
        SELECT x0.*,
               CASE
                   WHEN x0.occurred_at < (DATE :'today' - 30)::timestamptz
                       THEN CASE WHEN x0.r3 < 0.7 THEN 'CLOSED' ELSE 'SIGNED_OFF' END
                   ELSE CASE WHEN x0.r3 < 0.4 THEN 'REPORTED' WHEN x0.r3 < 0.7 THEN 'UNDER_REVIEW'
                             ELSE 'SIGNED_OFF' END
               END AS status
    ) AS x
) AS y
ORDER BY y.occurred_at;

-- ---------------------------------------------------------------------------
-- Corrective actions: :actions_per_incident per incident, due 7, 14, 21 ... days later.
-- Closed incidents: all DONE, 85 % on time. Others: past due -> DONE (40 %), OVERDUE (already
-- flagged by the nightly job) or still OPEN (not flagged yet); not yet due -> OPEN, some DONE.
-- 10 % have no assignee (optional relation).
-- ---------------------------------------------------------------------------
INSERT INTO corrective_action (incident_id, description, assignee_id, due_date, status, completed_at)
SELECT z.incident_id, format('Action %s of incident %s', z.k, z.incident_id),
       CASE WHEN z.r_assignee < 0.10 THEN NULL
            ELSE z.users[1 + floor(z.r_assignee * array_length(z.users, 1))::int] END,
       z.due_date, z.status,
       CASE WHEN z.status = 'DONE'
            THEN least((z.due_date + CASE WHEN z.r_late < 0.15 THEN 3 ELSE -2 END) + TIME '15:00',
                       DATE :'today' + TIME '12:00') AT TIME ZONE 'Europe/Zagreb' END
FROM (
    SELECT i.id AS incident_id, k, u.users,
           (i.occurred_at AT TIME ZONE 'Europe/Zagreb')::date + 7 * k AS due_date,
           r.r_assignee, r.r_late,
           CASE
               WHEN i.status = 'CLOSED' THEN 'DONE'
               WHEN (i.occurred_at AT TIME ZONE 'Europe/Zagreb')::date + 7 * k < DATE :'today'
                   THEN CASE WHEN r.r_status < 0.4 THEN 'DONE' WHEN r.r_status < 0.8 THEN 'OVERDUE' ELSE 'OPEN' END
               ELSE CASE WHEN r.r_status < 0.2 THEN 'DONE' ELSE 'OPEN' END
           END AS status
    FROM incident i
    JOIN site s ON s.id = i.site_id AND s.code LIKE 'PERF-%'
    CROSS JOIN generate_series(1, :actions_per_incident) AS k
    CROSS JOIN (SELECT array_agg(id ORDER BY id) AS users FROM app_user WHERE email LIKE '%@sitelog.test') AS u
    CROSS JOIN LATERAL (SELECT random() AS r_assignee, random() AS r_late, random() AS r_status, k AS same_row) AS r
) AS z
ORDER BY z.incident_id, z.k;

COMMIT;

-- Fresh statistics and visibility map, as autovacuum would leave them on a live database.
VACUUM (ANALYZE) site, daily_log, incident, corrective_action;

SELECT (SELECT count(*) FROM site WHERE code LIKE 'PERF-%') AS sites,
       (SELECT count(*) FROM daily_log)                      AS daily_logs,
       (SELECT count(*) FROM incident)                       AS incidents,
       (SELECT count(*) FROM corrective_action)              AS corrective_actions;
