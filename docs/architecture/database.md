---
title: Database schema
sidebar_position: 3
description: Physical PostgreSQL schema created by the Flyway migrations V1–V15 — tables, constraints, indexes (including the compliance report and overdue job indexes), lock and site-period triggers, append-only audit tables (Envers and domain actions), notifications, AI drafts with the manager review step and the AI request cap, the ShedLock table, corrective action completion notes, demo data.
---

# Database schema

This page describes the schema exactly as the Flyway migrations in
`src/main/resources/db/migration/` create it. **The migrations are the source of truth**; if this
page and a migration disagree, the migration wins. The V2–V5 rules are covered by integration
tests against PostgreSQL 17 (Testcontainers) in `src/test/java/hr/algebra/sitelog/db/`; for V6 the
repository queries and the two `CHECK` constraints are tested (`NotificationRepositoryTests`,
`NotificationConstraintTests`); V7 is exercised through the services against PostgreSQL
(`ReopenAndIncidentFlowTests` reads `domain_action`) and by `DomainActionAppendOnlyTriggerTests`,
`ReopenDecisionNoteConstraintTests`; V8 by `AiRequestUsageRepositoryTests` (the upsert) and the AI
service tests; V9 by `NonBlankTextConstraintTests` (every recreated constraint refuses
whitespace-only text and no `CHECK` still uses `btrim`); V10 through the AI review flow
(`IncidentDraftFlowTests`, `IncidentDraftHttpFlowTests`) and `NotificationConstraintTests`; V11
(indexes only) by the compliance report tests and the `EXPLAIN` plans in
[Performance](../performance.md#2-composite-index-for-the-compliance-report); V12 by
`ScheduledJobsIntegrationTests` (the lock row and two executors racing for it); V13 by the overdue
job tests (`ScheduledJobsIntegrationTests`, `CorrectiveActionRepositoryTests`), which write the new
`domain_action` value; V14 through the AI draft flow against PostgreSQL (`IncidentDraftFlowTests`,
`IncidentDraftHttpFlowTests`, `AiRequestUsageRepositoryTests`); V15 by
`SitePeriodAndCompletionNoteConstraintTests` (both triggers, the completion note `CHECK`s and the
backfill) and `SitePeriodAndTabCountsIntegrationTests`.
The JPA entities and the Envers mappings are checked by Hibernate against this schema at startup
(`ddl-auto=validate`). `incident_draft` is mapped by the `IncidentDraft` entity;
`ai_request_usage` has no entity on purpose (one atomic upsert through `JdbcClient`, see below).

Related pages: [domain model](./domain-model.md) (entities, roles, state machines),
[architecture overview](./overview.md) (layers and request flows),
[ADR-0001](../adr/0001-persistence-model.md) (persistence model),
[ADR-0003](../adr/0003-reopen-audit-trail.md) (reopen audit trail),
[ADR-0004](../adr/0004-scheduling-lock.md) (scheduled jobs and ShedLock).

## Migrations

| Migration | Creates |
|---|---|
| `V1__baseline.sql` | Nothing (comment only). Marks the start of the Flyway history. |
| `V2__sites_crews_daily_logs.sql` | `role` (+ the four role rows), `app_user`, `site`, `crew`, and the daily log aggregate `daily_log` → `work_entry` → `crew_assignment`. |
| `V3__incidents_and_reopen.sql` | `incident`, `incident_affected_crew`, `corrective_action`, `log_reopen_request`, `incident_draft`; the lock functions and triggers for signed-off daily logs; the Envers tables `revinfo`, `daily_log_aud`, `work_entry_aud`, `crew_assignment_aud`. |
| `V4__seed_demo_data.sql` | Demo data: 5 users, 3 sites, 6 crews, 8 daily logs with work entries and crew assignments, reopen requests, incidents, corrective actions, AI drafts. |
| `V5__append_only_audit_tables.sql` | Triggers that make the four audit tables append-only (no `UPDATE`, `DELETE`, `TRUNCATE`). |
| `V6__notifications.sql` | `notification` (in-app notifications under the bell icon) and its index `ix_notification_recipient_read`. |
| `V7__domain_actions_reopen_decision_notification_args.sql` | `domain_action` (rows written by the `@AuditedAction` aspect, append-only); `log_reopen_request.decision_note` with a `CHECK` that a rejection has a reason; `notification.body_key` / `body_args` (translatable body). |
| `V8__ai_draft_reason_and_request_usage.sql` | `incident_draft.rationale` and `manual_input_reason` (+ `ck_incident_draft_manual_input_reason`, `ck_incident_draft_manual_input`, index `ix_incident_draft_status`); table `ai_request_usage` (request cap). Fills the reason of the one `NEEDS_MANUAL_INPUT` seed draft. |
| `V9__non_blank_text_checks.sql` | Recreates five "not blank" `CHECK`s with `~ '\S'` instead of `btrim(...) <> ''` (same names); data fix for rows the new rules would refuse ([Non-blank text](#non-blank-text-v9)). |
| `V10__ai_draft_review_actions_and_notification.sql` | Only `CHECK` values: `ck_domain_action_action` (+ `INCIDENT_CREATED_FROM_DRAFT`, `INCIDENT_DRAFT_UPDATED`, `_REJECTED`, `_ACCEPTED`), `ck_domain_action_entity_type` (+ `INCIDENT_DRAFT`), `ck_notification_type` (+ `AI_DRAFT_CREATED`). |
| `V11__compliance_indexes.sql` | Indexes for the compliance report (AR3): `ix_incident_site_occurred_at`, `ix_incident_occurred_at`, `ix_daily_log_log_date`; drops `ix_incident_site` ([Indexes for the compliance report](#indexes-for-the-compliance-report-v11)). |
| `V12__shedlock.sql` | `shedlock`: the lock table of the scheduled jobs (ShedLock's PostgreSQL DDL), one row per job ([`shedlock`](#shedlock-v12--scheduled-job-locks)). |
| `V13__overdue_corrective_action_job.sql` | `ck_domain_action_action` + `CORRECTIVE_ACTION_OVERDUE` (timeline entry of the nightly job); partial index `ix_corrective_action_open_due` ([Index for the overdue job](#indexes-for-the-overdue-job-v13)). |
| `V14__ai_draft_manager_review.sql` | The site manager reviews an AI draft before the supervisor (14 Dec 2026, [ADR-0002 amendment](../adr/0002-ai-integration.md#amendment-2026-12-14-site-manager-reviews-the-draft-first)): `incident_draft` gets the AI's original proposal (`ai_*`), the incident fields and the four AR2 fields, `daily_log_id`, `submitted_by` / `submitted_at`; statuses `MANAGER_REVIEW` and `DISCARDED`; recreated `ck_incident_draft_status`, `_review`, `_manual_input`; new `ck_incident_draft_submitted`, `_ai_severity`, `_ai_category`, `_title`; `ck_domain_action_action` + `INCIDENT_DRAFT_SUBMITTED`, `INCIDENT_DRAFT_DISCARDED`; `ck_notification_type` + `AI_DRAFT_SUBMITTED`. Backfills old rows ([`incident_draft`](#incident_draft-v3-v8-v14--ai-output)). |
| `V15__site_period_completion_note_notifications.sql` | Fixes from end-to-end testing (week 16): triggers `trg_daily_log_site_period` and `trg_site_period` ([Site period](#site-period-v15)); `corrective_action.completion_note` and `completed_by` with three `CHECK`s and a backfill of older `DONE` rows; `ck_notification_type` + `CORRECTIVE_ACTION_ASSIGNED`, `INCIDENT_REPORTED`. |

Committed migrations are never edited; a change to the schema is a new file; the next one is `V16__...`. V9,
V10, V13, V14 and V15 change constraints of earlier migrations by dropping and adding them again with the same
name, inside the migration's transaction.

Conventions used in every migration (stated in the V2 header):

- Table and column names are singular `snake_case` (Hibernate's default physical naming).
- Surrogate keys are `bigint GENERATED BY DEFAULT AS IDENTITY`.
- Fixed enumerations are `varchar` + `CHECK`, matching `@Enumerated(EnumType.STRING)`.
- **No `ON DELETE CASCADE`** on any foreign key (all are the default `NO ACTION`, except
  `fk_incident_draft_daily_log` of V14, `ON DELETE SET NULL`, because the draft only proposes the
  link). Deletes are decided by the service layer; a delete that would orphan rows fails instead
  of silently removing data.
- Every foreign key column gets an index unless it is already the leading column of a unique
  constraint or primary key (PostgreSQL does not index foreign keys automatically).
- Constraint prefixes: `pk_` primary key, `uk_` unique, `ck_` check, `fk_` foreign key, `ix_` index.

## Physical ER diagram

Summarised: only keys and the columns that rules depend on. The full column lists are in the
[table reference](#table-reference). `*_aud` tables have no foreign keys to the domain tables
(see [Audit tables](#audit-tables-envers)); the dotted lines show which table each one audits.

```mermaid
erDiagram
    role ||--o{ app_user : "role_id"
    app_user ||--o{ site : "manager_id"
    site ||--o{ daily_log : "site_id"
    app_user |o--o{ daily_log : "signed_off_by"
    daily_log ||--o{ work_entry : "daily_log_id"
    work_entry ||--o{ crew_assignment : "work_entry_id"
    crew ||--o{ crew_assignment : "crew_id"
    daily_log ||--o{ log_reopen_request : "daily_log_id"
    app_user ||--o{ log_reopen_request : "requested_by"
    app_user |o--o{ log_reopen_request : "approved_by"
    site ||--o{ incident : "site_id"
    daily_log |o--o{ incident : "daily_log_id"
    app_user ||--o{ incident : "reported_by"
    app_user |o--o{ incident : "signed_off_by"
    incident ||--o{ incident_affected_crew : "incident_id"
    crew ||--o{ incident_affected_crew : "crew_id"
    incident ||--o{ corrective_action : "incident_id"
    app_user |o--o{ corrective_action : "assignee_id"
    app_user |o--o{ corrective_action : "completed_by (V15)"
    site ||--o{ incident_draft : "site_id"
    app_user ||--o{ incident_draft : "created_by"
    app_user |o--o{ incident_draft : "submitted_by (V14)"
    app_user |o--o{ incident_draft : "reviewed_by"
    daily_log |o--o{ incident_draft : "daily_log_id (V14, SET NULL)"
    incident |o--o| incident_draft : "incident_id"
    app_user ||--o{ ai_request_usage : "user_id"
    revinfo ||--o{ daily_log_aud : "rev"
    revinfo ||--o{ work_entry_aud : "rev"
    revinfo ||--o{ crew_assignment_aud : "rev"
    daily_log ||..o{ daily_log_aud : "audited as"
    work_entry ||..o{ work_entry_aud : "audited as"
    crew_assignment ||..o{ crew_assignment_aud : "audited as"
    app_user ||--o{ notification : "recipient_id"
    app_user |o--o{ domain_action : "actor_id"

    role {
        bigint id PK
        varchar name UK "ck_role_name"
    }
    app_user {
        bigint id PK
        varchar email UK "lower-case"
        bigint role_id FK
    }
    site {
        bigint id PK
        varchar code UK
        bigint manager_id FK "NOT NULL"
    }
    crew {
        bigint id PK
        varchar name UK
    }
    daily_log {
        bigint id PK
        bigint site_id FK "UK with log_date"
        date log_date
        varchar status "DRAFT, SIGNED_OFF, REOPENED"
        integer revision
        bigint signed_off_by FK "nullable"
        bigint version "optimistic lock"
    }
    work_entry {
        bigint id PK
        bigint daily_log_id FK
    }
    crew_assignment {
        bigint id PK
        bigint work_entry_id FK "UK with crew_id"
        bigint crew_id FK
        numeric hours_worked "numeric 4,2"
    }
    log_reopen_request {
        bigint id PK
        bigint daily_log_id FK "one PENDING per log"
        bigint requested_by FK
        bigint approved_by FK "nullable"
        varchar status
        text decision_note "V7, required when REJECTED"
    }
    incident {
        bigint id PK
        bigint site_id FK
        bigint daily_log_id FK "nullable"
        bigint reported_by FK
        bigint signed_off_by FK "nullable"
        varchar severity
        varchar status
        bigint version "optimistic lock"
    }
    incident_affected_crew {
        bigint incident_id PK, FK
        bigint crew_id PK, FK
    }
    corrective_action {
        bigint id PK
        bigint incident_id FK
        bigint assignee_id FK "nullable"
        varchar status
        varchar completion_note "V15, required when DONE"
        bigint completed_by FK "V15, nullable"
    }
    incident_draft {
        bigint id PK
        bigint site_id FK
        bigint created_by FK
        bigint submitted_by FK "V14, null until sent"
        bigint reviewed_by FK "nullable"
        bigint daily_log_id FK "V14, nullable"
        bigint incident_id FK, UK "nullable"
        varchar status "index (V8)"
        varchar manual_input_reason "V8, required when NEEDS_MANUAL_INPUT"
        text rationale "V8"
        varchar ai_severity "V14, AI original"
    }
    ai_request_usage {
        bigint user_id PK, FK
        date usage_date PK
        integer request_count "> 0"
    }
    notification {
        bigint id PK
        bigint recipient_id FK "index with read_at"
        varchar type
        varchar link "relative path"
        varchar body_key "V7, nullable"
        varchar body_args "V7, needs body_key"
        timestamptz read_at "null while unread"
    }
    domain_action {
        bigint id PK
        varchar action
        varchar entity_type "DAILY_LOG, INCIDENT, INCIDENT_DRAFT"
        bigint entity_id "no FK"
        bigint actor_id FK "nullable"
        varchar outcome "SUCCESS, REJECTED, DENIED, FAILED"
    }
    revinfo {
        bigint rev PK "identity"
        bigint revtstmp "epoch ms"
        varchar username "nullable"
    }
    daily_log_aud {
        bigint id PK
        bigint rev PK, FK
        smallint revtype
    }
    work_entry_aud {
        bigint id PK
        bigint rev PK, FK
        smallint revtype
    }
    crew_assignment_aud {
        bigint id PK
        bigint rev PK, FK
        smallint revtype
    }
    shedlock {
        varchar name PK "job lock name"
        timestamp lock_until
        timestamp locked_at
        varchar locked_by
    }
```

## Table reference

Notation: **NN** = `NOT NULL`. Every foreign key is `ON DELETE NO ACTION` (no cascade), so it is
not repeated per row; the one exception (`fk_incident_draft_daily_log`, `SET NULL`) is marked.

### `role` (V2)

| Column | Type | Null | Notes |
|---|---|---|---|
| `id` | `bigint` identity | NN | PK |
| `name` | `varchar(30)` | NN | `uk_role_name`; `ck_role_name`: `ADMIN`, `SITE_MANAGER`, `SAFETY_SUPERVISOR`, `INSPECTOR` |

Reference data: V2 inserts the four rows, so roles exist in every environment.

### `app_user` (V2)

| Column | Type | Null | Notes |
|---|---|---|---|
| `id` | `bigint` identity | NN | PK |
| `email` | `varchar(255)` | NN | `uk_app_user_email`; `ck_app_user_email_lower`: `email = lower(email)` |
| `password_hash` | `varchar(100)` | NN | BCrypt hash |
| `full_name` | `varchar(150)` | NN | |
| `preferred_language` | `varchar(2)` | NN | default `'en'`; `ck_app_user_language`: `en`, `hr` |
| `active` | `boolean` | NN | default `true` |
| `role_id` | `bigint` | NN | `fk_app_user_role` → `role(id)`; index `ix_app_user_role` |

Storing emails in lower case makes the unique constraint case-insensitive in practice.

### `site` (V2)

| Column | Type | Null | Notes |
|---|---|---|---|
| `id` | `bigint` identity | NN | PK |
| `code` | `varchar(20)` | NN | `uk_site_code` |
| `name` | `varchar(150)` | NN | |
| `address` | `varchar(255)` | NN | |
| `description` | `varchar(1000)` | null | free text shown on the site detail |
| `start_date` | `date` | NN | |
| `end_date` | `date` | null | `ck_site_dates`: `end_date IS NULL OR end_date >= start_date` |
| `manager_id` | `bigint` | NN | `fk_site_manager` → `app_user(id)`; index `ix_site_manager` |

That `manager_id` points to a `SITE_MANAGER` is checked by the service: a `CHECK` constraint
cannot look at another table. Trigger `trg_site_period` (V15) refuses a period change that would
leave a daily log of the site outside it ([Site period](#site-period-v15)).

### `crew` (V2)

| Column | Type | Null | Notes |
|---|---|---|---|
| `id` | `bigint` identity | NN | PK |
| `name` | `varchar(150)` | NN | `uk_crew_name` |
| `company` | `varchar(150)` | NN | |
| `trade` | `varchar(100)` | NN | |
| `active` | `boolean` | NN | default `true` |

### `daily_log` (V2) — aggregate root

| Column | Type | Null | Notes |
|---|---|---|---|
| `id` | `bigint` identity | NN | PK |
| `site_id` | `bigint` | NN | `fk_daily_log_site` → `site(id)`; covered by `uk_daily_log_site_date` |
| `log_date` | `date` | NN | `uk_daily_log_site_date (site_id, log_date)`: one log per site and day; index `ix_daily_log_log_date` (V11) |
| `status` | `varchar(20)` | NN | default `'DRAFT'`; `ck_daily_log_status`: `DRAFT`, `SIGNED_OFF`, `REOPENED` |
| `revision` | `integer` | NN | default `0`; `ck_daily_log_revision`: `>= 0`; +1 on each approved reopen |
| `weather` | `varchar(20)` | null | `ck_daily_log_weather`: `SUNNY`, `CLOUDY`, `RAIN`, `SNOW`, `WIND`, `FOG` |
| `notes` | `text` | null | |
| `signed_off_by` | `bigint` | null | `fk_daily_log_signed_off_by` → `app_user(id)`; index `ix_daily_log_signed_off_by` |
| `signed_off_at` | `timestamptz` | null | |
| `version` | `bigint` | NN | default `0`; `@Version` |

`ck_daily_log_signed_off`: `status <> 'SIGNED_OFF' OR (signed_off_by IS NOT NULL AND signed_off_at IS NOT NULL)`.
Trigger `trg_daily_log_lock` (V3), see [Locked daily logs](#locked-daily-logs); trigger
`trg_daily_log_site_period` (V15), see [Site period](#site-period-v15).

### `work_entry` (V2)

| Column | Type | Null | Notes |
|---|---|---|---|
| `id` | `bigint` identity | NN | PK |
| `daily_log_id` | `bigint` | NN | `fk_work_entry_daily_log` → `daily_log(id)`; index `ix_work_entry_daily_log` |
| `description` | `varchar(500)` | NN | |
| `location` | `varchar(150)` | null | |
| `start_time` | `time` | null | |
| `end_time` | `time` | null | `ck_work_entry_times`: if both are set, `end_time > start_time` |

Trigger `trg_work_entry_lock` (V3).

### `crew_assignment` (V2) — association entity `WorkEntry` ↔ `Crew`

| Column | Type | Null | Notes |
|---|---|---|---|
| `id` | `bigint` identity | NN | PK |
| `work_entry_id` | `bigint` | NN | `fk_crew_assignment_work_entry` → `work_entry(id)`; covered by `uk_crew_assignment_entry_crew` |
| `crew_id` | `bigint` | NN | `fk_crew_assignment_crew` → `crew(id)`; index `ix_crew_assignment_crew` |
| `hours_worked` | `numeric(4,2)` | NN | `ck_crew_assignment_hours`: `hours_worked > 0 AND hours_worked <= 24` |
| `worker_count` | `integer` | NN | `ck_crew_assignment_workers`: `> 0` |
| `task` | `varchar(255)` | null | |

`uk_crew_assignment_entry_crew (work_entry_id, crew_id)`: a crew appears at most once per work entry.
Trigger `trg_crew_assignment_lock` (V3).

### `incident` (V3) — aggregate root

| Column | Type | Null | Notes |
|---|---|---|---|
| `id` | `bigint` identity | NN | PK |
| `site_id` | `bigint` | NN | `fk_incident_site` → `site(id)`; covered by `ix_incident_site_occurred_at (site_id, occurred_at)` (V11, replaces `ix_incident_site` of V3) |
| `daily_log_id` | `bigint` | null | `fk_incident_daily_log` → `daily_log(id)`; index `ix_incident_daily_log`; optional relation |
| `occurred_at` | `timestamptz` | NN | index `ix_incident_occurred_at` (V11) |
| `title` | `varchar(200)` | NN | |
| `description` | `text` | NN | |
| `severity` | `varchar(10)` | NN | `ck_incident_severity`: `LOW`, `MEDIUM`, `HIGH`, `CRITICAL` |
| `category` | `varchar(30)` | NN | `ck_incident_category` (list below) |
| `status` | `varchar(20)` | NN | default `'REPORTED'`; `ck_incident_status`: `REPORTED`, `UNDER_REVIEW`, `SIGNED_OFF`, `CLOSED` |
| `root_cause` | `text` | null | required for `HIGH`/`CRITICAL` before sign-off |
| `witnesses` | `text` | null | idem |
| `medical_treatment` | `text` | null | idem |
| `authority_notified` | `boolean` | null | idem |
| `reported_by` | `bigint` | NN | `fk_incident_reported_by` → `app_user(id)`; index `ix_incident_reported_by` |
| `signed_off_by` | `bigint` | null | `fk_incident_signed_off_by` → `app_user(id)`; index `ix_incident_signed_off_by` |
| `signed_off_at` | `timestamptz` | null | |
| `version` | `bigint` | NN | default `0`; `@Version` |

Categories (`ck_incident_category`, same list in `ck_incident_draft_category`): `FALL_FROM_HEIGHT`,
`STRUCK_BY_OBJECT`, `MACHINERY`, `ELECTRICAL`, `MANUAL_HANDLING`, `SLIP_TRIP`, `FIRE_EXPLOSION`,
`ENVIRONMENTAL`, `NEAR_MISS`, `OTHER`. Also `ck_incident_severity_fields` and
`ck_incident_signed_off`, see [Integrity rules](#integrity-rules-in-the-database).

### `incident_affected_crew` (V3) — many-to-many without attributes

| Column | Type | Null | Notes |
|---|---|---|---|
| `incident_id` | `bigint` | NN | `fk_incident_affected_crew_incident` → `incident(id)` |
| `crew_id` | `bigint` | NN | `fk_incident_affected_crew_crew` → `crew(id)`; index `ix_incident_affected_crew_crew` |

PK `pk_incident_affected_crew (incident_id, crew_id)`.

### `corrective_action` (V3)

| Column | Type | Null | Notes |
|---|---|---|---|
| `id` | `bigint` identity | NN | PK |
| `incident_id` | `bigint` | NN | `fk_corrective_action_incident` → `incident(id)`; index `ix_corrective_action_incident` |
| `description` | `varchar(500)` | NN | |
| `assignee_id` | `bigint` | null | `fk_corrective_action_assignee` → `app_user(id)`; index `ix_corrective_action_assignee`; optional relation |
| `due_date` | `date` | NN | |
| `status` | `varchar(10)` | NN | default `'OPEN'`; `ck_corrective_action_status`: `OPEN`, `DONE`, `OVERDUE`; `OPEN` rows are in the partial index `ix_corrective_action_open_due (due_date)` (V13) |
| `completed_at` | `timestamptz` | null | `ck_corrective_action_completed`: `(status = 'DONE') = (completed_at IS NOT NULL)` |
| `completion_note` | `varchar(2000)` | null | **V15.** What was done. `ck_corrective_action_completion_note`: `(status = 'DONE') = (completion_note IS NOT NULL)`; `ck_corrective_action_completion_note_text`: `completion_note ~ '\S'` |
| `completed_by` | `bigint` | null | **V15.** Who marked it as done. `fk_corrective_action_completed_by` → `app_user(id)`; index `ix_corrective_action_completed_by`; `ck_corrective_action_completed_by`: `completed_by IS NULL OR status = 'DONE'` |

**Backfill (V15).** Actions already `DONE` before V15 get the neutral, clearly system-written note
`Completed before completion notes were recorded.` (in English, also for Croatian readers), so the
rule "`DONE` ⇔ a note" holds for every row without a cut-off date. `completed_by` stays `NULL` for
those rows: it was never recorded per action (`domain_action` stores the incident id, not the
action id), and the screens then show only the completion time.

### `log_reopen_request` (V3)

| Column | Type | Null | Notes |
|---|---|---|---|
| `id` | `bigint` identity | NN | PK |
| `daily_log_id` | `bigint` | NN | `fk_log_reopen_request_daily_log` → `daily_log(id)`; index `ix_log_reopen_request_daily_log` |
| `reason` | `text` | NN | `ck_log_reopen_request_reason`: `reason ~ '\S'` (V9; V3 had `btrim(reason) <> ''`) |
| `requested_by` | `bigint` | NN | `fk_log_reopen_request_requested_by` → `app_user(id)`; index `ix_log_reopen_request_requested_by` |
| `approved_by` | `bigint` | null | the supervisor who decided (approved **or** rejected); `fk_log_reopen_request_approved_by` → `app_user(id)`; index `ix_log_reopen_request_approved_by` |
| `requested_at` | `timestamptz` | NN | default `now()` |
| `decided_at` | `timestamptz` | null | `ck_log_reopen_request_dates`: `decided_at IS NULL OR decided_at >= requested_at` |
| `status` | `varchar(10)` | NN | default `'PENDING'`; `ck_log_reopen_request_status`: `PENDING`, `APPROVED`, `REJECTED` |
| `decision_note` | `text` | null | **V7.** The supervisor's note: optional on approval, mandatory on rejection. `ck_log_reopen_request_decision_note`: `PENDING` → null; `APPROVED` → any; `REJECTED` → not blank (`coalesce(decision_note ~ '\S', false)` since V9). V7 fills the one `REJECTED` row of the V4 seed before adding the check. |

Also `ck_log_reopen_request_decision` and the partial unique index `uk_log_reopen_request_pending`,
see [Integrity rules](#integrity-rules-in-the-database).

### `incident_draft` (V3, V8, V14) — AI output

Mapped by `ai.domain.IncidentDraft`. A proposal made from a shift note; never an incident by
itself ([ADR-0002](../adr/0002-ai-integration.md)). Since V14 it holds the AI's original proposal
(never updated), the working values the site manager and the supervisor edit, and the incident
fields, so the supervisor receives a pre-filled form.

| Column | Type | Null | Notes |
|---|---|---|---|
| `id` | `bigint` identity | NN | PK |
| `site_id` | `bigint` | NN | `fk_incident_draft_site` → `site(id)`; index `ix_incident_draft_site` |
| `shift_note` | `text` | NN | `ck_incident_draft_shift_note`: `shift_note ~ '\S'` (V9) |
| `ai_severity` | `varchar(10)` | null | **V14.** The AI's original proposal, written once and never updated; `ck_incident_draft_ai_severity` |
| `ai_category` | `varchar(30)` | null | **V14.** Idem; `ck_incident_draft_ai_category` (same list as `incident`) |
| `ai_affected_crews` | `text` | null | **V14.** Idem, crew names one per line |
| `ai_immediate_action` | `text` | null | **V14.** Idem |
| `severity` | `varchar(10)` | null | Working value (starts as the AI's); `ck_incident_draft_severity`: same values as `incident`; null when the model gave no usable value or a person cleared it |
| `category` | `varchar(30)` | null | `ck_incident_draft_category`: same list as `incident` (the model's `NONE` is never stored); null as above |
| `affected_crews` | `text` | null | crew **names**, one per line (`CrewNamesConverter`), as proposed or as the manager / supervisor saved them |
| `immediate_action` | `text` | null | |
| `rationale` | `text` | null | **V8.** The model's one- or two-sentence explanation, shown to the reviewers; part of the AI's proposal, never edited |
| `title` | `varchar(200)` | null | **V14.** Incident field filled by a person; `ck_incident_draft_title`: `title ~ '\S'` |
| `description` | `text` | null | **V14.** |
| `occurred_at` | `timestamptz` | null | **V14.** |
| `daily_log_id` | `bigint` | null | **V14.** Proposed link; `fk_incident_draft_daily_log` → `daily_log(id)` **`ON DELETE SET NULL`** (the only foreign key with a delete action: deleting a `DRAFT` daily log clears the proposal instead of being refused); index `ix_incident_draft_daily_log` |
| `root_cause`, `witnesses`, `medical_treatment` | `text` | null | **V14.** The AR2 fields, required by *Send to supervisor* and by signing for `HIGH` / `CRITICAL` (checked by the service) |
| `authority_notified` | `boolean` | null | **V14.** Idem |
| `status` | `varchar(20)` | NN | no default; `ck_incident_draft_status` (V14): `MANAGER_REVIEW`, `PENDING_REVIEW`, `NEEDS_MANUAL_INPUT`, `ACCEPTED`, `REJECTED`, `DISCARDED`; index `ix_incident_draft_status` (V8, queues) |
| `manual_input_reason` | `varchar(30)` | null | **V8.** `ck_incident_draft_manual_input_reason`: `PROVIDER_UNAVAILABLE`, `RATE_LIMITED`, `TIMEOUT`, `INVALID_OUTPUT`, `INCOMPLETE_OUTPUT`, `UNKNOWN_CREW`, `NO_INCIDENT_DETECTED` (Java enum `ManualInputReason`). Since V14 recorded at creation and kept for the life of the draft |
| `created_by` | `bigint` | NN | `fk_incident_draft_created_by` → `app_user(id)`; index `ix_incident_draft_created_by` |
| `submitted_by` | `bigint` | null | **V14.** The site manager who sent it; `fk_incident_draft_submitted_by` → `app_user(id)`; index `ix_incident_draft_submitted_by` |
| `submitted_at` | `timestamptz` | null | **V14.** |
| `reviewed_by` | `bigint` | null | Who closed it: the supervisor (`ACCEPTED` / `REJECTED`) or the site manager (`DISCARDED`). `fk_incident_draft_reviewed_by` → `app_user(id)`; index `ix_incident_draft_reviewed_by` |
| `incident_id` | `bigint` | null | `fk_incident_draft_incident` → `incident(id)`; `uk_incident_draft_incident` (also serves as its index) |
| `created_at` | `timestamptz` | NN | default `now()` |
| `reviewed_at` | `timestamptz` | null | |

Also `ck_incident_draft_review`, `ck_incident_draft_incident`, `ck_incident_draft_manual_input`
(V14: only `NEEDS_MANUAL_INPUT` requires a reason; every other status may keep the AI's reason)
and `ck_incident_draft_submitted` (V14). See [Integrity rules](#integrity-rules-in-the-database).

**Backfill (V14).** Rows written before V14 were in the supervisor's hands from the start, so
`submitted_by` / `submitted_at` are set to `created_by` / `created_at`; the `ai_*` columns get the
current values (the closest record of the proposal; earlier corrections are in `domain_action`);
an `ACCEPTED` draft gets the incident fields of the incident it created.

### `ai_request_usage` (V8) — AI request cap

One row per user and day: how many shift notes the user sent to the extractor that day.

| Column | Type | Null | Notes |
|---|---|---|---|
| `user_id` | `bigint` | NN | PK (with `usage_date`); `fk_ai_request_usage_user` → `app_user(id)`; covered by the primary key (leading column) |
| `usage_date` | `date` | NN | PK; the day in the sites' time zone (`sitelog.time-zone`, Europe/Zagreb), not the server's |
| `request_count` | `integer` | NN | `ck_ai_request_usage_count`: `> 0` |

- **Written by one statement**, in its own short transaction, **before** the call to the model
  (`AiRequestUsageRepository.incrementAndGet`):

  ```sql
  INSERT INTO ai_request_usage (user_id, usage_date, request_count)
  VALUES (:userId, :day, 1)
  ON CONFLICT (user_id, usage_date)
  DO UPDATE SET request_count = ai_request_usage.request_count + 1
  RETURNING request_count
  ```

  The upsert locks the row until the transaction ends, so two concurrent requests of one user are
  counted one after the other and the limit cannot be passed. If the returned value is over the
  limit, the service throws, the transaction rolls back (the increment is undone) and the caller
  gets 429.
- **No JPA entity:** JPA cannot express an upsert that returns the new value; `JdbcClient` joins
  the Spring transaction, so the rollback covers it.
- Rows are never deleted by the application; one row per active user per day is a negligible
  amount of data.

### `notification` (V6) — in-app notifications

| Column | Type | Null | Notes |
|---|---|---|---|
| `id` | `bigint` identity | NN | PK |
| `recipient_id` | `bigint` | NN | `fk_notification_recipient` → `app_user(id)`; covered by `ix_notification_recipient_read` (leading column) |
| `type` | `varchar(40)` | NN | `ck_notification_type`: `CORRECTIVE_ACTION_OVERDUE`, `DAILY_LOG_UNSIGNED`, `REOPEN_REQUESTED`, `HIGH_SEVERITY_INCIDENT`, `AI_DRAFT_CREATED` (V10, no longer written), `AI_DRAFT_SUBMITTED` (V14), `CORRECTIVE_ACTION_ASSIGNED`, `INCIDENT_REPORTED` (V15) (Java enum `NotificationType`) |
| `title` | `varchar(200)` | NN | `ck_notification_title`: `title ~ '\S'` (V9) |
| `body` | `varchar(1000)` | null | |
| `link` | `varchar(500)` | null | `ck_notification_link_relative`: `link IS NULL OR (link LIKE '/%' AND link NOT LIKE '//%')` |
| `created_at` | `timestamptz` | NN | default `now()` |
| `read_at` | `timestamptz` | null | `NULL` while unread; set once when the recipient marks it as read |
| `body_key` | `varchar(100)` | null | **V7.** Message key of the body, e.g. `notification.body.REOPEN_REQUESTED`; rendered in the reader's language |
| `body_args` | `varchar(1000)` | null | **V7.** Arguments of `body_key`, separated by the ASCII unit separator (U+001F), which the application removes from the values (`MessageArgsConverter`). `ck_notification_body_args`: `body_args IS NULL OR body_key IS NOT NULL` |

- **Relative link only.** The check accepts an application path such as `/daily-logs/42` and
  rejects an absolute URL (`https://...`) and a protocol-relative one (`//host/...`). The
  application checks the same thing again before redirecting (`NotificationController.open` uses
  `SafeRedirects.isLocalPath`), so opening a notification never sends the user to another site.
- **Only the recipient sees it.** Every service query filters by the current user
  (`findByIdAndRecipient_Id`); another user's notification id answers 404.
- **Index `ix_notification_recipient_read (recipient_id, read_at)`** serves the two queries the
  layout runs on every page: the unread counter and the newest unread items for the bell
  (`recipient_id = ? AND read_at IS NULL`). Its leading column also covers the foreign key.
- **Message key, not text (decision of 2026-11-08, columns added in V7).** Notifications created
  by the application store `title` = `notification.type.<TYPE>` (a key) and `body_key` +
  `body_args`; the old free-text `body` stays for rows created before V7. V6 stays as committed.
- **Producers.** `NotificationPublisher` inserts `REOPEN_REQUESTED`, `AI_DRAFT_SUBMITTED`,
  `HIGH_SEVERITY_INCIDENT` and `INCIDENT_REPORTED` rows for the active safety supervisors (the
  last two without the user who caused the event) and `CORRECTIVE_ACTION_ASSIGNED` for the
  assignee; the scheduled jobs insert `CORRECTIVE_ACTION_OVERDUE` (supervisors and assignee) and
  `DAILY_LOG_UNSIGNED` (site manager). `AI_DRAFT_CREATED` rows exist only from before V14
  ([Architecture — Notifications](./overview.md#14-notifications)).
- **De-duplication of the reminder.** The unsigned log job reads `(recipient_id, link)` of the
  `DAILY_LOG_UNSIGNED` rows created since midnight (Zagreb time) in one query and skips those;
  there is no unique constraint for it.

### `domain_action` (V7) — recorded domain actions

One row per call of a service method annotated with `@AuditedAction`
([Architecture — Domain action aspect](./overview.md#13-domain-action-aspect)).

| Column | Type | Null | Notes |
|---|---|---|---|
| `id` | `bigint` identity | NN | PK |
| `action` | `varchar(40)` | NN | `ck_domain_action_action`: the 21 values of `DomainActionType` (`LOG_SIGNED_OFF`, `LOG_REOPEN_REQUESTED`, `LOG_REOPEN_APPROVED`, `LOG_REOPEN_REJECTED`, `INCIDENT_REPORTED`, `INCIDENT_UPDATED`, `INCIDENT_REVIEW_STARTED`, `INCIDENT_SIGNED_OFF`, `INCIDENT_CLOSED`, `INCIDENT_DELETED`, `CORRECTIVE_ACTION_ADDED`, `CORRECTIVE_ACTION_UPDATED`, `CORRECTIVE_ACTION_DONE`, `CORRECTIVE_ACTION_DELETED`; V10: `INCIDENT_CREATED_FROM_DRAFT`, `INCIDENT_DRAFT_UPDATED`, `INCIDENT_DRAFT_REJECTED`, `INCIDENT_DRAFT_ACCEPTED`; V13: `CORRECTIVE_ACTION_OVERDUE`; V14: `INCIDENT_DRAFT_SUBMITTED`, `INCIDENT_DRAFT_DISCARDED`) |
| `entity_type` | `varchar(30)` | NN | `ck_domain_action_entity_type`: `DAILY_LOG`, `INCIDENT`, `INCIDENT_DRAFT` (V10) (corrective actions are recorded on their incident) |
| `entity_id` | `bigint` | null | **no foreign key on purpose**: the target table depends on `entity_type`, and the record of an action must outlive its target (a deleted incident) |
| `actor_id` | `bigint` | null | `fk_domain_action_actor` → `app_user(id)`; index `ix_domain_action_actor`; null for a call without a signed-in user and for the rows of the overdue job (shown as *System*) |
| `actor_email` | `varchar(255)` | null | kept as text, so the row stays readable if the user changes |
| `occurred_at` | `timestamptz` | NN | default `now()` |
| `outcome` | `varchar(10)` | NN | `ck_domain_action_outcome`: `SUCCESS`, `REJECTED`, `DENIED`, `FAILED` |
| `duration_ms` | `integer` | NN | default 0; `ck_domain_action_duration`: `>= 0` |
| `detail` | `varchar(500)` | null | message key of a business refusal or the exception class; null on a user's successful action; `corrective_action=<id>` on the rows of the overdue job; never a message with data |

- Index `ix_domain_action_entity (entity_type, entity_id, occurred_at)` serves the timeline of
  one record (incident detail, daily log history), oldest first.
- **Append-only:** `trg_domain_action_append_only` (`BEFORE UPDATE OR DELETE`, row) and
  `trg_domain_action_no_truncate` (`BEFORE TRUNCATE`, statement) call the same
  `audit_append_only_guard()` as the Envers tables ([Append-only](#append-only-v5)).

### `shedlock` (V12) — scheduled job locks

Written only by ShedLock's `JdbcTemplateLockProvider`; no JPA entity. Names and types are the
provider's official PostgreSQL DDL and must stay as they are.

| Column | Type | Null | Notes |
|---|---|---|---|
| `name` | `varchar(64)` | NN | PK; the lock name of `@SchedulerLock`: `overdue-corrective-actions`, `unsigned-daily-logs` |
| `lock_until` | `timestamp` | NN | locked until this moment: now + `lockAtMostFor` (10 min) while the job runs, `locked_at` + `lockAtLeastFor` (1 min) after it finished |
| `locked_at` | `timestamp` | NN | when the current or last run took the lock |
| `locked_by` | `varchar(255)` | NN | host name of the instance that took it |

The provider uses the database clock (`usingDbTime()`), so the two timestamps are UTC values from
PostgreSQL, not from the application servers. An instance takes the lock with
`UPDATE ... WHERE name = ? AND lock_until <= now()` (or an `INSERT` the first time); 0 rows means
another instance holds it and the run is skipped.

### Audit tables (V3, append-only since V5)

`revinfo`, `daily_log_aud`, `work_entry_aud`, `crew_assignment_aud`: described in
[Audit tables (Envers)](#audit-tables-envers).

## Indexes for the compliance report (V11)

The compliance report ([Architecture — AR3](./overview.md#16-ar3-compliance-report)) filters by a
period (30 days by default, at most 366) and optionally by one site. Before V11 `incident` had only
`(site_id)` and `daily_log` only `(site_id, log_date)`: for one site every incident of the site was
read and the period applied as a row filter; for every site `incident` and `daily_log` were read
in full (sequential scan).

| Index | Columns | Serves |
|---|---|---|
| `ix_incident_site_occurred_at` | `incident (site_id, occurred_at)` | One site and a period: equality on `site_id`, then the range on `occurred_at`. Also the incident list of a site and the foreign key. |
| `ix_incident_occurred_at` | `incident (occurred_at)` | Every site and a period: the composite index above cannot serve a range on its second column. |
| `ix_daily_log_log_date` | `daily_log (log_date)` | Daily log counters of every site for a period; one site keeps using `uk_daily_log_site_date`. |

- **Dropped:** `ix_incident_site (site_id)` (V3). `site_id` is the leading column of
  `ix_incident_site_occurred_at`, which serves every query the old index served; keeping both
  only costs writes and space.
- **Evaluated and rejected:** `corrective_action (incident_id, status, due_date) INCLUDE
  (completed_at, id)`. The join already uses `ix_corrective_action_incident` (about three actions
  per incident); the covering index gave an index-only scan but no measurable gain on the dataset,
  and it did not change the plan of the all-sites query.

The incident and corrective action queries of the report are written once for one site and once
for every site, so the site index is used even under a generic plan. Plans and numbers before and
after: [Performance — section 2](../performance.md#2-composite-index-for-the-compliance-report).

## Indexes for the overdue job (V13)

The nightly job runs one statement:

```sql
UPDATE corrective_action SET status = 'OVERDUE'
WHERE status = 'OPEN' AND due_date < :today
RETURNING id;
```

`ix_corrective_action_open_due ON corrective_action (due_date) WHERE status = 'OPEN'` holds only
the open actions, so it stays small while `DONE` actions accumulate, and only inserts of open
actions and status changes maintain it. Measured with `EXPLAIN (ANALYZE, BUFFERS)` on the
measurement dataset (`scripts/perf`, 150 000 corrective actions, 429 `OPEN`, 368 of them past
due):

| | Plan | Pages read | Scan time | Whole `UPDATE` |
|---|---|---|---|---|
| Without the index | Seq Scan on `corrective_action` | 2 000 | ~13–15 ms | 15–20 ms |
| With the index | Index Scan on `ix_corrective_action_open_due` | 17 | ~0.1–0.25 ms | 4–7 ms (writing the 368 rows) |

Index size: 16 kB against 16 MB of table. Without it the job's cost grows with the whole history;
with it, with the open actions only.

## Integrity rules in the database

The service validates first and returns a field-level error; these constraints guarantee that
no code path (a bug, a new endpoint, manual SQL) can store data that breaks the rule. A
violation raises SQLSTATE `23514` (check), `23505` (unique) or `23503` (foreign key).

| Rule | Constraint | Definition |
|---|---|---|
| Enumerations match the Java enums | `ck_role_name`, `ck_daily_log_status`, `ck_daily_log_weather`, `ck_incident_severity`, `ck_incident_category`, `ck_incident_status`, `ck_corrective_action_status`, `ck_log_reopen_request_status`, `ck_incident_draft_severity`, `ck_incident_draft_category`, `ck_incident_draft_ai_severity`, `ck_incident_draft_ai_category`, `ck_incident_draft_status`, `ck_incident_draft_manual_input_reason`, `ck_app_user_language`, `ck_notification_type`, `ck_domain_action_action`, `ck_domain_action_entity_type`, `ck_domain_action_outcome` | `column IN (...)`. A `CHECK` passes on `NULL`, so nullable columns (`weather`, draft `severity`/`category`) accept `NULL`. |
| Hours worked between 0 and 24 | `ck_crew_assignment_hours` | `hours_worked > 0 AND hours_worked <= 24` (0 itself is rejected) on a `numeric(4,2)` column. |
| At least one worker | `ck_crew_assignment_workers` | `worker_count > 0` |
| One log per site and day | `uk_daily_log_site_date` | `UNIQUE (site_id, log_date)` |
| A crew once per work entry | `uk_crew_assignment_entry_crew` | `UNIQUE (work_entry_id, crew_id)` |
| Signed-off log records who and when | `ck_daily_log_signed_off` | `status <> 'SIGNED_OFF' OR (signed_off_by IS NOT NULL AND signed_off_at IS NOT NULL)` |
| `HIGH`/`CRITICAL` fields before sign-off (AR2) | `ck_incident_severity_fields` | `severity IN ('LOW','MEDIUM') OR status IN ('REPORTED','UNDER_REVIEW') OR (root_cause, witnesses, medical_treatment each contain a non-whitespace character (`coalesce(x ~ '\S', false)`, V9) AND authority_notified IS NOT NULL)`. A `HIGH`/`CRITICAL` incident can be saved incomplete while `REPORTED`/`UNDER_REVIEW`, but cannot reach `SIGNED_OFF` or `CLOSED` without the four fields. Whitespace-only text counts as missing. |
| Signed-off incident records who and when | `ck_incident_signed_off` | `status IN ('REPORTED','UNDER_REVIEW') OR (signed_off_by IS NOT NULL AND signed_off_at IS NOT NULL)`, so it also holds for `CLOSED`. |
| Reopen decision is consistent | `ck_log_reopen_request_decision` | `PENDING` ⇒ `approved_by` and `decided_at` are `NULL`; `APPROVED`/`REJECTED` ⇒ both are set. |
| Reopen needs a reason | `ck_log_reopen_request_reason` | `reason ~ '\S'` (V9) |
| A rejection says why (V7) | `ck_log_reopen_request_decision_note` | `PENDING` ⇒ `decision_note IS NULL`; `APPROVED` ⇒ any; `REJECTED` ⇒ at least one non-whitespace character (V9). |
| One open reopen request per log | `uk_log_reopen_request_pending` | Partial unique index `ON log_reopen_request (daily_log_id) WHERE status = 'PENDING'`. Any number of `APPROVED`/`REJECTED` requests per log; a second `PENDING` one fails with `23505`. |
| Completion time only when done | `ck_corrective_action_completed` | `(status = 'DONE') = (completed_at IS NOT NULL)` |
| A done action says what was done (V15) | `ck_corrective_action_completion_note`, `ck_corrective_action_completion_note_text`, `ck_corrective_action_completed_by` | `(status = 'DONE') = (completion_note IS NOT NULL)`; `completion_note ~ '\S'`; `completed_by IS NULL OR status = 'DONE'` |
| Closed draft records who closed it | `ck_incident_draft_review` (V14) | `status IN ('MANAGER_REVIEW','PENDING_REVIEW','NEEDS_MANUAL_INPUT') OR (reviewed_by IS NOT NULL AND reviewed_at IS NOT NULL)` — the supervisor for `ACCEPTED` / `REJECTED`, the site manager for `DISCARDED` |
| Only an accepted draft points to an incident | `ck_incident_draft_incident` + `uk_incident_draft_incident` | `(status = 'ACCEPTED') = (incident_id IS NOT NULL)`; one draft per incident at most. |
| A draft that needs manual input says why (V8, relaxed in V14) | `ck_incident_draft_manual_input` | `status <> 'NEEDS_MANUAL_INPUT' OR manual_input_reason IS NOT NULL` (other statuses may keep the AI's reason) |
| Sent ⇔ it reached the supervisor (V14) | `ck_incident_draft_submitted` | `(submitted_by IS NULL) = (submitted_at IS NULL) AND (status IN ('MANAGER_REVIEW','DISCARDED')) = (submitted_by IS NULL)` |
| Draft title not blank (V14) | `ck_incident_draft_title` | `title ~ '\S'` |
| Daily log inside the site's period (V15) | triggers `trg_daily_log_site_period`, `trg_site_period` | see [Site period](#site-period-v15) |
| Draft has a shift note | `ck_incident_draft_shift_note` | `shift_note ~ '\S'` (V9) |
| AI request counter is positive (V8) | `ck_ai_request_usage_count` | `request_count > 0`; one row per user and day (`pk_ai_request_usage`). |
| Dates in order | `ck_site_dates`, `ck_work_entry_times`, `ck_log_reopen_request_dates` | end after start (site: `>=`; work entry: `>`); decision not before request. |
| Notification links stay inside the application | `ck_notification_link_relative` | `link IS NULL OR (link LIKE '/%' AND link NOT LIKE '//%')` |
| Notification has a title | `ck_notification_title` | `title ~ '\S'` (V9) |
| Body arguments only with a body key (V7) | `ck_notification_body_args` | `body_args IS NULL OR body_key IS NOT NULL` |
| Case-insensitive unique email | `ck_app_user_email_lower` + `uk_app_user_email` | `email = lower(email)` |

Not enforced by the database (service only): that `site.manager_id` is an active `SITE_MANAGER`,
who may sign off which severity, the order of incident and draft state transitions, the daily AI request limit itself (the table only counts), ownership of
a site, the site period rule for **incidents** (the day of a `timestamptz` depends on the
application's time zone, so it stays in `IncidentService`), the daily log rules confirmed on 2026-11-08 (log date not in the future, sign-off needs
at least one work entry, an inactive crew cannot be chosen for a new assignment) and the delete
rules of 2026-11-07 ([domain model](./domain-model.md#delete-rules)). The foreign keys without
cascade are the database backstop of the delete rules: a delete the service let through by mistake
still fails. For daily logs, only the transitions out of `SIGNED_OFF` are restricted by the database
(next section).

## Non-blank text (V9)

V3, V6 and V7 wrote "not blank" as `btrim(x) <> ''`. `btrim` with one argument removes only the
space character, so a value of tabs or line breaks (`E'\t\n'`) passed the check, while the
application (`@NotBlank`, `String.isBlank`) treats it as blank. Found by a test;
fixed by a new migration (V3, V6 and V7 stay as committed).

The rule is now a regular expression: `x ~ '\S'` is true when the text contains at least one
character that is not whitespace (`\S` = not space, tab, line feed, carriage return, vertical
tab, form feed).

| Constraint | Before | After (V9) |
|---|---|---|
| `ck_incident_severity_fields` | `nullif(btrim(root_cause), '') IS NOT NULL` (same for witnesses, medical treatment) | `coalesce(root_cause ~ '\S', false)` (same for the others) |
| `ck_log_reopen_request_reason` | `btrim(reason) <> ''` | `reason ~ '\S'` |
| `ck_log_reopen_request_decision_note` | `REJECTED` ⇒ `nullif(btrim(decision_note), '') IS NOT NULL` | `REJECTED` ⇒ `coalesce(decision_note ~ '\S', false)` |
| `ck_incident_draft_shift_note` | `btrim(shift_note) <> ''` | `shift_note ~ '\S'` |
| `ck_notification_title` | `btrim(title) <> ''` | `title ~ '\S'` |

- **Same names.** Each constraint is dropped and added again in the migration's single
  transaction, so the error mapping, tests and this page keep referring to the same names.
- **`coalesce(..., false)` for nullable columns.** A `CHECK` passes when its expression is
  `NULL`; `NULL ~ '\S'` is `NULL`, so without `coalesce` a missing root cause would pass.
- **Data fix first.** Rows the new rules would refuse are not expected (the application refuses
  blank text, the seed has none), but the migration replaces such text with
  `[not recorded - whitespace-only value replaced by V9]` and moves a `HIGH` / `CRITICAL`
  incident past review with a whitespace-only field back to `UNDER_REVIEW` (instead of inventing a
  root cause), so it cannot fail half-way on a database that has one.

Tested in `NonBlankTextConstraintTests`: whitespace-only text refused by each constraint, real
text accepted, each AR2 field of a signed-off `HIGH` incident, the constraint names kept, and no
`CHECK` in the schema still using `btrim`.

## Site period (V15)

Found in end-to-end testing (week 16): the compliance report counts a site's expected days from
its period, and a log dated before the site's start date made the *All sites* report skip the
site and the site report show "0 expected days, 2 logs". The service now refuses such dates
(`DailyLogService`, `IncidentService`, `SiteService`; field error, 422 on the API); V15 adds the
database's second layer for daily logs, like the AR1 lock triggers of V3. Only `date` columns are
compared, so no time zone is involved.

| Trigger | Fires | Rule |
|---|---|---|
| `trg_daily_log_site_period` → `daily_log_site_period_guard()` | `BEFORE INSERT OR UPDATE OF log_date, site_id ON daily_log`, per row | `log_date` must be `>= site.start_date` and, when the site has an `end_date`, `<= end_date`. An `UPDATE` that changes neither column is not checked. MESSAGE `daily_log_outside_site_period`. |
| `trg_site_period` → `site_period_guard()` | `BEFORE UPDATE OF start_date, end_date ON site`, per row | A changed period must still contain every daily log of the site. Compared with the old row, so a rename (Hibernate writes every column) is not checked. MESSAGE `site_period_excludes_daily_logs`. |

Both raise **SQLSTATE `23514`** (`check_violation`), like a `CHECK`, with a `DETAIL` and a `HINT`.
**Rows written before V15 are not re-checked**: an old out-of-period log can still be signed off;
it is fixed by widening the site period (the trigger accepts that) or by correcting the log date.

## Locked daily logs

Advanced requirement 1, second layer. The service rejects edits of a `SIGNED_OFF` log first
(domain exception → 409); the V3 triggers reject whatever reaches the database anyway. Every
violation raises **SQLSTATE `P0001`** (`raise_exception`) with **MESSAGE `daily_log_locked`**
(plus a `DETAIL` with the log id and operation and a `HINT`), which the application maps to its
domain exception (HTTP 409).

### Trigger on `daily_log`

`trg_daily_log_lock`: `BEFORE UPDATE OR DELETE ... FOR EACH ROW EXECUTE FUNCTION daily_log_lock_guard()`.
The decision depends on the **old** status of the row:

| `OLD.status` | `UPDATE` | `DELETE` |
|---|---|---|
| `DRAFT` | Allowed, any column (this includes the sign-off `DRAFT → SIGNED_OFF`). | Allowed by the trigger (child rows still block it through their foreign keys). |
| `REOPENED` | Allowed, any column (includes the re-sign-off `REOPENED → SIGNED_OFF`). | Allowed by the trigger (same note). |
| `SIGNED_OFF` | **Only the reopen**: `NEW.status = 'REOPENED'` **and** `NEW.revision = OLD.revision + 1` **and** `site_id`, `log_date`, `weather`, `notes` unchanged (`IS NOT DISTINCT FROM` for the nullable ones). `version`, `signed_off_by` and `signed_off_at` may change in the same statement. Anything else fails: content edits, a reopen without `revision + 1`, a reopen that also edits content, `SIGNED_OFF → DRAFT`, and a version-only update. | **Rejected.** |

A version-only update is rejected on purpose: `OPTIMISTIC_FORCE_INCREMENT` is only issued when a
child changes, and the children of a signed-off log are locked as well, so a legitimate code
path never needs it.

### Triggers on the children

| Trigger | Fires | Rule |
|---|---|---|
| `trg_work_entry_lock` → `work_entry_lock_guard()` | `BEFORE INSERT OR UPDATE OR DELETE`, per row | Fails if the parent `daily_log` is `SIGNED_OFF`. On `UPDATE` both the old and the new `daily_log_id` are checked, so an entry cannot be moved into or out of a signed-off log. |
| `trg_crew_assignment_lock` → `crew_assignment_lock_guard()` | `BEFORE INSERT OR UPDATE OR DELETE`, per row | Same rule; the parent log is found through `work_entry`. Old and new `work_entry_id` are checked on `UPDATE`. |

Both call `assert_daily_log_editable(p_daily_log_id)`, which reads the parent's `status` and
raises `daily_log_locked` when it is `SIGNED_OFF`. A missing parent (status `NULL`) is not
reported by the function; the foreign key reports it. In `DRAFT` and `REOPENED` all three
operations are allowed.

### Why the trigger does not lock the parent row (`FOR SHARE`)

`assert_daily_log_editable` uses a plain `SELECT`, not `SELECT ... FOR SHARE`. Concurrency on the
aggregate is handled by the optimistic lock: the service loads the `daily_log` with
`OPTIMISTIC_FORCE_INCREMENT`, so every transaction that changes a child also runs
`UPDATE daily_log SET version = version + 1 WHERE id = ? AND version = ?` at commit. A
`FOR SHARE` lock taken by the child trigger would then be upgraded to a row lock by that
`UPDATE` in the same transaction; two concurrent editors of the same log would each hold the
share lock and wait for the other — a deadlock. Without `FOR SHARE`, the concurrent case is
resolved by the version check: the loser updates 0 rows and gets a 409 (sequence in the
[architecture overview, section 6.2](./overview.md#62-signing-off-a-daily-log-and-two-users-at-the-same-time)).
The trigger catches every change made after the sign-off has committed.

Tested in `DailyLogLockTriggerTests` (every rejected case, the allowed reopen, and re-sign-off
locking again) and in the V4 seed itself, which has to sign off logs only after their children
are inserted.

## Audit tables (Envers)

Hibernate Envers records the history of `DailyLog`, `WorkEntry` and `CrewAssignment`
([ADR-0003](../adr/0003-reopen-audit-trail.md)). The tables are written by hand in V3 so that
`ddl-auto=validate` checks them like every other table. Names and types follow the Envers
defaults of the Hibernate version in use (7.4): table = entity table + `_aud`, revision column
`rev`, revision type `revtype`, all lower-cased by the physical naming strategy.

### `revinfo` — custom revision entity

| Column | Type | Null | Notes |
|---|---|---|---|
| `rev` | `bigint` identity | NN | PK (`@RevisionNumber`, `Long`) |
| `revtstmp` | `bigint` | NN | epoch milliseconds (`@RevisionTimestamp long`) |
| `username` | `varchar(255)` | null | email of the authenticated user, filled by the `RevisionListener` |

One row per transaction that changed audited data.

### `daily_log_aud`, `work_entry_aud`, `crew_assignment_aud`

- **Primary key `(id, rev)`** (`pk_*_aud`) and **`fk_*_aud_rev`** → `revinfo(rev)`.
- **`revtype smallint`**, nullable: `0` = add, `1` = modify, `2` = delete. Envers maps it as
  `TINYINT`, which PostgreSQL does not have; Hibernate's PostgreSQL dialect uses `smallint`.
- **The audited columns** of the entity table, with the same types but **all nullable**: Envers
  writes a delete row with only `id`, `rev` and `revtype`.
- **No `version` column**: the `@Version` field is not audited
  (`do_not_audit_optimistic_locking_field` defaults to `true`).
- **No foreign keys to the domain tables**, so the history survives when the audited row or a
  row it references is deleted.
- Indexes: `ix_daily_log_aud_rev`, `ix_work_entry_aud_rev`, `ix_work_entry_aud_daily_log`,
  `ix_crew_assignment_aud_rev`, `ix_crew_assignment_aud_work_entry` ("changes in one revision" and
  "history of one log"). History of one row uses the primary key (`id` leading).

| Table | Audited columns |
|---|---|
| `daily_log_aud` | `site_id`, `log_date`, `status`, `revision`, `weather`, `notes`, `signed_off_by`, `signed_off_at` |
| `work_entry_aud` | `daily_log_id`, `description`, `location`, `start_time`, `end_time` |
| `crew_assignment_aud` | `work_entry_id`, `crew_id`, `hours_worked` (`numeric(4,2)`), `worker_count`, `task` |

### Append-only (V5)

The audit trail is the evidence for a reopen; if its rows could be rewritten, the history of a
reopen could be erased. V5 adds, on each of the four tables:

- a row trigger `trg_<table>_append_only`: `BEFORE UPDATE OR DELETE ... FOR EACH ROW`;
- a statement trigger `trg_<table>_no_truncate`: `BEFORE TRUNCATE ... FOR EACH STATEMENT`.
  `TRUNCATE` does not fire row triggers, so it needs its own trigger; this also covers
  `TRUNCATE revinfo CASCADE`.

All of them call `audit_append_only_guard()`, which raises **SQLSTATE `P0001`** with
**MESSAGE `audit_append_only`** (same convention as `daily_log_locked`). `INSERT` stays allowed.

Consequences for the Envers configuration:

- **`DefaultAuditStrategy` only** (the default). It only inserts audit rows and never updates
  them, so it works with the triggers.
- **`ValidityAuditStrategy` is rejected**: it `UPDATE`s the previous audit row to set its end
  revision (`REVEND`), which the triggers block. `hibernate.envers.audit_strategy` stays at its
  default.
- **`revinfo` is written once.** The `RevisionListener` must fill `username` in
  `newRevision()`, before the row is inserted; a later update of the revision row is rejected.

Limit: the triggers stop application code and ordinary SQL, not a database administrator. The
table owner can still `ALTER TABLE ... DISABLE TRIGGER` or drop the table, and a superuser can
bypass triggers with `session_replication_role = replica`.

Tested in `AuditAppendOnlyTriggerTests` (insert allowed; update, delete and truncate rejected on
each table; rewriting a revision's author, deleting a revision and `TRUNCATE ... CASCADE` rejected).

V7 attaches the same guard function to `domain_action` ([table reference](#domain_action-v7--recorded-domain-actions)).

## Demo data (V4)

`V4__seed_demo_data.sql` inserts a small, consistent data set. Rows are linked through natural
keys (email, site code, crew name, site + date, description), not hard-coded ids. Dates are fixed
(October/November 2026) so tests do not depend on the current date.

**Users** — all with the demo password `SiteLog-demo-2026` (BCrypt, strength 10). The password
is only valid for these `@sitelog.test` demo accounts.

| Email | Role | Sites |
|---|---|---|
| `admin@sitelog.test` | `ADMIN` | — |
| `manager@sitelog.test` | `SITE_MANAGER` | `ZG-01`, `ZG-02` |
| `manager.split@sitelog.test` | `SITE_MANAGER` | `ST-01` |
| `supervisor@sitelog.test` | `SAFETY_SUPERVISOR` | — |
| `inspector@sitelog.test` | `INSPECTOR` | — |

The second site manager exists to demonstrate the "own sites only" rule: `manager@sitelog.test`
must be able to edit logs of `ZG-01`/`ZG-02` and be refused on `ST-01`, and the other way round.

**Content and the states it covers**

| Data | What is there |
|---|---|
| Sites | 3: `ZG-01`, `ZG-02` (Zagreb), `ST-01` (Split, with an end date). |
| Crews | 6, one inactive (`Perić Plumbing`). |
| Daily logs | 8 with 9 work entries and 11 crew assignments: 4 `SIGNED_OFF`, 1 `REOPENED` (`ZG-01`, 2026-10-28, `revision` 1), 3 `DRAFT`. |
| Reopen requests | 3: `APPROVED` (the reopened log), `REJECTED` (log stays signed off), `PENDING` (`ST-01`, waiting for the supervisor). |
| Incidents | 6, every severity and every status: `LOW`/`REPORTED`, `MEDIUM`/`UNDER_REVIEW`, `HIGH`/`SIGNED_OFF` (all four extra fields), `CRITICAL`/`CLOSED`, `HIGH`/`UNDER_REVIEW` with the extra fields still incomplete, `LOW`/`SIGNED_OFF` signed by a site manager. Two are not linked to a daily log. |
| Affected crews | 7 incident–crew links. |
| Corrective actions | 6: `OPEN`, `DONE`, `OVERDUE`; one without an assignee. |
| AI drafts | 3: `ACCEPTED` (linked to the `LOW` slip incident), `PENDING_REVIEW`, `NEEDS_MANUAL_INPUT` (severity and category `NULL`; V8 sets its `manual_input_reason` to `INCOMPLETE_OUTPUT`). V14 marks all three as sent by their author, so the two open ones are in the supervisor's queue. |

Signed-off logs are inserted as `DRAFT`, filled with children, and only then updated to
`SIGNED_OFF`; the reopened log goes `SIGNED_OFF → REOPENED` with `revision + 1`. The seed therefore
passes through the same lock triggers as the application.

The seed is plain SQL run by Flyway, not by Hibernate, so it creates **no Envers revisions**
(`revinfo` and `*_aud` are empty after V4).

**Runs in every environment, including production.** The deployed instance must have the demo
accounts for the evaluation and the defence, and a single migration location keeps local,
test and production schemas identical (the Testcontainers tests run against the same seed that
is deployed). The cost: the deployed application has accounts with a published password, which is
acceptable only because it holds demo data and the accounts use the reserved `.test` domain.

Tested in `DemoSeedDataTests` (an active account per role with the documented password, the sites,
logs in every status with work and crews, the reopened log with its approved request, incidents
covering every severity and status, the AI draft waiting for review).
