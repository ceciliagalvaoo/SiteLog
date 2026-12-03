-- Why the report has one query per site and one for all sites instead of a single query with
-- "(? is null or site_id = ?)" (the first version of AR3).
--
-- The PostgreSQL JDBC driver turns a statement executed 5 times into a server-side prepared
-- statement (prepareThreshold = 5). PostgreSQL then may plan it ONCE for any parameter values
-- (a "generic plan"). In a generic plan the planner does not know whether $3 is null, so
-- "($3 is null or site_id = $3)" cannot be an index condition on site_id. force_generic_plan
-- shows that plan directly.
PREPARE incidents_or_filter(timestamptz, timestamptz, bigint) AS
select i1_0.severity, i1_0.category, i1_0.status, count(i1_0.id)
from incident i1_0
where i1_0.occurred_at >= $1 and i1_0.occurred_at < $2
  and ($3 is null or i1_0.site_id = $3)
group by i1_0.severity, i1_0.category, i1_0.status;

PREPARE incidents_of_site(timestamptz, timestamptz, bigint) AS
select i1_0.severity, i1_0.category, i1_0.status, count(i1_0.id)
from incident i1_0
where i1_0.occurred_at >= $1 and i1_0.occurred_at < $2
  and i1_0.site_id = $3
group by i1_0.severity, i1_0.category, i1_0.status;

SET plan_cache_mode = force_generic_plan;

\echo '--- single query with (? is null or site_id = ?), generic plan, one site'
EXPLAIN (ANALYZE, BUFFERS) EXECUTE incidents_or_filter(:'from_ts', :'to_ts', :site_id);

\echo '--- query of one site (site_id = ?), generic plan'
EXPLAIN (ANALYZE, BUFFERS) EXECUTE incidents_of_site(:'from_ts', :'to_ts', :site_id);
