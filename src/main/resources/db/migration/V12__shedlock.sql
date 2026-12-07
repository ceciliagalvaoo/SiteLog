-- V12: lock table for the scheduled jobs (ShedLock, ADR-0004).
--
-- Every @Scheduled method of hr.algebra.sitelog.job is wrapped by @SchedulerLock. Before a run,
-- the instance tries to insert/update the row of the job's name here: only the instance that
-- gets the row runs the job, every other instance skips that run. This is what stops two
-- instances (e.g. the old and the new one while Render deploys) from running a job twice.
--
-- Official PostgreSQL DDL of shedlock-provider-jdbc-template (names and types must stay as they
-- are: the provider writes these columns by name). The provider is configured with usingDbTime(),
-- so lock_until / locked_at are UTC timestamps taken from the database clock, not from the
-- application servers' clocks:
--   name        the lock name (@SchedulerLock(name = ...)), one row per job, primary key
--   lock_until  the job is locked until this moment (now + lockAtMostFor while it runs,
--               locked_at + lockAtLeastFor after it finished)
--   locked_at   when the current / last run took the lock
--   locked_by   host name of the instance that took it (useful when reading the table)
CREATE TABLE shedlock (
    name       VARCHAR(64)  NOT NULL,
    lock_until TIMESTAMP    NOT NULL,
    locked_at  TIMESTAMP    NOT NULL,
    locked_by  VARCHAR(255) NOT NULL,
    PRIMARY KEY (name)
);
