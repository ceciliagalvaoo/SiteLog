# SiteLog

[![CI](https://github.com/ceciliagalvaoo/SiteLog/actions/workflows/ci.yml/badge.svg)](https://github.com/ceciliagalvaoo/SiteLog/actions/workflows/ci.yml)

Web application for construction sites: site managers record **daily logs**, and **safety
incidents** follow a controlled workflow from report to sign-off.

Individual project P42 — *Construction site logs and safety* — for the course *Rapid Development
of Java Applications Using Programming Frameworks*, Algebra Bernays University, 2026/27.

- **Documentation site:** https://ceciliagalvaoo.github.io/SiteLog/ (built from `docs/` by
  Docusaurus and published to GitHub Pages, see [Documentation](#documentation))
- **Figma prototype (clickable):** https://www.figma.com/proto/OdFchbgQXPWVLw115Wc3iz/SiteLog?node-id=49-74&starting-point-node-id=49%3A74 ·
  design file: https://www.figma.com/design/OdFchbgQXPWVLw115Wc3iz/SiteLog
- **Component set (Figma):** https://www.figma.com/design/OdFchbgQXPWVLw115Wc3iz/SiteLog?node-id=9-2 ·
  **Screens (Figma):** https://www.figma.com/design/OdFchbgQXPWVLw115Wc3iz/SiteLog?node-id=9-3 ·
  frame → template table: [Figma frame → template mapping](#figma-frame--template-mapping)
- **Hi-fi prototype:** [`docs/prototype.pdf`](docs/prototype.pdf) · rationale in
  [`docs/design-rationale.md`](docs/design-rationale.md)
- **Wireframes (low-fi):** [`docs/prototype/wireframes.pdf`](docs/prototype/wireframes.pdf) ·
  review in [`docs/design/wireframes.md`](docs/design/wireframes.md)
- **Live application:** https://sitelog-aq2e.onrender.com (Render + Supabase; read the
  [cold start](#cold-start) note first) · [demo accounts per role](#demo-accounts-and-permissions)
- **Demo recording (10 min):** https://youtu.be/6skqhpZsVzs

## What it does

**Aggregate:** `Site → DailyLog → WorkEntry → Crew` (crews assigned to a work entry through
`CrewAssignment`, which carries hours, worker count and task) and `Site → Incident →
CorrectiveAction`. Full CRUD on screens and through the REST API.

**Advanced requirements**

1. **Lockable daily log.** A daily log locks after sign-off. Changing it afterwards needs a
   reopen request with a mandatory reason, approved by a safety supervisor; every change made while
   reopened is audited (Hibernate Envers, see [ADR-0003](docs/adr/0003-reopen-audit-trail.md)).
2. **Incident severity workflow.** Severities `LOW` · `MEDIUM` · `HIGH` · `CRITICAL`. `HIGH` and
   `CRITICAL` require extra fields (root cause, witnesses, medical treatment, authority notified)
   and a safety supervisor sign-off.
3. **Compliance report** per site and period, aggregating incidents, corrective actions and
   their completion.

**Roles.** `ADMIN` (sites, crews, users), `SITE_MANAGER` (daily logs of own sites, sign-off,
reopen requests, shift notes and the first review of their AI drafts), `SAFETY_SUPERVISOR`
(incident review and sign-off, reopen approval, corrective actions, signing AI drafts) and
`INSPECTOR` (read-only, compliance report).

**AI feature.** A site manager enters a free-text shift note; the backend asks Anthropic Claude
(through Spring AI 2.x) for a structured incident draft — severity, category, affected crews,
immediate action. The draft is validated and goes first to **the site manager**, who corrects it,
fills in the incident (and, for `HIGH` / `CRITICAL`, the four investigation fields) and sends it to
the safety supervisors, or discards it. It becomes an incident only when **a safety supervisor**
reviews and signs it. The AI's original proposal is kept next to the edited values ("AI proposed
X → changed to Y"). AI output is never written to the domain without that review. A `stub`
profile replaces the provider for tests, CI and offline use.

Domain model, roles and state machines: [`docs/architecture/domain-model.md`](docs/architecture/domain-model.md).

## Project status

| Milestone | Due | Scope | Status |
|---|---|---|---|
| M1 | week 4 (delivered week 5, 2026-11-01) | Domain model, ADR-0001, empty project running with PostgreSQL in Docker, CI, low-fi wireframes, hosting and AI provider chosen | Done |
| M2 | week 8 (2026-11-22) | Architecture and database design, migrations + seed, parent-child CRUD on screens, hi-fi prototype and component set | Done (professor's feedback: "All items in place") |
| M3 | week 11 (2026-12-13) | Security with all roles, REST API + OpenAPI, audited reopen and severity workflow, AI feature behind a port with stub + evaluation cases, first deployment | Done: implemented and verified; official checkpoint 2026-12-13 |
| M4 | week 14 (2027-01-03) | Compliance report, test coverage, i18n (en/hr), scheduled jobs, performance measurement, final deployment | Done: implemented and verified; official checkpoint 2027-01-03 |
| Final | week 15 (2027-01-10) | Everything, including the 10-minute video | Done: documentation finalised, 10-minute recording at https://youtu.be/6skqhpZsVzs |

What exists today:

- Flyway migrations `V1`–`V15`: domain tables with constraints, lock triggers for signed-off
  daily logs, append-only audit tables (Envers and `domain_action`), notifications, AI drafts and
  the AI request counter, demo data, the indexes of the compliance report, the ShedLock table,
  the partial index of the overdue job, the site manager's review of AI drafts (V14) and the
  site-period triggers and corrective action completion notes (V15)
  ([database schema](docs/architecture/database.md)). Hibernate runs with `ddl-auto=validate`.
- JPA entities for the whole model; Hibernate Envers audits
  `DailyLog`, `WorkEntry` and `CrewAssignment` with the user in `revinfo`
  ([ADR-0003](docs/adr/0003-reopen-audit-trail.md)).
- Screens (Thymeleaf, English and Croatian, language switcher stored in a cookie):
  - **Sites** `/sites`: list with search, *All / Active / Finished* filter and paging; site
    overview with the daily logs tab; one tab bar on every site page (overview, daily logs,
    incidents, compliance) with the site's total daily logs and incidents; create, edit, delete
    (only without logs, incidents or AI drafts). A site's period (start and end date) must
    contain every daily log and incident of the site.
  - **Daily logs**: one form for the log with its work entries and crew rows (rows added and
    removed without JavaScript; the date must be inside the site's period), detail page, separate pages to change one work entry or crew
    row, sign-off (at least one work entry) with confirmation, lock after sign-off, delete of a
    draft. A stale form version or concurrent change answers 409 with a reload link.
  - **Reopen** (on the daily log detail): *Request reopen* with a mandatory reason (Site
    Manager of the site), *Approve* (optional note) / *Reject* (mandatory reason) for the Safety
    Supervisor, who has a queue of pending requests at `/reopen-requests`. **Revision history**
    `/daily-logs/{id}/history`: every Envers revision with before / after per field, the reopen
    requests and the recorded actions.
  - **Incidents** `/incidents` and `/sites/{id}/incidents`: list with status and severity
    filters, report and edit form (a severity guide next to the select; the four extra fields
    required for `HIGH` / `CRITICAL`; the day inside the site's period),
    detail with the next workflow step for the signed-in role (start review → sign off → close),
    sign-off disabled while fields are missing, timeline of recorded actions; delete of a
    reported incident without actions.
  - **Corrective actions** (on the incident detail): add, edit, delete (Safety Supervisor), *mark
    as done* (Safety Supervisor or the assignee) in a modal with a required **completion note**
    (what was done), shown under the action, in the API and in the compliance report.
  - **Compliance report** (AR3) `/reports/compliance` (every site, or one with the *Site*
    filter) and the site's *Compliance* tab `/sites/{id}/compliance`: daily log compliance
    (expected working days, recorded, signed off, days without a log), incidents by severity,
    category and status, corrective actions with the share closed on time, and the action table
    (*All / Open / Done / Overdue*). Period defaults to the last 30 days, at most 366 days. Every
    role reads it; *Export report* downloads the JSON of the REST endpoint
    ([Architecture — AR3](docs/architecture/overview.md#16-ar3-compliance-report)).
  - **Crews** `/crews`: list, create, edit, deactivate, delete only if never used.
  - **Notifications** `/notifications` and the bell in the top bar: unread counter, mark as read.
    Created for every active Safety Supervisor when a reopen is requested, when an incident is
    reported (`HIGH_SEVERITY_INCIDENT` for `HIGH` / `CRITICAL`, `INCIDENT_REPORTED` for `LOW` /
    `MEDIUM`; never to the user who acted) and when a site manager sends an AI draft
    (`AI_DRAFT_SUBMITTED`); for the assignee when a corrective action is assigned
    (`CORRECTIVE_ACTION_ASSIGNED`); by the scheduled jobs for overdue corrective actions
    (supervisors and assignee) and unsigned daily logs (site manager). Stored as message key +
    arguments and shown in the reader's language.
  - **Login** `/login` (e-mail + password) and **logout** (POST with CSRF token).
  - **My profile** `/profile`: name, preferred language, password change.
  - **Users** `/admin/users` (Admin): list with search, create, edit, activate / deactivate,
    assign sites to a site manager.
  - Error pages 403, 404, 409, 500 without stack traces, in the user's language.
- **Security** (Spring Security 7): users from `app_user` with BCrypt hashes, one role each;
  an inactive user cannot sign in; the preferred language is applied at login. URL rules in the
  `SecurityFilterChain`, business rules as `@PreAuthorize` on every service, including "only the
  manager of this site" (`SiteAccess`). Buttons a role may not use are hidden; the service
  refuses the call anyway (403). Details: [Architecture — Security](docs/architecture/overview.md#8-security)
  and the [permission matrix](docs/architecture/domain-model.md#permissions).
- **REST API** `/api/v1` for sites, daily logs, work entries, crew assignments, incidents,
  corrective actions, reopen requests, revisions, AI drafts and the compliance report, with OpenAPI / Swagger UI and RFC 9457
  `ProblemDetail` errors for every error under `/api/**`, including an unknown path (404), a wrong
  method (405) and Spring's own 400 / 415, each with a `code` and a localized `detail` (see
  [REST API](#rest-api)).
- **Audit trail** in three layers: reopen requests (why, who decided), Hibernate Envers (what
  changed, before / after) and the `@AuditedAction` aspect, which records sign-off, reopen
  request / approval / rejection, incident transitions and corrective action changes with
  their outcome in `domain_action` ([Architecture — Domain action aspect](docs/architecture/overview.md#13-domain-action-aspect)).
- **Scheduled jobs** with ShedLock: overdue corrective actions every night at 00:15, unsigned
  daily log reminders every morning at 08:00, Zagreb time; one run per day even with two
  instances (see [Scheduled jobs and locking](#scheduled-jobs-and-locking)).
- **i18n audit** (English and Croatian): two tests check the message bundles and every rendered
  screen in both languages (see [Internationalisation](#internationalisation-en--hr)).
- **Deployment files**: `application-prod.yml` (environment variables only), multi-stage
  `Dockerfile`, `render.yaml`, app + database with one `docker compose up` (see
  [Deployment](#deployment)).
- Tests (`./mvnw clean verify`, Testcontainers PostgreSQL 17): schema constraints, lock and
  append-only triggers, demo seed, entity mappings, repositories (including an N+1 regression
  test, see [performance](docs/performance.md)), services, controllers, a test that renders
  every screen in English and Croatian, and security tests: every protected endpoint × the five
  demo users + anonymous (`RoleAccessMatrixTests`), and forbidden calls over real HTTP (403 page,
  database unchanged, missing or forged CSRF token, inactive user, logout, session fixation;
  `ForbiddenCallsHttpTests`); REST API tests per controller (`@WebMvcTest`: status codes,
  `Location`, `ProblemDetail`) and over real HTTP (`RestApiHttpTests`: CSRF, 401, the `HIGH`
  incident flow 422 → 201 → 403 → 200 → 409 → 200); reopen and incident flows against
  PostgreSQL (`ReopenAndIncidentFlowTests`); the aspect (`DomainActionAspectTests`); the
  scheduled jobs and their lock (`ScheduledJobsIntegrationTests`); the i18n audit
  (`MessageBundleAuditTests`, `I18nRenderingAuditTests`); the full daily log lifecycle against
  PostgreSQL (create, edit, sign off, lock trigger `P0001`, reopen, correct, sign off again, with
  the Envers history; `DailyLogLifecycleIntegrationTests`); concurrent sign-off and reopen
  decisions and concurrent edits of work entries and crew rows (`ConcurrentDecisionTests`); the
  API error contract over real HTTP (`RestApiErrorContractHttpTests`); the AI draft flow with the
  site manager's review (`IncidentDraftFlowTests`, `IncidentDraftHttpFlowTests`) and the site
  period and completion note rules against PostgreSQL (`SitePeriodAndCompletionNoteConstraintTests`,
  `SitePeriodAndTabCountsIntegrationTests`). 1,689 tests, 0 failures (15 Dec 2026); JaCoCo line
  coverage 97.9 % for the project and 99.5 % for the `service` packages together (1,746 of 1,755
  lines, branches 92.7 %). Coverage report: [`docs/jacoco/`](docs/jacoco/index.html).

Deployed at https://sitelog-aq2e.onrender.com (Render + Supabase).

AI incident draft: a site manager's shift note becomes a draft through the
`IncidentDraftExtractor` port (Anthropic Claude with the `ai` profile, a keyword stub otherwise);
the site manager reviews, completes and sends it, and only a safety supervisor turns it into an
incident, already signed off
([AI provider](#ai-provider-1), [ADR-0002](docs/adr/0002-ai-integration.md),
[AI evaluation](docs/ai-evaluation.md)).

## Technology choices

| Technology | Why |
|---|---|
| Java 25 (Temurin) | Required by the assignment; current LTS. |
| Spring Boot 4.1 (4.1.2) | Required by the assignment; dependency management and auto-configuration for everything below. |
| Spring MVC + Thymeleaf (+ security dialect) | Server-rendered screens with form binding and validation; the dialect hides actions per role. |
| Spring Security 7 | Form login against `app_user` (BCrypt), CSRF, URL rules in a `SecurityFilterChain` bean and `@PreAuthorize` on the services, so screens and the REST API share one set of rules. |
| Spring Data JPA / Hibernate 7 | Aggregate mapping with conscious fetch strategies; repositories without boilerplate. |
| PostgreSQL 17 | Graded database; same engine locally (Docker), in tests (Testcontainers) and in production (Supabase). |
| Flyway | Schema and seed as versioned SQL; Hibernate only validates (see [ADR-0001](docs/adr/0001-persistence-model.md)). |
| HikariCP | Spring Boot's default pool, configured explicitly for the Supabase pooler (see [HikariCP configuration](#hikaricp-configuration)). |
| Bean Validation | Constraint annotations on form objects and DTOs, messages in en/hr. |
| Spring Boot Actuator | `/actuator/health` for Docker and the Render health check. |
| springdoc-openapi 3.x (3.2.0) | OpenAPI 3.1 document and Swagger UI generated from the REST controllers, with the status codes and `ProblemDetail` examples of every operation. |
| Spring AI 2.x (2.0.3) + Anthropic Claude | Provider abstraction with structured output; see [AI provider](#ai-provider). |
| ShedLock 7.11.0 | Lock row in PostgreSQL around each `@Scheduled` job, so only one instance runs it; one table instead of Quartz's ~11 (see [ADR-0004](docs/adr/0004-scheduling-lock.md)). |
| JUnit 6, Mockito, Testcontainers | Unit tests with mocks; integration tests against real PostgreSQL, not H2. |
| JaCoCo 0.8.14 | Coverage report in `docs/jacoco/`; `./mvnw verify` fails if a `service` package drops below 80 % line coverage. |
| Maven (wrapper) | Reproducible build without a local Maven install. |
| Docker / Docker Compose | Multi-stage image (same for Render and local); `docker compose up` starts app + database with one command. |
| GitHub Actions | `ci.yml`: build and tests on every push; `docs.yml`: documentation site. |
| Docusaurus | Documentation site rendered from `docs/`, published to GitHub Pages. |
| Figma | Wireframes and prototype, made before the implementation. |

## Hosting and AI decisions

### Hosting

- **Application: Render** (Docker web service built from the multi-stage `Dockerfile`, see [Deployment](#deployment)), `prod` profile
  reading all credentials from environment variables, health check on `/actuator/health`.
- **Database: Supabase** (managed PostgreSQL). Render connects through the Supabase connection
  pooler (session mode) with `sslmode=require`; Flyway migrates the schema on first boot.
- The documentation site on GitHub Pages is **not** the application deployment.

Reasons and rejected alternatives: [ADR-0001](docs/adr/0001-persistence-model.md).

### AI provider

- **Anthropic Claude via Spring AI 2.0.3** (`spring-ai-starter-model-anthropic`), model
  `claude-haiku-5-5` by default.
- Behind a port (interface) with a Claude adapter and a stub adapter; tests and CI always use
  the stub.
- API key only in the `ANTHROPIC_API_KEY` environment variable; request cap, configurable model
  and low `max-tokens`.
- Decision record: [ADR-0002](docs/adr/0002-ai-integration.md); how it works: [AI provider](#ai-provider-1).

## Getting started

### Prerequisites

- JDK 25 (Temurin recommended). Maven is not needed: use `./mvnw`.
- Docker with Docker Compose (local database and Testcontainers).
- Node.js 22 (only for the documentation site).

### Run locally (profile `dev`)

```bash
cp .env.example .env            # then set POSTGRES_PASSWORD in .env
docker compose up -d db         # PostgreSQL 17 on localhost:${DB_PORT:-5432}
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
```

The `dev` profile must be activated explicitly. It reads the same `.env` file as Docker Compose
(`spring.config.import: optional:file:.env[.properties]`), so the app and the container always
use the same credentials. Flyway creates the schema and the demo data on the first start.

| URL | What |
|---|---|
| http://localhost:8080/login | Sign in with a [demo account](#demo-accounts-and-permissions) (start here) |
| http://localhost:8080/sites | Sites list; a site opens its overview and daily logs |
| http://localhost:8080/incidents | Incidents of all sites (filters: status, severity) |
| http://localhost:8080/reopen-requests | Pending reopen requests (Safety Supervisor only) |
| http://localhost:8080/assisted-reporting | Shift note → AI incident draft (site manager); queue at `/assisted-reporting/drafts` (site manager: own unsent drafts to complete, send or discard; safety supervisor: sent drafts to sign or reject) |
| http://localhost:8080/reports/compliance | Compliance report (AR3), every role; a site's report at `/sites/{id}/compliance` |
| http://localhost:8080/crews | Crews |
| http://localhost:8080/notifications | Notifications |
| http://localhost:8080/profile | My profile: name, language, password |
| http://localhost:8080/admin/users | Users (Admin only) |
| http://localhost:8080/swagger-ui.html | Swagger UI of the REST API (signed-in users only) |
| http://localhost:8080/v3/api-docs | OpenAPI document (JSON, signed-in users only) |
| http://localhost:8080/api/v1/incident-drafts | REST: `POST` shift note → draft (201, 429 over the cap), `GET` list / `{id}` / `usage`; `PUT {id}` (save, manager before sending or supervisor after); manager `POST {id}/submit`, `POST {id}/discard`; supervisor `POST {id}/reject`, `POST {id}/accept` (201, Location of the incident) |
| http://localhost:8080/api/v1/reports/compliance | REST: compliance report (`siteId`, `from`, `to`); action table at `/api/v1/reports/compliance/corrective-actions` (`status`, paged) |
| http://localhost:8080/actuator/health | Health check (public) |
| `?lang=hr` / `?lang=en` on any page | Switch the language (kept in a cookie) |

### Profiles

| Profile | File | Use |
|---|---|---|
| `dev` | `application-dev.yml` | Local run against the Docker Compose PostgreSQL; credentials from the git-ignored `.env`. |
| `prod` | `application-prod.yml` | Render + Supabase and the Docker Compose `app` service: datasource from `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` with no defaults, no stack traces, only `/actuator/health` exposed. |
| `ai` | `application-ai.yml` | Added to `dev` or `prod` (`dev,ai`, `prod,ai`): the incident draft calls Anthropic Claude; needs `ANTHROPIC_API_KEY` (no default, the app does not start without it). Production runs `prod,ai`. |
| `stub` | `application-stub.yml` | Makes the keyword stub explicit (`dev,stub`). The stub is already used whenever `ai` is not active, so tests and CI never call the provider and every screen works offline. |

Run without the provider: `./mvnw spring-boot:run -Dspring-boot.run.profiles=dev,stub`. Details:
[AI provider](#ai-provider-1).

### Run app and database with one command (Docker Compose)

```bash
cp .env.example .env            # then set POSTGRES_PASSWORD in .env
docker compose up --build       # PostgreSQL 17 + the application image, profile prod
curl localhost:8080/actuator/health   # {"status":"UP"}
docker compose down             # keeps the data volume
```

The `app` service is built from the same multi-stage `Dockerfile` as the deployment and waits
until the database is healthy (`depends_on: condition: service_healthy`). `docker compose up -d db`
still starts only the database for the `dev` workflow above (stop one of them if both use port 8080).
Then open http://localhost:8080/login. The container runs the `prod` profile, whose session
cookie is marked `Secure`; Chrome and Firefox accept such a cookie on `http://localhost`.

### Tests

```bash
./mvnw clean verify
```

Starts a PostgreSQL 17 container through Testcontainers (Docker must be running). CI runs
`./mvnw verify` on every push. Use `clean` locally: an IDE that compiles into `target/` can leave
class files there that do not match the sources.

### Documentation site

```bash
cd docs
npm ci
npm start          # dev server; `npm run build` fails on broken links
```

## REST API

JSON API under `/api/v1` for the two branches of the aggregate (sites → daily logs → work
entries → crew assignments; sites → incidents → corrective actions), plus reopen requests, the
revision history, AI incident drafts and the compliance report. It calls the same services as the screens, so the same role rules apply
(403 otherwise). Design and conventions:
[Architecture — REST API](docs/architecture/overview.md#10-rest-api).

| | Local | Production |
|---|---|---|
| Base URL | `http://localhost:8080/api/v1` | `https://sitelog-aq2e.onrender.com/api/v1` |
| Swagger UI | http://localhost:8080/swagger-ui.html | https://sitelog-aq2e.onrender.com/swagger-ui.html |
| OpenAPI 3.1 | http://localhost:8080/v3/api-docs | https://sitelog-aq2e.onrender.com/v3/api-docs |

- **Authentication: session + CSRF** (no separate token mechanism). Swagger UI and the OpenAPI
  document need a signed-in user: sign in at `/login` in the same browser first. In Swagger UI,
  call `GET /api/v1/csrf` and paste the `token` into *Authorize → csrf* before any `POST`,
  `PUT` or `DELETE`.
- **Status codes:** `201` + `Location` on create, `200` on update and workflow steps, `204` on
  delete; errors as RFC 9457 `ProblemDetail` (`application/problem+json`) with a stable `code`
  and, for field errors, `errors[]`: `400` invalid request, `401` not signed in, `403` role or
  CSRF, `404` not found, `409` stale version / locked log / step not allowed, `422` business rule
  (for example the four required fields of a `HIGH` incident, a date outside the site's period,
  a missing completion note). The OpenAPI description of the incident and draft operations
  includes the severity guide (`ApiDocs.SEVERITY_GUIDE`).
- **Optimistic lock:** send the `version` you last read in the body (`?version=` on `DELETE`);
  a stale one answers `409`.
- **Paging:** `?page=0&size=20&sort=logDate,desc`; `size` at most 100, an unknown sort property
  answers `400`.

Example with `curl` and `jq` (local; for production use the production base URL and allow for
the [cold start](#cold-start)):

```bash
BASE=http://localhost:8080
JAR=$(mktemp)

# 1. CSRF token of a new (anonymous) session
TOKEN=$(curl -s -c "$JAR" -b "$JAR" "$BASE/api/v1/csrf" | jq -r .token)

# 2. Form login: 302 on success (to /login?error on failure)
curl -s -o /dev/null -w '%{http_code}\n' -c "$JAR" -b "$JAR" -X POST "$BASE/login" \
  --data-urlencode email=manager@sitelog.test \
  --data-urlencode password=SiteLog-demo-2026 \
  --data-urlencode _csrf="$TOKEN"

# 3. The login creates a new session and token: fetch it again
TOKEN=$(curl -s -c "$JAR" -b "$JAR" "$BASE/api/v1/csrf" | jq -r .token)

# 4. GET: the sites, then the daily logs of ZG-01 (a site this manager manages)
curl -s -b "$JAR" "$BASE/api/v1/sites?sort=code,asc" | jq '.content[] | {id, code, name}'
SITE=$(curl -s -b "$JAR" "$BASE/api/v1/sites?sort=code,asc" | jq '.content[] | select(.code == "ZG-01") | .id')
curl -s -b "$JAR" "$BASE/api/v1/sites/$SITE/daily-logs" | jq '.content[] | {id, logDate, status}'
LOG=<id of a SIGNED_OFF log from the list>
VERSION=$(curl -s -b "$JAR" "$BASE/api/v1/daily-logs/$LOG" | jq .version)

# 5. POST with the CSRF header: request a reopen of that log
curl -s -i -b "$JAR" -X POST "$BASE/api/v1/daily-logs/$LOG/reopen-requests" \
  -H "X-CSRF-TOKEN: $TOKEN" -H 'Content-Type: application/json' \
  -d "{\"version\": $VERSION, \"reason\": \"Crew hours of the concrete crew were entered twice\"}"
# -> 201 Created, Location: .../api/v1/daily-logs/<LOG>/reopen-requests/<requestId>
#    409 if the log already has a pending request or is not signed off
```

Without the `X-CSRF-TOKEN` header the `POST` answers `403`; without the session cookie every
`/api/**` call answers `401` as `ProblemDetail` (the screens redirect to `/login` instead).

## AI provider

The AI incident draft turns a site manager's free-text shift note into a structured draft
(severity, category, affected crews, immediate action). It uses **Anthropic Claude through
Spring AI 2.0.3** (`claude-haiku-5-5` by default, structured output) when the `ai` profile is
active, and a deterministic keyword **stub** otherwise (tests, CI, `dev`, `prod` without a key).
A draft is never an incident. The site manager of the site reviews it first (*Save draft*,
*Send to supervisor* with the same checks as sign-off, or *Discard*); the safety supervisors are
notified only when it is sent, and then only a supervisor edits, rejects or signs it. Signing
creates the incident already signed off, with the same high-severity rules (AR2). A supervisor
acting on an unsent draft gets 403; a step on a draft whose status moved on gets 409.

- Profiles: `dev` or `prod` → stub; `dev,ai` or `prod,ai` → Claude. With `ai` and no
  `ANTHROPIC_API_KEY` the application does not start.
- Cost control: at most `AI_DAILY_REQUEST_LIMIT` (default 20) requests per user per day, counted
  in the database before each call (429 when used up); `max-tokens` 600, low effort, timeout 20 s
  with one retry; spend limit in the Anthropic Console.
- Failures (provider down, rate limit, timeout, invalid answer) never show an error page: the
  draft is stored with the reason, and the site manager fills it in (or uses the manual form).
- Decision: [ADR-0002](docs/adr/0002-ai-integration.md) · evaluation cases:
  [docs/ai-evaluation.md](docs/ai-evaluation.md) · setup on Render:
  [Deployment — AI provider](docs/operations/deployment.md#ai-provider-anthropic).

## Scheduled jobs and locking

| Job | When (Europe/Zagreb) | What it does |
|---|---|---|
| Overdue corrective actions | 00:15 every day | `OPEN` actions with a due date before today → `OVERDUE` (one `UPDATE ... RETURNING id`); the incident's version is incremented; every active Safety Supervisor and the assignee are notified; the incident timeline shows the change by *System*. |
| Unsigned daily logs | 08:00 every day | Logs of the last 7 days up to yesterday still `DRAFT` or `REOPENED`, on running sites → reminder to the site's manager, at most once per log and day. |

- **Lock:** ShedLock with the `shedlock` table (V12) in the same PostgreSQL. Every instance fires
  its trigger; only the one that takes the job's row runs it. `lockAtMostFor` 10 min (a crashed
  instance releases the lock), `lockAtLeastFor` 1 min (a late trigger on another instance still
  skips), database clock (`usingDbTime()`). Chosen over Quartz JDBC (about 11 tables and its own
  job model for two daily jobs without retry); reasons and other alternatives in
  [ADR-0004](docs/adr/0004-scheduling-lock.md).
- **Idempotent anyway:** the overdue job changes each action once (state transition); the
  reminder job skips (manager, log) pairs already notified today.
- **No user:** the two services the jobs call have no `@PreAuthorize` and no HTTP entry point.
- **Configuration:** `SITELOG_JOBS_ENABLED` (default `true`), `JOB_OVERDUE_ACTIONS_CRON`,
  `JOB_UNSIGNED_LOGS_CRON`, `JOB_UNSIGNED_LOGS_LOOKBACK_DAYS`; off in the tests, which call the
  jobs directly. One `job_run` log line per run (logger `sitelog.jobs`).
- **Free plan:** a sleeping Render instance runs no trigger, so a cron-job.org job sends `GET
  /actuator/health` every 10 minutes to keep it awake (an UptimeRobot monitor only alerts); see
  [Deployment — Scheduled jobs](docs/operations/deployment.md#scheduled-jobs).

Details: [Architecture — Scheduled jobs](docs/architecture/overview.md#17-scheduled-jobs).

## Internationalisation (en / hr)

Every screen, validation message, error page, notification and REST error exists in English
(`messages.properties`) and Croatian (`messages_hr.properties`). The language comes from the
`lang` cookie, set by `?lang=en|hr` (switcher in the user menu) or by the user's preferred
language at login; English otherwise. Numbers and dates are formatted per locale through message
keys (`7.25 hrs` / `7,25 h`, `83%` / `83 %`).

Evidence (LO7), both run with `./mvnw verify`:

- `MessageBundleAuditTests`: both bundles have the same keys, no empty or duplicate values, the
  same `MessageFormat` arguments; every key is used; every enum shown in the UI has a text; no
  template contains hard-coded visible text.
- `I18nRenderingAuditTests`: about 63 screens, each as the role that uses it, in both languages,
  plus error pages, form errors and REST `ProblemDetail` errors: no missing key, correct
  `<html lang>`, no text of the other language; date, time and hour formats per locale.

Known limitation: Croatian plurals use two forms (`1` and more than 1); the separate form for 2–4
is not modelled. Details: [Architecture — Internationalisation](docs/architecture/overview.md#18-internationalisation).

## Deployment

- **Image route: multi-stage `Dockerfile`** (not buildpacks, not Render's native runtime). Stage 1
  builds the jar with the Maven wrapper on `eclipse-temurin:25-jdk-alpine`; stage 2 runs it on
  `eclipse-temurin:25-jre-alpine` as a non-root user. `.dockerignore` is an allow-list, so `.env`
  and other local files never enter the image.
- **Render** web service (Docker, free plan, Frankfurt) defined in `render.yaml`, health check
  `/actuator/health`, auto-deploy on every commit to `main`; **Manual Deploy** in the dashboard
  redeploys the latest commit.
- **Supabase** PostgreSQL through the Supavisor **session pooler** (port 5432) with
  `sslmode=require`; Flyway migrates the schema on boot.
- Profile `prod` reads `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` (and optionally `DB_POOL_SIZE`)
  from the environment, with no defaults; no stack traces in error responses and only
  `/actuator/health` exposed.

Step-by-step guide, environment variables, redeploy and wake-up procedure:
[`docs/operations/deployment.md`](docs/operations/deployment.md).
Production verified item by item (HTTPS, health, no secrets in error responses, demo accounts
per role, AI with the real provider and the cap, jobs, configuration change and redeploy):
[`docs/operations/deployment-checklist.md`](docs/operations/deployment-checklist.md).

### Live URL

**https://sitelog-aq2e.onrender.com** — Render free web service (Frankfurt) on a Supabase
PostgreSQL database (session pooler, Frankfurt). Health check:
[`/actuator/health`](https://sitelog-aq2e.onrender.com/actuator/health). Sign in with the
[demo accounts](#demo-accounts-and-permissions). If the page takes a while, the service is waking
up (see Cold start below).

### Cold start

The Render free web service sleeps after 15 minutes without traffic, and a free Supabase project
pauses after a week without activity. A cron-job.org job sends `GET /actuator/health` every
10 minutes (the check also uses the database), so normally the instance is awake and the database
active; an UptimeRobot monitor (`HEAD` every 5 minutes, the free plan's method) e-mails an alert
when the service is down. Two services because a `HEAD` request does not wake a sleeping free
instance: on 14 Dec 2026 the instance stopped at 21:31 UTC and stayed down for about 7 hours while
the monitor kept receiving `502`, until a `GET` woke it
([Deployment — Keep-alive](docs/operations/deployment.md#scheduled-jobs)). If it does sleep, the first request takes about 1–3 minutes (168 s measured locally with
the free plan's 512 MB / 0.1 CPU) and Render answers `502` meanwhile; after any restart or
redeploy users sign in again (sessions are in memory), and the first Swagger UI load after a
start takes about 26 s. On 7 Dec 2026 that first Swagger load restarted the instance (out of
memory with a 75 % heap); the heap is now 40 % of the 512 MB
([Deployment — Memory](docs/operations/deployment.md#memory-oom-kill-on-the-first-v3api-docs)).
The checks against production are in the
[deployment checklist](docs/operations/deployment-checklist.md#7-cold-start). The wake-up procedure before a demo is in
[Deployment — Cold start and pausing](docs/operations/deployment.md#cold-start-and-pausing).

## Demo accounts and permissions

Seeded by Flyway `V4__seed_demo_data.sql` in every environment (local, Docker Compose,
production). All accounts share the demo password **`SiteLog-demo-2026`**, which is valid only
for these `@sitelog.test` demo accounts. Sign in at `/login` with the e-mail; the UI switches to
the account's preferred language.

| Role | E-mail | Sites | What the account can do today |
|---|---|---|---|
| `ADMIN` | `admin@sitelog.test` | — | Create, edit and delete sites (and choose their manager); create, edit, deactivate and delete crews; create and edit users, activate / deactivate them, assign sites to a site manager. Reads everything. Does not write daily logs. |
| `SITE_MANAGER` | `manager@sitelog.test` | `ZG-01`, `ZG-02` | **Only on ZG-01 and ZG-02:** create daily logs, edit draft or reopened logs with their work entries and crew rows, delete a draft log; sign off logs; request a reopen; report incidents, edit them while reported, move `LOW` / `MEDIUM` incidents through review, sign-off and close, delete a reported incident without actions; write shift notes and review, send or discard the resulting AI drafts. Marks as done (with a completion note) the corrective actions assigned to them. Reads every site. |
| `SITE_MANAGER` | `manager.split@sitelog.test` | `ST-01` | The same on ST-01 only; a write on ZG-01 or ZG-02 answers 403 (shows the own-sites rule). |
| `SAFETY_SUPERVISOR` | `supervisor@sitelog.test` | — (acts on every site) | Approves or rejects reopen requests (queue `/reopen-requests`); reviews, signs off and closes incidents of any severity (the only role for `HIGH` / `CRITICAL`) and edits them until sign-off; manages corrective actions; edits, signs or rejects AI drafts the site manager has sent. Receives the reopen, reported-incident and sent-draft notifications. Reads everything. |
| `INSPECTOR` | `inspector@sitelog.test` | — | Reads everything (including the revision history, the compliance report and the API); writes nothing. |

Every account can read its notifications and change its own name, language and password
(`/profile`; current password required, new one at least 12 characters and at most 72 bytes). The full matrix
(confirmed on 2026-11-24) is in
[Domain model — Permissions](docs/architecture/domain-model.md#permissions).
What else the seed contains: [Database schema — Demo data](docs/architecture/database.md#demo-data-v4).

## Documentation

| Document | Path |
|---|---|
| Overview | [`docs/intro.md`](docs/intro.md) |
| Domain model (Mermaid ER + state diagrams) | [`docs/architecture/domain-model.md`](docs/architecture/domain-model.md) |
| Architecture overview (C4, layers, profiles, request flows) | [`docs/architecture/overview.md`](docs/architecture/overview.md) |
| Database schema (tables, constraints, triggers, audit tables, demo data) | [`docs/architecture/database.md`](docs/architecture/database.md) |
| ADR-0001 Persistence model | [`docs/adr/0001-persistence-model.md`](docs/adr/0001-persistence-model.md) |
| ADR-0002 AI integration | [`docs/adr/0002-ai-integration.md`](docs/adr/0002-ai-integration.md) |
| AI evaluation | [`docs/ai-evaluation.md`](docs/ai-evaluation.md) |
| ADR-0003 Reopen audit trail (Hibernate Envers) | [`docs/adr/0003-reopen-audit-trail.md`](docs/adr/0003-reopen-audit-trail.md) |
| ADR-0004 Scheduled jobs and locking (ShedLock) | [`docs/adr/0004-scheduling-lock.md`](docs/adr/0004-scheduling-lock.md) |
| Wireframes and review | [`docs/design/wireframes.md`](docs/design/wireframes.md) |
| Hi-fi prototype and design rationale | [`docs/prototype.pdf`](docs/prototype.pdf) · [`docs/design-rationale.md`](docs/design-rationale.md) |
| Performance (N+1 on the daily log list and detail, incident detail; composite indexes for the compliance report) | [`docs/performance.md`](docs/performance.md) |
| Test coverage report (JaCoCo, committed) | [`docs/jacoco/index.html`](docs/jacoco/index.html) |
| AI usage log (assistance while building) | [`docs/ai-usage.md`](docs/ai-usage.md) |
| Deployment (Render + Supabase, env vars, scheduled jobs, redeploy, cold start) | [`docs/operations/deployment.md`](docs/operations/deployment.md) |
| Deployment checklist verified against production (with evidence) | [`docs/operations/deployment-checklist.md`](docs/operations/deployment-checklist.md) |

The site is live at https://ceciliagalvaoo.github.io/SiteLog/. It is deployed by `.github/workflows/docs.yml` on pushes to `main` that touch `docs/` (repository setting: *Settings → Pages → Source: GitHub Actions*).

## Project structure

```
.
├── src/main/java/hr/algebra/sitelog/   application code by feature: site, crew, dailylog, incident,
│                                       notification, user (+ user/security: login), audit (aspect), ai,
│                                       report (compliance, AR3), job (scheduled jobs + ShedLock);
│                                       api/ (REST /api/v1); common/ and config/
├── src/main/resources/
│   ├── application.yml                 shared settings (HikariCP, ddl-auto=validate, Envers, actuator, springdoc, jobs)
│   ├── application-dev.yml             local PostgreSQL from .env
│   ├── application-prod.yml            Render + Supabase, all values from environment variables
│   ├── application-ai.yml, application-stub.yml   AI provider (Anthropic Claude) / explicit stub
│   ├── prompts/                        system prompt of the AI incident draft (incident-draft.st)
│   ├── db/migration/                   Flyway migrations V1–V15 (schema, triggers, audit, seed, notifications, domain actions, AI drafts, report indexes, shedlock, overdue job, manager review of AI drafts, site period + completion notes)
│   ├── templates/                      Thymeleaf screens, fragments/, error/
│   ├── static/                         css/app.css, img/icons.svg, js/app.js
│   └── messages.properties, messages_hr.properties   UI texts (en, hr)
├── src/test/java/hr/algebra/sitelog/   unit, slice and Testcontainers tests (db/ = schema rules)
├── docs/                               Docusaurus site and documentation content
│   ├── intro.md                        overview (site home)
│   ├── architecture/                   domain model, architecture overview, database schema
│   ├── adr/                            architecture decision records (0001–0004)
│   ├── design/  prototype/             wireframes review and PDF export
│   ├── prototype.pdf, design-rationale.md   hi-fi prototype export and design rationale
│   ├── ai-usage.md, ai-evaluation.md   AI usage log, evaluation of the AI feature
│   ├── performance.md                  measured performance improvements
│   ├── operations/                     deployment guide and production checklist
│   ├── jacoco/                         committed JaCoCo coverage report
│   └── docusaurus.config.ts, sidebars.ts, src/, static/   site configuration
├── .github/workflows/                  ci.yml, docs.yml
├── Dockerfile, .dockerignore           multi-stage image (JDK 25 build, JRE 25 runtime, non-root)
├── docker-compose.yml                  PostgreSQL (db) + application (app) with one command
├── render.yaml                         Render Blueprint (web service, health check, env var names)
└── .env.example                        template for the git-ignored .env
```

## Figma frame → template mapping

Each frame of the prototype ([`docs/prototype.pdf`](docs/prototype.pdf), page numbers below are
the frame numbers printed on each page) and the Thymeleaf template that implements it. Figma:
[Screens page](https://www.figma.com/design/OdFchbgQXPWVLw115Wc3iz/SiteLog?node-id=9-3) ·
[Component set](https://www.figma.com/design/OdFchbgQXPWVLw115Wc3iz/SiteLog?node-id=9-2).
Templates are in `src/main/resources/templates/`; every page uses `layout.html` and the fragments
in `fragments/` that mirror the Figma components (`button`, `input`, `chip`, `flash`, `table-row`,
`modal`, `toggle`, `navbar`, `notifications`, `crew-row`), plus `site-tabs`, `severity-guide` and
`investigation`, added in week 16 without a frame. One stylesheet, `static/css/app.css`,
holds the Figma tokens as CSS variables and the single 640 px breakpoint for the 390 px frames.

**Changes that apply to every screen** (details in
[From prototype to implementation](docs/design-rationale.md#from-prototype-to-implementation)):
secondary text darkened to pass WCAG AA (≥ 4.5:1); 14 px base / 12 px minimum type instead of
10–12 px; native `type="date"` / `type="time"` inputs instead of drawn text fields (the browser
shows the user's format and picker, the value is ISO); seed data (ZG-01 Lanište, ZG-02 Radnička,
ST-01 Hotel Žnjan) instead of the illustrative "Riverside Tower"; validation messages come only
from the server (`novalidate`), with the prototype's texts in `messages.properties` and their
Croatian translation in `messages_hr.properties`; the *Admin* sidebar group and every action the
signed-in role may not perform are hidden (`sec:authorize`, plus the `siteAccess` bean for "only
the manager of this site"): Admin – sites, crews, users; Site Manager of the site – daily logs,
work entries, crew rows, sign-off, reopen request, incident report; Safety Supervisor – reopen
decisions, incident review / sign-off / close, corrective actions; Inspector – read only. Hiding
is cosmetic: the services refuse the same calls with 403.

| Frame (PDF page) | Template | Deviation from the frame and reason |
|---|---|---|
| 01 Access – Login | `auth/login.html` | Own page outside the layout (no navigation before sign-in). *Keep me signed in* omitted: no remember-me cookie on shared site tablets, the session ends with *Log out*. One message for a wrong password and an inactive account, so the page never reveals which e-mails exist. The *Live project* card is omitted (an anonymous page shows no project data) and the company footer became "Accounts are created by the administrator". EN / HR switcher added top right. |
| 02 Daily logs – New daily log form | `dailylog/form.html` (+ `fragments/crew-row`, `fragments/input`) | One *Save daily log* button: every saved log is a draft until sign-off, so "Save and finish later" would do the same; *Cancel* added. Rows are added and removed with submit buttons (`action=addEntry`, `removeEntry-i`, `addCrew-i`, `removeCrew-i-j`), so the form works without JavaScript and nothing is saved until *Save*. |
| 03 Daily log form – validation errors | `dailylog/form.html` + `fragments/flash` | Same summary and field messages. Errors are also shown on work entry and crew row fields ("Hours worked must be between 0 and 24", "Select a crew"), which the frame does not draw. |
| 04 Site overview – "Daily log saved" flash | `site/detail.html` + `fragments/flash` | The flash is a message key stored before the redirect (POST-Redirect-GET) and rendered in the user's language; the detail line shows the log date. |
| 05 Daily log detail – Signed off, read-only | `dailylog/detail.html` | No editing control is rendered; a lock notice states the rule. *Request reopen* only for the Site Manager of the site. The *Activity* card became **Reopen requests** (every request with its status chip, reason, requester and decision) plus a *Revision history* link to the full audit trail; "Created by" is not shown (the creator is not a column of the log). Shift facts in one row of five (date, weather, crews, workers, crew hours). |
| 06–07 Request reopen modal (+ error) | `fragments/modal :: modalIcon` in `dailylog/detail.html` | Same icon, eyebrow, title, text and *Send request*. A missing reason is a server-side error: the page is rendered again with the dialog already open (`data-open-on-load`) and the message under the field, so it also works without JavaScript. |
| 08 Daily log detail – reopen pending | `dailylog/detail.html` | Same amber banner (requester, time, reason, "remains locked"); *Approve* / *Reject* only for the Safety Supervisor, everyone else sees the banner only. *Reject* opens a modal with a mandatory reason (not drawn; built from the Modal component) because the site manager is told why. The supervisor reaches it from the new *Reopen requests* queue (see below). |
| 09 Daily log detail – Reopened | `dailylog/detail.html` | *Reopened* chip and the amber banner with reason, requester and approver (the approved request). Editing works as on a draft through *Edit log* and the per-entry / per-row controls instead of inline inputs in every crew row with *Save changes* / *Cancel editing*: one edit form keeps one optimistic-lock version and one Envers revision per save. |
| 10 Daily log detail – Draft | `dailylog/detail.html` | Adds per-entry *Edit entry / Remove entry*, per-row *Edit / Remove* and *Add crew* (small changes without reopening the whole form), *Delete log* only when the draft has no incident or reopen history, and a confirmation before *Sign off* because sign-off locks the log. |
| 11 Mobile 390 – Login | `auth/login.html` | Same markup: below 640 px the brand panel is hidden and the logo sits above the form, as drawn. |
| 12 Mobile 390 – Sites list | `site/list.html` | Same template; cards in one column below 640 px. |
| 13 Mobile 390 – Daily logs as cards | `site/detail.html` (`?tab=logs`) | The same table becomes cards (date block, date, weather · entries, status chip) through CSS. The status filter pills are not implemented: one log per day keeps the list short, it is paged and sorted by date, and each card carries its status chip. |
| 14 Mobile 390 – New daily log form, sticky Save | `dailylog/form.html` | One column; the *Log summary* card turns into the sticky bar with the work entry count and *Save daily log*. Crew rows stack Crew / Hours + Workers / Task as drawn. |
| 15 Incidents – Incidents list | `incident/list.html` (`/incidents`) | Same columns and chips; the row title links the whole row, the sub-line shows site code and reporter (there is no incident number such as INC-1042). Filters are *Status* and *Severity* (GET, kept by the pager) instead of search and site: the AR2 questions are "what is open" and "what is serious". The KPI strip is left to the compliance report (AR3, frame 27). *Report incident* is on the site's list only, because an incident belongs to the site it is reported from. Below 640 px the table becomes cards. |
| 16–18 Report incident – Low, High, High with errors | `incident/form.html` (+ `fragments/severity-guide`, `fragments/investigation`) | One template for new and edit. A **severity guide** (what each level means, "when unsure, choose the higher one") sits next to the severity select (week 16, not in the prototype; the same definitions as the AI prompt). The *Investigation* section is always present: grey and optional for Low / Medium, amber "Investigation required" with `*` markers for High / Critical. The server renders the state from the submitted severity; `app.js` only switches it while the select changes. Errors as drawn (title, occurred at, description, root cause, witnesses, treatment, "Select Yes or No"). *Site* is read-only (from the URL), *Authority notified?* is a Yes / No segmented control instead of a select, affected crews are checkbox chips. *Cancel* added. |
| 19 Incidents – Incident detail with corrective actions | `incident/detail.html` | Same summary strip, *What happened*, *Investigation*, *Corrective actions* and *Status timeline*. Only the next valid action is rendered (Start review → Sign off → Close) and only for a role that may do it; *Sign off* stays visible but disabled while AR2 fields are missing, and an amber notice lists them (each one is also marked "Missing" in the investigation card). *Close* is disabled while an action is open, with the reason. A *Timeline* card lists every recorded action (aspect, `@AuditedAction`). *Delete incident* (Site Manager, reported and without actions) asks for confirmation. *Mark as done* for the supervisor and the assignee opens a modal with a required completion note (week 16, not in the prototype; built from the Modal component, re-opened by the server with the error); the note is shown under a done action. *Edit* / *Remove* for the supervisor. |
| 20–21 Add corrective action modal (+ errors) | `correctiveaction/form.html` | Drawn as its own page with the modal's card (icon, eyebrow, title, subtitle, *Cancel* / *Add action*): the form needs the assignee list and must show its errors after the POST without JavaScript. Same page for *Edit corrective action*. Safety Supervisor only. |
| 22–26 Assisted reporting (idle, loading, draft, manual input, unavailable) | `ai/shift-note.html` (+ `fragments/flash :: banner`, `static/js/app.js`) | Same two steps, *Human review required* banner (no ×: the rule stays visible) and amber *Needs supervisor signature* notice. The proposal sits in a lavender **AI suggestion** box with the model's rationale, so it never looks like a signed record. Step 1 adds the *Site* select and the daily AI usage instead of "processed securely" (the note is sent to the AI provider); when the cap is used up *Analyse note* is disabled with a notice. Loading: spinner and skeleton are shown by `app.js` (`aria-busy`), the button is disabled against double requests; without JS the form just submits. A draft has its own URL. **Week 16 (V14), not in the prototype:** a new draft is first an editable **draft review form for the Site Manager** of the site (*Discard · Save draft · Send to supervisor*, "Not sent yet"); once sent, the editable review panel is rendered only for the Safety Supervisor, pre-filled with what the manager sent (*Reject · Save draft · Sign and create incident*, "Sent by … on …"); others see it read-only. Under each AI value "Changed to: …" shows a person's change; the severity select has the severity guide. *Edit* became *Save draft*; the panel adds *Incident to create* (pre-filled from the note) and the incident form's Investigation section, required for High / Critical (AR2). Frame 25: "could not extract this field" under each missing value, but *Send* / *Sign* stay enabled and the server lists every missing field. Frame 26: reason + *Open the manual incident form →* for the manager of the draft's site while it is not sent. Accepted / rejected / discarded drafts show a notice and the read-only values. |
| — Incident drafts (no frame) | `ai/drafts.html` | Built from the incidents list (p. 15): note excerpt with site and author, written, proposed severity, category, status chip; whole row is the link; without a filter the caller's queue (Site Manager: own unsent drafts; other roles: drafts sent for review), with a status filter; empty state; cards below 640 px. *Assisted reporting* in the menu opens this queue for every role except the Site Manager, who gets the shift note form. |
| 27 Compliance report | `report/compliance.html` (`/reports/compliance`) | Same filter card, four KPI cards (severity bars, categories, corrective actions, *Closed on time* "5 of 6 actions" counting actions) and the corrective action table with *All / Open / Done / Overdue* segments. Added: the applied period under the filter (empty dates = last 30 days), an *Incidents by status* strip, a *Daily logs* card (expected working days, recorded, signed off, awaiting sign-off, corrected after sign-off, days without a log) with a per-site table and an *All sites* total, the site code under the incident, "Closed …, on time / late" under a *Done* chip, a pager. Incident shown as `INC-{id} · title`; severity bars show the share of the period's incidents. *Export report* downloads the JSON of `GET /api/v1/reports/compliance` with the same applied filter (no separate export endpoint). Invalid period: error on the date field and a summary, no figures. Every role reads it; no action buttons. Below 640 px one column and both tables as cards. |
| 28 Sites – Sites list | `site/list.html` | Card statistics (daily logs, open incidents, city) replaced by *Site manager*, *Started*, *End date*: counts per card would cost queries per site and are shown on the site overview; there is no city field. *Project status* offers All / Active / Finished (derived from the end date, there is no status column); search matches code or name. |
| 29 Sites – Site detail – overview | `site/detail.html` (+ `fragments/site-tabs`) | KPI captions say what is counted ("Draft or reopened logs", "Open or overdue") instead of illustrative values; a *Site details* card shows code, manager, dates and description; *Delete site* added (see the modal row). The tab bar is one shared fragment (week 16) with the site's **total** daily logs and incidents, the same on every site page. |
| 30 Sites – Site settings | `site/form.html` | Same template as New site (`siteId` set); required fields are marked with `*`. |
| 31 Site detail – daily logs list | `site/detail.html` (`?tab=logs`) | Columns Date, Weather, Work entries, Crews, Crew hours, Status come from one aggregate query (no N+1). "Workers" and "Created by" are not columns of that query; search and month filter replaced by paging. |
| 31b Site detail – daily logs empty | `site/detail.html` + `fragments/table-row :: emptyState` | Same title and text, plus the *New daily log* button in the empty state. |
| 32 Site detail – incidents | `incident/list.html` (`/sites/{id}/incidents`) | The *Incidents* tab links to the site's incident list, which repeats the site header and the shared tab bar with *Incidents* current; the counts are the site's totals, not the size of the filtered list (week 16: they used to differ between tabs). KPI strip and search as on p. 15. `?tab=incidents` still answers with a link to the list. |
| 33 Site detail – compliance | `report/compliance.html` (`/sites/{id}/compliance`) | Same template with the site header, breadcrumbs and the shared tab bar (*Compliance* current) with the site's total logs and incidents (week 16; earlier omitted); no *Site* select; the export carries `siteId`; the *Daily logs* card shows the site's figures without the per-site table; a done action shows its completion note. `?tab=compliance` redirects here. |
| 34 Sites – New site form | `site/form.html` | Error summary (Flash component) when the form has errors; the end date error is shown on *End date*. |
| 35 Account – My profile (user menu open) | `user/profile.html` + `fragments/navbar :: userMenu` | Identity card shows e-mail and managed sites instead of *Last sign-in* (not stored). The e-mail is read-only: it is the login and only the Admin changes it. Language is the segmented control (English / Croatian) and applies at once. A *Change password* card is added below, with its own errors (current password wrong, too short, confirmation mismatch); passwords are never sent back to the browser. |
| 36 Administration – Users list | `user/list.html` | *Role* and *Status* filter selects replaced by a text search (name or e-mail) and sortable *Name*, *E-mail* and *Status* columns. *Assigned sites* column omitted (one more query per row; the sites are on the user page); *Language* column added. Admin only. |
| 37 Administration – User detail | `user/form.html` (edit) | Detail and edit are one page: header with name, role and status chips and *Deactivate user* / *Activate user* (not on the Admin's own account). *Recent activity* is omitted: the audit trail (Envers, `domain_action`) records daily logs, incidents and AI drafts, not changes to user accounts. |
| 38–39 New user form (+ e-mail already used) | `user/form.html` | Same fields, summary and "Email is already used" on the field. *Assigned sites* is a separate card on the edit page, with checkboxes and its own POST, only for an active Site Manager (a site can never be left without a manager, so the whole assignment is checked at once). *Active* only when editing (a new user is active). The initial password needs at least 12 characters (the frame says 10), the password policy of the application. Own account: role and *Active* read-only. |
| 40 Administration – Crews list | `crew/list.html` | Search, trade and status filters omitted: the list is short and Admin-only; *Edit* and *Delete* in each row. |
| 41 Administration – New crew form | `crew/form.html` | *Trade* is a text field, not a select: `crew.trade` is free text in the model. Same template for *Edit crew*. |
| 42 New crew form – name already used | `crew/form.html` | Same summary and "Name is already used" on the field (checked by the service, backed by the unique index). |
| 43–44 Notifications panel (unread, empty) | `fragments/notifications.html` (bell) + `notification/list.html` | The bell panel is in the layout; the full page lists all notifications with paging, *Open* and *Mark as read*. |
| — (no frame) Revision history | `dailylog/history.html` (`/daily-logs/{id}/history`) | Built from the daily log detail layout: Envers revisions newest first, each change with a *Before* / *After* table (old value struck through on red, new value on green, column headers so colour is not the only signal); side panel with the recorded actions and the reopen requests. Every signed-in user. |
| — (no frame) Reopen requests queue | `dailylog/reopen-requests.html` (`/reopen-requests`) | Built from the Data table: pending requests oldest first with log date, site, reason, requester and *Review* (opens the log, where p. 8 applies). Linked in the sidebar and, as a fifth tab, in the mobile tab bar for the Safety Supervisor only. |
| 45 Components – component set | `fragments/*.html`, `static/css/app.css`, `static/img/icons.svg` | One fragment per component; tokens as CSS variables. |
| *no frame* – delete confirmation (site, daily log, crew) and sign-off confirmation | `fragments/modal :: confirm` in `site/detail.html`, `dailylog/detail.html`, `crew/list.html` | Built from the Modal component with a warning icon. A site with daily logs or incidents (its totals, fixed in week 16) gets the explanation instead of the *Delete* button ("Set an end date to finish it"); a crew in use is refused and the message suggests deactivating it. |
| *no frame* – work entry and crew row pages | `workentry/form.html`, `crewassignment/form.html` | Built from the "Work completed" block and the Crew row component, to change one entry or one row from the log detail. |
| *no frame* – error pages 403, 404, 409, 500 and fallback | `error/403.html`, `error/404.html`, `error/409.html`, `error/500.html`, `error.html` + `fragments/error-page.html` | Built from the empty state and button components inside the layout; texts from `messages*.properties`, never a stack trace or exception message. 409 offers *Reload the page*. |
| *no frame* – pager | `fragments/pagination.html` | Lists are paged on the server (`?page=`); the frames fit on one page. |

## HikariCP configuration

Set in `application.yml` for every profile (`spring.datasource.hikari.*`), not left at the
HikariCP defaults (10 connections, 30 s timeout).

| Setting | Value | Why |
|---|---|---|
| `maximum-pool-size` | `${DB_POOL_SIZE:5}` | In production the app connects through the Supabase Supavisor pooler in **session mode**, where every Hikari connection holds one server connection for as long as it is open. On the project's free plan (Nano compute) the pool size is 15 server connections per user + database, shared with the Supabase dashboard and any other client ([values read in the dashboard](docs/operations/deployment.md)). 5 leaves headroom, also while an old and a new instance overlap during a deploy (10 at most), and is enough for one Render instance: transactions are short, and only one scheduled job runs at a time. `DB_POOL_SIZE` changes it without a new build. |
| `minimum-idle` | `2` | Two warm connections; the free instance serves little traffic. |
| `connection-timeout` | `10000` (10 s) | Fails fast when the pool is exhausted or the Supabase project is paused, so the request ends with an error page instead of hanging for 30 s. |
| `idle-timeout` | `300000` (5 min) | Idle connections above `minimum-idle` are released. |
| `max-lifetime` | `1500000` (25 min) | Every connection is replaced before the pooler or a network device drops it silently; HikariCP recommends a value a few minutes below any infrastructure timeout. |
| `keepalive-time` | `240000` (4 min) | Idle connections are tested every 4 min, so a connection closed by the pooler is replaced before a request gets it. |
| `spring.jpa.open-in-view` | `false` | A connection is held only inside a service transaction, never while a page renders, which keeps transactions short and a small pool sufficient. |

## Limitations

- **Free hosting.** Render's free instance has 512 MB and 0.1 CPU: a cold start takes 1–3
  minutes and the memory margin is small (heap capped at 40 %, peak about 470 MB measured
  locally). Supabase's free project pauses after a week without activity. Both stay awake only
  because of the cron-job.org keep-alive request ([Cold start](#cold-start)).
- **Sessions in memory.** Sessions live in Tomcat's memory on one instance: every restart or
  redeploy signs everyone out, and a second instance would need a shared session store.
- **First Swagger UI load is slow.** The OpenAPI document is built on the first request after
  each start (about 26 s on Render, then cached); pre-loading it would only make every boot
  longer.
- **Scheduled jobs depend on the keep-alive.** If the instance sleeps at 00:15 or 08:00 (for
  example when the cron-job.org request fails), that run does not happen and is not repeated when
  it wakes; the next run catches up ([Scheduled jobs and locking](#scheduled-jobs-and-locking)).
- **Croatian plurals.** Counts use two forms (`1` and more than 1); the separate Croatian form for
  2–4 (22–24, …) is not modelled, so those counts read in the general plural.
- **AI cost and quality.** Every draft is a paid call to Anthropic, limited by the per-user daily
  cap and the Console spend limit; the model can misjudge a note, which is why the site manager
  and a supervisor review every draft ([AI evaluation](docs/ai-evaluation.md)).
- **Backfilled completion notes.** Corrective actions marked done before V15 carry the neutral
  English text "Completed before completion notes were recorded." (also on the Croatian screens)
  and no "completed by", which was never recorded per action.
- **Old records outside a site's period.** V15 checks a daily log's date only when it is written
  or changed, and a site's period only when it changes. Logs or incidents written before
  15 Dec 2026 outside their site's period (in production, the case that hid a site from the *All
  sites* compliance report) stay until someone fixes them: the admin widens the site period
  (accepted by the rule) or the manager corrects the log date.
- **AI drafts from before V14** were marked as sent by their author when created, and their
  "AI proposed" values are the values at the time of the migration (earlier supervisor
  corrections are only in the timeline).

## Next steps

- Paid instance (or more memory) to remove the cold start and the dependence on the external keep-alive job.
- Shared session store (Spring Session JDBC on the same PostgreSQL) for restarts and more than
  one instance.
- Croatian plural forms with ICU `MessageFormat` (`plural` with `one` / `few` / `other`).
- Catch-up of missed job runs on start-up, so a sleeping instance does not skip a day.
