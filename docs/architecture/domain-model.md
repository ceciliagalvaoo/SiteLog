---
title: Domain model
sidebar_position: 1
description: Entities, relations, business rules, delete rules, roles and state machines of SiteLog.
---

# Domain model

This page is the logical model; the physical schema (every column, constraint, index and
trigger) is in [Database schema](./database.md), and the migrations win if the two disagree. The
reasoning behind the mapping is in [ADR-0001](../adr/0001-persistence-model.md).

Entities in the code (`hr.algebra.sitelog.<feature>.domain`): `Site`, `Crew`, `AppUser`, `Role`,
`DailyLog`, `WorkEntry`, `CrewAssignment`, `LogReopenRequest`, `Incident`, `CorrectiveAction`,
`Notification`, `DomainAction` (`audit.domain`), `IncidentDraft` (`ai.domain`), plus
the Envers revision entity `AuditRevision` (`common.audit`). The AI request counter
`ai_request_usage` is a table without entity (written by one SQL upsert).

## Aggregates

| Aggregate root | Owns (cascade, orphan removal) | References (no cascade) |
|---|---|---|
| `DailyLog` | `WorkEntry` → `CrewAssignment` | `Site`, `Crew`, `AppUser` |
| `LogReopenRequest` | — | `DailyLog`, `AppUser` (requester, decider) |
| `Incident` | `CorrectiveAction` | `Site`, `Crew` (affected crews), `DailyLog` (optional), `AppUser` |
| `Site`, `Crew`, `AppUser` | — | `Role` (`AppUser`), `AppUser` (`Site.manager`) |
| `Notification` | — | `AppUser` (recipient) |
| `DomainAction` (append-only, written by the aspect) | — | `AppUser` (actor, optional); the target record by type + id, without foreign key |
| `IncidentDraft` (AI proposal, never an incident by itself) | — | `Site`, `AppUser` (author, sender, reviewer), `Incident` (only after acceptance), `DailyLog` (optional, plain id); affected crews by **name** |

`LogReopenRequest` is deliberately **not** cascaded from `DailyLog`: requests are history and must
not disappear with an edit of the log. A log that has a reopen request can therefore not be
deleted (see [Delete rules](#delete-rules)).

The assignment's chain *Site → DailyLog → WorkEntry → Crew* and *Site → Incident →
CorrectiveAction* is covered by these aggregates. `Site` is the parent in the UI and in the
REST URLs; `DailyLog` and `Incident` carry the `@Version` column and are the units that lock.

## Entity diagram — logs and incidents

Required relation types:

- **One-to-many:** `Site` → `DailyLog` → `WorkEntry`; `Site` → `Incident` → `CorrectiveAction`.
- **Many-to-many with an association entity carrying attributes:** `WorkEntry` ↔ `Crew`
  through `CrewAssignment` (`hours_worked`, `worker_count`, `task`).
- **Many-to-many without attributes:** `Incident` ↔ `Crew` (affected crews), plain join table.
- **Optional relations:** `Incident` → `DailyLog` (0..1), `CorrectiveAction` → `AppUser`
  assignee (0..1).

```mermaid
erDiagram
    SITE ||--o{ DAILY_LOG : "has"
    DAILY_LOG ||--o{ WORK_ENTRY : "contains"
    WORK_ENTRY ||--o{ CREW_ASSIGNMENT : "staffed by"
    CREW ||--o{ CREW_ASSIGNMENT : "assigned in"
    SITE ||--o{ INCIDENT : "has"
    INCIDENT ||--o{ CORRECTIVE_ACTION : "requires"
    INCIDENT ||--o{ INCIDENT_AFFECTED_CREW : "affects"
    CREW ||--o{ INCIDENT_AFFECTED_CREW : "affected by"
    DAILY_LOG |o--o{ INCIDENT : "optionally linked to"
    APP_USER |o--o{ CORRECTIVE_ACTION : "optional assignee"

    SITE {
        bigint id PK
        varchar code UK
        varchar name
        varchar address
        varchar description "nullable"
        date start_date
        date end_date "nullable"
        bigint manager_id FK "NOT NULL, AppUser with role SITE_MANAGER (service check)"
    }
    DAILY_LOG {
        bigint id PK
        bigint site_id FK
        date log_date "unique with site_id"
        varchar status "DRAFT, SIGNED_OFF, REOPENED"
        int revision "default 0, incremented on each approved reopen"
        varchar weather "nullable: SUNNY, CLOUDY, RAIN, SNOW, WIND, FOG"
        text notes "nullable"
        bigint signed_off_by FK "AppUser, nullable"
        timestamptz signed_off_at "nullable"
        bigint version "optimistic lock (@Version)"
    }
    WORK_ENTRY {
        bigint id PK
        bigint daily_log_id FK
        varchar description
        varchar location "nullable"
        time start_time "nullable"
        time end_time "nullable, after start_time"
    }
    CREW_ASSIGNMENT {
        bigint id PK
        bigint work_entry_id FK "unique with crew_id"
        bigint crew_id FK
        numeric hours_worked "numeric 4,2: greater than 0, at most 24"
        int worker_count "greater than 0"
        varchar task "nullable"
    }
    CREW {
        bigint id PK
        varchar name UK
        varchar company
        varchar trade
        boolean active
    }
    INCIDENT {
        bigint id PK
        bigint site_id FK
        bigint daily_log_id FK "nullable (optional relation)"
        timestamptz occurred_at
        varchar title
        text description
        varchar severity "LOW, MEDIUM, HIGH, CRITICAL"
        varchar category "fixed list of 10, ck_incident_category"
        varchar status "REPORTED, UNDER_REVIEW, SIGNED_OFF, CLOSED"
        text root_cause "nullable, required for HIGH, CRITICAL before sign-off"
        text witnesses "nullable, required for HIGH, CRITICAL before sign-off"
        text medical_treatment "nullable, required for HIGH, CRITICAL before sign-off"
        boolean authority_notified "nullable, required for HIGH, CRITICAL before sign-off"
        bigint reported_by FK "AppUser"
        bigint signed_off_by FK "AppUser, nullable"
        timestamptz signed_off_at "nullable"
        bigint version "optimistic lock (@Version)"
    }
    INCIDENT_AFFECTED_CREW {
        bigint incident_id PK, FK
        bigint crew_id PK, FK
    }
    CORRECTIVE_ACTION {
        bigint id PK
        bigint incident_id FK
        varchar description
        bigint assignee_id FK "AppUser, nullable (optional relation)"
        date due_date
        varchar status "OPEN, DONE, OVERDUE"
        timestamptz completed_at "nullable"
        varchar completion_note "V15: required exactly when DONE"
        bigint completed_by FK "V15: AppUser who marked it done, nullable"
    }
    APP_USER {
        bigint id PK
        varchar email UK "lower-case"
    }
```

## Entity diagram — users, reopen requests and AI drafts

```mermaid
erDiagram
    ROLE ||--o{ APP_USER : "granted to"
    APP_USER ||--o{ SITE : "manages"
    DAILY_LOG ||--o{ LOG_REOPEN_REQUEST : "reopened through"
    APP_USER ||--o{ LOG_REOPEN_REQUEST : "requests"
    APP_USER |o--o{ LOG_REOPEN_REQUEST : "decides"
    SITE ||--o{ INCIDENT_DRAFT : "for"
    APP_USER ||--o{ INCIDENT_DRAFT : "writes shift note"
    APP_USER |o--o{ INCIDENT_DRAFT : "sends (V14)"
    APP_USER |o--o{ INCIDENT_DRAFT : "closes (reviews or discards)"
    INCIDENT_DRAFT |o--o| INCIDENT : "becomes, after sign-off"
    APP_USER ||--o{ NOTIFICATION : "receives"
    APP_USER |o--o{ DOMAIN_ACTION : "performs"
    APP_USER ||--o{ AI_REQUEST_USAGE : "counted per day"

    ROLE {
        bigint id PK
        varchar name UK "ADMIN, SITE_MANAGER, SAFETY_SUPERVISOR, INSPECTOR"
    }
    APP_USER {
        bigint id PK
        varchar email UK "login name, stored lower-case"
        varchar password_hash "BCrypt"
        varchar full_name
        varchar preferred_language "en or hr, applied at login"
        boolean active "inactive users cannot log in"
        bigint role_id FK
    }
    LOG_REOPEN_REQUEST {
        bigint id PK
        bigint daily_log_id FK
        text reason "mandatory, not blank"
        bigint requested_by FK "AppUser"
        bigint approved_by FK "AppUser who decided (approve or reject), null while PENDING"
        timestamptz requested_at "default now()"
        timestamptz decided_at "nullable"
        varchar status "PENDING, APPROVED, REJECTED; at most one PENDING per log"
        text decision_note "V7: optional on approval, required on rejection"
    }
    INCIDENT_DRAFT {
        bigint id PK
        bigint site_id FK
        text shift_note "free text written by the site manager"
        varchar ai_severity "V14: the AI's original proposal, never updated"
        varchar ai_category "V14: AI original"
        text ai_affected_crews "V14: AI original, crew names"
        text ai_immediate_action "V14: AI original"
        text rationale "V8: the model's explanation"
        varchar severity "nullable, working value (starts as the AI's)"
        varchar category "nullable, working value"
        text affected_crews "nullable, crew names one per line"
        text immediate_action "nullable, working value"
        varchar title "V14: incident field, nullable while open"
        text description "V14: nullable while open"
        timestamptz occurred_at "V14: nullable while open"
        bigint daily_log_id FK "V14: optional, ON DELETE SET NULL"
        text root_cause "V14: AR2 field"
        text witnesses "V14: AR2 field"
        text medical_treatment "V14: AR2 field"
        boolean authority_notified "V14: AR2 field"
        varchar status "MANAGER_REVIEW, PENDING_REVIEW, NEEDS_MANUAL_INPUT, ACCEPTED, REJECTED, DISCARDED"
        varchar manual_input_reason "V8: why the AI answer was not usable; required for NEEDS_MANUAL_INPUT"
        bigint created_by FK "AppUser"
        bigint submitted_by FK "V14: site manager who sent it, null until sent"
        timestamptz submitted_at "V14: null until sent"
        bigint reviewed_by FK "AppUser who closed it (supervisor or, for DISCARDED, manager)"
        bigint incident_id FK "nullable, unique: set on acceptance"
        timestamptz created_at "default now()"
        timestamptz reviewed_at "nullable"
    }
    NOTIFICATION {
        bigint id PK
        bigint recipient_id FK "AppUser"
        varchar type "8 values, see Notifications (V6, V10, V14, V15)"
        varchar title "not blank"
        varchar body "nullable, free text of rows before V7"
        varchar body_key "V7: message key of the body"
        varchar body_args "V7: arguments of body_key"
        varchar link "nullable, relative path only"
        timestamptz created_at "default now()"
        timestamptz read_at "null while unread"
    }
    DOMAIN_ACTION {
        bigint id PK
        varchar action "LOG_SIGNED_OFF, LOG_REOPEN_*, INCIDENT_*, CORRECTIVE_ACTION_*, INCIDENT_DRAFT_*"
        varchar entity_type "DAILY_LOG, INCIDENT or INCIDENT_DRAFT"
        bigint entity_id "no FK: survives a deleted target"
        bigint actor_id FK "AppUser, nullable"
        varchar actor_email "nullable"
        timestamptz occurred_at
        varchar outcome "SUCCESS, REJECTED, DENIED, FAILED"
        int duration_ms
        varchar detail "message key or exception class"
    }
    AI_REQUEST_USAGE {
        bigint user_id PK, FK
        date usage_date PK "sites' time zone"
        integer request_count "> 0, atomic upsert before each AI call"
    }
    SITE {
        bigint id PK
    }
    DAILY_LOG {
        bigint id PK
    }
    INCIDENT {
        bigint id PK
    }
```

Entities repeated with only `id` are fully described in the first diagram. `DOMAIN_ACTION` has
no relation line to `DAILY_LOG` or `INCIDENT` because `entity_id` has no foreign key.

### Mapping notes

- Every association is `FetchType.LAZY`, including `@ManyToOne` (whose JPA default is
  `EAGER`). Screens that need children load them with a fetch join or `@EntityGraph`.
- Every entity extends `BaseEntity` (`common.domain`): identity key, equality by class and id,
  constant `hashCode` per class, so an entity stays findable in a `Set` before and after it gets
  its id.
- **Child collections are ordered `Set`s, not `List`s.** `DailyLog.workEntries`
  (`@OrderBy("startTime ASC, id ASC")`), `WorkEntry.assignments` (`@OrderBy("id ASC")`),
  `Incident.correctiveActions` (`@OrderBy("dueDate ASC, id ASC")`) and `Incident.affectedCrews`
  (`@OrderBy("name ASC")`). The detail query join-fetches two levels at once; with `List`s
  ("bags") Hibernate either throws `MultipleBagFetchException` or repeats each work entry once
  per crew row. With `@OrderBy` Hibernate uses an ordered set, so the screen order is stable.
- Both sides of a parent–child relation are kept in sync by the parent
  (`DailyLog.addWorkEntry/removeWorkEntry`, `WorkEntry.addAssignment/removeAssignment`,
  `Incident.addCorrectiveAction/removeCorrectiveAction`); the getters return read-only views.
  Removing a child from the collection deletes it on flush (`orphanRemoval = true`).
- `CrewAssignment` is a full entity with its own `id` and a unique constraint on
  `(work_entry_id, crew_id)`, not a `@ManyToMany`, because it carries attributes.
- `Incident` ↔ `Crew` is a plain `@ManyToMany` over `incident_affected_crew`.
- `DailyLog.version` and `Incident.version` are `@Version` columns: a stale update fails
  and the API answers **409 Conflict**. Changing only a child (`WorkEntry`,
  `CrewAssignment`, `CorrectiveAction`) does not increment the root's version in Hibernate,
  so services that change a child load the root with `LockModeType.OPTIMISTIC_FORCE_INCREMENT`
  (see [ADR-0001](../adr/0001-persistence-model.md), decision 6).
- A signed-off log is protected in the database by triggers on `daily_log`, `work_entry` and
  `crew_assignment` (migration `V3`). The child triggers check the **parent** log's status:
  `INSERT`, `UPDATE` and `DELETE` on `work_entry` / `crew_assignment` fail when the owning
  `daily_log.status` is `SIGNED_OFF`, and are allowed in `DRAFT` and `REOPENED`. On a
  `SIGNED_OFF` `daily_log` row the only accepted change is the reopen (`REOPENED`,
  `revision` + 1, content unchanged); `DELETE` fails. Details in
  [Database schema](./database.md#locked-daily-logs).
- `DailyLog`, `WorkEntry` and `CrewAssignment` are `@Audited` (Envers). Their
  references to reference data (`Site`, `Crew`, `AppUser`) are
  `@Audited(targetAuditMode = NOT_AUDITED)`: the audit row keeps the foreign key value only.
- An `IncidentDraft` never writes to `incident` by itself; an `Incident` is created only
  when a supervisor accepts the draft (see [Incident draft](#incident-draft-ai-output)).
- `IncidentDraft.affectedCrewNames` is a `List<String>` stored in the text column
  `affected_crews` by `CrewNamesConverter` (one name per line), not a relation: the draft keeps
  what was proposed even if a crew is renamed or deactivated; the review form resolves the names
  to active crews (`crew.name` is unique). `IncidentDraft.incident` is a `@OneToOne(LAZY)` over the
  unique `incident_id`. Since V14 the draft keeps **two sets of values**: the AI's original
  proposal (`ai_severity`, `ai_category`, `ai_affected_crews`, `ai_immediate_action`, plus
  `rationale`), written once by `recordAiProposal` and never changed, and the working values
  (the same four fields plus the incident fields and the four AR2 fields) that the site manager
  and then the supervisor edit (`edit`). Screens show "AI proposed X → changed to Y" from the
  two sets. State changes go through `recordAiProposal`, `edit`, `submit`, `discard`,
  `refreshSupervisorStatus`, `markAccepted`, `markRejected`, which refuse a change in the wrong
  status (`requireWithManager`, `requireWithSupervisor`). `daily_log_id` is a plain id, not a
  relation: the draft only proposes the link.

## Business rules (confirmed 2026-11-08)

Checked by the services before anything is written; a field rule answers on the form field, a
workflow rule with a flash message.

| Rule | Where it is checked |
|---|---|
| A site is **Finished** when `end_date` is set and `end_date <= today`; otherwise it is **Active** (a future end date is only planned). There is no status column. | `SiteService.isFinished`, and the same condition in the `Active` / `Finished` filter query of the sites list (`SiteRepository.searchByStatusWithManager`). |
| A daily log's date cannot be in the future. | `DailyLogService` (field error on *Date*). |
| **Site period** (decided 14 Dec 2026): a daily log's date and an incident's day (in the sites' time zone) must lie within the site's period, on or after `start_date` and, when set, on or before `end_date`. A site's period cannot be changed so that an existing log or incident falls outside it. | `DailyLogService.checkDate`, `IncidentService.checkOccurredAt` (also for an incident created from an AI draft, and on *Send to supervisor*), `SiteService.requirePeriodCoversRecords` (field errors, 422 on the API); triggers `trg_daily_log_site_period` and `trg_site_period` (V15) for daily logs. |
| One daily log per site and day. | `DailyLogService`, backed by `uk_daily_log_site_date`. |
| Sign-off needs **at least one work entry**. | `DailyLogService.signOff` (flash error). |
| A signed-off log and its children are read-only. | `DailyLogRules.requireEditable`, backed by the V3 triggers. |
| The form must carry the version the user saw; a different version is a conflict (409). | `DailyLogRules.requireVersion`, plus `@Version` at commit. |
| An **inactive crew** is not offered and is rejected for a new crew row, but stays on the logs where it was already assigned (and stays selectable on that row when such a log is edited). | `CrewService.optionsIncluding`, `DailyLogAssembler.resolveCrew`. |
| A site's manager must be an active user with role `SITE_MANAGER`. | `SiteService` (field error on *Site manager*). |

"Today" is taken from one `Clock` bean in the sites' time zone (`sitelog.time-zone:
Europe/Zagreb`), not the server's (Render runs in UTC).

## Delete rules

Decided on 2026-11-07. Records that other records point to are kept, because logs and incidents are
evidence. The service checks first and answers with a flash message; the foreign keys (no
`ON DELETE CASCADE`) stop anything the service missed.

| Entity | Can be deleted when | Otherwise |
|---|---|---|
| `Site` | It has no daily logs, no incidents and no AI incident drafts. | Refused; the message asks to set an *End date* instead (the site then shows as Finished). |
| `DailyLog` | Its status is `DRAFT` and no incident or reopen request points to it. Its work entries and crew rows are deleted with it (cascade from the aggregate root). | Refused with a message. A `SIGNED_OFF` log is also blocked by the lock trigger. |
| `WorkEntry`, `CrewAssignment` | The parent log is editable (`DRAFT` or `REOPENED`). | Refused (log locked). |
| `Crew` | It is not used in any crew assignment and is not an affected crew of any incident. | Refused; the message suggests deactivating it (`active = false` removes it from the selection lists). |

## Notifications

`Notification` (V6) is an in-app message for one user, shown under the bell in the top bar
until it is read (`read_at` set): the bell shows the unread counter and the newest 10 unread, the
list page has *mark as read* / *mark all as read* / *open*; only the recipient sees or reads it.

| Type | Created when | Recipients | Producer |
|---|---|---|---|
| `REOPEN_REQUESTED` | A site manager requests a reopen | Every active `SAFETY_SUPERVISOR` | `LogReopenService.request` |
| `HIGH_SEVERITY_INCIDENT` | An incident is reported as `HIGH` / `CRITICAL`, raised to it by an edit, or created from an accepted `HIGH` / `CRITICAL` AI draft | Every active `SAFETY_SUPERVISOR` except the user who caused it | `IncidentService.report`, `update`, `createSignedOffFromDraft` |
| `INCIDENT_REPORTED` | A `LOW` / `MEDIUM` incident is reported (form or API) | Every active `SAFETY_SUPERVISOR` except the user who reported it | `IncidentService.report` (type added in V15) |
| `AI_DRAFT_SUBMITTED` | A site manager sends a reviewed AI draft to the supervisors (*Send to supervisor*) | Every active `SAFETY_SUPERVISOR` | `IncidentDraftReviewService.submit` (type added in V14) |
| `AI_DRAFT_CREATED` | **No longer sent** (legacy): before V14 the analysis of a shift note notified the supervisors at once. Kept so old notifications still render. | — | (type added in V10) |
| `CORRECTIVE_ACTION_ASSIGNED` | A corrective action is created with an assignee, or its assignee changes | The new assignee, unless they assigned it to themselves | `CorrectiveActionService.create`, `update` (type added in V15) |
| `CORRECTIVE_ACTION_OVERDUE` | The nightly job marks an `OPEN` action past its due date as `OVERDUE` | Every active `SAFETY_SUPERVISOR` and the action's assignee if active (once, also when the assignee is a supervisor) | `CorrectiveActionOverdueService.markOverdue` (job) |
| `DAILY_LOG_UNSIGNED` | The morning job finds a log of an earlier day still `DRAFT` or `REOPENED` | The site's manager, if active; at most once per log and day | `UnsignedDailyLogReminderService.remind` (job) |

**Decision (2026-11-08): store a message key and arguments, not finished text.** The title is
the key `notification.type.<TYPE>`, the body is `body_key` + `body_args` (V7), and both are
rendered in the reader's language, so the same notification reads correctly in English and
Croatian. V6 was not edited; V7 added the two columns.

## Decision — reopen audit trail (AR1)

Advanced requirement 1 asks for an audited reopen: while a log is `REOPENED`, each change must
record the value before and after, who changed it and when. `LOG_REOPEN_REQUEST` records the
reopen itself (reason, requester, approver), not the field changes. Two options:

**(a) Hibernate Envers.** `@Audited` on `DailyLog`, `WorkEntry` and `CrewAssignment`; Envers
writes `*_AUD` tables, and a custom `REVINFO` entity (with a `RevisionListener`) adds the user.

- Pros: little code; whole-entity history; queryable with `AuditReader`; standard and easy to
  name in the defence.
- Cons: audits every change, also in `DRAFT`, unless filtered; `*_AUD` tables still need
  Flyway migrations (`ddl-auto=validate`); "before/after" per field must be computed by
  comparing revisions; one more dependency.

**(b) Own table `DAILY_LOG_AUDIT`** (proposal, not in the diagrams above):

```text
DAILY_LOG_AUDIT (proposed)
  id            bigint PK
  daily_log_id  bigint FK -> DAILY_LOG
  revision      int        -- DAILY_LOG.revision at the time of the change
  entity        varchar    -- DAILY_LOG, WORK_ENTRY, CREW_ASSIGNMENT
  entity_id     bigint
  field         varchar
  old_value     text
  new_value     text
  changed_by    bigint FK -> APP_USER
  changed_at    timestamptz
```

- Pros: written only for edits in `REOPENED`; one row per field gives before/after directly;
  simple to show on screen and in the report; full control in plain SQL.
- Cons: the service must write each row (risk of missing a field); more code and tests; values
  stored as text.

**Decision (2026-10-31): (a) Hibernate Envers**, recorded in ADR-0003: `@Audited` on the
aggregate, revision entity `AuditRevision` with `AuditRevisionListener`, and the before/after
history page `/daily-logs/{id}/history` built from the revisions.

- Reopen edits touch the children (`WorkEntry`, `CrewAssignment`), including deletions. Envers
  records inserts, updates and deletes on every `@Audited` entity without per-field service code,
  which is where a hand-written trail (option b) would most likely miss a change.
- Before/after is obtained by comparing two revisions with `AuditReader`; a `RevisionListener`
  stores the authenticated user on the custom revision entity.
- The `*_aud` tables and the revision table (`revinfo`) are created by Flyway (`V3`), so the
  audit schema is explicit and validated like the rest (`ddl-auto=validate`); `V5` makes them
  append-only ([Database schema](./database.md#audit-tables-envers)).
- The audit works in three layers: `LOG_REOPEN_REQUEST` (why and who decided), the domain
  aspect writing `DOMAIN_ACTION` (which action happened, by whom, with which outcome) and Envers
  (what changed in the data)
  ([Architecture — AR1](./overview.md#11-ar1-audited-reopen)).

## Roles and capabilities

Confirmed on 2026-11-24. Capabilities of each role.

| Role | Can | Cannot |
|---|---|---|
| `ADMIN` | Manage sites, crews and users (users are only deactivated, never deleted). Read everything. | Write daily logs, reopen requests, incidents or corrective actions. |
| `SITE_MANAGER` | On the sites they manage: create, edit and delete daily logs, work entries and crew rows; sign off a log; request a reopen (with reason); report incidents; edit an own-site incident while `REPORTED`; start review, sign off and close `LOW` / `MEDIUM` incidents of the own site; delete a `REPORTED` incident without corrective actions; write shift notes for the AI draft, then review, complete, send or discard the unsent draft. Mark as done (with a completion note) a corrective action assigned to them. Read every site. | Edit a signed-off log; approve or reject a reopen; move a `HIGH` / `CRITICAL` incident through the workflow or lower its severity; manage corrective actions; change an AI draft once it is sent; sign or reject AI drafts. |
| `SAFETY_SUPERVISOR` | On every site: approve or reject reopen requests (own queue); start review, sign off and close incidents of any severity (only role for `HIGH` / `CRITICAL`); edit incidents while `REPORTED` or `UNDER_REVIEW`, including lowering a `HIGH` / `CRITICAL` severity; create, edit, assign, mark as done and delete corrective actions; review, edit, sign or reject AI drafts **sent** by a site manager. Read everything. | Manage users, sites and crews; write daily logs; report incidents; act on an AI draft the site manager has not sent yet (403). |
| `INSPECTOR` | Read logs, incidents, revision history; view the compliance report. | Any write operation. |

Authorization is enforced on service methods (`@PreAuthorize`), and the Thymeleaf security
dialect hides actions the current user cannot perform. Hiding is cosmetic; the service check is
the rule, for the screens and the REST API alike. How the checks are wired:
[Architecture overview — Security](./overview.md#8-security).

### Permissions

Confirmed on 2026-11-24. "Own site" means `site.manager_id` is the
signed-in user (checked by `SiteAccess` and `IncidentAccess`). **Read** = list and detail pages,
the `GET` endpoints of the API and the read methods of the services, which require only a
signed-in user.

| Operation | `ADMIN` | `SITE_MANAGER` | `SAFETY_SUPERVISOR` | `INSPECTOR` |
|---|---|---|---|---|
| Read sites, daily logs, work entries, crew rows, crews, incidents, corrective actions, reopen requests of a log, revision history | yes | yes, every site | yes | yes |
| Create, edit, delete a site; choose its manager | yes | no | no | no |
| Create, edit, deactivate, delete a crew | yes | no | no | no |
| Create a daily log (*New daily log* form); edit a draft or reopened log; delete a draft log | no | own sites only | no | no |
| Add, edit, remove work entries and crew rows | no | own sites only | no | no |
| Sign off a daily log | no | own sites only | no | no |
| Request a reopen | no | own sites only | no | no |
| Approve or reject a reopen; see the pending queue (`/reopen-requests`) | no | no | yes | no |
| Report an incident | no | own sites only | no | no |
| Edit an incident | no | own sites, only while `REPORTED` | yes, while `REPORTED` or `UNDER_REVIEW` | no |
| Lower the severity of a `HIGH` / `CRITICAL` incident | no | no | yes | no |
| Start review, sign off, close an incident | no | own sites, `LOW` / `MEDIUM` only | yes, any severity | no |
| Delete an incident (`REPORTED`, no corrective actions) | no | own sites only | no | no |
| Create, edit, delete a corrective action | no | no | yes | no |
| Mark a corrective action as done (completion note required) | no | if they are its assignee | yes | no |
| List, create and edit users; activate / deactivate; assign sites | yes | no | no | no |
| Write a shift note → AI draft (`/assisted-reporting`, `POST /api/v1/incident-drafts`), within the daily cap | no | own sites only | no | no |
| Read AI drafts and the review queue; own AI usage of the day | yes | yes | yes | yes |
| Edit (*Save draft*), send to supervisor or discard an AI draft in `MANAGER_REVIEW` | no | own sites only | no (403) | no |
| Edit (*Save draft*), reject or sign an AI draft that was sent (`PENDING_REVIEW` / `NEEDS_MANUAL_INPUT`; signing creates the incident, already signed off) | no | no (409 once sent) | yes | no |
| Read the compliance report of every site or one site (`/reports/compliance`, `/sites/{id}/compliance`, `GET /api/v1/reports/compliance`), including *Export report* | yes | yes, every site | yes | yes |
| Own profile: name, preferred language, password | yes | yes | yes | yes |
| Own notifications: read, mark as read | yes | yes | yes | yes |

A refused call throws `AccessDeniedException` before the method body runs; the screen answers
with the 403 page, the API with a 403 `ProblemDetail`. An id that does not exist answers 404,
not 403 (`SiteAccess`, `IncidentAccess` and `IncidentDraftAccess` let the call through and the
service throws its not-found exception). On AI drafts, 403 means "not your business" (another
site's manager, a supervisor on an unsent draft, a manager trying to sign) and 409 means "it was
yours, but the status moved on" (the manager's draft is already sent, the draft is closed, a
second click). `RoleAccessMatrixTests` calls representative endpoints of these rows
(pages, and POSTs with a valid CSRF token and body) as each of the five demo users and
anonymously, and expects success for the allowed users and 403 for everyone else; the API
controller tests check the 403 of the API per role.

### Reopen requests

Confirmed on 2026-11-24 (AR1). Implemented in `LogReopenService`.

| Rule | Where it is checked |
|---|---|
| Only a `SIGNED_OFF` log can be reopened, and the request carries the version the user saw. | `LogReopenService.request` (409 otherwise). |
| The reason is mandatory. | Service (field error / 422), `ck_log_reopen_request_reason`. |
| At most one `PENDING` request per log. | Service (409), `uk_log_reopen_request_pending`. |
| Every active safety supervisor is notified. | `NotificationPublisher.notifyRole` (`REOPEN_REQUESTED`). |
| Approval: the request becomes `APPROVED`, the log `REOPENED` with `revision` + 1; the note is optional. | `LogReopenService.approve`; the V3 trigger accepts exactly this change on a `SIGNED_OFF` row. |
| Rejection needs a reason; the log stays `SIGNED_OFF`. | `LogReopenService.reject`, `ck_log_reopen_request_decision_note` (V7). |
| A request is decided once. Two supervisors deciding at the same moment: the second waits for the first, then gets 409. | `SELECT ... FOR UPDATE` on the request (`findForDecisionById`), status check after the lock. |
| A concurrent change of the log while it is being reopened is a conflict. | `DailyLog.@Version` (409). |
| A reopened log is edited and signed off again like a draft; every change is in the revision history. | `DailyLogService`, Envers, `DailyLogHistoryService`. |

### Incidents and corrective actions

Confirmed on 2026-11-24 (AR2). Implemented in `IncidentService` and `CorrectiveActionService`.

| Rule | Where it is checked |
|---|---|
| `HIGH` / `CRITICAL` need root cause, witnesses, medical treatment and authority notified: on report, on every edit and again at sign-off. Blank text counts as missing. | `IncidentRules.missingSeverityFields` → `MissingSeverityFieldsException` (422 with every missing field); `ck_incident_severity_fields` (V3) as the database safety net for `SIGNED_OFF` / `CLOSED`. |
| `HIGH` / `CRITICAL` are moved through the workflow (start review, sign-off, close) only by a safety supervisor. | `@PreAuthorize` with `@incidentAccess.isLowSeverityOnOwnSite`, repeated on the loaded record in the service. |
| Only a safety supervisor may lower a `HIGH` / `CRITICAL` severity (otherwise a manager could downgrade and sign it himself). | `IncidentService.update` (field error on *Severity*). |
| Every reported incident notifies every active safety supervisor except the one who acted: `HIGH_SEVERITY_INCIDENT` for `HIGH` / `CRITICAL` (also when an edit raises it to that level), `INCIDENT_REPORTED` for `LOW` / `MEDIUM` (decided 15 Dec 2026). Who may sign / close does not change. | `IncidentService.notifyReported`, `NotificationPublisher.notifyRoleExcept`. |
| Edit: site manager only while `REPORTED`; supervisor while `REPORTED` or `UNDER_REVIEW`; no edit after sign-off. | `IncidentService.update` (409). |
| Delete: only a `REPORTED` incident without corrective actions. | `IncidentService.delete` (409). |
| Close: only `SIGNED_OFF`, and only when every corrective action is `DONE`. | `IncidentService.close` (409). |
| The incident date cannot be in the future and its day must lie within the site's period; the optional daily log must belong to the same site; a newly added affected crew must be active. | `IncidentService` (field errors / 422). |
| Corrective actions: not on a `CLOSED` incident; due date not in the past (an unchanged past date of an overdue action may stay); the assignee is optional and must be an active `SITE_MANAGER` or `SAFETY_SUPERVISOR`; a `DONE` action is final (no edit, no delete). | `CorrectiveActionService` (field errors / 422, 409). |
| *Mark as done* by a supervisor or by the action's assignee, with a required **completion note** (what was done, at most 2000 characters); `completed_at` and `completed_by` are set. The note is shown on the incident detail, in the API responses and in the compliance report. | `@PreAuthorize` with `@incidentAccess.isAssignee`; `CorrectiveActionService.markDone` (field error / 422); `ck_corrective_action_completed`, `ck_corrective_action_completion_note` (V15). |
| Giving an action to an assignee (on create, or a new assignee on edit) notifies that user, unless they assigned it to themselves. | `CorrectiveActionService.notifyAssigned` (`CORRECTIVE_ACTION_ASSIGNED`). |
| `OPEN` → `OVERDUE` is set by the nightly job, not on read ([scheduled jobs](#scheduled-jobs)). Moving the due date of an `OVERDUE` action to today or later makes it `OPEN` again. | `CorrectiveActionOverdueService`; `CorrectiveActionService.update`. |
| Every change sends the version the user saw; a corrective action change bumps the incident's version. | `IncidentRules.requireVersion`, `OPTIMISTIC_FORCE_INCREMENT` on the incident (409). |

### AI incident drafts

Classes: `IncidentDraftService`, `IncidentDraftReviewService`
([ADR-0002](../adr/0002-ai-integration.md)).

| Rule | Where it is checked |
|---|---|
| Only the site manager of the site writes a shift note; at most 4000 characters, not blank. | `@PreAuthorize` with `@siteAccess.canManageSite(#siteId)`; `IncidentDraftService` (422). |
| At most `AI_DAILY_REQUEST_LIMIT` (default 20) AI requests per user per day, counted before the call, also when the provider then fails. | `AiRequestCap` (429), `ai_request_usage` upsert. |
| The AI output is validated like user input; an invalid, incomplete or missing answer still gives a draft, with the reason (`manual_input_reason`) shown to the site manager. Every new draft starts as `MANAGER_REVIEW`; the AI's proposal is also stored unchanged in the `ai_*` columns. | `IncidentDraftProposalValidator`, `IncidentDraft.recordAiProposal`. |
| A draft is never an incident. **Two people review it, one after the other** (decided 14 Dec 2026, V14): first the site manager of the draft's site, then a safety supervisor. | `@PreAuthorize` with `@incidentDraftAccess.isOnOwnSite` (manager) or `@incidentDraftAccess.wasSent` (supervisor); status check after `SELECT ... FOR UPDATE`. |
| `MANAGER_REVIEW`: only the site manager of the site may *Save draft* (anything, half done is fine), *Send to supervisor* or *Discard* (`DISCARDED`). Supervisors do not see it in their queue and get 403 if they act on it. | `IncidentDraftReviewService.update` / `submit` / `discard` (403, 409 once sent or closed). |
| *Send to supervisor* applies the checks of sign-off: title, time, severity, category, description and immediate action required; for `HIGH` / `CRITICAL` the four AR2 fields; time not in the future and within the site's period; crews and daily log valid. Then `PENDING_REVIEW` with `submitted_by` / `submitted_at`. | `IncidentDraftReviewService.requireReadyForSupervisor`, `IncidentRules.missingSeverityFields` (422 listing the missing fields); `ck_incident_draft_submitted`. |
| Sent drafts (`PENDING_REVIEW`, `NEEDS_MANUAL_INPUT`): only a safety supervisor edits, rejects or signs them; the manager gets 409. A supervisor's *Save draft* sets `NEEDS_MANUAL_INPUT` when severity, category or immediate action is cleared, `PENDING_REVIEW` otherwise. | `IncidentDraftReviewService` (409 when not in the caller's hands). |
| Signing creates the incident already `SIGNED_OFF` by the supervisor, reported by the note's author, with every AR2 rule of report + sign-off (including the site period); draft `ACCEPTED` in the same transaction. | `IncidentService.createSignedOffFromDraft` (422 for missing `HIGH` / `CRITICAL` fields), `ck_incident_draft_incident`, `uk_incident_draft_incident`. |
| The supervisors are told when a draft is **sent**, not when it is created. | `NotificationPublisher` (`AI_DRAFT_SUBMITTED`; `AI_DRAFT_CREATED` is legacy). |
| Every review action is recorded. | `@AuditedAction` (`INCIDENT_DRAFT_UPDATED`, `_SUBMITTED`, `_DISCARDED`, `_REJECTED`, `_ACCEPTED`, `INCIDENT_CREATED_FROM_DRAFT`). |

### Compliance report (AR3)

Classes: `ComplianceReportService`, `CompliancePeriod`,
`ComplianceReportRepository` ([Architecture — AR3](./overview.md#16-ar3-compliance-report)).
The report only reads; every rule below is a counting rule.

| Rule | Where it is applied |
|---|---|
| Period: `from` and `to` both included; defaults `to` = today, `from` = 30 days ending on `to`; `from` after `to` or more than 366 days is refused (field error on the screen, 400 on the API). | `CompliancePeriod.resolve` (`InvalidReportPeriodException`). |
| Days are days in the sites' time zone (Europe/Zagreb): an incident belongs to the period when `occurred_at` is in `[from 00:00, to + 1 day 00:00)` Zagreb time. | `CompliancePeriod.start` / `endExclusive` with the `Clock` zone. |
| Global report: the sites active at some point of the period (`start_date <= to` and no `end_date` or `end_date >= from`). | `ComplianceReportRepository.dailyLogCountsBySite`. |
| **Expected daily logs** = working days (Monday to Friday) of the period on which the site is active (from its start date to its end date, if any), not after today. Public holidays are not excluded. | `ComplianceReportService.siteLogs`, `CompliancePeriod.workingDays`. |
| **Days without a log** = expected days minus the logs written on such days (one log per site and day, so a day is never counted twice). A log on a weekend counts as recorded but does not reduce the missing days. | `ComplianceReportService.siteLogs`, `dailyLogCountsBySite`. |
| Log figures by status: signed off, awaiting sign-off (`DRAFT`), reopened, corrected after sign-off (`revision > 0`). | `dailyLogCountsBySite`. |
| **Corrective actions are counted through their incident**: the actions of the incidents that occurred in the period, whatever the action's due date or completion date. | `correctiveActionCounts`, `correctiveActions`. |
| Status as of today: *open* = `OPEN` with due date today or later; *overdue* = `OVERDUE`, or `OPEN` with the due date passed (the nightly job has not marked it yet); *done* = `DONE`. | Same `case` expressions in the counts and in the *Open / Done / Overdue* filter of the table. |
| **On time** = `DONE` and the completion date, taken in Zagreb time, is on or before the due date; otherwise *done late*. | `timezone(zone, completed_at)` cast to a date in `ACTION_COUNTS`. |
| **Closed on time %** = done on time ÷ done (actions, not incidents), rounded; no value when no action is done. | `ActionSummary.of`. |

### Scheduled jobs

See [ADR-0004](../adr/0004-scheduling-lock.md) and
[Architecture — Scheduled jobs](./overview.md#17-scheduled-jobs). Times are in the sites' time
zone (`Europe/Zagreb`). Both jobs run under a ShedLock lock, so only one instance runs each of
them.

| Rule | Where it is checked |
|---|---|
| Every night at 00:15 every `OPEN` corrective action with a due date **before today** becomes `OVERDUE` (an action due today is not overdue yet). `DONE` and already `OVERDUE` actions are not touched. | `CorrectiveActionOverdueService.markOverdue` (`UPDATE ... WHERE status = 'OPEN' AND due_date < :today RETURNING id`). |
| Each marked action notifies every active safety supervisor and the assignee if active; an assignee who is also a supervisor gets one notification. The incident's timeline gets a `CORRECTIVE_ACTION_OVERDUE` entry with actor *System*. | `CorrectiveActionOverdueService.recipients`, `DomainActionRecorder`. |
| The job changes the incident aggregate: the version of each affected incident is incremented, so a form opened before the run answers 409 on save. | `IncidentRepository.incrementVersions`. |
| Running the overdue job twice on the same day changes and notifies nothing the second time (the transition happens once). | Same `UPDATE`: only the returned ids are notified. |
| Every morning at 08:00 the manager of a site gets a `DAILY_LOG_UNSIGNED` reminder for each log of that site that is still `DRAFT` or `REOPENED`, from the last **7 days** up to yesterday. Today's log is never reminded. Logs older than the window are not reminded (the site page still lists them). | `UnsignedDailyLogReminderService.remind`, `DailyLogRepository.findUnsignedForReminder`; window `JOB_UNSIGNED_LOGS_LOOKBACK_DAYS`. |
| Only sites still running in the window (no end date, or an end date on or after the window start) and only an active manager. | `findUnsignedForReminder` (`s.endDate`, `m.active`). |
| At most one reminder per (manager, log) and day: a reminder already created since midnight, read or not, is not repeated. A log still unsigned the next day is reminded again. | `NotificationPublisher.sentSince` → `NotificationRepository.findSentSince`. |
| The jobs have no signed-in user; their services have no `@PreAuthorize` and no HTTP entry point. | Package structure: only the job classes call them. |

### User accounts

| Rule | Where it is checked |
|---|---|
| The login is the e-mail, unique ignoring case. | `AppUserDetailsService` (case-insensitive lookup), `UserService` (field error on *E-mail*); `uk_app_user_email` + `ck_app_user_email_lower` (stored lower-case). |
| An inactive user cannot sign in. The login page shows the same message as for a wrong password, so it does not reveal which e-mails exist. | `AppUserPrincipal.isEnabled()` → Spring Security's authentication provider. |
| Users are never deleted, only deactivated: daily logs, incidents and audit rows point to them (confirmed 2026-11-24). | `UserService` has no delete operation. |
| An admin cannot deactivate their own account or change their own role. | `UserService.update` / `setActive`. |
| Deactivating a user or changing the role ends the user's open sessions; the next request goes to `/login?expired` (API: 401). | `UserSessionExpirer.expireAfterCommit` (after the commit), `SessionRegistry` in `SecurityConfig`. |
| Every site has exactly one manager, an active `SITE_MANAGER`. A site leaves a manager only by being assigned to another one, so a user who still manages sites keeps the `SITE_MANAGER` role. | `UserService.assignSites` and `update`, `SiteService`; `site.manager_id NOT NULL`. |
| Password: at least 12 characters and at most 72 bytes (BCrypt uses only the first 72 bytes). A change needs the current password and a matching confirmation, and must differ from the current one. Stored only as a BCrypt hash. | `PasswordPolicy` (service), `@PasswordLength` on the forms (one message per field). |
| The preferred language (`en` / `hr`) becomes the UI language at login. | `PreferredLanguageLoginSuccessHandler` (`lang` cookie). |

## State machines

### Daily log (advanced requirement 1)

```mermaid
stateDiagram-v2
    [*] --> DRAFT : SITE_MANAGER creates log
    DRAFT --> DRAFT : edit work entries and crews
    DRAFT --> SIGNED_OFF : SITE_MANAGER signs off (at least one work entry)
    DRAFT --> [*] : delete (no incident or reopen request linked)
    SIGNED_OFF --> REOPENED : SAFETY_SUPERVISOR approves reopen request (reason required, revision + 1)
    REOPENED --> REOPENED : edit (changes audited)
    REOPENED --> SIGNED_OFF : SITE_MANAGER signs off again
    note right of SIGNED_OFF
        Read-only. The service rejects edits (409)
        and database triggers block changes to the log,
        its work entries and crew assignments.
        A rejected reopen request leaves the log SIGNED_OFF.
    end note
```

### Reopen request (advanced requirement 1)

```mermaid
stateDiagram-v2
    [*] --> PENDING : SITE_MANAGER of the site requests (reason required, log SIGNED_OFF, none pending)
    PENDING --> APPROVED : SAFETY_SUPERVISOR approves (note optional), log becomes REOPENED
    PENDING --> REJECTED : SAFETY_SUPERVISOR rejects (reason required), log stays SIGNED_OFF
    APPROVED --> [*]
    REJECTED --> [*]
```

### Incident (advanced requirement 2)

Values of `IncidentStatus`. Who may perform each step is in [Permissions](#permissions).

```mermaid
stateDiagram-v2
    [*] --> REPORTED : SITE_MANAGER reports (own site)
    REPORTED --> REPORTED : edit (manager of the site or supervisor)
    REPORTED --> [*] : delete (manager of the site, no corrective actions)
    REPORTED --> UNDER_REVIEW : start review
    UNDER_REVIEW --> UNDER_REVIEW : edit (supervisor only)
    UNDER_REVIEW --> SIGNED_OFF : sign-off (signed_off_by, signed_off_at set)
    SIGNED_OFF --> CLOSED : close (every corrective action DONE)
    note right of REPORTED
        HIGH and CRITICAL need root cause, witnesses,
        medical treatment and authority notified
        on report, on every edit and at sign-off (422).
    end note
    note right of SIGNED_OFF
        Start review, sign-off, close:
        HIGH and CRITICAL only SAFETY_SUPERVISOR;
        LOW and MEDIUM also the SITE_MANAGER of the site.
    end note
```

An accepted AI draft does not go through these steps: the supervisor's signature creates the
incident directly as `SIGNED_OFF`, with the same AR2 field rules
(`IncidentService.createSignedOffFromDraft`, see [Incident draft](#incident-draft-ai-output)).

### Corrective action

Values of `CorrectiveActionStatus`.

```mermaid
stateDiagram-v2
    [*] --> OPEN : SAFETY_SUPERVISOR adds (due date today or later)
    OPEN --> DONE : mark as done (supervisor or assignee), completion note required, completed_at and completed_by set
    OPEN --> OVERDUE : nightly job 00:15, due date before today (System)
    OVERDUE --> OPEN : supervisor moves the due date to today or later
    OVERDUE --> DONE : mark as done
    OPEN --> [*] : delete (supervisor)
    OVERDUE --> [*] : delete (supervisor)
    note right of DONE
        Final: no edit, no delete.
    end note
```

No change on a `CLOSED` incident.

### Incident draft (AI output)

Values of `IncidentDraftStatus` (since V14, decided 14 Dec 2026). `ManualInputReason` says why
the AI could not give a complete, usable proposal; it is recorded when the draft is created and
kept for the life of the draft.

```mermaid
stateDiagram-v2
    [*] --> MANAGER_REVIEW : site manager's shift note analysed (complete or not, provider up or down)
    MANAGER_REVIEW --> MANAGER_REVIEW : site manager saves draft (any values)
    MANAGER_REVIEW --> PENDING_REVIEW : site manager sends to supervisor (sign-off checks pass), supervisors notified
    MANAGER_REVIEW --> DISCARDED : site manager discards
    PENDING_REVIEW --> NEEDS_MANUAL_INPUT : supervisor saves with severity, category or immediate action cleared
    NEEDS_MANUAL_INPUT --> PENDING_REVIEW : supervisor saves a complete draft
    PENDING_REVIEW --> ACCEPTED : supervisor signs, Incident created SIGNED_OFF (one transaction)
    NEEDS_MANUAL_INPUT --> ACCEPTED : supervisor completes and signs
    PENDING_REVIEW --> REJECTED : supervisor rejects
    NEEDS_MANUAL_INPUT --> REJECTED : supervisor rejects
    ACCEPTED --> [*]
    REJECTED --> [*]
    DISCARDED --> [*]
```

`NEEDS_MANUAL_INPUT` is a supervisor-side status only: drafts created before V14 started there,
and a supervisor's *Save draft* moves a draft there when she clears a required field. A new draft
whose AI answer was unusable is `MANAGER_REVIEW` with a reason.

| Reason (`manual_input_reason`) | Set when |
|---|---|
| `PROVIDER_UNAVAILABLE` | network error, 5xx, wrong API key, any unexpected exception of the extractor |
| `RATE_LIMITED` | the provider answered 429 |
| `TIMEOUT` | no answer within `AI_TIMEOUT` and its one retry |
| `INVALID_OUTPUT` | the answer is not the expected JSON |
| `INCOMPLETE_OUTPUT` | severity, category or immediate action missing or not an allowed value |
| `UNKNOWN_CREW` | a crew id not in the list given to the model (dropped) |
| `NO_INCIDENT_DETECTED` | the model answered category `NONE` |

`ACCEPTED`, `REJECTED` and `DISCARDED` are final: every action on them answers 409, and the
entity refuses the change as well. `DISCARDED` is not `REJECTED`: a rejected draft is "a safety
supervisor decided this is not an incident", a discarded one never reached a supervisor.
