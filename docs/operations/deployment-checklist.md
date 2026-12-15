---
title: Deployment checklist (verified)
sidebar_position: 2
---

# Deployment checklist: verified against production

The deployment requirements of the project specification (section 6) were checked against the
live instance **https://sitelog-aq2e.onrender.com** on **7 December 2026, 21:52–22:00 Zagreb
time**, from a machine outside Render, with `curl` and the public demo accounts only. No
credential of Render, Supabase or Anthropic was used. Apart from one AI draft (item 5), nothing
was created or changed in production: every other request was a read or a request that the
application refused.

The deployed version is the current `main`: the stylesheet served by production
(`/css/app.css`) has the same SHA-256 as the file in the repository at that commit.

| # | Requirement | Result |
|---|---|---|
| 1 | Public HTTPS URL, HTTP → HTTPS, certificate, health check, no sensitive actuator endpoints | Pass |
| 2 | Own managed database (Supabase), Flyway on boot | Pass (indirect evidence; schema version in the deploy log) |
| 3 | `prod` reads every secret from env vars without defaults; no secret in any response | Pass (API `404`/`405` format fixed afterwards, see below) |
| 4 | Demo accounts per role: login, one allowed and one forbidden page | Pass (5 of 5 accounts) |
| 5 | AI feature with the real provider and the request cap | Pass |
| 6 | Scheduled jobs | Both jobs ran in production on 8 Dec 2026 with `outcome=SUCCESS` (Render log); first state change expected on 16 Dec |
| 7 | Honest cold-start note | Pass (README and [Deployment](deployment.md#cold-start-and-pausing)); restart on the first `/v3/api-docs` was OOM, fixed (heap 40 %) |
| 8 | Redeploy in front of the examiner, including a configuration change | Rehearsed on 8 Dec 2026: cap 20 → 25 visible in the API, then set back to 20 |

## Setup used for the checks

```bash
BASE=https://sitelog-aq2e.onrender.com
JAR=$(mktemp)
# CSRF token of a new session, then form login (302 to /sites on success)
TOKEN=$(curl -s -c "$JAR" -b "$JAR" "$BASE/api/v1/csrf" | jq -r .token)
curl -s -o /dev/null -w '%{http_code} %{redirect_url}\n' -c "$JAR" -b "$JAR" -X POST "$BASE/login" \
  --data-urlencode email=manager@sitelog.test \
  --data-urlencode password=SiteLog-demo-2026 \
  --data-urlencode _csrf="$TOKEN"
```

The same login was done for each of the five demo accounts (one cookie jar per account).

## 1. HTTPS, certificate, health, actuator

| Check | Command | Observed |
|---|---|---|
| Health | `curl -s $BASE/actuator/health` | `200 {"groups":["liveness","readiness"],"status":"UP"}`, 0.24 s (instance awake) |
| HTTP → HTTPS | `curl -sI http://sitelog-aq2e.onrender.com/actuator/health` | `301 Moved Permanently`, `Location: https://sitelog-aq2e.onrender.com/actuator/health` |
| HSTS | response headers of any page | `strict-transport-security: max-age=31536000 ; includeSubDomains` |
| Certificate | `openssl s_client -connect sitelog-aq2e.onrender.com:443 \| openssl x509 -noout -subject -issuer -dates` | `CN = onrender.com`, SAN `*.onrender.com`, issuer Google Trust Services (WE1), valid 19 Nov 2026 – 17 Feb 2027 (renewed by Render) |
| Session cookie | `Set-Cookie` on `/login` | `JSESSIONID=…; Path=/; Secure; HttpOnly; SameSite=Lax` |

Actuator endpoints other than health:

| Path | Anonymous | Logged in (all 5 accounts, including `ADMIN`) |
|---|---|---|
| `/actuator/env` | `302` → `/login` | `404` |
| `/actuator/heapdump` | `302` → `/login` | `404` |
| `/actuator/configprops` | `302` → `/login` | `404` |
| `/actuator/beans`, `/info`, `/metrics`, `/loggers`, `/mappings` | `302` → `/login` | not exposed |
| `/actuator` (index) | `302` → `/login` | `200`, lists only `health` and `health-path` |

The health response shows no details (no database, disk or version), as configured by
`management.endpoint.health.show-details: never`.

## 2. Managed database and Flyway

The database is the project's own Supabase PostgreSQL (Frankfurt, session pooler). Its
credentials are not needed to show that it works:

- All five demo accounts log in (item 4): the accounts exist only because Flyway ran
  `V4__seed_demo_data.sql` on this database.
- The seeded data is served: `GET /api/v1/sites` returns `ZG-01 Residential Complex Lanište`,
  `ZG-02 Office Building Radnička`, `ST-01 Hotel Žnjan`; `GET /api/v1/incidents` returns the six
  seeded incidents with their corrective actions.
- Later migrations are in use: the AI request counter (`V8`) answers
  `GET /api/v1/incident-drafts/usage`, the draft review (`V10`) stores a `PENDING_REVIEW` draft
  (the status of a new draft until V14; since 15 Dec 2026 a new draft is `MANAGER_REVIEW`).
- `spring.jpa.hibernate.ddl-auto=validate`: Hibernate refuses to start if a mapped table or
  column is missing, so a running instance of the current `main` means the schema matches it.

The exact schema version is not exposed over HTTP on purpose (no `/actuator/flyway`). It is in
the Render log of every boot (Render → service → **Logs**, search `Flyway`):
`Current version of schema "public": 13` (on 7 Dec 2026; 15 after the deploy of the week 16 fixes) followed by
`Schema "public" is up to date. No migration necessary.` (or `Successfully applied … migrations`
on the boot that brought a new one). In Supabase the same is visible with
`select version, description, success from flyway_schema_history order by installed_rank desc limit 3;`.

## 3. Configuration from environment variables, no secret in responses

### Where the values come from

| Value | File and line | Default |
|---|---|---|
| JDBC URL | `src/main/resources/application-prod.yml`, `url: ${DB_URL}` (line 12) | none |
| Database user | `application-prod.yml`, `username: ${DB_USERNAME}` (line 14) | none |
| Database password | `application-prod.yml`, `password: ${DB_PASSWORD}` (line 15) | none |
| Anthropic API key | `src/main/resources/application-ai.yml`, `api-key: ${ANTHROPIC_API_KEY}` (line 16) | none |
| AI request cap | `src/main/resources/application.yml`, `daily-request-limit: ${AI_DAILY_REQUEST_LIMIT:20}` (line 74) | `20` (not a secret; `render.yaml` sets it explicitly) |

A missing database variable stops the boot (Flyway cannot connect); a missing key with the `ai`
profile stops the boot as well. Render then keeps the previous deploy running.
`render.yaml` declares the four secrets with `sync: false`: their values exist only in the Render
dashboard.

### Error pages and API errors

Each response body below was searched for `exception`, `stack trace`, `trace`, `caused by`,
Java package names, `hibernate`, `springframework`, `jdbc`, `postgres`, `supabase`, `pooler`,
`DB_URL`, `DB_PASSWORD`, `ANTHROPIC` and `sk-ant`. **No match in any of them.**

| Request | As | Status | Response |
|---|---|---|---|
| `GET /no-such-page` (HTML) | manager | `404` | own *Page not found* page (in the user's language, Croatian for this account) |
| `GET /daily-logs/999999` (HTML) | manager | `404` | own *Page not found* page |
| `GET /daily-logs/abc` (HTML, invalid id) | manager | `400` | own *The request could not be processed* page |
| `GET /incidents/abc` (HTML) | manager | `400` | same |
| `GET /login?x=%ZZ` (malformed query) | anonymous | `400` | same |
| `GET /sites/new` (HTML) | inspector | `403` | own *Access denied* page |
| `GET /admin/users` (HTML) | manager | `403` | own *Access denied* page |
| `GET /api/v1/daily-logs/abc` | manager | `400` | `{"detail":"Failed to convert 'id' with value: 'abc'","instance":"/api/v1/daily-logs/abc","status":400,"title":"Bad Request"}` |
| `GET /api/v1/daily-logs/999999` | manager | `404` | ProblemDetail, `"code":"error.notFound"` |
| `GET /api/v1/sites?sort=nope,asc` | manager | `400` | ProblemDetail, `"code":"validation.page.invalid"`, lists the sortable properties |
| `GET /api/v1/sites` | anonymous | `401` | ProblemDetail, `"code":"error.401"`, explains how to sign in |
| `POST /api/v1/incident-drafts` without CSRF header | manager | `403` | ProblemDetail, `"code":"error.csrf"` |
| `POST /api/v1/incident-drafts` | inspector | `403` | ProblemDetail, `"code":"error.403.body"`; the inspector's AI usage stayed `0` |
| `POST /api/v1/sites` with malformed JSON | manager | `400` | `{"detail":"Failed to read request",…}` (no parser message) |
| `DELETE /api/v1/sites` | manager | `405` | `{"timestamp":…,"status":405,"error":"Method Not Allowed","path":"/api/v1/sites"}` |
| `GET /api/v1/no-such` | inspector | `404` | `{"timestamp":…,"status":404,"error":"Not Found","path":"/api/v1/no-such"}` |

At the time of the check the last two came from Spring Boot's default error handler instead of
the application's ProblemDetail format, and the two Spring `400`s (`abc` as id, malformed JSON)
had no `code` and an English `detail`. None of them contained internal detail. **Fixed after
the check:** under `/api/**` an unknown path now answers `404` and a wrong method `405` (with
`Allow`) as `application/problem+json` with `code` `error.api.routeNotFound` /
`error.api.methodNotAllowed` and a `detail` in the user's language (`ApiRouteExceptionHandler`);
Spring's own `400` and `415` also carry a `code` and a localized `detail`. Screens keep the HTML
error pages. Covered by `RestApiErrorContractHttpTests` and `ApiExceptionHandlerTests`.
After the next deploy, repeat:

```bash
curl -s -i -b "$JAR" -X DELETE "$BASE/api/v1/sites"   # 405 problem+json, Allow lists GET and POST
curl -s -i -b "$JAR" "$BASE/api/v1/no-such"            # 404, "code":"error.api.routeNotFound"
```

A `500` cannot be provoked from outside without a bug; it is covered by tests:
`ScreenRenderingTests.containerErrorsUseTheOwnPagesWithoutDetails` (403, 404, 500, 400 pages
rendered with an exception whose message must not appear) and
`ApiExceptionHandlerTests.unexpectedError_is500WithoutInternals` (ProblemDetail
`"code":"error.500.body"`, no message). The `prod` profile also sets
`server.error.include-stacktrace: never`, `include-message: never`,
`include-binding-errors: never`, `include-exception: false`.

### Response headers

Every response checked carries `server: cloudflare` and `x-render-origin-server: Render` (both
added by Render's edge), no `X-Powered-By`, no Tomcat or Spring version, plus
`x-content-type-options: nosniff`, `x-frame-options: DENY` and
`cache-control: no-cache, no-store, max-age=0, must-revalidate` from Spring Security.

## 4. Demo accounts per role

Password `SiteLog-demo-2026` for all accounts. Only `GET` requests (forms are opened, not
submitted):

| Account | Login | Allowed | Forbidden |
|---|---|---|---|
| `admin@sitelog.test` (`ADMIN`) | `302` → `/sites` | `GET /admin/users` → `200` | `GET /sites/1/daily-logs/new` (write a daily log) → `403` |
| `manager@sitelog.test` (`SITE_MANAGER`, ZG-01, ZG-02) | `302` → `/sites` | `GET /sites/1/daily-logs/new` (ZG-01) → `200` | `GET /sites/3/daily-logs/new` (ST-01, not their site) → `403`; `GET /admin/users` → `403` |
| `manager.split@sitelog.test` (`SITE_MANAGER`, ST-01) | `302` → `/sites` | `GET /sites/3/daily-logs/new` (ST-01) → `200` | `GET /sites/1/daily-logs/new` (ZG-01) → `403` |
| `supervisor@sitelog.test` (`SAFETY_SUPERVISOR`) | `302` → `/sites` | `GET /reopen-requests` → `200` | `GET /sites/new` → `403` |
| `inspector@sitelog.test` (`INSPECTOR`) | `302` → `/sites` | `GET /reports/compliance` → `200`; `GET /swagger-ui.html` → `200` | `GET /sites/new` → `403`; `GET /sites/1/incidents/new` → `403` |

All five can open `/sites`; `/crews/new` and `/admin/users` answer `403` to every role except
`ADMIN`; `/reopen-requests` answers `403` to every role except `SAFETY_SUPERVISOR`.

## 5. AI with the real provider and the cap

As `manager@sitelog.test`, on site ZG-01 (id 1):

```bash
curl -s -b "$JAR" "$BASE/api/v1/incident-drafts/usage"
# {"used":0,"limit":20,"remaining":20}

curl -s -i -b "$JAR" -X POST "$BASE/api/v1/incident-drafts?lang=en" \
  -H "X-CSRF-TOKEN: $TOKEN" -H 'Content-Type: application/json' \
  -d '{"siteId":1,"shiftNote":"Deployment check: around 10:30 a worker slipped on wet formwork on level 2 and twisted his ankle; first aid given, he went home. Area taped off."}'
# HTTP/2 201, Location: .../api/v1/incident-drafts/5, about 10 s

curl -s -b "$JAR" "$BASE/api/v1/incident-drafts/usage"
# {"used":1,"limit":20,"remaining":19}
```

The draft (id 5) came back as `PENDING_REVIEW` (before V14; the same answer is stored as
`MANAGER_REVIEW` today), severity `MEDIUM`, category `SLIP_TRIP`,
immediate action *"First aid given and the area taped off."*, rationale *"A worker slipped on
wet formwork on level 2 and twisted an ankle; first aid was enough, so severity is MEDIUM. The
note does not name any crew, and the worker's employer is not stated, so no crew id is
assigned."* The stub's rationale always starts with `Keyword rules (stub)`; this one does not,
so the answer came from Claude. The counter went up by exactly one. The draft is only a draft:
it becomes an incident only after the site manager sends it (since V14) and a safety supervisor
reviews and signs it.

The cap was not exhausted in production (that would cost 20 calls). It is shown by:

- `IncidentDraftHttpFlowTests.dailyCap_thirdNoteOfTheDay_is429ProblemDetail_andNothingIsStored`:
  with the limit set to 2, the third `POST` over real HTTP answers `429`
  `application/problem+json` with `"code":"aiDraft.flash.limitReached"`, no draft is stored and
  usage reads `"used":2,"remaining":0`;
- `IncidentDraftApiControllerTests.create_overTheCap_is429ProblemDetail`;
- the live `limit` field: production reads the cap from `AI_DAILY_REQUEST_LIMIT` (`20` in
  `render.yaml`); changing it is the configuration change of item 8, visible in the same
  `usage` response.

## 6. Scheduled jobs

What can be checked from outside, without credentials:

- The two jobs only produce visible results when there is something to do. On 7 December the
  production data had **no OPEN corrective action past its due date** (the open ones are due
  15 Dec 2026, 31 Jan 2027 and 15 Feb 2027; the one already `OVERDUE` was seeded that way) and
  **no daily log in the last 7 days** (compliance report: 0 logs in the last 30 days). The
  runs of the coming nights are therefore expected to write
  `updated=0 notified=0` and `unsigned=0 notified=0`.
- `supervisor@` and `manager@` had no `CORRECTIVE_ACTION_OVERDUE` or `DAILY_LOG_UNSIGNED`
  notification yet.
- First visible effect: corrective action 1 (*Provide pallet trucks and lifting aids for block
  deliveries*, incident *Back strain while unloading blocks*, due **15 Dec 2026**) must turn
  `OVERDUE` in the run of **16 Dec 2026 at 00:15**, with a notification to `manager@` (assignee)
  and `supervisor@`. Check: `GET /api/v1/incidents/2/corrective-actions` and the notification
  bell.

What is checked in the Render log (Render → service → **Logs**, search `job_run`), the morning
after a night with the instance awake:

```text
job_run job=overdue-corrective-actions day=2026-12-08 outcome=SUCCESS updated=0 notified=0 durationMs=…
job_run job=unsigned-daily-logs day=2026-12-08 outcome=SUCCESS unsigned=0 notified=0 skipped=… durationMs=…
```

**Observed in production (Render log, 8 Dec 2026):**

```text
2026-12-07T23:15:00.513Z INFO sitelog.jobs : job_run job=overdue-corrective-actions day=2026-12-08 outcome=SUCCESS updated=0 notified=0 durationMs=267
2026-12-08T07:00:00.892Z INFO sitelog.jobs : job_run job=unsigned-daily-logs day=2026-12-08 outcome=SUCCESS unsigned=0 notified=0 skipped=0 durationMs=709
```

Both triggers fired at the configured Zagreb times (00:15 and 08:00, logged in UTC) on the instance
kept awake by the UptimeRobot monitor (the only keep-alive at that time; replaced by the
cron-job.org `GET` on 15 Dec 2026, see item 7), and found nothing to change, as expected for the
demo data.

A line with `outcome=FAILED` would show the error class. In Supabase,
`select * from shedlock;` shows `locked_at` of each job's last run (UTC).

## 7. Cold start

- The cron-job.org job sends `GET /actuator/health` every 10 minutes, so the free instance
  does not reach Render's 15-minute idle limit and stays awake; the same request opens a
  database connection, so the Supabase project never counts as inactive.
- The UptimeRobot monitor (`HEAD` every 5 minutes) only alerts: a `HEAD` does not wake a
  sleeping instance (14 Dec 2026: down from 21:31 UTC for about 7 hours with `502` and
  `X-Render-Routing: no-deploy`, no Render event, back after one `GET`). The cron-job.org job was
  added on 15 Dec 2026 for that reason.
- If the instance does sleep (keep-alive job paused, free hours used up), the first request waits for
  the container and the JVM: about **1–3 minutes**. Local measurement with the free plan's limits
  (512 MB, 0.1 CPU): 168 s to `Started SiteLogApplication`. After the restart observed on
  7 December (below) the instance answered `200` on `/actuator/health` about 2 minutes after
  the first `502`.
- During that time Render answers `502 Bad Gateway` with `x-render-routing: no-deploy`; it
  clears without action.
- Sessions are kept in memory: after any restart or redeploy every user has to sign in again.
- **Swagger UI the first time:** the OpenAPI document (`/v3/api-docs`, 157 kB, 32 paths) is
  generated on the first request after each start: **26 s** on the free instance, then **0.3 s**
  (cached). The very first `/v3/api-docs` request of this check coincided with a restart of the
  instance (~21:56; 502 for about 2 minutes, sessions lost); the second attempt after the restart
  succeeded.
- **That restart was an out-of-memory kill, now fixed.** Reproduced locally with the free plan's
  limits: with `-XX:MaxRAMPercentage=75` the heap may reach 384 MB, the JVM needs ~240 MB outside
  the heap, and building the OpenAPI document pushed the container past 512 MB (`OOMKilled=true`,
  exit 137). The Dockerfile now sets `MaxRAMPercentage=40` (heap ~205 MB; peak 457–470 MB, never at
  the limit). Measurements: [Deployment — Memory](deployment.md#memory-oom-kill-on-the-first-v3api-docs).
  **After the next deploy:** open `/swagger-ui.html` signed in as the first request after the start,
  then check Render → **Events** (no new *Instance failed* / restart) and **Logs** (no new
  `Started SiteLogApplication` line at that time). Opening Swagger UI is therefore part of the warm-up before a demo
  ([Deployment — Cold start and pausing](deployment.md#cold-start-and-pausing)).

## 8. Redeploy and configuration change (defence task)

Two ways to redeploy (both rehearsed before the defence):

1. **Commit on `main`**: `git push` → Render builds and deploys automatically
   (`autoDeployTrigger: commit`).
2. **Manual Deploy → Deploy latest commit** on the service page.

### "Change a configuration value in Render and redeploy"

The service is defined by a **Blueprint** (`render.yaml`), and that matters for environment
variables:

| Variable in `render.yaml` | Changed in the dashboard | Changed in `render.yaml` + push |
|---|---|---|
| Declared with `value:` (`SPRING_PROFILES_ACTIVE`, `DB_POOL_SIZE`, `AI_DAILY_REQUEST_LIMIT`) | Takes effect with the next deploy, but the next Blueprint sync writes the file's value back | Permanent and versioned; the sync updates the variable and the commit triggers the deploy |
| Declared with `sync: false` (`DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `ANTHROPIC_API_KEY`) | The only place to change it; the Blueprint never overwrites it | Not possible (secrets are not written in the file) |
| Not declared (`AI_MAX_TOKENS`, `AI_TIMEOUT`, `JOB_*`, …) | Permanent; the Blueprint does not touch it | Possible by adding it to the file |

**Rehearsal (the examiner's task), with a change that is visible in the API:** raise the AI cap
from 20 to 25.

1. Render → service `sitelog` → **Environment** → `AI_DAILY_REQUEST_LIMIT` → **Edit** → `25`.
2. Save with **Save and deploy** (no rebuild is needed, the image does not change; *Save,
   rebuild, and deploy* also works, only slower; *Save only* would not restart anything, the
   running instance keeps the old value). **Events** shows *Deploy started*, then *Deploy live*. The
   old instance keeps serving until the new one passes `/actuator/health`.
3. Verify: sign in again (sessions do not survive the restart) and
   ```bash
   curl -s -b "$JAR" "$BASE/api/v1/incident-drafts/usage"
   # {"used":…,"limit":25,"remaining":…}
   ```
   `/assisted-reporting` shows the same as *19 of 25 AI drafts left today* (for a user with one
   request today).
4. Make the dashboard and the Blueprint agree again, otherwise the next sync silently sets the
   cap back to 20: either set `value: "25"` for `AI_DAILY_REQUEST_LIMIT` in `render.yaml` and
   push (the versioned way, which also shows auto-deploy on commit), or put `20` back in the
   dashboard and deploy again.

**Rehearsal done (8 Dec 2026, by the developer):** `AI_DAILY_REQUEST_LIMIT` changed from 20 to 25 in
the dashboard and deployed; after signing in again as `manager@sitelog.test`,
`GET /api/v1/incident-drafts/usage` answered `{"used":0,"limit":25,"remaining":25}`. The value was
then set back to 20 in the dashboard, so the dashboard and `render.yaml` agree again.

The versioned alternative from the start: edit `render.yaml` (`value: "25"`), commit, push;
Render syncs the Blueprint and deploys; verify as in step 3.

A dashboard-only rehearsal without any Blueprint interaction uses a variable that `render.yaml`
does not declare, for example `AI_MAX_TOKENS` (default `600`); its effect is not visible in an
API response, which is why the cap is the better demonstration.

## 9. README

The README's *Deployment* section links to this checklist, and its *Cold start* subsection is the
honest cold-start note (sleep, wake-up time, cron-job.org keep-alive, UptimeRobot alerting, the
outage of 14 Dec 2026, Supabase pause).
