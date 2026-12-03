-- Parameters shared by every measured query (prepended by measure.sh). The values are what the
-- application binds for the report's DEFAULT period: the 30 days ending :today, in the sites'
-- time zone, for one active site of the dataset (PERF-001) or for every site (siteId = null).
\if :{?site_code}
\else
    \set site_code PERF-001
\endif
\if :{?today}
\else
    \set today 2026-11-30
\endif
\set zone Europe/Zagreb
SELECT id AS site_id FROM site WHERE code = :'site_code' \gset
SELECT DATE :'today' - 29                                       AS from_date,
       DATE :'today'                                            AS to_date,
       (DATE :'today' - 29)::timestamp AT TIME ZONE :'zone'     AS from_ts,
       (DATE :'today' + 1)::timestamp AT TIME ZONE :'zone'      AS to_ts \gset
