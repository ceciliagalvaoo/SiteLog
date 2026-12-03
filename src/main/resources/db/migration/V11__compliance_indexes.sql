-- V11: indexes for the compliance report (AR3), chosen with EXPLAIN (ANALYZE, BUFFERS) on the
-- measurement dataset (scripts/perf/measure.sh, docs/performance.md section 2).
--
-- The report filters by a PERIOD (30 days by default, at most a year) and optionally by a SITE.
-- Before V11 the only index on incident was (site_id) and daily_log had (site_id, log_date):
--   * one site:   every incident of the site was read from the table and the period was a
--                 filter on the rows (most of them thrown away);
--   * all sites:  incident and daily_log were read in full (sequential scan) to keep the period.
--
-- The queries of one site and of every site are separate statements
-- (ComplianceReportRepository): a single "(? is null or site_id = ?)" query cannot use the
-- site index once PostgreSQL switches to a generic plan.

-- One site and a period: site_id first (equality), then the range on occurred_at, so the index
-- returns exactly the incidents of the site in the period. Also serves the incident list of a
-- site and the foreign key, which is why it replaces ix_incident_site (V3): (site_id) is its
-- leading column, keeping both would only cost writes and space.
CREATE INDEX ix_incident_site_occurred_at ON incident (site_id, occurred_at);
DROP INDEX ix_incident_site;

-- Every site and a period: a range on occurred_at alone. The composite index above cannot serve
-- it (its leading column is site_id), so the report of all sites needs its own index.
CREATE INDEX ix_incident_occurred_at ON incident (occurred_at);

-- Daily log counters of every site for a period: uk_daily_log_site_date (site_id, log_date)
-- serves one site; across sites the range on log_date needs log_date as the leading column.
CREATE INDEX ix_daily_log_log_date ON daily_log (log_date);

-- Evaluated and NOT added: corrective_action (incident_id, status, due_date) INCLUDE
-- (completed_at, id). The join goes through ix_corrective_action_incident (V3) with about three
-- actions per incident; the covering index gave an index-only scan but no measurable gain on
-- the dataset, and it does not change the plan of the all-sites query.
