---
title: Architecture overview
sidebar_position: 2
description: System context, containers, components, layering rules, profiles, request flows and cross-cutting concerns of SiteLog.
---

# Architecture overview

The domain is described in the [domain model](./domain-model.md); persistence choices in
[ADR-0001](../adr/0001-persistence-model.md); the reopen audit trail in
[ADR-0003](../adr/0003-reopen-audit-trail.md); the physical schema in
[Database schema](./database.md).

## 1. System context

Who uses SiteLog and which external systems it depends on. Diagrams use Mermaid flowcharts
in the C4 style (Mermaid's native C4 syntax is experimental).

```mermaid
flowchart TB
    manager["Site manager<br/>[person]<br/>Daily logs, sign-off,<br/>reopen requests, shift notes"]
    supervisor["Safety supervisor<br/>[person]<br/>Incident sign-off, reopen approval,<br/>AI draft review"]
    inspector["Inspector<br/>[person]<br/>Read-only, compliance report"]
    admin["Admin<br/>[person]<br/>Sites, crews, users"]

    sitelog["SiteLog<br/>[software system]<br/>Construction site daily logs<br/>and safety incidents"]

    db[("Supabase PostgreSQL<br/>[external system]<br/>Managed database")]
    anthropic["Anthropic API<br/>[external system]<br/>Claude model, shift note<br/>to incident draft"]
    pages["GitHub Pages<br/>[external system]<br/>Documentation site only"]

    manager -->|"HTTPS, browser"| sitelog
    supervisor -->|"HTTPS, browser"| sitelog
    inspector -->|"HTTPS, browser / REST"| sitelog
    admin -->|"HTTPS, browser"| sitelog
    sitelog -->|"JDBC over TLS"| db
    sitelog -->|"HTTPS, profile ai only"| anthropic
    pages -.-|"documents, not part of the runtime"| sitelog
```

| Element | Details |
|---|---|
| Four roles | Form login with the users of `app_user`, one role each ([section 8](#8-security)). |
| Supabase PostgreSQL | Production database, reached by the `prod` profile through the session pooler ([ADR-0001](../adr/0001-persistence-model.md), [section 9](#9-deployment)). |
| Anthropic API | Called only when profile `ai` is active; otherwise the stub answers ([ADR-0002](../adr/0002-ai-integration.md), [section 15](#15-ai-incident-drafts)). |
| GitHub Pages | `docs.yml` publishes this site. It is not the application deployment. |

## 2. Containers

```mermaid
flowchart LR
    user["Browser<br/>[person, any role]"]
    client["REST client<br/>[Swagger UI, curl]"]

    subgraph render["Render (free web service)"]
        app["SiteLog application<br/>[container: Spring Boot 4.1, Java 25,<br/>Docker image from Dockerfile]<br/>Thymeleaf screens, REST API /api/v1,<br/>scheduled jobs, Flyway on startup"]
    end

    subgraph supabase["Supabase"]
        pooler["Supavisor pooler<br/>[session mode, sslmode=require]"]
        pg[("PostgreSQL 17.11<br/>[container: database]<br/>Domain tables, *_aud tables,<br/>triggers, shedlock table")]
    end

    ai["Anthropic API<br/>[external, Claude]"]

    subgraph github["GitHub"]
        ci["GitHub Actions<br/>ci.yml: ./mvnw verify<br/>docs.yml: Docusaurus build"]
        ghp["GitHub Pages<br/>[documentation site]"]
    end

    user -->|"HTTPS, HTML forms"| app
    client -->|"HTTPS, JSON"| app
    app -->|"JDBC, HikariCP"| pooler
    pooler --> pg
    app -->|"HTTPS via Spring AI 2.x"| ai
    ci -->|"publishes"| ghp
    ci -.->|"builds and tests the same code<br/>(Testcontainers, profile stub)"| app
```

| Container | Technology | Details |
|---|---|---|
| SiteLog application | Spring Boot 4.1 jar in a Docker image on Render | Multi-stage `Dockerfile` and `render.yaml`; runs locally with `docker compose up`. Deployed at https://sitelog-aq2e.onrender.com. |
| Database | PostgreSQL 17 — `postgres:17-alpine` locally and in tests, Supabase 17.11 in production | Schema from Flyway migrations `V1`–`V15` ([Database schema](./database.md)). Production: connection settings in `application-prod.yml` (session pooler). |
| AI provider | Anthropic Claude through Spring AI 2.0.3 | Profile `ai` only (`AnthropicIncidentDraftExtractor`); production runs `prod,ai` ([section 15](#15-ai-incident-drafts)). |
| CI | GitHub Actions `ci.yml` (`./mvnw verify`), `docs.yml` (this site) | Every push; tests use Testcontainers and the stub. |

## 3. Components (inside the application)

Base package `hr.algebra.sitelog`, split **by feature**, each feature split **by layer**
(`domain`, `repository`, `service`, `web`). The diagram shows the packages and their main
dependencies.

```mermaid
flowchart TB
    subgraph dailylog["dailylog (detail of one feature)"]
        direction TB
        dl_web["web<br/>DailyLogController, WorkEntryController,<br/>CrewAssignmentController, LogReopenController,<br/>nested forms, RowActions"]
        dl_service["service<br/>DailyLogService, WorkEntryService,<br/>CrewAssignmentService, LogReopenService,<br/>DailyLogHistoryService, DailyLogAssembler,<br/>DailyLogRules, commands and view records"]
        dl_repo["repository<br/>DailyLogRepository (fetch joins,<br/>DailyLogSummary projection), WorkEntry-,<br/>CrewAssignment-, LogReopenRequestRepository"]
        dl_domain["domain<br/>DailyLog, WorkEntry, CrewAssignment,<br/>LogReopenRequest, LogStatus, ReopenStatus, Weather"]
        dl_web --> dl_service
        dl_service --> dl_repo
        dl_service --> dl_domain
        dl_repo --> dl_domain
    end

    subgraph features["other features (same layers)"]
        site["site<br/>CRUD, Active/Finished filter,<br/>SiteAccess (own-site rule), tab counts"]
        crew["crew<br/>CRUD, deactivate"]
        notification["notification<br/>bell, list, mark as read,<br/>NotificationPublisher"]
        incident["incident<br/>IncidentService, CorrectiveActionService,<br/>IncidentAccess, IncidentRules, screens"]
        user["user<br/>AppUser, Role, UserService,<br/>security: login, web: profile, users"]
        audit["audit<br/>@AuditedAction, DomainActionAspect,<br/>domain_action recorder and timeline"]
    end

    api["api<br/>REST /api/v1: controllers, request/response<br/>records, ProblemDetail, CSRF endpoint, OpenAPI"]

    subgraph aifeature["ai (shift note → incident draft)"]
        direction TB
        ai_service["service<br/>IncidentDraftService, IncidentDraftReviewService,<br/>IncidentDraftAccess, validator, AiRequestCap"]
        ai_port["port IncidentDraftExtractor"]
        ai_adapters["adapter<br/>Anthropic (profile ai) | stub (!ai)"]
        ai_service --> ai_port
        ai_adapters -.->|"implements"| ai_port
    end

    subgraph common["common + config"]
        c_web["common.web<br/>WebExceptionHandler, LayoutModelAdvice,<br/>Flash, SafeRedirects, Pages"]
        c_other["common.exception / validation /<br/>audit (Envers) / domain / time"]
        config["config<br/>SecurityConfig, MethodSecurityConfig,<br/>AuditConfig, WebConfig (locale)"]
    end

    report["report<br/>ComplianceReportService,<br/>ComplianceReportRepository (aggregate<br/>queries into records), screens"]

    jobs["job<br/>OverdueCorrectiveActionsJob, UnsignedDailyLogsJob<br/>(@Scheduled + @SchedulerLock), JobRunLog"]

    api --> dl_service
    api --> incident
    api --> site
    api --> ai_service
    api --> report
    ai_service -->|"accept: createSignedOffFromDraft"| incident
    ai_service --> notification
    audit -.-> ai_service
    dl_service --> site
    dl_service --> crew
    dl_service --> user
    dl_service --> notification
    incident --> notification
    audit -.->|"intercepts @AuditedAction methods"| dl_service
    audit -.-> incident
    c_web --> notification
    c_web --> incident
    c_web --> user
    c_web -.->|"advises every @Controller"| dl_web
    jobs -->|"CorrectiveActionOverdueService"| incident
    jobs -->|"UnsignedDailyLogReminderService"| dl_service
```

| Package | Contents | See also |
|---|---|---|
| `config` | `SecurityConfig` (filter chain: URL rules, form login, logout, BCrypt encoder, per-path 401/403 handlers), `MethodSecurityConfig` (`@EnableMethodSecurity`), `AuditConfig` (`@EnableAspectJAutoProxy(proxyTargetClass = true)`: Spring Boot 4 has no AOP auto-configuration without its AspectJ starter; `aspectjweaver` already comes with Spring Data JPA), `WebConfig` (`CookieLocaleResolver` + `LocaleChangeInterceptor`). | [Section 8](#8-security), [section 18](#18-internationalisation). |
| `common.domain` | `BaseEntity`: identity key, equality by id. | — |
| `common.exception` | `DomainException` (message key + arguments) and its subclasses `NotFoundException`, `InvalidFieldException`, `InvalidTransitionException`, `LogLockedException`, `DeletionNotAllowedException`, `MissingSeverityFieldsException` (AR2: the list of missing fields). | [Section 7](#7-cross-cutting-concerns). |
| `common.validation` | `@Chronological` class-level constraint (end not before start) and its validator. | — |
| `common.audit` | Envers revision entity `AuditRevision` (`revinfo`) and `AuditRevisionListener` (stores the user's email, or `system`). | [ADR-0003](../adr/0003-reopen-audit-trail.md). |
| `common.time` | `TimeConfig`: one `Clock` bean in `sitelog.time-zone` (Europe/Zagreb). | — |
| `common.web` | `WebExceptionHandler`, `LayoutModelAdvice` (the two `@ControllerAdvice`s, section 7), `Flash` (flash message keys), `SafeRedirects` (back to the referer only if it is a local path), `Pages` (caps page size and whitelists sort fields). `LayoutModelAdvice` skips REST handlers. | [Section 7](#7-cross-cutting-concerns). |
| `user` | `domain`: `AppUser`, `Role`, `RoleName`. `security`: `AppUserDetailsService` (login lookup), `AppUserPrincipal` (the user kept in the session), `PreferredLanguageLoginSuccessHandler`, `UserSessionExpirer` (ends a user's sessions after deactivation or a role change). `service`: `UserService` (administration, profile, password change), `PasswordPolicy`, `CurrentUserProvider` with `SecurityContextCurrentUserProvider`. `web`: `LoginController`, `ProfileController`, `UserAdminController` (`/admin/users`), forms with `@PasswordLength`. | [Section 8](#8-security). |
| `site` | CRUD screens, `Active` / `Finished` filter computed in the query, delete rule, site period rule (a period change must still contain every log and incident); `service.SiteAccess`, the `@siteAccess` bean of the own-site rule; `SiteTabCounts` (total daily logs and incidents of the shared tab bar `fragments/site-tabs.html`). | [Section 8](#8-security). |
| `crew` | CRUD screens, delete only if unused, otherwise deactivate. | — |
| `dailylog` | Aggregate `DailyLog → WorkEntry → CrewAssignment`: nested form, separate work entry and crew row pages, detail with lock notice, sign-off, delete. Reopen: `LogReopenService` (request, approve, reject, supervisor queue), `LogReopenController` (modals on the log detail, `/reopen-requests` queue, `/daily-logs/{id}/history`), `DailyLogHistoryService` (Envers `AuditReader`, before/after per field). | [Section 11](#11-ar1-audited-reopen). |
| `incident` | `Incident`, `CorrectiveAction`, enums, repositories; `IncidentStatsService` (open incident counter in the sidebar); `IncidentService` (report, edit, start review, sign-off, close, delete), `CorrectiveActionService`, `IncidentAccess` (`@incidentAccess` bean of the record-level rules), `IncidentRules` (AR2 field check, version check); `IncidentController`, `CorrectiveActionController` and their forms. | [Section 12](#12-ar2-incident-severity-workflow). |
| `notification` | `Notification` entity, bell data, list page, *mark as read*, *mark all as read*, *open*; `NotificationPublisher` (creates notifications as message key + arguments); `MessageArgsConverter` (`body_args` column). | [Section 14](#14-notifications). |
| `audit` | `aspect`: `@AuditedAction`, `DomainActionAspect`. `domain`: `DomainAction`, `DomainActionType`, `ActionOutcome`, `AuditedEntityType`. `service`: `DomainActionRecorder` (writes the row), `DomainActionService` (timeline of one record). | [Section 13](#13-domain-action-aspect). |
| `api` | One package for the REST API, split by resource: `api.site`, `api.dailylog`, `api.incident`, `api.reopen`, `api.ai`, `api.report` (controllers, request and response records; `api.ai` holds `IncidentDraftApiController`, `api.report` holds `ComplianceReportApiController`); `api.common` (`ApiPaging`, `PageResponse`); `api.error` (`ApiExceptionHandler`, `ApiRouteExceptionHandler` for unknown `/api/**` paths and wrong methods, `FieldViolation`); `api.security` (`CsrfTokenController`, `ApiSecurityHandlers`: 401/403 and expired session as ProblemDetail); `api.docs` (`OpenApiConfig`, example bodies). | [Section 10](#10-rest-api). |
| `ai` | `domain`: `IncidentDraft` (entity of `incident_draft`), `IncidentDraftStatus`, `ManualInputReason`, `CrewNamesConverter`. `service`: port `IncidentDraftExtractor` with `IncidentDraftProposal` / `ProposedCategory`, `IncidentDraftProposalValidator`, `IncidentDraftService` (create from shift note, read, list, usage), `IncidentDraftReviewService` (site manager: update, submit, discard; supervisor: update, reject, accept), `IncidentDraftAccess` (`@incidentDraftAccess`: `isOnOwnSite`, `wasSent`), `AiRequestCap`. `adapter`: `AnthropicIncidentDraftExtractor` (`ai`), `StubIncidentDraftExtractor` (`!ai`). `repository`: `IncidentDraftRepository` (`FOR UPDATE` for the review), `AiRequestUsageRepository` (`JdbcClient` upsert). `config`: `AiConfig`, `AiProperties`. `web`: `AssistedReportingController` (`/assisted-reporting`), `ShiftNoteForm`, `DraftReviewForm`. | [Section 15](#15-ai-incident-drafts), [ADR-0002](../adr/0002-ai-integration.md). |
| `report` | Compliance report per site and period (AR3). `repository`: `ComplianceReportRepository` (aggregate JPQL queries with constructor expressions) and its records `SiteLogCounts`, `IncidentCount`, `CorrectiveActionCounts`, `ComplianceActionRow`, `ReportSiteOption`. `service`: `ComplianceReportService`, `CompliancePeriod` (defaults, limits, working days), `InvalidReportPeriodException`, `ActionFilter` and the view records (`ComplianceReport`, `LogCompliance`, `SiteLogCompliance`, `IncidentSummary`, `ActionSummary`, `CategoryCount`, `ComplianceActionItem`, `ReportSite`). `web`: `ComplianceReportController`, `ComplianceFilterForm`. | [Section 16](#16-ar3-compliance-report). |
| `job` | `OverdueCorrectiveActionsJob`, `UnsignedDailyLogsJob` (`@Scheduled` + `@SchedulerLock`, only decide when and under which lock), `JobRunLog` (one `job_run` line per run). `job.config`: `SchedulingConfig` (`@EnableScheduling` behind `sitelog.jobs.enabled`), `SchedulerLockConfig` (`@EnableSchedulerLock`, `JdbcTemplateLockProvider` with database time). The work is in two system services: `incident.service.CorrectiveActionOverdueService` and `dailylog.service.UnsignedDailyLogReminderService`. | [Section 17](#17-scheduled-jobs), [ADR-0004](../adr/0004-scheduling-lock.md). |

## 4. Layering rules

| Layer | Contains | May call | Must not |
|---|---|---|---|
| `web` | `@Controller`, form objects (`DailyLogForm`, `WorkEntryForm`, ...; Bean Validation annotations), view names | its own and other features' `service` (for example the crew options of the daily log form) | contain business rules; touch repositories; open transactions; put entities in a form backing object |
| `api` | `@RestController` under `/api/v1/...`, request/response **records**, mappers entity → record | its feature's `service` | return entities; contain business rules |
| `service` | `@Service` classes: business rules, state transitions, transactions (class-level `@Transactional(readOnly = true)`, `@Transactional` on writes), authorization (`@PreAuthorize`); **commands** in (`DailyLogCommand`, ...) and **view records** out (`DailyLogDetails`, `SiteListItem`, ...) | own `repository`, other features' `repository` for existence checks of the delete rules, other features' `service`, the AI port | depend on `web`/`api` types (HTTP, `Model`, `RedirectAttributes`); return entities to controllers |
| `repository` | Spring Data JPA interfaces; JPQL with fetch joins / `@EntityGraph`; record projections for reports | — | contain business decisions |
| `domain` | JPA entities, enums, domain exceptions; invariants that depend only on the entity's own state | — | depend on Spring MVC or on other layers |

Rules applied everywhere:

- **Constructor injection only** (no field `@Autowired`); a single constructor needs no annotation.
- **Thin controllers:** bind and validate the form → call one service method → redirect
  (POST-Redirect-GET) with a flash message, or re-render the form on validation errors.
- **Forms and DTOs are not entities.** Forms live in `web`, request/response records and their
  mappers in `api`. Mapping happens inside the service transaction or from a fully loaded
  object, because `open-in-view=false` makes lazy loading outside a transaction fail.
- **Domain exceptions → HTTP.** Services throw subclasses of `DomainException`, which carry a
  message key and arguments, never translated text. For screens: `InvalidFieldException` is
  caught by the controller and put on the form field (form re-rendered); everything else goes
  to `WebExceptionHandler` (section 7). For the REST API, `ApiExceptionHandler`
  (`@RestControllerAdvice`) turns the same exceptions into `ProblemDetail` (400 validation, 404
  not found, 409 conflict / locked log / stale version / workflow step, 422 business rule;
  [section 10](#10-rest-api)); 429 when the daily AI request cap is used up
  (`AiRequestLimitExceededException`, [section 15](#15-ai-incident-drafts)).
- **Schema only through Flyway**; Hibernate validates (`ddl-auto=validate`).

## 5. Profiles

Profiles are combined: one **datasource** profile plus one **AI** profile
(for example `dev,stub`, `prod,ai`). No profile has default credentials; secrets come from the
environment.

| Profile | Datasource | AI adapter | Secrets come from | Notes |
|---|---|---|---|---|
| `dev` | PostgreSQL 17 from `docker-compose.yml`; pool settings shared from `application.yml` (5 by default) | — (combine with `stub` or `ai`) | git-ignored `.env` (template `.env.example`), read by Docker Compose and by Spring (`spring.config.import`) | Activated explicitly (`-Dspring-boot.run.profiles=dev`). |
| Tests | Testcontainers `postgres:17-alpine`, connection injected by `@ServiceConnection` | stub (no `ai` profile) | none (container credentials are generated) | No named profile. |
| `stub` | — | `StubIncidentDraftExtractor`: deterministic keyword rules, no network; `application-stub.yml` only sets `spring.ai.model.chat: none`, which is already the default | none | Optional: the stub runs in every profile combination without `ai`. |
| `ai` | — | `AnthropicIncidentDraftExtractor` via Spring AI 2.0.3; model, `max-tokens`, timeout, retries, effort from environment variables (`application-ai.yml`) | `ANTHROPIC_API_KEY`, no default: **with `ai` and no key the application does not start** | Never used by tests or CI. |
| `prod` | Supabase through the Supavisor pooler, session mode, `sslmode=require`; Flyway migrates on startup | stub with `prod`; Claude with `prod,ai` | Render environment variables `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` (optional `DB_POOL_SIZE`); `ANTHROPIC_API_KEY` and the optional `AI_*` variables for `prod,ai` | Production runs `prod,ai` ([deployment](../operations/deployment.md#ai-provider-anthropic)). |

Exactly one `IncidentDraftExtractor` bean exists in every combination: the Anthropic adapter is
`@Profile("ai")`, the stub `@Profile("!ai")`. Without `ai` the Spring AI Anthropic
auto-configuration is off (`spring.ai.model.chat: none` in `application.yml`), so no key is read.
The request cap (`AI_DAILY_REQUEST_LIMIT`) applies to both adapters.

## 6. Request flows

### 6.1 Creating a daily log (screen, POST-Redirect-GET)

```mermaid
sequenceDiagram
    autonumber
    actor M as Site manager (browser)
    participant F as SecurityFilterChain
    participant C as DailyLogController (web)
    participant S as DailyLogService (proxy)
    participant R as Repositories
    participant DB as PostgreSQL

    M->>F: POST /sites/42/daily-logs (form fields, CSRF token)
    F->>F: authenticated session and CSRF checked
    F->>C: create(siteId, @Valid DailyLogForm, BindingResult)
    alt form invalid (Bean Validation)
        C-->>M: 200, form re-rendered with field errors (no service call, no transaction)
    else form valid
        C->>S: create(siteId, command built from the form)
        S->>S: @PreAuthorize (SITE_MANAGER of this site), evaluated before the transaction
        Note over S,DB: @Transactional begins (connection taken from HikariCP)
        S->>R: load Site, check date not in the future and no log exists for (site, date)
        R->>DB: SELECT
        S->>R: save(new DailyLog, status DRAFT)
        R->>DB: INSERT daily_log (and daily_log_aud and revinfo via Envers)
        Note over S,DB: commit: flush, UNIQUE (site_id, log_date) checked, connection returned
        S-->>C: id of the new log (no entity leaves the service)
        C-->>M: 302 redirect to /sites/42, flash "Daily log saved"
        M->>F: GET /sites/42
        F->>C: SiteController.detail (read-only service calls, no entity in the model)
        C-->>M: 200, site overview with the flash message
    end
```

- **Transaction boundary:** starts when the call enters the service proxy and ends at commit,
  before the controller builds the redirect. The controller and the view run outside any
  transaction; with `open-in-view=false` they cannot trigger lazy loading.
- **Authorization:** `@PreAuthorize` is checked by the method-security interceptor, which by
  default sits outside the transaction interceptor, so a denied call never opens a transaction.
  A denial returns 403 (screen: error page; API: `ProblemDetail`).
- **Validation in two places:** field format on the form (`@NotNull`, `@Size`, ...); business
  rules (one log per site and day, site must be active) in the service, backed by the database
  constraint.
- **REST variant:** `POST /api/v1/sites/42/daily-logs` with a JSON request record goes to the
  **same** service method. Success answers `201 Created` with a `Location` header and a
  response record; a validation error answers 400 and a domain error its `ProblemDetail`
  status, instead of a re-rendered form or a flash message.

Classes: `DailyLogController` (screen), `DailyLogApiController` (REST), `DailyLogService`
(rules and `@PreAuthorize`).

### 6.2 Signing off a daily log, and two users at the same time

The edit form and the sign-off form both carry the log's `version` as a hidden field.
Below, user A signs off while user B saves a change to a work entry of the same log; both
opened the page at `version = 7`.

```mermaid
sequenceDiagram
    autonumber
    actor A as User A (sign-off)
    actor B as User B (edit work entry)
    participant S as DailyLogService
    participant DB as PostgreSQL (daily_log row, triggers)

    A->>S: signOff(logId, version 7)
    Note over S,DB: transaction A begins
    S->>DB: SELECT daily_log (status DRAFT, version 7)
    S->>S: status is DRAFT or REOPENED, form version equals 7
    S->>DB: UPDATE daily_log SET status = SIGNED_OFF, version = 8 WHERE id = ? AND version = 7
    DB->>DB: trigger on daily_log: OLD.status is not SIGNED_OFF, change allowed
    Note over S,DB: commit A, 1 row updated

    B->>S: updateWorkEntry(logId, entryId, version 7)
    Note over S,DB: transaction B begins
    S->>DB: SELECT daily_log with OPTIMISTIC_FORCE_INCREMENT (status SIGNED_OFF, version 8)
    alt normal case: the service sees the new state
        S-->>B: domain exception (log locked, or stale version 7 vs 8), rollback, 409
    else B read the log before A committed
        S->>DB: UPDATE work_entry
        DB-->>S: trigger on work_entry finds parent SIGNED_OFF, raises error
        S-->>B: rollback, 409
    else B wrote first and A's UPDATE runs at the same time
        S->>DB: at commit, UPDATE daily_log SET version = 8 WHERE id = ? AND version = 7
        DB-->>S: waits for A's row lock, re-checks WHERE after A commits, 0 rows
        S-->>B: ObjectOptimisticLockingFailureException, rollback, 409
    end
```

- **Who wins:** whichever transaction updates the `daily_log` row first. PostgreSQL row locks
  serialize the two writes; under `READ COMMITTED` the loser's `WHERE version = 7` is
  re-evaluated against the committed row and matches nothing. The second request always ends
  in **409 Conflict** (`ProblemDetail` in the API, flash error plus reload on the screen); no
  update is lost.
- **Why `OPTIMISTIC_FORCE_INCREMENT`:** B changes only a child (`work_entry`). Without the
  forced increment the root's `version` would not change and the conflict with A's sign-off
  could go unnoticed ([ADR-0001](../adr/0001-persistence-model.md), decision 6).
- **Where the triggers act:** last line of defence. The service rejects edits of a
  `SIGNED_OFF` log first (domain exception → 409); the triggers on `daily_log`, `work_entry`
  and `crew_assignment` reject any `INSERT`/`UPDATE`/`DELETE` that reaches the database anyway
  (a bug in the service, a race like the second branch above, or manual SQL). The exact rules
  are in [Database schema — Locked daily logs](./database.md#locked-daily-logs).
- **Reopen** follows the same pattern: a `LogReopenRequest` with a reason; on approval by a
  safety supervisor the log goes to `REOPENED`, `revision` + 1, and the changes made while
  reopened are read back from the Envers revisions ([section 11](#11-ar1-audited-reopen),
  [ADR-0003](../adr/0003-reopen-audit-trail.md)).

Where it lives: version check in the service (`DailyLogRules.requireVersion`),
`OPTIMISTIC_FORCE_INCREMENT` (`findForChildUpdateById`), triggers, 409 page. The stale-version
and lock cases are tested against PostgreSQL in `DailyLogAggregateFlowTests`
(`childChangeBumpsTheLogVersionAndAStaleVersionIsRefused`, `signOffLocksTheLogAndItsChildren`);
`ConcurrentDecisionTests` signs off and decides reopen requests from two threads at the same
time, and edits work entries and crew rows of the same log concurrently.

### 6.3 Shift note → AI draft → site manager review → supervisor sign-off

Since V14 (14 Dec 2026, [ADR-0002 amendment](../adr/0002-ai-integration.md#amendment-2026-12-14-site-manager-reviews-the-draft-first))
two people review a draft, one after the other.

```mermaid
sequenceDiagram
    autonumber
    actor M as Site manager
    actor V as Safety supervisor
    participant S as IncidentDraftService
    participant P as IncidentDraftExtractor (port)
    participant X as Adapter (Anthropic or stub)
    participant R as IncidentDraftReviewService
    participant DB as PostgreSQL

    M->>S: POST shift note (site, note), @PreAuthorize own site
    S->>DB: tx 1: upsert ai_request_usage +1 (over the cap: rollback, 429)
    S->>P: extract(note, active crews, UI locale), no transaction, no connection held
    P->>X: Claude via Spring AI (profile ai) or keyword stub
    X-->>S: IncidentDraftProposal (or extraction exception)
    S->>S: validate: complete, or reason (manual_input_reason)
    S->>DB: tx 2: INSERT incident_draft MANAGER_REVIEW, ai_* columns = proposal (nobody notified)
    M->>R: Save draft / Send to supervisor (incident fields, AR2 fields for HIGH / CRITICAL)
    R->>DB: SELECT incident_draft FOR UPDATE, still MANAGER_REVIEW? (else 409)
    R->>R: sign-off checks: required fields, AR2 fields, not in the future, within the site period (else 422)
    R->>DB: UPDATE draft PENDING_REVIEW, submitted_by / submitted_at; notification AI_DRAFT_SUBMITTED to supervisors
    V->>R: Sign and create incident (pre-filled form), @PreAuthorize supervisor and sent (else 403)
    R->>DB: SELECT incident_draft FOR UPDATE, still with the supervisor? (else 409)
    R->>DB: INSERT incident (SIGNED_OFF, AR2 rules), UPDATE draft ACCEPTED + incident_id, one transaction
```

The AI never writes an `Incident`: only the supervisor's signature creates one. The manager may
instead *Discard* his unsent draft (`DISCARDED`), and the supervisor may *Reject* a sent one
(`REJECTED`). Details in [section 15](#15-ai-incident-drafts) and
[ADR-0002](../adr/0002-ai-integration.md).

## 7. Cross-cutting concerns

| Concern | Design | Details |
|---|---|---|
| **Security** | Form login with users from the database (BCrypt), four roles. URL rules in the `SecurityFilterChain` (public: health check, login, static assets); business authorization with `@PreAuthorize` on service methods, including ownership checks (a site manager only edits logs of the sites they manage). The Thymeleaf security dialect hides actions; it does not replace the service check. REST API secured with the same rules (same session, same CSRF protection). Deactivating a user or changing the role ends the user's open sessions (`SessionRegistry` + `UserSessionExpirer`). | [Section 8](#8-security); REST API in [section 10](#10-rest-api). |
| **Auditing** | Three layers: `LogReopenRequest` records **why** and who requested/decided; the domain aspect `DomainActionAspect` records **which action** (sign-off, reopen, incident and corrective action changes), by whom and with which outcome in `domain_action`; Hibernate Envers records **what changed** (before/after per revision) on `DailyLog`, `WorkEntry`, `CrewAssignment`. See [ADR-0003](../adr/0003-reopen-audit-trail.md). | `@Audited` on the three entities, `revinfo` with the user, append-only tables (V5); append-only `domain_action` (V7); before/after history page `/daily-logs/{id}/history` ([sections 11](#11-ar1-audited-reopen) and [13](#13-domain-action-aspect)). |
| **Concurrency** | `@Version` on `DailyLog` and `Incident`; `OPTIMISTIC_FORCE_INCREMENT` when a child changes (work entry, crew row, corrective action); `SELECT ... FOR UPDATE` on a reopen request and on an AI draft while it is decided; atomic upsert for the AI request counter; conflict → 409 (section 6.2). | `ConcurrentDecisionTests` runs concurrent sign-offs, reopen decisions and child edits in parallel threads against PostgreSQL. |
| **i18n** | All UI text from `messages.properties` (en) and `messages_hr.properties` (hr); `fallback-to-system-locale: false`, so an unsupported language falls back to English. `WebConfig`: `?lang=hr` is read by a `LocaleChangeInterceptor` and stored in the `lang` cookie by a `CookieLocaleResolver` (default English, one year); an invalid value is ignored. Flash messages and domain errors are message keys, translated when the page renders. | Every screen, validation message, error page, notification and REST error. The user's `preferred_language` is applied at login. Checked by two audit tests ([section 18](#18-internationalisation)). |
| **Error handling** | Domain exceptions thrown by services; `ApiExceptionHandler` (`@RestControllerAdvice`) → `ProblemDetail` for `/api/**`; screens get flash errors or an error page. No stack traces or internal messages in responses (`include-stacktrace: never`, `include-message: never` outside `dev`). | Screens: controller advices below; REST: [section 10](#10-rest-api). |
| **Scheduling** | Two daily `@Scheduled` jobs (overdue corrective actions, unsigned log reminder), protected against double execution by ShedLock ([ADR-0004](../adr/0004-scheduling-lock.md)). Each job calls a service method, which holds the transaction. The overdue job is what moves a corrective action from `OPEN` to `OVERDUE`. | [Section 17](#17-scheduled-jobs). |
| **Transactions** | `@Transactional` on services only (`readOnly = true` for queries); `open-in-view=false`. | Short transactions, so a pool of 5 connections is enough (README, *HikariCP configuration*). |
| **Health** | `/actuator/health` public, used by Docker and the Render health check; no details exposed. | Also checks the database connection. |

### Controller advices (screens)

Two `@ControllerAdvice` classes in `common.web` serve the Thymeleaf screens.

| Advice | Scope | What it does |
|---|---|---|
| `WebExceptionHandler` | `annotations = Controller.class` | Optimistic-lock conflict (stale version from the form, or concurrent commit) → **409** page `error/409` with "changed by someone else" and a reload link. `LogLockedException` → redirect to the log detail with an error flash. `InvalidTransitionException`, `DeletionNotAllowedException` → redirect back (`SafeRedirects`) with the error flash. `NotFoundException` → **404** page. `DataAccessException` whose cause is the `daily_log_locked` trigger message, or any `DataIntegrityViolationException` → **409** page; anything else is re-thrown to the generic error page. |
| `LayoutModelAdvice` | `basePackages = "hr.algebra.sitelog"` | Adds what the layout needs to every model: `currentUser`, `unreadCount`, the newest 10 unread `notifications`, `openIncidentCount`. Skipped for handlers with `@ResponseBody` (every `@RestController`): a JSON response has no layout, so each REST call saves these 4 queries. |

`LayoutModelAdvice` is restricted to the application's own package on purpose: Spring Boot's
`BasicErrorController` (403, 404 for unknown URLs, 500) must render even when the database is the
cause of the error, so the error pages do not query it, and the layout treats those attributes as
optional. The error templates (`error/403.html`, `404`, `409`, `500`, fallback `error.html`) show
translated text only, never a stack trace or exception message.


## 8. Security

The REST API goes through the same chain and the same service rules. Two layers, each with its own job: the **filter chain** decides who
may reach a URL at all, **method security** on the services decides who may perform an
operation. The services are the rule; the URL rules and the hidden buttons are additional.

```mermaid
flowchart LR
    req["HTTP request"] --> chain
    subgraph chain["SecurityFilterChain (SecurityConfig)"]
        direction TB
        csrf["CSRF check on POST"]
        url["URL rules<br/>public / /admin/** ADMIN /<br/>crew forms + POSTs ADMIN /<br/>everything else authenticated"]
        csrf --> url
    end
    chain -->|"anonymous on a protected URL"| login["302 /login<br/>(/api/**: 401 ProblemDetail)"]
    chain --> ctrl["@Controller<br/>(binds form, no rules)"]
    ctrl --> proxy
    subgraph proxy["Service proxy"]
        direction TB
        pre["@PreAuthorize<br/>hasRole(...) and @siteAccess..."]
        tx["@Transactional method"]
        pre --> tx
    end
    pre -->|"refused: AccessDeniedException"| forbidden["403 page<br/>(user's language;<br/>/api/**: 403 ProblemDetail)"]
```

### URL level: `SecurityConfig`

| Rule | Paths | Why at URL level |
|---|---|---|
| Public | `/login`, `/error`, `/actuator/health`, `/css/**`, `/js/**`, `/img/**`, `/favicon.ico` | Needed before sign-in (login page and its assets) and by the Docker / Render health check. |
| Public | `GET /api/v1/csrf` | A REST client needs a CSRF token before it can `POST /login` ([section 10](#10-rest-api)). The token is bound to the caller's own session, so handing it out reveals nothing. |
| `ADMIN` | `/admin/**` (user administration) | Second line of defence next to `@PreAuthorize("hasRole('ADMIN')")` on `UserService`. |
| `ADMIN` | `GET /crews/new`, `GET /crews/*/edit`, every `POST` under `/crews` | Refused before form binding and validation, so a non-admin never sees the crew form, not even re-rendered with errors. The crew list stays readable. |
| Signed in | everything else, including `/api/**`, `/v3/api-docs` and `/swagger-ui.html` | Every page shows site data; no anonymous reading. |

### Method level: `@PreAuthorize` on the services

`MethodSecurityConfig` carries `@EnableMethodSecurity`. Every service class has
`@PreAuthorize("isAuthenticated()")` for its read methods, and each write method narrows it:

| Service methods | Expression |
|---|---|
| Sites (create, update, delete, manager options), crews (create, update, delete), all of `UserService` except the profile | `hasRole('ADMIN')` |
| `DailyLogService.create`, `SiteService.getSummaryForNewLog` (the *New daily log* form) | `hasRole('SITE_MANAGER') and @siteAccess.canManageSite(#siteId)` |
| Daily log update, sign-off, delete, edit form; work entry and crew row create / update / delete | `hasRole('SITE_MANAGER') and @siteAccess.canManageLog(#dailyLogId)` (or `#id`) |
| Incident: report; *Report incident* form options | `hasRole('SITE_MANAGER') and @siteAccess.canManageSite(#siteId)` |
| Incident: edit, edit form | `hasRole('SAFETY_SUPERVISOR') or (hasRole('SITE_MANAGER') and @incidentAccess.isOnOwnSite(#id))`; the service then allows a site manager only while `REPORTED` |
| Incident: start review, sign-off, close | `hasRole('SAFETY_SUPERVISOR') or (hasRole('SITE_MANAGER') and @incidentAccess.isLowSeverityOnOwnSite(#id))`; the service repeats the severity check on the loaded record |
| Incident: delete | `hasRole('SITE_MANAGER') and @incidentAccess.isOnOwnSite(#id)` |
| Corrective action: create, edit, delete, form | `hasRole('SAFETY_SUPERVISOR')` |
| Corrective action: mark as done (and the access check of its modal, `checkMayComplete`) | `hasRole('SAFETY_SUPERVISOR') or @incidentAccess.isAssignee(#actionId)` |
| Reopen: request | `hasRole('SITE_MANAGER') and @siteAccess.canManageLog(#dailyLogId)` |
| Reopen: approve, reject, pending queue | `hasRole('SAFETY_SUPERVISOR')` |
| AI draft: create from a shift note | `hasRole('SITE_MANAGER') and @siteAccess.canManageSite(#siteId)` |
| AI draft, site manager step (V14): manager form, submit, discard | `hasRole('SITE_MANAGER') and @incidentDraftAccess.isOnOwnSite(#id)` |
| AI draft, supervisor step: review form, reject, accept | `hasRole('SAFETY_SUPERVISOR') and @incidentDraftAccess.wasSent(#id)` |
| AI draft: update (*Save draft*, either step) | `(hasRole('SAFETY_SUPERVISOR') and @incidentDraftAccess.wasSent(#id)) or (hasRole('SITE_MANAGER') and @incidentDraftAccess.isOnOwnSite(#id))`; the service then checks the status is in the caller's hands (409 otherwise) |
| `IncidentService.createSignedOffFromDraft` | `hasRole('SAFETY_SUPERVISOR')` |
| AI draft: read, list, own daily usage | `isAuthenticated()` |
| Profile, preferred language, password change | `isAuthenticated()` |

- **Why on the services:** the REST API and any future caller go through the same methods,
  so one rule protects screens and API. A refused call throws `AccessDeniedException` before the
  method body and before the transaction opens.
- **`IncidentAccess`** (`incident.service`, bean name `incidentAccess`) does the same for incidents:
  `isOnOwnSite`, `isLowSeverityOnOwnSite` (own site **and** `LOW` / `MEDIUM`), `isAssignee` (the
  signed-in user is the assignee of the corrective action).
- **`IncidentDraftAccess`** (`ai.service`, bean name `incidentDraftAccess`, V14) for AI drafts:
  `isOnOwnSite` (the draft is on a site the user manages) and `wasSent` (the site manager has
  sent it; a supervisor has no right on an unsent draft, 403). 409 is left to the service when
  the draft was the caller's business but its status moved on.
- **`SiteAccess`** (`site.service`, bean name `siteAccess`) answers only "is the signed-in user
  the manager of this site / of this log's site?" (`existsByIdAndManager_Id`,
  `existsByIdAndSite_Manager_Id`). The role is checked in the expression itself. An id that does
  not exist answers `true`, so the service throws its not-found exception and the user sees 404
  instead of a misleading 403; nothing is revealed, since every signed-in user may read every site.
- **Why a separate `MethodSecurityConfig`:** the `@WebMvcTest` slices import `SecurityConfig` and
  mock the services. Keeping `@EnableMethodSecurity` out of `SecurityConfig` keeps those slices
  free of method-security proxies; the rules are tested on the real services instead
  (`MethodSecurityTests`, `RoleAccessMatrixTests`).
- **In the templates** the Thymeleaf security dialect hides actions the user may not perform:
  `sec:authorize="hasRole('ADMIN')"` for admin actions, and for the own-site rule a flag computed
  once per page with `th:with` (`#authorization.expression('hasRole(''SITE_MANAGER'')') and
  @siteAccess.canManageSite(site.id)`, or `canManageLog(log.id)` on the log detail). This is
  cosmetic only.

The resulting permission matrix per role is in
[Domain model — Permissions](./domain-model.md#permissions).

### Login, session and logout

```mermaid
sequenceDiagram
    autonumber
    actor U as User
    participant F as SecurityFilterChain
    participant P as DaoAuthenticationProvider
    participant D as AppUserDetailsService
    participant H as PreferredLanguageLoginSuccessHandler

    U->>F: POST /login (email, password, _csrf)
    F->>P: authenticate
    P->>D: loadUserByUsername(email)
    D-->>P: AppUserPrincipal (id, role, language, active, BCrypt hash)
    alt inactive or wrong password
        P-->>U: 302 /login?error (same message for both)
    else valid
        P->>P: erase hash from the principal, new session id
        F->>H: onAuthenticationSuccess
        H-->>U: lang cookie = preferred language, 302 to the saved page or /sites
    end
```

| Topic | Implementation |
|---|---|
| Users | `AppUserDetailsService` looks the e-mail up case-insensitively in `app_user` with its role (one query). `AppUserPrincipal` is a copy of the row, not the JPA entity (the session outlives the persistence context); authority `ROLE_<role>`. |
| Passwords | `BCryptPasswordEncoder` (strength 10), the same algorithm as the hashes in the `V4` seed. Policy: at least 12 characters, at most 72 bytes (BCrypt's input limit); a change requires the current password and a confirmation. |
| Inactive user | `isEnabled()` is the `active` flag; the provider refuses the login before checking the password. The page shows the same message as for a wrong password, so it does not reveal which e-mails exist. |
| Language at login | `PreferredLanguageLoginSuccessHandler` writes the user's `preferred_language` through the application's `LocaleResolver` (the `lang` cookie of section 7), then continues to the saved request or `/sites`. |
| Current user | `SecurityContextCurrentUserProvider`: `currentUserId()` reads the id from the principal without a query; `findCurrentUser()` reloads name and role, so a name changed on the profile shows at once. The Envers `AuditRevisionListener` records the same user. |
| CSRF | On (Spring Security default) for screens and the REST API alike. Thymeleaf forms with `th:action` get the hidden `_csrf` field automatically; REST clients send the token from `GET /api/v1/csrf` in the `X-CSRF-TOKEN` header. A POST, PUT or DELETE without a valid token answers 403. The token stays in the session (`HttpSessionCsrfTokenRepository`, the default). |
| Session | HTTP session with Spring Security's default session-fixation protection (new session id at login). In `prod` the cookie is `Secure`, `HttpOnly`, `SameSite=Lax`. |
| Session expiry on account change | The role and the `active` flag are copied into the session at login, so without more a deactivated user would keep working and a demoted one would keep the old rights until signing out. `SecurityConfig` registers every login in a `SessionRegistry` (`sessionConcurrency`, `maximumSessions(-1)`: no limit on sessions per user) and an `HttpSessionEventPublisher` (removes timed-out and logged-out sessions from the registry and follows the session id change at login). When the admin deactivates a user or changes the role, `UserService` calls `UserSessionExpirer.expireAfterCommit`: **after the commit** every session of that user is marked expired (expiring before the commit would let a login in between read the old state and survive). On the user's next request the `ConcurrentSessionFilter` invalidates the session: screens go to `/login?expired` (with a message), `/api/**` gets 401 `ProblemDetail` (`ApiSecurityHandlers.expiredSessionStrategy`). The registry is in memory, which matches the single Render instance with in-memory Tomcat sessions; several instances would need a shared session store. Tests: `UserSessionExpirerTests`, `SessionLifecycleTests`. |
| Logout | `POST /logout` with the CSRF token (a GET link cannot log anyone out); invalidates the session, deletes `JSESSIONID`, redirects to `/login?logout`. |
| Refused calls | Screens: signed-in user → 403 page in the user's language; anonymous → redirect to `/login`. `/api/**`: 403 and 401 as `ProblemDetail` JSON. One entry point and one access-denied handler decide by path (`ApiSecurityHandlers`), so a screen request is never answered with JSON. Tested over real HTTP in `ForbiddenCallsHttpTests` (database unchanged after a refused POST, missing or forged CSRF token, inactive user, logout, session fixation) and `RestApiHttpTests` (401 on the API, redirect on the screens, 403 without the CSRF header). |

## 9. Deployment

Deployed on Render at https://sitelog-aq2e.onrender.com. Full procedure, environment variables, redeploy and the wake-up steps before a demo:
[Deployment (Render + Supabase)](../operations/deployment.md).

```mermaid
flowchart LR
    dev["git push to main"] --> gh["GitHub repository"]
    gh -->|"auto-deploy on commit<br/>(render.yaml Blueprint)"| build["Render build<br/>multi-stage Dockerfile:<br/>JDK 25 build, JRE 25 runtime"]
    build --> app["SiteLog container<br/>profile prod, non-root,<br/>health check /actuator/health"]
    browser["Browser"] -->|"HTTPS"| proxy["Render proxy<br/>(TLS ends here)"]
    proxy -->|"HTTP + X-Forwarded-*"| app
    app -->|"JDBC, HikariCP (5),<br/>sslmode=require"| pooler["Supabase Supavisor<br/>session pooler :5432"]
    pooler --> pg[("Supabase PostgreSQL 17<br/>Flyway migrates on boot")]
```

| Decision | Choice | Reason |
|---|---|---|
| Image | Multi-stage `Dockerfile` (`eclipse-temurin:25-jdk-alpine` build, `25-jre-alpine` runtime), not buildpacks | The same image runs locally (`docker compose up`) and on Render; the build is explicit and reviewable; the runtime has no JDK or Maven and runs as a non-root user. |
| Service definition | `render.yaml` Blueprint (free plan, Frankfurt, auto-deploy on commit, health check) | Versioned with the code; secrets are only names (`sync: false`), values are entered in the Render dashboard. |
| Database connection | Supavisor **session** pooler, port 5432, TLS required | The direct connection is IPv6 only, which Render does not reach; the transaction pooler (6543) breaks server-side prepared statements and session state. In session mode each Hikari connection holds one pooler connection, hence the small pool (README, *HikariCP configuration*). |
| Configuration | `application-prod.yml` reads `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` with no defaults | A missing variable fails the startup instead of connecting somewhere else; Render keeps the previous deploy. |
| Exposure | Only `/actuator/health` (no details); no stack trace or message in error responses | Nothing about the configuration leaks through the deployed instance. |
| AI provider | `ANTHROPIC_API_KEY` as a Render secret (`sync: false`); `SPRING_PROFILES_ACTIVE=prod,ai` only after the key is set | With `ai` and no key the startup fails (no default on purpose); with `prod` alone the stub answers, so the deployment never depends on the provider. Spend limit in the Anthropic Console on top of the per-user cap. |
| Startup on 0.1 CPU | `-XX:TieredStopAtLevel=1 -XX:+UseSerialGC` in `JAVA_TOOL_OPTIONS` (Dockerfile) | Measured locally with the free plan's limits: 349 s → 168 s to start, at the cost of peak throughput the application does not need. |
| Memory on 512 MB | `-XX:MaxRAMPercentage=40` in the same variable (heap ceiling ~205 MB) | With 75 % (heap up to 384 MB) plus ~240 MB outside the heap, the first `/v3/api-docs` pushed the process past 512 MB and the kernel killed the container (exit 137). Live data after a full GC is ~57 MB; with 40 % the peak stayed at 457–470 MB. Measurements in [Deployment — Memory](../operations/deployment.md#memory-oom-kill-on-the-first-v3api-docs). A `JAVA_TOOL_OPTIONS` set in the Render dashboard would replace all three options. |

## 10. REST API

Package `hr.algebra.sitelog.api`. The API is a second entry point to
the **same services** as the screens: the controllers map JSON records to the service commands
and the service view records back to response records. No entity leaves the service, no rule
lives in a controller, and `@PreAuthorize` protects both entry points with one set of rules.

### Resources

Base path `/api/v1`. The full list with request and response schemas is the OpenAPI document.

| Resource | Endpoints |
|---|---|
| Sites | `GET /sites` (paged), `GET /sites/{id}`, `POST /sites`, `PUT /sites/{id}`, `DELETE /sites/{id}` |
| Daily logs | `GET /sites/{siteId}/daily-logs` (paged), `POST /sites/{siteId}/daily-logs`, `GET` / `PUT` / `DELETE /daily-logs/{id}`, `POST /daily-logs/{id}/sign-off` |
| Work entries | `GET` / `POST /daily-logs/{logId}/work-entries`, `GET` / `PUT` / `DELETE .../work-entries/{id}` |
| Crew assignments | `GET` / `POST /daily-logs/{logId}/work-entries/{entryId}/crew-assignments`, `GET` / `PUT` / `DELETE .../crew-assignments/{id}` |
| Incidents | `GET /incidents` and `GET /sites/{siteId}/incidents` (paged, filter by status and severity), `POST /sites/{siteId}/incidents`, `GET` / `PUT` / `DELETE /incidents/{id}`; workflow steps `POST /incidents/{id}/start-review`, `/sign-off`, `/close` |
| Corrective actions | `GET` / `POST /incidents/{incidentId}/corrective-actions`, `GET` / `PUT` / `DELETE .../corrective-actions/{id}`, `POST .../corrective-actions/{id}/done` |
| Reopen requests | `GET` / `POST /daily-logs/{id}/reopen-requests`, `GET .../reopen-requests/{requestId}`, `POST .../{requestId}/approve`, `POST .../{requestId}/reject`; supervisor queue `GET /reopen-requests` |
| Revisions | `GET /daily-logs/{id}/revisions` (Envers history with before/after) |
| Compliance report (AR3) | `GET /reports/compliance` (filter `siteId`, `from`, `to`), `GET /reports/compliance/corrective-actions` (paged, `status` = `ALL` / `OPEN` / `DONE` / `OVERDUE`) — [section 16](#16-ar3-compliance-report) |
| Incident drafts (AI) | `POST /incident-drafts` (shift note → draft `MANAGER_REVIEW`, 201 + `Location` of the draft), `GET /incident-drafts` (paged; without `status` the caller's queue: a site manager's unsent drafts, everyone else's the sent drafts; filter `siteId`, `status`), `GET /incident-drafts/usage`, `GET /incident-drafts/{id}`; `PUT /incident-drafts/{id}` (*Save draft*, site manager before sending or supervisor after); site manager `POST .../{id}/submit`, `POST .../{id}/discard`; supervisor `POST .../{id}/reject`, `POST .../{id}/accept` (201 + `Location` of the **incident**) — [section 15](#15-ai-incident-drafts) |
| CSRF token | `GET /csrf` (public) |

Workflow steps (sign-off, start review, close, approve, reject, done, submit, discard, accept) are `POST` on a
sub-resource, not a `PUT` of the `status` field: each step has its own rule and its own
permission, and a client cannot jump to a state the workflow does not allow.

### Conventions

| Topic | Rule |
|---|---|
| Create | `201 Created`, `Location` header with the new resource's URL, response record in the body. |
| Update, workflow step | `200 OK` with the updated resource. |
| Delete | `204 No Content`. |
| Paging | `?page=&size=&sort=property,dir` on the collections; `size` at most 100; sortable properties are whitelisted per resource (for example `code`, `name`, `startDate` for sites); an unknown sort property answers **400** (the screens ignore it instead), so a client learns about its typo. Response: `PageResponse` (`content`, `page`, `size`, `totalElements`, `totalPages`, `first`, `last`, `sort`). |
| Optimistic lock | The `version` the client last read travels **in the request body** (query parameter `?version=` on `DELETE`), the same contract as the hidden field of the forms. A stale version or a concurrent commit answers **409**. `If-Match` / `412` was not used: the screens and the API share one service signature with an explicit version, and 409 is what the forms already answer. |
| Errors | RFC 9457 `ProblemDetail` (`application/problem+json`) for every error, see below. |
| Documentation | springdoc-openapi 3.2.0: OpenAPI 3.1 document at `/v3/api-docs`, Swagger UI at `/swagger-ui.html`, only `hr.algebra.sitelog.api` and `/api/**` documented. Both need a signed-in user. Every operation lists its status codes with example `ProblemDetail` bodies. |

### Error responses

`ApiExceptionHandler` (`@RestControllerAdvice(basePackages = "hr.algebra.sitelog.api")`,
`@Order(HIGHEST_PRECEDENCE)` so it wins over `WebExceptionHandler`, which matches every
`@Controller` and therefore also `@RestController`). Every body has `type`, `title`, `status`,
`detail` (in the request's language), `instance` (the path) and `code` (the stable message
key); field errors add `errors[]` with `field`, `code`, `message`.

Errors raised by Spring MVC itself before or around the controller (malformed JSON, wrong
parameter type, unsupported content type) also get a `code` and a `detail` in the request's
language, not Spring's English default text.

A second advice, `ApiRouteExceptionHandler` (no package scope,
`@Order(HIGHEST_PRECEDENCE + 1)`), covers the requests that never reach an API controller: an
unknown path under `/api/**` (**404**, `code` `error.api.routeNotFound`) and a known path with the
wrong method (**405**, `code` `error.api.methodNotAllowed`, plus the `Allow` header). A scoped
advice cannot see them because there is no API handler yet when they happen; without this
advice Spring Boot's `/error` answered with its own JSON. The advice decides by path with the
same matcher as the security chain (`ApiRequests.API`); for any other URL it re-throws, so the
screens keep the HTML error pages. Tests: `RestApiErrorContractHttpTests`
(`unknownApiPath_is404Problem_notBootsDefaultJson`,
`wrongMethodOnApiPath_is405ProblemWithAllow_inTheCookieLanguage`,
`screens_keepTheHtmlErrorPages`).

| Status | When |
|---|---|
| 400 | Bean Validation of the request body (`errors[]` per field), malformed JSON, wrong parameter type, missing `version`, unknown sort property. |
| 401 | Not signed in (written by the filter chain, `ApiAuthenticationEntryPoint`). |
| 403 | `@PreAuthorize` refused the call (including a supervisor on an AI draft the site manager has not sent), or the CSRF token is missing or wrong (`ApiAccessDeniedHandler`). |
| 404 | Record not found, or no API endpoint at the path (`ApiRouteExceptionHandler`). |
| 405 | The path exists, but not for this HTTP method; `Allow` lists the supported ones. |
| 409 | Stale `version` or concurrent commit; signed-off (locked) log; workflow step not allowed in the current state; delete refused; database constraint or lock trigger. |
| 415 | A request body with a `Content-Type` the endpoint does not accept (the API reads JSON). |
| 422 | Well-formed request refused by a business rule on a field (duplicate code, future date, date outside the site's period, a site period that would leave out existing logs or incidents, inactive crew, past due date, blank or too long shift note, missing completion note); for a `HIGH` / `CRITICAL` incident or AI draft sent / signed without the AR2 fields, `MissingSeverityFieldsException` with one entry in `errors[]` per missing field. |
| 429 | The caller's daily AI request cap is used up (`POST /incident-drafts`); nothing is stored. |
| 500 | Anything else, without internals in the body. |

Example, `POST /api/v1/sites/3/incidents` with severity `HIGH` and two AR2 fields missing:

```json
{"type":"about:blank","title":"Unprocessable Content","status":422,
 "detail":"High and Critical incidents need root cause, witnesses, medical treatment and authority notification.",
 "instance":"/api/v1/sites/3/incidents","code":"incident.flash.missingFields",
 "errors":[{"field":"rootCause","code":"validation.incident.rootCause.required","message":"Root cause is required"},
           {"field":"authorityNotified","code":"validation.incident.authorityNotified.required","message":"Select Yes or No"}]}
```

### Authentication for REST clients

Decision of 2026-11-24: the API uses the **same session and the same CSRF protection** as the
screens, with no exception in the filter chain.

```mermaid
sequenceDiagram
    autonumber
    participant C as REST client (cookie jar)
    participant A as SiteLog
    C->>A: GET /api/v1/csrf
    A-->>C: 200 {headerName: X-CSRF-TOKEN, parameterName: _csrf, token}, anonymous session cookie
    C->>A: POST /login (form: email, password, _csrf)
    A-->>C: 302, new JSESSIONID (session fixation protection, new token)
    C->>A: GET /api/v1/csrf
    A-->>C: 200 {token} of the signed-in session
    C->>A: POST /api/v1/... with header X-CSRF-TOKEN and JSESSIONID
    A-->>C: 201 / 200 / ProblemDetail
```

- **Why not stateless (tokens, CSRF off for `/api/**`):** the screens already have a secure
  session login; a second authentication mechanism would be a second thing to secure and to
  test, for an API whose clients are Swagger UI, `curl` and the tests.
- **Why not `CookieCsrfTokenRepository`** (`XSRF-TOKEN` cookie readable by JavaScript): it would
  change the token storage of every screen and expose the token to any script on the page, only
  to save the client one `GET`.
- **OpenAPI:** two security schemes, `session` (cookie `JSESSIONID`) and `csrf` (header
  `X-CSRF-TOKEN`), the latter required on every `POST`, `PUT` and `DELETE`. In Swagger UI the
  browser session is reused, and the token from `GET /api/v1/csrf` is pasted once into
  *Authorize* (`persist-authorization: true` keeps it across reloads).

Tests: one `@WebMvcTest` class per API controller (status codes, `Location`, `ProblemDetail`
bodies, 403 per role), `ApiExceptionHandlerTests`, and `RestApiHttpTests` on a real Tomcat with
PostgreSQL: CSRF endpoint, 401 vs. login redirect, admin site CRUD (201 → 422 duplicate → 204 →
404), 403 for a site manager, 403 without the CSRF header, stale version 409, OpenAPI only for
signed-in users, and the `HIGH` incident flow below.

## 11. AR1: audited reopen

Classes: `LogReopenService`, `LogReopenController`, `ReopenApiController`,
`DailyLogHistoryService`. Rules in [Domain model — Reopen requests](./domain-model.md#reopen-requests).

```mermaid
sequenceDiagram
    autonumber
    actor M as Site manager (own site)
    actor V as Safety supervisor
    participant X as DomainActionAspect
    participant S as LogReopenService
    participant DB as PostgreSQL

    M->>X: request(logId, version, reason)
    X->>S: @PreAuthorize SITE_MANAGER and @siteAccess.canManageLog
    S->>DB: log SIGNED_OFF, version unchanged, no PENDING request
    S->>DB: INSERT log_reopen_request (PENDING), INSERT notification per active supervisor
    X->>DB: INSERT domain_action LOG_REOPEN_REQUESTED, SUCCESS
    V->>X: approve(logId, requestId, optional note)
    X->>S: @PreAuthorize SAFETY_SUPERVISOR
    S->>DB: SELECT log_reopen_request ... FOR UPDATE (still PENDING?)
    S->>DB: UPDATE daily_log SET status = REOPENED, revision = revision + 1 (version + 1)
    DB->>DB: V3 trigger: the one change allowed on a SIGNED_OFF row
    S->>DB: UPDATE request APPROVED, approved_by, decided_at, decision_note
    Note over S,DB: commit, then Envers writes daily_log_aud and revinfo with the supervisor
    X->>DB: INSERT domain_action LOG_REOPEN_APPROVED, SUCCESS
    M->>S: edits (DailyLogService, audited by Envers), then sign-off again
```

- **Two supervisors at once.** The request row is read with `PESSIMISTIC_WRITE`
  (`SELECT ... FOR UPDATE`, `LogReopenRequestRepository.findForDecisionById`). The second
  decision waits for the first commit, then finds the request decided and answers **409**
  (`reopen.flash.alreadyDecided`). Without the lock, an approve and a reject could both read
  `PENDING` and both write.
- **A concurrent change of the log** during the approval conflicts through `@Version` (409);
  nothing is decided.
- **Reject** needs a reason (`decision_note`, V7 `CHECK`); the log stays `SIGNED_OFF` and is not
  touched.
- **History page** `/daily-logs/{id}/history` (and `GET /api/v1/daily-logs/{id}/revisions`):
  `DailyLogHistoryService` reads the Envers revisions of the log, its work entries and their
  crew rows with `AuditReader` (three audit queries; deleted children are found through
  `relatedId`), compares each revision with the previous snapshot of the same row and lists
  before → after per field, grouped by revision with user and time. The API returns the values
  as typed JSON; the screen formats them in the reader's language (date and time patterns,
  hours as a localised number: `6.50` → `6,5` in Croatian, enum values through their message
  keys). The reopen requests and the recorded domain actions are shown next to the revisions.

Test: `ReopenAndIncidentFlowTests` (Testcontainers): sign-off → request → approve → edit →
sign-off again, with the reopen request, the Envers revisions and the `domain_action` rows
checked; rejection needs a reason and keeps the log signed off; only one pending request per log.

## 12. AR2: incident severity workflow

Classes: `IncidentService`, `CorrectiveActionService`, `IncidentAccess`,
`IncidentRules`; screens `incident/*`, `correctiveaction/form`; API `IncidentApiController`,
`CorrectiveActionApiController`. State machine and rules in
[Domain model — Incidents and corrective actions](./domain-model.md#incidents-and-corrective-actions).

| Check | Where |
|---|---|
| `HIGH` / `CRITICAL` need root cause, witnesses, medical treatment, authority notified | `IncidentRules.missingSeverityFields`, called by the service on report, on every edit and again on sign-off → `MissingSeverityFieldsException` (screen: field errors; API: 422 with `errors[]`). The form uses a validation group for the same fields (user experience only): `IncidentController` and `AssistedReportingController` only choose whether the `HighSeverity` group is validated, from the severity the user picked, so the screen can mark every missing field at once; the rule itself lives in the service, which is why the REST API, which has no such group, returns the same 422. `ck_incident_severity_fields` (V3) is the database safety net. |
| Every reported incident notifies the supervisors | `HIGH_SEVERITY_INCIDENT` (`HIGH` / `CRITICAL`) or `INCIDENT_REPORTED` (`LOW` / `MEDIUM`, V15), never to the user who acted; who may sign / close is unchanged ([section 14](#14-notifications)). |
| Incident day inside the site's period | `IncidentService.checkOccurredAt` (field error / 422) on report, edit and the incident created from a draft. |
| Mark as done needs a completion note | `CorrectiveActionService.markDone` (field error / 422); the screen opens a modal with the note on the incident detail and re-renders it with the error; `ck_corrective_action_completion_note` (V15). |
| `HIGH` / `CRITICAL` signed off only by a safety supervisor | `@PreAuthorize` with `@incidentAccess.isLowSeverityOnOwnSite(#id)` for the site manager, **and** `loadForTransition` repeats the check on the loaded record, so the rule does not depend on the expression alone. |
| A site manager cannot downgrade a `HIGH` / `CRITICAL` incident to sign it himself | `IncidentService.update` (`validation.incident.severity.downgrade`). |
| Close only when every corrective action is `DONE` | `IncidentService.close` → 409. |
| Concurrent changes | `Incident.@Version`; corrective action changes load the incident with `OPTIMISTIC_FORCE_INCREMENT` (same pattern as work entries). |

Screens: the detail page renders only the next valid step for a role that may do it; *Sign off*
stays visible but disabled while AR2 fields are missing, with the list of missing fields. The
timeline card shows the recorded domain actions of the incident. The report / edit form shows the
severity guide (`fragments/severity-guide.html`: what `LOW` … `CRITICAL` mean and "when unsure,
choose the higher one", the same definitions as the AI prompt and `ApiDocs.SEVERITY_GUIDE`).

Test over real HTTP (`RestApiHttpTests.highSeverityIncidentWorkflow`): report `HIGH` without
the fields → 422; with the fields → 201; supervisor starts review → 200; site manager signs off
→ 403; supervisor signs off → 200; corrective action → 201; close with the action open → 409;
action done → 200; close → 200.

## 13. Domain action aspect

**What the aspect intercepts:** every Spring bean method annotated with `@AuditedAction`
(pointcut `@annotation(hr.algebra.sitelog.audit.aspect.AuditedAction)`, an `@Around` advice in
`DomainActionAspect`). These 20 service methods:

| Area | Methods (`DomainActionType`) |
|---|---|
| Daily log | `DailyLogService.signOff` (`LOG_SIGNED_OFF`) |
| Reopen | `LogReopenService.request`, `approve`, `reject` (`LOG_REOPEN_REQUESTED`, `_APPROVED`, `_REJECTED`) |
| Incident | `IncidentService.report`, `update`, `startReview`, `signOff`, `close`, `delete` (`INCIDENT_REPORTED`, `_UPDATED`, `_REVIEW_STARTED`, `_SIGNED_OFF`, `_CLOSED`, `_DELETED`) |
| Corrective action | `CorrectiveActionService.create`, `update`, `markDone`, `delete` (`CORRECTIVE_ACTION_ADDED`, `_UPDATED`, `_DONE`, `_DELETED`) |
| AI draft review | `IncidentDraftReviewService.update`, `reject`, `accept` (`INCIDENT_DRAFT_UPDATED`, `_REJECTED`, `_ACCEPTED`, entity type `INCIDENT_DRAFT`; V10), `submit`, `discard` (`INCIDENT_DRAFT_SUBMITTED`, `_DISCARDED`; V14); `IncidentService.createSignedOffFromDraft` (`INCIDENT_CREATED_FROM_DRAFT`, on the new incident) |

For each call it records the action, the record id (first `Long` argument, or the returned id
for `report` and `createSignedOffFromDraft`), the signed-in user (id and e-mail, from the security context without a query),
the time, the duration and the **outcome**: `SUCCESS`, `REJECTED` (a `DomainException`, with
its message key), `DENIED` (`AccessDeniedException` from `@PreAuthorize`) or `FAILED` (anything
else, class name only). It writes one structured line to the `sitelog.audit` logger and one row
to `domain_action` (V7, append-only). The exception is always re-thrown unchanged: the aspect
observes, it never changes the result.

```mermaid
flowchart LR
    call["Controller / API call"] --> aspect
    subgraph proxy["Service proxy (CGLIB), advice order"]
        direction LR
        aspect["DomainActionAspect<br/>@Order(HIGHEST_PRECEDENCE)"] --> sec["@PreAuthorize"] --> tx["@Transactional"] --> body["service method"]
    end
    aspect -->|"after the call returns or throws"| row[("domain_action<br/>+ sitelog.audit log")]
```

- **Why outermost:** outside method security, the aspect sees refused calls (`DENIED`);
  outside the transaction, it sees failures that only happen at commit (optimistic lock
  conflict, trigger), and a `SUCCESS` row is written only after the business transaction has
  committed. `DomainActionRecorder` writes the row in its own transaction (or joins an outer
  one, then rolls back with it).
- **Recording never breaks the call:** the log line is written first; a failure to store the
  row is logged and swallowed.
- **Annotation read by reflection**, not bound as an advice parameter: binding
  (`@annotation(audited)`) needs Spring's `ExposeInvocationInterceptor` to run first, which is
  not the case for the outermost advice ("JoinPointMatch was NOT bound").
- **Only public methods called through the proxy** are intercepted; a call from inside the same
  class is not (Spring AOP limitation, documented on the annotation).
- **Where it is shown:** the incident timeline and the daily log history page list the
  `SUCCESS` rows of the record (`DomainActionService.timeline`). `DENIED`, `REJECTED` and
  `FAILED` rows stay in the table and the log for investigation.
- **Third layer of the audit trail** ([ADR-0003](../adr/0003-reopen-audit-trail.md), decision 6):
  `log_reopen_request` says why and who decided, Envers says what changed, `domain_action` says
  which action happened, by whom and how it ended.

Tests: `DomainActionAspectTests` (record id from argument or return value, `REJECTED` with
message key, `DENIED`, `FAILED` with class only, no annotation → not intercepted, no user,
storage failure does not break the call); `ReopenAndIncidentFlowTests` checks the rows against
PostgreSQL.

## 14. Notifications

`NotificationPublisher` creates notifications for other services; it has no
`@PreAuthorize` (the caller's rule already decided that the event may happen, and the scheduled
jobs have no signed-in user) and joins the caller's transaction, so a rolled-back change sends
nothing.

| Event | Producer | Recipients |
|---|---|---|
| `REOPEN_REQUESTED` | `LogReopenService.request` | every **active** safety supervisor; link to the log |
| `HIGH_SEVERITY_INCIDENT` | `IncidentService.report` (`HIGH` / `CRITICAL`), and `update` when the severity is raised to `HIGH` / `CRITICAL` | every **active** safety supervisor except the user who caused it (`notifyRoleExcept`); link to the incident |
| `INCIDENT_REPORTED` (V15) | `IncidentService.report` when the incident is `LOW` / `MEDIUM` | every **active** safety supervisor except the reporter; link to the incident |
| `HIGH_SEVERITY_INCIDENT` | `IncidentService.createSignedOffFromDraft` when the signed draft is `HIGH` / `CRITICAL` | every **active** safety supervisor except the one who signed; link to the incident (a `LOW` / `MEDIUM` one notifies nobody: the team already got `AI_DRAFT_SUBMITTED`) |
| `AI_DRAFT_SUBMITTED` (V14) | `IncidentDraftReviewService.submit` (*Send to supervisor*), in its transaction | every **active** safety supervisor; link `/assisted-reporting/drafts/{id}` |
| `AI_DRAFT_CREATED` (V10, legacy) | No longer written since V14 (it was sent when a draft was created); kept so older rows still render | — |
| `CORRECTIVE_ACTION_ASSIGNED` (V15) | `CorrectiveActionService.create`, and `update` when the assignee changes | the new assignee, unless they assigned it to themselves; link to the incident |
| `CORRECTIVE_ACTION_OVERDUE` | `CorrectiveActionOverdueService.markOverdue` (nightly job) | every **active** safety supervisor and the action's assignee if active (once, also when the assignee is a supervisor); link to the incident |
| `DAILY_LOG_UNSIGNED` | `UnsignedDailyLogReminderService.remind` (morning job) | the site's manager if active; link to the log; at most once per log and day |

A notification stores a message key and its arguments (`title` = `notification.type.<TYPE>`,
`body_key` + `body_args`, V7), never finished text; the bell and the list page render it in the
reader's language. Only the recipient can see or mark it as read.

## 15. AI incident drafts

Package `hr.algebra.sitelog.ai` (+ `api.ai`). Decision and rejected
alternatives: [ADR-0002](../adr/0002-ai-integration.md); evaluation with the real model:
[AI evaluation](../ai-evaluation.md).

### Port and adapters

```mermaid
flowchart LR
    screen["AssistedReportingController<br/>/assisted-reporting"] --> svc
    rest["IncidentDraftApiController<br/>/api/v1/incident-drafts"] --> svc
    subgraph svc["IncidentDraftService"]
        direction TB
        cap["AiRequestCap<br/>(own tx: upsert ai_request_usage)"]
        port["IncidentDraftExtractor<br/>(port)"]
        val["IncidentDraftProposalValidator"]
        save["own tx: save IncidentDraft<br/>MANAGER_REVIEW, ai_* columns"]
        cap --> port --> val --> save
    end
    port -.->|"profile ai"| anthropic["AnthropicIncidentDraftExtractor<br/>Spring AI ChatClient,<br/>prompts/incident-draft.st,<br/>native structured output"]
    port -.->|"profile !ai"| stub["StubIncidentDraftExtractor<br/>keyword rules en/hr"]
    anthropic -->|"HTTPS"| api["Anthropic API<br/>claude-haiku-5-5 (AI_MODEL)"]
```

| Part | What it does |
|---|---|
| `IncidentDraftExtractor` | `extract(shiftNote, crews, locale) → IncidentDraftProposal` (severity, category incl. `NONE`, crew ids, immediate action, rationale). Never validated by the adapter. |
| `AnthropicIncidentDraftExtractor` | System prompt from `prompts/incident-draft.st` with the active crews and the answer language as parameters; the note as the user message inside `<shift_note>` tags (tags typed in the note removed); `.entity(BeanOutputConverter)` with a lenient mapper; thinking off, effort `AI_EFFORT`. Maps failures to a `ManualInputReason` (`RATE_LIMITED`, `TIMEOUT`, `INVALID_OUTPUT`, `PROVIDER_UNAVAILABLE`). |
| `StubIncidentDraftExtractor` | Deterministic: first matching keyword list gives the category, CRITICAL / HIGH words give the severity, crews whose name appears in the note, first sentence with an action word as immediate action. Used by tests, CI, `dev` and `prod` without `ai`. |
| `IncidentDraftProposalValidator` | Allowed values, known crews, required fields; first failing rule gives the reason (`NO_INCIDENT_DETECTED`, `INCOMPLETE_OUTPUT`, `UNKNOWN_CREW`); valid fields are kept. |

### Creating a draft

`IncidentDraftService.createFromShiftNote(siteId, note, locale)`, only the site manager of the site:

1. note not blank and at most 4000 characters (else 422, nothing counted); site exists (else 404);
2. `AiRequestCap.reserve` — own short transaction, atomic upsert on `ai_request_usage`; over the
   cap (`AI_DAILY_REQUEST_LIMIT`, default 20 per user per day) → rollback and 429;
3. the extractor is called with **no transaction and no connection** held
   (`@Transactional(propagation = NOT_SUPPORTED)`; the pool has 5 connections and a call can take
   up to about 2 × `AI_TIMEOUT`);
4. the answer is validated; any extraction failure or unexpected exception becomes a reason
   (`manual_input_reason`) on the draft — never an error page or a 500;
5. own short transaction: insert `incident_draft` as `MANAGER_REVIEW`, with the AI's proposal
   both in the `ai_*` columns (never changed again) and as the first working values. **Nobody is
   notified yet** (V14).

The screen shows a loading state while waiting, the remaining requests of the day
(`aiDraft.usage`), and, when the AI could not complete the draft, the translated reason
(`aiDraft.manualReason.<REASON>`); when the provider failed, also a link to the manual incident
form.

### Review: site manager first, then the safety supervisor

`IncidentDraftReviewService`, every write method `@AuditedAction`, each one locking the draft row
first (`IncidentDraftRepository.findForReviewById`, `SELECT ... FOR UPDATE`). **403** when the
draft is not the caller's business (`@PreAuthorize` with `@incidentDraftAccess`), **409** when it
was but the status moved on (already sent, closed, a second click).

| Step | Action | Screen / REST | Effect |
|---|---|---|---|
| Site manager of the site, `MANAGER_REVIEW` | Save draft | `POST /assisted-reporting/drafts/{id}` · `PUT /api/v1/incident-drafts/{id}` | Stores any values (half done is fine): severity, category, crews, immediate action, title, description, time, daily log, the four AR2 fields. Stays `MANAGER_REVIEW`. |
| | Send to supervisor | `POST .../drafts/{id}/submit` · `POST /api/v1/incident-drafts/{id}/submit` | The checks of signing: required fields, AR2 fields for `HIGH` / `CRITICAL` (422 listing them), not in the future, within the site's period, valid crews and daily log. Then `PENDING_REVIEW` with `submitted_by` / `submitted_at`, and `AI_DRAFT_SUBMITTED` to every active supervisor. |
| | Discard | `POST .../drafts/{id}/discard` · `POST /api/v1/incident-drafts/{id}/discard` | `DISCARDED` with the manager and the time. Never reaches a supervisor. |
| Safety supervisor, sent draft (`PENDING_REVIEW` / `NEEDS_MANUAL_INPUT`) | Save draft | same as above | Corrects anything (crews: active ones, or ones the draft already named). Severity, category and immediate action complete → `PENDING_REVIEW`, else `NEEDS_MANUAL_INPUT`. No incident. |
| | Reject | `POST .../drafts/{id}/reject` · `POST /api/v1/incident-drafts/{id}/reject` | `REJECTED` with reviewer and time. No incident. |
| | Sign and create incident | `POST .../drafts/{id}/accept` · `POST /api/v1/incident-drafts/{id}/accept` | One transaction: `IncidentService.createSignedOffFromDraft` creates the incident `SIGNED_OFF` by the supervisor, reported by the note's author, with the AR2 rules (`HIGH` / `CRITICAL` fields → 422, no future date, within the site period, active crews, daily log of the same site); the draft becomes `ACCEPTED` with `incident_id`. Any refusal rolls both back. REST answers 201 with `Location` of the incident. |

Every screen of a draft shows the AI's original value next to the current one ("AI proposed X →
changed to Y") and the severity guide next to the severity select. Two requests on the same
draft (a double click on *Send*, two supervisors signing): the second waits for the row lock,
then finds the new status (409), so a draft is sent and notified once.
`uk_incident_draft_incident` prevents two incidents from one draft at the database level.

### Configuration

| Variable | Default | Profile file |
|---|---|---|
| `ANTHROPIC_API_KEY` | none (startup fails with `ai` and no key) | `application-ai.yml` |
| `AI_MODEL` | `claude-haiku-5-5` | `application-ai.yml` |
| `AI_MAX_TOKENS` | `600` | `application-ai.yml` |
| `AI_TIMEOUT` | `20s` (per attempt) | `application-ai.yml` |
| `AI_MAX_RETRIES` | `1` | `application-ai.yml` |
| `AI_EFFORT` | `low` | `application-ai.yml` |
| `AI_NATIVE_STRUCTURED_OUTPUT` | `true` | `application-ai.yml` |
| `AI_DAILY_REQUEST_LIMIT` | `20` (`0` = feature off) | `application.yml` (all profiles) |

Tests (stub or fake extractor only): `IncidentDraftProposalValidatorTests`,
`IncidentDraftServiceTests`, `AiRequestCapTests`, `AiRequestUsageRepositoryTests`,
`IncidentDraftReviewServiceTests`, `IncidentDraftFlowTests`, `StubIncidentDraftExtractorTests`,
`AnthropicIncidentDraftExtractorTests`, `AssistedReportingControllerTests`,
`IncidentDraftApiControllerTests`, `IncidentDraftHttpFlowTests`.

## 16. AR3: compliance report

Packages `hr.algebra.sitelog.report` and `api.report`.

### What it shows

For one site or for every site active in the period:

| Block | Figures |
|---|---|
| Daily logs | Expected working days, logs recorded, signed off, awaiting sign-off (draft), reopened, corrected after sign-off (`revision > 0`), days without a log. Global report: one row per site plus the *All sites* total. |
| Incidents | Count by severity, by category and by status for incidents that occurred in the period. |
| Corrective actions | Actions of the period's incidents: total, open, done, done on time, done late, overdue, and *closed on time* in % (`doneOnTime ÷ done`, empty when nothing is done). |
| Action table | One page of those actions (incident, site, assignee, due date, status, completion with the completion note and who completed it), filtered *All / Open / Done / Overdue* by the status as of today, sortable by `dueDate`, `status`, `description`, `id`. |

The counting rules are in [Domain model — Compliance report](./domain-model.md#compliance-report-ar3).

### Queries

`ComplianceReportRepository` only has aggregate JPQL queries with a constructor expression into
a record (`select new ...SiteLogCounts(...)`): the database counts, no entity is loaded, nothing
is summed row by row in Java. One report is **three statements** whatever the data volume:

| # | Query | Result |
|---|---|---|
| 1 | `dailyLogCountsBySite`: `Site left join DailyLog` in the period, grouped by site, `sum(case ...)` per status | `SiteLogCounts` per site (a site without logs still gets a row of zeros) |
| 2 | `incidentCounts`: incidents in the period grouped by severity, category, status | `IncidentCount` rows (at most 4 × 10 × 4) |
| 3 | `correctiveActionCounts`: actions joined to the period's incidents, one row of `sum(case ...)` | `CorrectiveActionCounts` |

A page of the action table adds two statements (rows + count). `ComplianceReportQueryCountTests`
asserts the statement count with Hibernate statistics.

**One site and every site are separate queries** for incidents and corrective actions
(`...OfSite` with `and i.site.id = :siteId`, `...OfAllSites` without it; a `default` method
picks one). A single query with `(:siteId is null or i.site.id = :siteId)` cannot use the site
index once pgJDBC switches to a server-side prepared statement (from the fifth execution) and
PostgreSQL picks a generic plan, built without knowing whether the parameter is null. Query 1
keeps the `is null` form: there it only filters the small `site` table, and the join to
`daily_log` is served by an index in both cases. Measured in
[Performance — section 2](../performance.md#2-composite-index-for-the-compliance-report).

### Period and time zone

- Dates `from` and `to`, both included. Defaults: `to` = today, `from` = 29 days before `to`
  (30 days). At most 366 days; `from` after `to` or a longer period → `InvalidReportPeriodException`
  (400 on the API, field error on the screen, no figures).
- The sites' time zone is the `Clock` bean (`sitelog.time-zone`, Europe/Zagreb). The period
  becomes the half-open instant range `[from 00:00, to + 1 day 00:00)` in that zone, so an
  incident at 23:30 in Zagreb belongs to that day.
- "On time" compares the completion date in Zagreb with the due date:
  `cast(function('timezone', :zone, ca.completedAt) as LocalDate) <= ca.dueDate`.

### Screens, REST and permissions

| Entry point | Path | Notes |
|---|---|---|
| Screen, every site (Figma 27) | `GET /reports/compliance?siteId=&from=&to=&actions=&page=&sort=` | Sidebar *Compliance*. GET form, no POST. |
| Screen, one site (Figma 33) | `GET /sites/{id}/compliance` | Site header and tabs; `/sites/{id}?tab=compliance` redirects here. |
| REST report | `GET /api/v1/reports/compliance?siteId=&from=&to=` | `ComplianceReportResponse`; 400 invalid period, 404 unknown site. |
| REST action table | `GET /api/v1/reports/compliance/corrective-actions?status=&page=&size=&sort=` | `PageResponse<ComplianceActionResponse>`. |

*Export report* on the screen is a link to the REST report with the applied filter: the
download is that JSON, there is no separate export endpoint. Screen and API call the same
`ComplianceReportService`, so the figures are identical.

`ComplianceReportService` is `@PreAuthorize("hasAnyRole('ADMIN', 'SITE_MANAGER',
'SAFETY_SUPERVISOR', 'INSPECTOR')")`: every role reads the report of every site; the report has
no write action.

### Performance

The report's indexes (V11: `ix_incident_site_occurred_at`, `ix_incident_occurred_at`,
`ix_daily_log_log_date`) are described in
[Database schema — Indexes for the compliance report](./database.md#indexes-for-the-compliance-report-v11).
`EXPLAIN (ANALYZE, BUFFERS)` before and after on a large dataset (`scripts/perf/`), and the
N+1 fixes of the daily log and incident detail pages (`IncidentAccess.isAssigneeOf`), are in
[Performance](../performance.md).

Tests: `ComplianceReportRepositoryTests`, `ComplianceReportServiceTests`,
`ComplianceReportControllerTests`, `ComplianceReportApiControllerTests`,
`ComplianceReportQueryCountTests`.

## 17. Scheduled jobs

Package `hr.algebra.sitelog.job` and two system services. Decision
and rejected alternatives: [ADR-0004](../adr/0004-scheduling-lock.md).

### The two jobs

| Job (lock name) | When (Zagreb time) | Service | What it does |
|---|---|---|---|
| `OverdueCorrectiveActionsJob` (`overdue-corrective-actions`) | 00:15 every day, `JOB_OVERDUE_ACTIONS_CRON` | `CorrectiveActionOverdueService.markOverdue(today)` | `OPEN` actions with `due_date < today` → `OVERDUE`; increments the version of each affected incident; one `CORRECTIVE_ACTION_OVERDUE` notification per action to every active safety supervisor and the active assignee; one `CORRECTIVE_ACTION_OVERDUE` domain action per action on the incident's timeline, actor *System*. |
| `UnsignedDailyLogsJob` (`unsigned-daily-logs`) | 08:00 every day, `JOB_UNSIGNED_LOGS_CRON` | `UnsignedDailyLogReminderService.remind(today)` | Daily logs still `DRAFT` or `REOPENED` from the last 7 days (`JOB_UNSIGNED_LOGS_LOOKBACK_DAYS`) up to yesterday, on sites still running in that window and with an active manager → one `DAILY_LOG_UNSIGNED` notification to the site's manager per log. Today's log is never reminded. |

`today` is `LocalDate.now(clock)` with the application's `Clock` in `sitelog.time-zone`, and both
crons are evaluated in the same zone (`@Scheduled(zone = "${sitelog.time-zone}")`). 00:15 is
outside the 02:00–03:00 hour that daylight saving time skips or repeats.

```mermaid
sequenceDiagram
    autonumber
    participant S as Spring scheduler (each instance)
    participant L as ShedLock proxy
    participant DB as PostgreSQL
    participant J as OverdueCorrectiveActionsJob
    participant O as CorrectiveActionOverdueService

    S->>L: cron 00:15 fires
    L->>DB: UPDATE shedlock SET lock_until = now() + 10 min WHERE name = ? AND lock_until <= now()
    alt row taken by another instance
        DB-->>L: 0 rows
        L-->>S: skip (debug log only)
    else lock acquired
        L->>J: run()
        J->>J: LockAssert.assertLocked()
        J->>O: markOverdue(today) (one transaction)
        O->>DB: UPDATE corrective_action SET status = 'OVERDUE' WHERE status = 'OPEN' AND due_date < :today RETURNING id
        O->>DB: select changed actions + incident + site + assignee (one query)
        O->>DB: UPDATE incident SET version = version + 1 WHERE id IN (...)
        O->>DB: insert notifications and domain_action rows
        J-->>L: job_run ... outcome=SUCCESS updated=N notified=M
        L->>DB: lock_until = locked_at + 1 min (lockAtLeastFor)
    end
```

### Locking (ShedLock)

- One row per job in `shedlock` (V12). The instance that inserts or updates the row runs the job;
  any other instance whose trigger fires meanwhile skips that run. Lock times come from the
  database clock (`usingDbTime()`).
- `lockAtMostFor = 10 min`: a lock of an instance that died frees itself. `lockAtLeastFor =
  1 min`: a late trigger of another instance still finds the lock taken.
- `@EnableSchedulerLock` in mode `PROXY_METHOD`; every job method starts with
  `LockAssert.assertLocked()`, so a call that bypasses the proxy fails.
- The lock statements run in their own short transactions on the same HikariCP pool, outside the
  job's transaction.

### Idempotency

- **Overdue:** the `UPDATE ... WHERE status = 'OPEN' ... RETURNING id` changes each action once;
  only the returned ids are notified and recorded. A second run on the same day changes nothing.
  Served by the partial index `ix_corrective_action_open_due` (V13,
  [database](./database.md#indexes-for-the-overdue-job-v13)).
- **Unsigned:** no state changes, so before notifying, one query reads which (recipient, link)
  pairs already got a `DAILY_LOG_UNSIGNED` notification since midnight Zagreb time, read or not
  (`NotificationRepository.findSentSince`), and skips them. The next day a still-unsigned log is
  reminded again, once.

### Concurrency with users

The overdue job bumps `incident.version` in bulk, like the `OPTIMISTIC_FORCE_INCREMENT` of a
user's change to a corrective action: a supervisor who opened the incident before the run gets a
409 on save. Row locks are taken in the same order as a user's change (action rows, then the
incident row). A `DONE` committed by a user just before the `UPDATE` is skipped, because
PostgreSQL re-checks `status = 'OPEN'` on the committed row.

### System services, no user

A job has no signed-in user. `CorrectiveActionOverdueService` and
`UnsignedDailyLogReminderService` therefore have no `@PreAuthorize`; they are not injected into
any controller and cannot be reached over HTTP. A fake "system" authentication was rejected: role
expressions would accept a user that does not exist, and the audit would show it as a person.
The domain action written by the overdue job has no actor id and no e-mail; the timeline shows
*System*.

### Configuration and observability

| Property | Environment variable | Default |
|---|---|---|
| `sitelog.jobs.enabled` | `SITELOG_JOBS_ENABLED` | `true` (the tests set `false` in `src/test/resources/config/application.yml`) |
| `sitelog.jobs.overdue-corrective-actions.cron` | `JOB_OVERDUE_ACTIONS_CRON` | `0 15 0 * * *` |
| `sitelog.jobs.unsigned-daily-logs.cron` | `JOB_UNSIGNED_LOGS_CRON` | `0 0 8 * * *` |
| `sitelog.jobs.unsigned-daily-logs.lookback-days` | `JOB_UNSIGNED_LOGS_LOOKBACK_DAYS` | `7` (at least 1, checked at startup) |

Each run writes one line to the `sitelog.jobs` logger:

```text
job_run job=overdue-corrective-actions day=2026-12-07 outcome=SUCCESS updated=3 notified=8 durationMs=41
job_run job=unsigned-daily-logs day=2026-12-07 outcome=SUCCESS unsigned=4 notified=4 skipped=0 durationMs=23
```

A failed run is logged with `outcome=FAILED` and the exception class, and the exception is
re-thrown; the transaction rolls back, so the next run does everything again. A run skipped
because of the lock has no line (ShedLock logs it at debug level); the `shedlock` row shows
`locked_at` and `locked_by` of the last run.

With jobs off in the tests, no trigger fires during a test; the job beans and the lock proxy still
exist and the tests call them directly. Tests: `ScheduledJobsTests` (unit: Zagreb date, refusal
without the proxy, failed-run log, the switch), `ScheduledJobsIntegrationTests` (PostgreSQL: both
jobs end to end with a second run, the `shedlock` row and the skip within `lockAtLeastFor`, two
lock executors racing for the same lock), `CorrectiveActionOverdueServiceTests`,
`UnsignedDailyLogReminderServiceTests`,
`NotificationPublisherTests` and the repository tests.

## 18. Internationalisation

Two languages, English (default bundle `messages.properties`) and Croatian
(`messages_hr.properties`), for screens, validation messages, error pages, notifications and the
REST API errors.

### Choosing the locale

| Source | How |
|---|---|
| Cookie `lang` | `CookieLocaleResolver` (`WebConfig`), one year; no cookie → English. |
| `?lang=en` / `?lang=hr` | `LocaleChangeInterceptor` writes the cookie; the language switcher in the user menu uses it (`LanguageLinkAdvice` builds the links). An invalid value is ignored. |
| Login | `PreferredLanguageLoginSuccessHandler` writes the user's `preferred_language` through the same `LocaleResolver` ([section 8](#8-security)). |

`spring.messages.fallback-to-system-locale: false`: an unsupported language falls back to the
English bundle, never to the server's system locale.

### Where text is resolved

- **Templates:** `#{...}` only; no visible literal text (checked by a test, below).
- **Validation:** Bean Validation messages are message keys (`{validation...}`) resolved through
  the application's `MessageSource`; conversion errors use the `typeMismatch.*` keys.
- **Domain errors and flash messages:** message key + arguments, translated when the page
  renders.
- **REST:** `ApiExceptionHandler` resolves the field errors of a `ProblemDetail` with the
  `MessageSource` in the request's locale (the `lang` cookie); `code` keeps the stable key.
- **Notifications:** stored as key + arguments ([section 14](#14-notifications)), rendered in the
  reader's language.

### Formats

| Value | Key | English | Croatian |
|---|---|---|---|
| Hours | `format.hours` = `{0,number,#,##0.##}` | `7.25 hrs` | `7,25 h` |
| Percent | `format.percent` = `{0,number,integer}%` (hr: with a space) | `83%` | `83 %` |
| Long date | `format.date.long` | `Thursday, 29 October 2026` | `četvrtak, 29. listopada 2026.` |
| Date and time | `format.datetime` | `26 Oct 2026, 18:02` | `26. 10. 2026. 18:02` |

Numbers go through `MessageFormat` with the request's locale, and date patterns are message keys
per language. Before the audit the hours were rounded to one decimal, so 7.25 showed as 7.3. Croatian plurals use
`choice` with the cases `1` and `>1` (for example `{0,choice,0#...|1#...|1<...}`); Croatian has a
third form for 2–4 (and 22–24, ...), so counts from 2 to 4 read in the general plural form. This
is a known limitation.

### Audit tests

| Test | What it checks |
|---|---|
| `MessageBundleAuditTests` (no Spring context) | Both bundles have exactly the same keys; no empty value; no duplicate key; the same arguments in both languages and valid `MessageFormat` patterns; every key is referenced from the code or the templates (keys built as `prefix + enum` count through their prefix); every enum shown in the UI has a text in both languages; no template contains visible text that does not come from a message key. |
| `I18nRenderingAuditTests` (Testcontainers) | About 63 screens, each opened by the role that uses it, in English and in Croatian, plus the 400 / 403 / 404 / 500 pages, form validation errors (Bean Validation, business rules, conversion errors), the compliance period error and the REST `ProblemDetail` field errors: no missing key (`??key??`), `<html lang>` set to the chosen language, and no text node or visible attribute (`placeholder`, `title`, `aria-label`, `alt`, `data-label`) equal to a message of the other language. Also the date, time and hours formats per locale. |

The percent format is checked in `ComplianceReportControllerTests`. The Croatian terms were
unified during the audit (for example `SAFETY_SUPERVISOR` = *Voditelj zaštite na radu*).
