---
title: Performance
sidebar_position: 6
description: Measured performance work - the N+1 of the daily log list and of the detail pages (statements before and after), and the composite indexes of the compliance report (EXPLAIN ANALYZE before and after on a large dataset), with the procedure to reproduce every number.
---

# Performance

This page records the measured performance work of SiteLog, each with the method, the SQL or
plan before and after, and the numbers:

1. [N+1 on the site's daily log list](#1-n1-on-the-sites-daily-log-list) - aggregate projection.
2. [Composite index for the compliance report](#2-composite-index-for-the-compliance-report) -
   `V11__compliance_indexes.sql`, measured with `EXPLAIN (ANALYZE, BUFFERS)` on a large dataset.
3. [N+1 on the detail pages](#3-n1-on-the-detail-pages) - fetch join of the daily log aggregate,
   and a per-row query on the incident detail.
4. [How to reproduce the measurements](#4-how-to-reproduce-the-measurements).

## 1. N+1 on the site's daily log list

### Where it appears

The site detail page has a *Daily logs* tab: one row per log with its date, status, weather and,
per row, the number of work entries, the number of crews and the total crew hours. Those three
figures live in the children of the aggregate `DailyLog -> WorkEntry -> CrewAssignment -> Crew`.

Every association is `LAZY` and `open-in-view` is off
([ADR-0001](./adr/0001-persistence-model.md), item 5). The natural first implementation loads a
page of `DailyLog` entities and lets the page walk `log.workEntries` -> `entry.assignments` ->
`assignment.crew` to count and sum. Each collection access is a separate query: **one query for
the page, then one per log, then one per work entry** - the classic N+1 (here even N+M+1).

### How it was reproduced

Test `DailyLogListQueryCountTests` (`src/test/java/hr/algebra/sitelog/performance/`), run against
PostgreSQL 17 in Testcontainers with `hibernate.generate_statistics=true`:

- data: one site, **30 daily logs**, 2 work entries per log, 2 crew rows per entry;
- request: first page of 20 logs, sorted by date descending (what the tab shows);
- metric: `Statistics.getPrepareStatementCount()` - JDBC statements prepared by Hibernate while
  building the page; the SQL itself was captured with `logging.level.org.hibernate.SQL=debug`.

### Before: entity page + lazy collections - 64 statements

Repository method `findBySite_Id(siteId, pageable)` (site and signer fetched with an entity
graph), then the loop over the children:

```sql
-- 1x  the page (site and signer are joined, so no N+1 on the to-one side)
select dl1_0.id, dl1_0.log_date, ..., s1_0.code, s1_0.name, ...
from daily_log dl1_0 left join app_user sob1_0 on sob1_0.id = dl1_0.signed_off_by
  join site s1_0 on s1_0.id = dl1_0.site_id
where dl1_0.site_id = ? order by dl1_0.log_date desc fetch first ? rows only   -- page 0: no offset
-- 1x  total for the pager
select count(*) from daily_log dl1_0 where dl1_0.site_id = ?
-- 20x one per log on the page
select we1_0.daily_log_id, we1_0.id, we1_0.description, ... from work_entry we1_0
where we1_0.daily_log_id = ? order by we1_0.start_time, we1_0.id
-- 40x one per work entry
select a1_0.work_entry_id, a1_0.id, a1_0.crew_id, a1_0.hours_worked, ... from crew_assignment a1_0
where a1_0.work_entry_id = ? order by a1_0.id
-- 2x  one per distinct crew (later ones come from the persistence context)
select c1_0.id, c1_0.active, c1_0.company, c1_0.name, c1_0.trade from crew c1_0 where c1_0.id = ?
```

**1 + 1 + 20 + 40 + 2 = 64 statements** for one page. The count grows linearly with the page size
and with the number of work entries per log.

### After: one aggregate query - 2 statements

The list does not need the child entities, only figures computed from them. Repository method
`findSummariesBySiteId(siteId, pageable)` returns a record projection (`DailyLogSummary`) computed
by the database with `GROUP BY`:

```sql
-- 1x  the page with the per-row figures
select dl1_0.id, dl1_0.log_date, dl1_0.status, dl1_0.weather, dl1_0.revision,
       count(distinct we1_0.id), count(distinct a1_0.crew_id), sum(a1_0.hours_worked)
from daily_log dl1_0
left join work_entry we1_0 on dl1_0.id = we1_0.daily_log_id
left join crew_assignment a1_0 on we1_0.id = a1_0.work_entry_id
where dl1_0.site_id = ?
group by dl1_0.id, dl1_0.log_date, dl1_0.status, dl1_0.weather, dl1_0.revision
order by dl1_0.log_date desc fetch first ? rows only   -- page 0: no offset
-- 1x  total for the pager
select count(dl1_0.id) from daily_log dl1_0 where dl1_0.site_id = ?
```

**2 statements**, independent of the page size and of the number of children.
`DailyLogService.listForSite` uses this query; the test asserts `before >= 62` and `after == 2`.

| | Statements for a page of 20 logs | Grows with |
|---|---|---|
| Before (`findBySite_Id` + lazy children) | **64** | logs on the page + work entries on the page |
| After (`findSummariesBySiteId`, `GROUP BY` projection) | **2** | constant |

### Why this fix and not another

| Option | Why not chosen |
|---|---|
| `EAGER` on the collections | Loads children everywhere, also where nobody needs them; still N+1 unless every query fetch-joins. |
| `join fetch` of both collections on the page query | Pagination with collection fetch joins is done **in memory** by Hibernate (HHH90003004 warning: the whole result is loaded, then cut), and it still transfers every child row only to count them. |
| `@BatchSize` / `default_batch_fetch_size` | Reduces 60 queries to a few `IN (...)` queries, but still loads entities that the list only counts. Kept in mind for pages that really show the children. |
| **Aggregate projection (chosen)** | The database counts and sums; no child entity is loaded; constant number of statements. |

The detail page, which **does** show every work entry and crew row, uses the opposite technique:
a single `select distinct ... join fetch` of the whole aggregate (`DailyLogRepository.findDetailById`,
both collections are `Set`s to avoid duplicated rows and `MultipleBagFetchException`), measured in
[section 3](#3-n1-on-the-detail-pages).

### Related finding

While wiring the services, the query used to lock the log for child changes
(`findForChildUpdateById`, `OPTIMISTIC_FORCE_INCREMENT`) also fetch-joined the site. Hibernate
applies the lock mode to every fetched entity, and `Site` has no `@Version`, so every call failed.
The fetch join was removed; the site is loaded lazily inside the transaction when needed.

## 2. Composite index for the compliance report

### The queries

The compliance report (AR3, `ComplianceReportService`) costs a fixed number of statements - three
for the figures, two for a page of the action table (`ComplianceReportQueryCountTests`). Each one
filters by a **period** (the last 30 days by default, at most a year) and, optionally, by a **site**:

| # | Repository method | Reads | Filter |
|---|---|---|---|
| 1 | `dailyLogCountsBySite` | `site` left join `daily_log` | `log_date between :from and :to`, one site or every active site |
| 2 | `incidentCounts` | `incident` | `occurred_at >= :from and occurred_at < :toExclusive`, one site or all |
| 3 | `correctiveActionCounts` | `corrective_action` join `incident` | the incident's period, one site or all |
| 4 | `correctiveActions` (page + count) | `corrective_action` join `incident`, `site`, `app_user` | same, plus the status filter, `order by due_date, id` |

Since V15 (week 16) query 4 also selects the completion note and left-joins `app_user` a second
time for `completed_by`; it is still one statement per page, so the counts below did not change
(`ComplianceReportQueryCountTests` still passes). The plans below were measured before V15.

Indexes that existed before V11 (V2/V3): `incident (site_id)`, `daily_log (site_id, log_date)`
(unique), `corrective_action (incident_id)`. None of them has the **period** column where the
period is the only filter, and `incident (site_id)` returns every incident the site ever had.

### Method

- **Database**: a disposable PostgreSQL 17 container started by `scripts/perf/measure.sh`, with
  every migration up to V10 applied (V11 left out), then V11 applied in the middle of the run.
- **Dataset**: `scripts/perf/large-dataset.sql`, kept out of the Flyway migrations and off the
  classpath so neither the application nor the tests can load it. 200 sites started over 2024,
  ~118 000 daily logs (one per working day and site), 50 000 incidents (250 per site) and 150 000
  corrective actions, history from 2024-01-01 to 2026-11-30, rows inserted in time order across
  sites (as the application writes them). The default 30-day period selects ~3 % of the incidents.
- **Queries**: `scripts/perf/queries/*.sql` - the SQL Hibernate generates (copied from
  `ComplianceReportQueryCountTests`), with the values the application binds: site `PERF-001` or
  every site, period 2026-11-01 to 2026-11-30, zone Europe/Zagreb.
- **Metric**: `EXPLAIN (ANALYZE, BUFFERS)`, each query 7 times per phase, **median execution time**,
  and the **shared buffers** of the plan root (8 kB pages read from cache or disk - this number
  does not depend on the machine).

### Before V11: what the plans did

One site (query 2) - every incident of the site is fetched from the table, the period is only a
filter on the rows:

```text
Bitmap Heap Scan on incident i1_0
  Recheck Cond: (site_id = ?)
  Filter: ((occurred_at >= ...) AND (occurred_at < ...))
  Rows Removed by Filter: 239
  ->  Bitmap Index Scan on ix_incident_site
        Index Cond: (site_id = ?)
```

Every site (queries 1-4) - the whole table is read to keep the period:

```text
Seq Scan on incident i1_0
  Filter: ((occurred_at >= ...) AND (occurred_at < ...))
  Rows Removed by Filter: 48426
```

### The change: `V11__compliance_indexes.sql`

| Index | Serves | Why |
|---|---|---|
| `ix_incident_site_occurred_at (site_id, occurred_at)` | report of one site (queries 2-4) | equality column first, range column second: the index returns exactly the site's incidents of the period |
| `ix_incident_occurred_at (occurred_at)` | report of every site (queries 2-4) | the composite index cannot serve a range on its second column alone |
| `ix_daily_log_log_date (log_date)` | daily log counters of every site (query 1) | `uk_daily_log_site_date (site_id, log_date)` already serves one site, not a date range across sites |
| `ix_incident_site` **dropped** | - | its only column is the leading column of `ix_incident_site_occurred_at`, which also serves the foreign key and the incident list of a site; keeping both only costs writes and space |

Evaluated and **not** added: `corrective_action (incident_id, status, due_date) INCLUDE
(completed_at, id)`. The join already goes through `ix_corrective_action_incident` with about three
actions per incident; the covering index gave an index-only scan but no measurable gain (median
0.42 ms with it, 0.41 ms without, measured while designing V11), so it would only add write cost.

After V11, one site:

```text
Bitmap Heap Scan on incident i1_0
  Recheck Cond: ((site_id = ?) AND (occurred_at >= ...) AND (occurred_at < ...))
  ->  Bitmap Index Scan on ix_incident_site_occurred_at
        Index Cond: ((site_id = ?) AND (occurred_at >= ...) AND (occurred_at < ...))
```

Every site:

```text
Index Scan using ix_incident_occurred_at on incident i1_0
  Index Cond: ((occurred_at >= ...) AND (occurred_at < ...))
```

### Results

Median of 7 runs, PostgreSQL 17, dataset above, measured on a laptop (WSL2 with Docker Desktop), 2 Dec 2026, `scripts/perf/measure.sh`.

| Query (`scripts/perf/queries/`) | Before ms | After ms | Speed-up | Buffers before | Buffers after |
|---|---|---|---|---|---|
| `01-daily-logs-site` | 0.375 | 0.295 | 1.3x | 31 | 31 |
| `02-daily-logs-all` | 9.650 | 6.219 | 1.6x | 1538 | 65 |
| `03-incidents-site` | 0.762 | 0.190 | 4.0x | 230 | 18 |
| `04-incidents-all` | 4.088 | 0.883 | 4.6x | 1602 | 51 |
| `05-actions-site` | 0.982 | 0.310 | 3.2x | 260 | 48 |
| `06-actions-all` | 20.897 | 22.292 | 0.9x | 3665 | 2051 |
| `07-action-page-site` | 1.020 | 0.442 | 2.3x | 335 | 63 |
| `08-action-page-all` | 21.324 | 27.982 | 0.8x | 3704 | 2061 |

Reading the table:

- `01-daily-logs-site` is the **control**: no new index applies to it (it already used
  `uk_daily_log_site_date`), so its numbers should stay the same - differences there are noise.
- `06-actions-all` and `08-action-page-all` improve on the incident side only. Their plan still
  reads the whole `corrective_action` table and hashes it: with the default
  `random_page_cost = 4` the planner estimates one index probe per incident of the period as more
  expensive than one sequential read. The plan in `after/06-actions-all.txt` shows it: the
  incidents of the period now come from `Index Scan using ix_incident_occurred_at` (1,580 rows),
  but `corrective_action` is still read with `Seq Scan` (150,006 rows) and joined by hash. The
  buffers drop (3,665 → 2,051) because the incident side is cheaper; the time does not, and the
  small differences (21 → 22 ms, 21 → 28 ms) are within the run-to-run noise of a laptop. These
  two queries only run for the report of every site.

### Why one query per site and one for every site

The first version of AR3 had one query per figure with `(:siteId is null or site_id = :siteId)`.
The PostgreSQL JDBC driver turns a statement executed 5 times into a server-side prepared
statement, and PostgreSQL may then plan it once for any parameter value (a *generic plan*). In a
generic plan the planner does not know whether the parameter is null, so the `OR` cannot become an
index condition on `site_id`. `queries/_generic-plan.sql` forces that plan after V11:

| Generic plan, one site | Index condition | Rows removed by filter | Execution time |
|---|---|---|---|
| single query with `(? is null or site_id = ?)` | `occurred_at` range only | 1,569 | 0.417 ms |
| query of one site (`site_id = ?`) | `site_id` and `occurred_at` | 0 | 0.102 ms |

So `ComplianceReportRepository` has `...OfSite` and `...OfAllSites` methods, and the default
methods `incidentCounts`, `correctiveActionCounts` and `correctiveActions` pick one by `siteId`
(the service and its tests did not change). `dailyLogCountsBySite` keeps one query: its "is null"
condition only filters the small `site` table.

## 3. N+1 on the detail pages

All screens and REST endpoints were requested with Hibernate statistics on, as each role, with
more data than the seed (a log with 10 work entries x 3 crew rows, an incident with 12 corrective
actions, 30 more incidents and notifications) to see which statement counts grow with the data.
The lists stay constant (entity graphs on their to-one associations, section 1 for the log list).
Two detail pages were checked in depth.

### Daily log detail: fetch join of the whole aggregate

The page shows the log, its site, who signed it, every work entry, every crew row and the crew of
each row - four levels of `LAZY` associations. Test `DailyLogDetailQueryCountTests`: two signed-off
logs, 10 and 20 work entries, 3 crew rows each, 3 distinct crews.

**Before** - `findById` and the page walking the associations:

```sql
-- 1x the log
select dl1_0.id, dl1_0.log_date, ..., dl1_0.signed_off_by, dl1_0.site_id, ... from daily_log dl1_0 where dl1_0.id = ?
-- 1x its site, 1x who signed it
select s1_0.id, s1_0.address, s1_0.code, ... from site s1_0 where s1_0.id = ?
select au1_0.id, au1_0.active, au1_0.email, au1_0.full_name, ... from app_user au1_0 where au1_0.id = ?
-- 1x its work entries
select we1_0.daily_log_id, we1_0.id, ... from work_entry we1_0 where we1_0.daily_log_id = ? order by we1_0.start_time, we1_0.id
-- one per work entry
select a1_0.work_entry_id, a1_0.id, a1_0.crew_id, ... from crew_assignment a1_0 where a1_0.work_entry_id = ? order by a1_0.id
-- one per distinct crew
select c1_0.id, c1_0.active, c1_0.company, c1_0.name, c1_0.trade from crew c1_0 where c1_0.id = ?
```

**After** - `DailyLogRepository.findDetailById`, one statement:

```sql
select distinct dl1_0.id, ..., sob1_0.full_name, ..., s1_0.name, ..., we1_0.description, ..., a1_0.hours_worked, ..., c1_0.name, ...
from daily_log dl1_0
join site s1_0 on s1_0.id = dl1_0.site_id
left join app_user sob1_0 on sob1_0.id = dl1_0.signed_off_by
left join work_entry we1_0 on dl1_0.id = we1_0.daily_log_id
left join crew_assignment a1_0 on we1_0.id = a1_0.work_entry_id
left join crew c1_0 on c1_0.id = a1_0.crew_id
where dl1_0.id = ?
order by we1_0.start_time, we1_0.id, a1_0.id
```

| | 10 work entries | 20 work entries | Grows with |
|---|---|---|---|
| Before (`findById` + lazy loading) | 17 | 27 | work entries + distinct crews |
| After (`findDetailById`, fetch join) | 1 | 1 | constant |
| Whole detail request (`GET /daily-logs/{id}`) | 6 | 6 | constant |

Why a JPQL `join fetch` and not `@EntityGraph` or `@BatchSize` here:

- Two collection levels (`workEntries`, then `assignments`) in one fetch are only allowed because
  both are `Set`s: with two `List`s (bags) Hibernate throws `MultipleBagFetchException`, because it
  cannot tell repeated join rows from real duplicates. `@OrderBy` keeps them ordered (ordered sets).
- The result multiplies rows (one per crew row), which is fine for **one** log. On a **paged**
  query the same fetch join would make Hibernate paginate in memory (warning HHH90003004) - which
  is why the list uses the projection of section 1 instead.
- `@EntityGraph(attributePaths = {"site", "signedOffBy", "workEntries", "workEntries.assignments",
  "workEntries.assignments.crew"})` produces the same SQL; the JPQL keeps `distinct` and the join
  types visible in one place.
- `@BatchSize` would still cost one statement per level and is meant for collections touched on
  many parents (lists), not for one aggregate.

### Incident detail: one authorization query per corrective action

Found by the statistics, not by an ORM lazy load. For a user who is not a safety supervisor, the
action table asked `@incidentAccess.isAssignee(a.id)` on **every row** to decide whether to show
"Mark as done" - `existsByIdAndAssignee_Id`, and `existsById` when the answer was no - although
`IncidentRepository.findDetailById` had already loaded each action with its assignee.

Fix: `IncidentAccess.isAssigneeOf(CorrectiveActionView)` compares the loaded assignee id with the
signed-in user (no query, no transaction); the template calls it instead. The security rule itself
does not move: "mark as done" is still authorized by `@PreAuthorize("... or
@incidentAccess.isAssignee(#actionId)")` on `CorrectiveActionService.markDone`.

Test `IncidentDetailQueryCountTests` (12 actions assigned to someone else, viewer = site manager):

| | Statements |
|---|---|
| Before: assignee check for 12 rows (`isAssignee(id)`) | 24 |
| After: assignee check for 12 rows (`isAssigneeOf(view)`) | 0 |
| Whole detail request, 2 actions / 12 actions | 8 / 8 |

## 4. How to reproduce the measurements

Requirements: Docker running, JDK 25 (`JAVA_HOME`), from the repository root (WSL or Linux).

**Compliance report indexes** (about one minute):

```bash
bash scripts/perf/measure.sh
```

The script starts its own container (`sitelog-perf-<pid>`, no published port, data in memory) and
removes it at the end - it never touches the docker-compose database or Supabase. It prints, per
query, the median time and buffers before and after V11, then the generic-plan comparison, and
saves every plan in `target/perf/<timestamp>/before/` and `after/`. Options: `RUNS=11` for more
runs, `KEEP=1` to keep the container and explore it with
`docker exec -it sitelog-perf-<pid> psql -U postgres -d sitelog`. The dataset can be removed from
such a container with `scripts/perf/large-dataset-remove.sql`; both dataset scripts refuse to run
unless the session sets `sitelog.disposable=on` (the script does).

**N+1 statement counts** (Testcontainers, about one minute):

```bash
./mvnw -Dtest='DailyLogListQueryCountTests,DailyLogDetailQueryCountTests,IncidentDetailQueryCountTests' test
```

Each test prints one line starting with `N+1 ...` with the numbers of the tables above;
`DailyLogDetailQueryCountTests` also prints the SQL before and after (`Detail BEFORE SQL:` /
`Detail AFTER SQL:`).
