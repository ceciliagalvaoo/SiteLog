---
title: "ADR-0004: Scheduled jobs locked with ShedLock"
sidebar_label: "0004 Scheduling and locking"
sidebar_position: 4
slug: /adr/0004-scheduling-lock
description: How the two daily jobs run at most once per trigger when more than one instance is up — Spring @Scheduled with ShedLock and a lock row in PostgreSQL, compared with Quartz JDBC, no lock, an external cron and an in-memory lock.
---

# ADR-0004: Scheduled jobs locked with ShedLock

- **Status:** Accepted
- **Decision date:** 2026-12-07

## Context

SiteLog has two jobs that no user starts:

1. **Overdue corrective actions** (every night): `OPEN` actions whose due date has passed become
   `OVERDUE`; the safety supervisors and the assignee are notified, and the incident's timeline
   gets an entry.
2. **Unsigned daily logs** (every morning): a daily log of an earlier day that is still `DRAFT`
   or `REOPENED` gives its site manager a reminder.

Both write to the database and create notifications, so **a second run of the same day must not
happen**, or at least must change nothing. Situations with more than one running instance:

- A **Render deploy** starts the new container while the old one still serves traffic, until the
  new one passes the health check. A trigger that fires in that window fires on both.
- Scaling to two instances later. Each instance has its own scheduler and fires its own trigger.

Constraints from earlier decisions: one PostgreSQL database (Supabase in production) and no other
shared infrastructure ([ADR-0001](./0001-persistence-model.md)); a HikariCP pool of 5 connections;
a free Render instance that sleeps after inactivity; the jobs are simple (one run per day, no
retry policy, no job parameters, no history beyond a log line).

## Decision

1. **Spring `@Scheduled` with a cron per job**, evaluated in `sitelog.time-zone`
   (`Europe/Zagreb`), not in the server's UTC:
   - overdue corrective actions at **00:15** (`0 15 0 * * *`): right after the due date has
     passed, and outside the 02:00–03:00 hour that is skipped or repeated when daylight saving
     time changes;
   - unsigned daily logs at **08:00** (`0 0 8 * * *`): the start of the working day.

   Both crons and a master switch are properties with environment variables
   (`SITELOG_JOBS_ENABLED`, `JOB_OVERDUE_ACTIONS_CRON`, `JOB_UNSIGNED_LOGS_CRON`).
   `@EnableScheduling` sits on `SchedulingConfig`, which only loads when
   `sitelog.jobs.enabled=true`; the tests set it to `false`.

2. **ShedLock** (`shedlock-spring` + `shedlock-provider-jdbc-template` 7.11.0) around each job
   method with `@SchedulerLock`. The lock is one row per job name in the `shedlock` table (V12,
   the provider's official PostgreSQL DDL: `name`, `lock_until`, `locked_at`, `locked_by`).
   Every instance fires its trigger; the first one to insert or update the row
   (`UPDATE ... WHERE lock_until <= now()`) runs the job, the others skip that run.

3. **Lock settings**, the same for both jobs:
   - `lockAtMostFor = 10 min` (also the `defaultLockAtMostFor`): if an instance dies mid-run, the
     row frees itself after 10 minutes. A run takes milliseconds to a few seconds, so the lock
     cannot expire while the job still runs.
   - `lockAtLeastFor = 1 min`: the lock is kept for a minute even after a 50 ms run, so a trigger
     that fires a few seconds later on another instance (clock drift, slow start) finds it taken
     and skips.
   - `usingDbTime()`: lock times come from PostgreSQL's clock, not from each instance's, so two
     instances agree on whether a lock has expired.
   - Mode `PROXY_METHOD` (the default): the lock is taken by an AOP proxy around the method.
     Each job method starts with `LockAssert.assertLocked()`, so calling it without the proxy
     fails instead of running unlocked.

4. **Idempotent work, independent of the lock.** The lock prevents parallel runs; the services
   make a second run harmless anyway:
   - overdue: one `UPDATE corrective_action SET status = 'OVERDUE' WHERE status = 'OPEN' AND
     due_date < :today RETURNING id`. The state transition happens once, and only the returned
     ids are notified, so a second run changes and notifies nothing;
   - unsigned: nothing changes state, so the service reads in one query which manager already
     got a `DAILY_LOG_UNSIGNED` notification for which log link since midnight (Zagreb time) and
     skips those.

5. **Thin job, system service.** The job class (`hr.algebra.sitelog.job`) only decides when and
   under which lock, and logs the run. The work is in `CorrectiveActionOverdueService` and
   `UnsignedDailyLogReminderService`, one transaction each. These services have no
   `@PreAuthorize`: a job has no signed-in user. They are never injected into a controller, so
   they cannot be reached over HTTP.

6. **One log line per run** in the `sitelog.jobs` logger:
   `job_run job=... day=... outcome=SUCCESS|FAILED ... durationMs=...`. A failed run logs the
   exception class and re-throws.

## Alternatives rejected and why

| Alternative | Why rejected |
|---|---|
| **Quartz with the JDBC job store** (clustered mode) | Solves the same problem, but needs about 11 `QRTZ_*` tables in Flyway, its own job, trigger and scheduler configuration, and replaces `@Scheduled` with Quartz job classes. Its strengths (misfire handling, persistent triggers, retries, job data, many jobs) are not used by two daily jobs without retry. ShedLock needs one table of four columns and keeps Spring's `@Scheduled`. |
| **`@Scheduled` without a lock** | Correct with exactly one instance, but a Render deploy briefly runs two, and the trigger fires on both. The services are idempotent, so the result would usually be right, but two transactions would compete for the same rows and the unsigned-log check could let both runs pass before either commits (duplicate reminders). The lock removes the race instead of relying on timing. |
| **External cron** (a Render cron job calling an HTTP endpoint, or a GitHub Actions schedule) | Needs a protected endpoint that triggers the job, plus credentials for the caller; a Render cron job is a separate service outside the free web instance used here. The endpoint would have to be secured for a caller that is not a user, which is exactly what the system services avoid. Two places to configure and monitor instead of one. |
| **Lock in memory** (`synchronized`, a flag, a single-thread scheduler) | Works only inside one JVM. Two instances do not share memory, so it does not prevent the case this ADR is about. |
| **Fake "system" authentication** so the jobs can call the user-facing services with `@PreAuthorize` | Every role expression would accept a user that does not exist, and the audit would show that user as a person. The user-facing `CorrectiveActionService` also needs the incident version the user saw. Rejected in favour of system services without `@PreAuthorize` (decision 5). |

## Consequences accepted

- **One more dependency and one more table.** `shedlock` (V12) is written on every run; the lock
  statements use their own short transactions on the application's HikariCP pool, outside the
  job's transaction. One job runs at a time, so it takes one connection of the five.
- **No catch-up of missed runs.** `@Scheduled` does not remember runs that did not happen. If the
  free Render instance is asleep at 00:15 or 08:00 (likely at night without traffic), that run is
  skipped and not repeated on wake-up, so on the free plan the jobs run only on days when the
  instance is awake at that time. The overdue job catches up on the next run that happens
  (`due_date < today` covers every earlier day); the reminder job covers the last 7 days
  (`JOB_UNSIGNED_LOGS_LOOKBACK_DAYS`). Quartz misfire handling would not change this: it also
  needs a running instance. In production the instance is kept awake by an external scheduler
  (cron-job.org) that sends `GET /actuator/health` every 10 minutes, below Render's 15-minute
  idle limit, so the triggers fire (an UptimeRobot monitor alerts when it is down); the catch-up behaviour above remains the safety net if the
  monitor stops. A paid instance that does not sleep would remove the dependency on the monitor.
- **A skipped run leaves no line in `sitelog.jobs`.** A run that did not get the lock never
  reaches the job method; ShedLock logs it at debug level only. The `shedlock` row
  (`locked_at`, `locked_by`) shows which instance ran last.
- **Clock and time zone.** The trigger uses the Zagreb time zone; the lock uses the database
  clock in UTC. A cron changed through an environment variable is still evaluated in Zagreb time.
- **The overdue job changes the incident aggregate.** It increments `incident.version` for every
  incident whose action it marked (one bulk `UPDATE`), consistent with the
  `OPTIMISTIC_FORCE_INCREMENT` of a user's change. A supervisor who opened the incident form
  before the run gets a 409 on save instead of writing the old status back.
- **System actor in the audit.** The timeline entry `CORRECTIVE_ACTION_OVERDUE` has no actor id
  and no e-mail; the screen shows it as *System*.
- **`lockAtLeastFor` blocks manual re-runs for a minute.** A second call of a job through its
  bean within a minute is skipped. Calling the service directly is not locked (used by tests).

## Implementation

- **Schema:** `V12__shedlock.sql` (lock table); `V13__overdue_corrective_action_job.sql` (adds
  `CORRECTIVE_ACTION_OVERDUE` to `ck_domain_action_action` and the partial index
  `ix_corrective_action_open_due ON corrective_action (due_date) WHERE status = 'OPEN'`). On the
  measurement dataset (`scripts/perf`, 150 000 corrective actions, 429 open) the index changes the
  job's scan from a sequential scan of 2 000 pages (about 14 ms) to an index scan of 17 pages
  (about 0.2 ms) ([database schema](../architecture/database.md#indexes-for-the-overdue-job-v13)).
- **Configuration:** `job.config.SchedulingConfig` (`@EnableScheduling` behind
  `sitelog.jobs.enabled`), `job.config.SchedulerLockConfig` (`@EnableSchedulerLock`,
  `JdbcTemplateLockProvider` with `usingDbTime()`); properties `sitelog.jobs.*` in
  `application.yml`; `src/test/resources/config/application.yml` turns the triggers off.
- **Jobs:** `OverdueCorrectiveActionsJob`, `UnsignedDailyLogsJob`, `JobRunLog`.
- **Services:** `CorrectiveActionOverdueService` (`CorrectiveActionRepository.markOverdueDueBefore`,
  `IncidentRepository.incrementVersions`, notifications, domain action per action);
  `UnsignedDailyLogReminderService` (`DailyLogRepository.findUnsignedForReminder`,
  `NotificationPublisher.sentSince`).
- **Tests:** `ScheduledJobsTests` (today in the Zagreb time zone, refusal without the lock proxy,
  failed-run logging, the switch) and `ScheduledJobsIntegrationTests` against PostgreSQL (overdue
  run and an idempotent second run, reminder once a day for earlier days only, the lock row and
  the skip within `lockAtLeastFor`, two lock executors on the same database where only one runs
  the task), plus the service and repository tests.
- **Details:** [Architecture — Scheduled jobs](../architecture/overview.md#17-scheduled-jobs),
  [domain model — scheduled jobs](../architecture/domain-model.md#scheduled-jobs),
  [deployment — scheduled jobs](../operations/deployment.md#scheduled-jobs).
