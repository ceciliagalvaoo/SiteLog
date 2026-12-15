---
title: Deployment (Render + Supabase)
sidebar_position: 1
---

# Deployment: Render + Supabase

The application runs as a **Docker web service on Render**, built from the repository's
**multi-stage `Dockerfile`** (not from Render's native Java runtime or buildpacks). The database is
**Supabase** (managed PostgreSQL 17), reached through the **Supavisor pooler in session mode** with
TLS required. Flyway creates and migrates the schema, including the demo data, on the first boot.

The requirements of the specification were verified against the live instance, with the
commands and responses, in the [deployment checklist](deployment-checklist.md).

```mermaid
flowchart LR
  B[Browser] -- HTTPS --> R[Render proxy]
  R -- "HTTP + X-Forwarded-*" --> A["SiteLog container<br/>profile prod, port $PORT"]
  A -- "JDBC, sslmode=require<br/>session pooler :5432" --> S[(Supabase PostgreSQL)]
  G[GitHub main] -- push --> R
```

## How the image is built

| Stage | Base image | What happens |
|---|---|---|
| `build` | `eclipse-temurin:25-jdk-alpine` | `./mvnw dependency:go-offline` (cached layer while `pom.xml` is unchanged), then `./mvnw package -DskipTests`; the jar is extracted into layers (`java -Djarmode=tools ... extract --layers`). |
| runtime | `eclipse-temurin:25-jre-alpine` | Only the JRE and the extracted jar (`/app/app.jar` + `/app/lib`). Runs as the unprivileged user `sitelog`. `JAVA_TOOL_OPTIONS` sizes the heap from the container limit and starts faster on a small CPU share (see below). |

- Tests are not run in the image build; CI runs `./mvnw verify` (with Testcontainers) on every push.
- `.dockerignore` is an allow-list (`mvnw`, `.mvn/`, `pom.xml`, `src/`): `.env`, `.git`, `target/`
  and `docs/` never enter the build context, so they cannot end up in the image.
- The `HEALTHCHECK` in the Dockerfile is used by Docker Compose; Render runs its own check on the
  same path.

### Startup on the free instance

The Render free instance has 512 MB of memory and 0.1 CPU. The same limits were reproduced locally
with `docker run --memory=512m --cpus=0.1` against the Compose database. The JVM options are set in
the Dockerfile:

```dockerfile
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=40 -XX:TieredStopAtLevel=1 -XX:+UseSerialGC"
```

| `JAVA_TOOL_OPTIONS` | Startup (`Started SiteLogApplication in ...`) | Memory after start |
|---|---|---|
| `-XX:MaxRAMPercentage=75` | 349 s | 333 MiB |
| `-XX:MaxRAMPercentage=75 -XX:TieredStopAtLevel=1 -XX:+UseSerialGC` | 168 s | 315 MiB |

- `TieredStopAtLevel=1` keeps only the fast C1 compiler: less CPU spent compiling at startup,
  lower peak throughput, which a low-traffic application does not need.
- `UseSerialGC`: one GC thread, the smallest GC footprint; enough for one small CPU share.
- `MaxRAMPercentage=40`: heap ceiling of about 205 MB. It was 75 when the table above was
  measured; the reason for the change is the next subsection.
- "Memory after start" was read **before any request**. It does not include what the first
  requests load (Swagger, the AI client, the report), so it is not the peak.

Render's own CPU share differs from the local throttling; the real cold start is in
[Cold start and pausing](#cold-start-and-pausing).

:::warning `JAVA_TOOL_OPTIONS` in the Render dashboard
An environment variable `JAVA_TOOL_OPTIONS` set in Render → service → **Environment** replaces the
Dockerfile value completely (heap percentage included). It is not set today; keep it that way, or
copy all three options into it.
:::

### Memory: OOM kill on the first `/v3/api-docs`

On 7 December 2026 the production instance restarted while the first `/v3/api-docs` request of the
deployment check was running ([checklist, item 7](deployment-checklist.md#7-cold-start)). The cause
was reproduced locally and confirmed: the kernel killed the container for exceeding 512 MB.

- With `MaxRAMPercentage=75` the heap may grow to **384 MB**.
- Outside the heap the JVM needs **about 240 MB** once springdoc has run (Native Memory Tracking:
  metaspace ~104 MB, symbols ~27 MB, code cache ~24 MB, class space ~21 MB, plus threads and
  malloc).
- 384 + 240 > 512. Building the OpenAPI document (springdoc / swagger-core) loads many classes and
  allocates a lot at once, which pushes the process to the limit.
- Live data after a full GC is about **57 MB**: the heap does not need 384 MB. This is not a leak.

Measured with `docker run --memory=512m --cpus=0.1`, the first `/v3/api-docs` followed by repeated
rounds of requests over the screens and the API:

| Run | Heap | Profiles | Result |
|---|---|---|---|
| A | 75 % | `prod`, empty database | **OOM kill**: `OOMKilled=true`, exit 137, cgroup `memory.peak` = limit |
| A2 | 75 % | `prod` | survived; peak RSS (`VmHWM`) 496 MB |
| E | 75 % | `prod,ai` | 510 MB after 19 rounds (~14 MB below the limit) |
| B | 50 % | `prod` | `VmHWM` 508 MB; `memory.events` `max=70` (70 times at the limit) |
| C | 40 % | `prod` | `VmHWM` 457 MB |
| D | 40 % | `prod,ai` (final image) | `VmHWM` 463 MB, 470 MB after 20 rounds; `memory.events` `max=0` |

A and A2 are the same configuration: whether 75 % is killed depends on when the GC runs, so it is a
matter of luck. 40 % is the first setting that never reached the limit, with ~40 MB to spare and a
heap still more than three times the live data.

The first `/v3/api-docs` stays slow because it is CPU-bound (class loading): about 60 s with 0.1 CPU
locally, about 26 s on Render; afterwards under 0.5 s. `springdoc.pre-loading-enabled` was tried and
**not** enabled: it only moves the same cost into the boot (about 270 s locally), which makes
every cold start and redeploy slower. Opening Swagger UI is therefore a warm-up step before a demo
(below).

## Configuration: the `prod` profile

`src/main/resources/application-prod.yml` reads every connection value from environment
variables **without defaults**. A missing variable makes the startup fail (Flyway cannot connect),
so a broken configuration never goes live: Render keeps the previous deploy running.

| Setting | Value | Why |
|---|---|---|
| `spring.datasource.url/username/password` | `${DB_URL}`, `${DB_USERNAME}`, `${DB_PASSWORD}` | No credential in the repository or the image. |
| `spring.datasource.hikari.data-source-properties.sslmode` | `require` | TLS to Supabase even if the URL forgets `sslmode`. A parameter written in the URL wins (driver rule); Docker Compose uses that to disable TLS for the local container. |
| `server.port` | `${PORT:8080}` | Render injects `PORT`. |
| `server.forward-headers-strategy` | `framework` | Render terminates HTTPS and forwards `X-Forwarded-Proto/Host`; redirects (for example to `/login`) then use `https://` and the public host. |
| `server.servlet.session.cookie.*` | `secure: true`, `http-only: true`, `same-site: lax` | Session cookie only over HTTPS, not readable by JavaScript, not sent on cross-site POSTs. |
| `server.error.include-*` | `never` / `false` | No stack trace, exception message, exception class or binding errors in any error response. |
| `management.endpoints.web.exposure.include` | `health` | `/actuator/env`, `/configprops`, `/heapdump` etc. are not exposed (404 even when logged in). |
| `management.endpoint.health.show-details` | `never` | `/actuator/health` answers only `{"status":"UP"}`. |
| `spring.jpa.hibernate.ddl-auto` | `validate` | The schema belongs to Flyway; Hibernate only checks it. |
| `spring.flyway.enabled` | `true` | Migrations run on every boot; applied ones are skipped. |

HikariCP settings are shared by all profiles and explained in the README (section *HikariCP
configuration*); only the maximum pool size is adjustable here, with `DB_POOL_SIZE`.

## Environment variables (Render → service → Environment)

| Variable | Example / format | Where the value comes from |
|---|---|---|
| `SPRING_PROFILES_ACTIVE` | `prod,ai` | Set by `render.yaml`. `prod,ai` calls Claude and needs `ANTHROPIC_API_KEY`; `prod` alone uses the stub ([AI provider](#ai-provider-anthropic)). |
| `DB_URL` | `jdbc:postgresql://aws-0-eu-central-1.pooler.supabase.com:5432/postgres?sslmode=require` | Supabase → **Connect** → **Session pooler** (see below), converted to JDBC form. |
| `DB_USERNAME` | `postgres.<project-ref>` | Same dialog: the pooler user includes the project reference after the dot. |
| `DB_PASSWORD` | the database password | Chosen when the Supabase project was created; reset in Supabase → Project Settings → Database → *Reset database password*. |
| `DB_POOL_SIZE` | `5` | Optional (default 5). Keep it below the pooler's client limit of the plan, see below. |
| `PORT` | set by Render | Do not set it. |
| `ANTHROPIC_API_KEY` | `sk-ant-...` | Secret (`sync: false` in `render.yaml`). Anthropic Console → API keys. Read only with the `ai` profile. |
| `AI_DAILY_REQUEST_LIMIT` | `20` | Optional (default 20). AI requests per user per day; `0` switches the feature off. Applies with or without `ai`. |
| `AI_MODEL`, `AI_MAX_TOKENS`, `AI_TIMEOUT`, `AI_MAX_RETRIES`, `AI_EFFORT`, `AI_NATIVE_STRUCTURED_OUTPUT` | see [AI provider](#ai-provider-anthropic) | Optional; only read with the `ai` profile. |
| `SITELOG_JOBS_ENABLED`, `JOB_OVERDUE_ACTIONS_CRON`, `JOB_UNSIGNED_LOGS_CRON`, `JOB_UNSIGNED_LOGS_LOOKBACK_DAYS` | see [Scheduled jobs](#scheduled-jobs) | Optional; the defaults are the production values. |

## Setting up from scratch

### 1. Supabase: the database

1. Create (or open) the project at [supabase.com](https://supabase.com). Region: **Central EU
   (Frankfurt)**, `eu-central-1`. Keep the database password in a password manager.
2. Open **Connect** (top of the project page). Choose the **Session pooler** connection
   (Supavisor, **port 5432**), not *Direct connection* (IPv6 only, which Render does not reach)
   and not *Transaction pooler* (port 6543, which breaks server-side prepared statements and
   session state that Hibernate and Flyway rely on).
3. The dialog shows a URI like
   `postgresql://postgres.<project-ref>:[YOUR-PASSWORD]@aws-0-eu-central-1.pooler.supabase.com:5432/postgres`.
   Turn it into the three variables:
   - `DB_URL` = `jdbc:postgresql://` + host + `:5432/postgres?sslmode=require`
     (no user and no password in the URL);
   - `DB_USERNAME` = `postgres.<project-ref>`;
   - `DB_PASSWORD` = the database password.
4. Pool limit: in **Database → Settings → Connection pooling** (the dashboard moved it out of
   Project Settings), read the *Connection pool size* and *Max client connections*. In session mode
   every Hikari connection occupies one server connection for as long as it is open, and the
   dashboard and SQL editor share the same pool, so `DB_POOL_SIZE` must stay clearly below the
   pool size.

   Values read on the SiteLog project (free plan, Nano compute, 2026-11-24):

   | Setting | Value | Meaning |
   |---|---|---|
   | Connection pool size | 15 | Server connections to PostgreSQL per user + database (default for Nano, adjustable). |
   | Max client connections | 200 | Client connections the pooler accepts (fixed for Nano). |

   The app's 5 connections use a third of the 15, which leaves 10 for the dashboard, the SQL
   editor and a second app instance during a zero-downtime deploy (old and new instance overlap
   for a moment, so up to 10 app connections).
5. Do **not** create tables by hand: Flyway creates everything on the first boot.

### 2. Render: the web service

Recommended: **Blueprint** (the service definition is versioned in `render.yaml`).

1. Render dashboard → **New → Blueprint** → connect the GitHub repository → branch `main`.
2. Render reads `render.yaml` and asks for the values marked `sync: false`: paste `DB_URL`,
   `DB_USERNAME`, `DB_PASSWORD` from step 1. Confirm (**Apply**).
3. The first build takes a few minutes (Maven downloads the dependencies). Follow it in **Logs**:
   Flyway lists the migrations `V1`…`V15`, then `Started SiteLogApplication`.
4. Open `https://<service-name>.onrender.com/actuator/health` → `{"status":"UP"}`.

Equivalent manual setup (if a Blueprint is not used): **New → Web Service** → repository → 
*Language* **Docker**, *Branch* `main`, *Region* **Frankfurt (EU Central)**, *Instance type*
**Free**, *Dockerfile path* `./Dockerfile`; under **Advanced**: *Health Check Path*
`/actuator/health`, *Auto-Deploy* **On Commit**; add the variables of the table above under
**Environment**.

## AI provider (Anthropic)

The AI incident draft ([ADR-0002](../adr/0002-ai-integration.md)) uses Claude only when the `ai`
profile is active. With `SPRING_PROFILES_ACTIVE=prod` the deterministic stub answers and no key
is read, so the deployment never depends on the provider.

**Order matters.** `ANTHROPIC_API_KEY` has **no default**. With the `ai` profile and no key the
application **does not start**: the new deploy fails and Render keeps the previous one running.
Set the key first, then add `ai` to the profiles.

1. **Anthropic Console** ([console.anthropic.com](https://console.anthropic.com)): add credit, then
   set a **monthly spend limit** for the organisation (Settings → Limits). This bounds the cost
   independently of the application's per-user cap.
2. Create an API key (Settings → API keys), name it after the deployment (for example
   `sitelog-render`). Copy it once; it is not shown again.
3. Render → service → **Environment**: set `ANTHROPIC_API_KEY`. `render.yaml` declares it with
   `sync: false`, but Render asks for such values only when a Blueprint is first created; on the
   existing service add it by hand if it is not listed. Do not change the profile in the same step.
4. Change `SPRING_PROFILES_ACTIVE` from `prod` to `prod,ai` **in `render.yaml`** and push the
   commit. The service is managed by the Blueprint, so a value changed only in the dashboard is
   overwritten by the next Blueprint sync.
5. Check: `/actuator/health` is `UP`; log in as `manager@sitelog.test`, open
   `/assisted-reporting`, analyse a short note. The draft's rationale must **not** start with
   `Keyword rules (stub)` (that text only comes from the stub). In the Console, the usage page
   shows the request.

Back to the stub at any time: set `SPRING_PROFILES_ACTIVE` to `prod` in `render.yaml` and push (the
key can stay). To switch the
feature off for everyone: `AI_DAILY_REQUEST_LIMIT=0`.

Optional variables (read only with `ai`; defaults in `application-ai.yml`, the cap in
`application.yml`):

| Variable | Default | Meaning |
|---|---|---|
| `AI_MODEL` | `claude-haiku-5-5` | Anthropic model id. |
| `AI_MAX_TOKENS` | `600` | Ceiling on output tokens per call (the JSON answer needs about 150–300). |
| `AI_TIMEOUT` | `20s` | Timeout per attempt; with one retry a draft waits at most about twice this before it falls back to manual input. |
| `AI_MAX_RETRIES` | `1` | Retries of the SDK client (408/409/429/5xx and connection errors, with back-off). |
| `AI_EFFORT` | `low` | Anthropic effort level sent with every call (`low`, `medium`, `high`). |
| `AI_NATIVE_STRUCTURED_OUTPUT` | `true` | `true`: JSON schema enforced by the API; `false`: schema appended to the prompt as text. |
| `AI_DAILY_REQUEST_LIMIT` | `20` | Requests per user per day (all profiles); `0` = feature off. |

If the key is wrong or revoked the application still starts (the key is only checked on a call):
every draft is stored with the reason `PROVIDER_UNAVAILABLE` (status `MANAGER_REVIEW`, the site
manager fills it in or uses the manual form) and the log shows
`Anthropic rejected the API key (check ANTHROPIC_API_KEY)`.

Locally: put `ANTHROPIC_API_KEY=...` in `.env` and run
`./mvnw spring-boot:run -Dspring-boot.run.profiles=dev,ai` (the `dev` profile imports `.env`).
The Docker Compose `app` service does not pass the key and runs with the stub.

## Scheduled jobs

Two daily jobs run inside the application ([ADR-0004](../adr/0004-scheduling-lock.md),
[Architecture — Scheduled jobs](../architecture/overview.md#17-scheduled-jobs)). Nothing has to
be set up in Render or Supabase: the `shedlock` table is created by Flyway (V12).

| Variable | Default | Meaning |
|---|---|---|
| `SITELOG_JOBS_ENABLED` | `true` | `false` turns the triggers off on this instance (the jobs never run there). |
| `JOB_OVERDUE_ACTIONS_CRON` | `0 15 0 * * *` | Overdue corrective actions: 00:15 every day. Spring cron (second minute hour day month weekday), evaluated in `Europe/Zagreb`, not in the server's UTC. |
| `JOB_UNSIGNED_LOGS_CRON` | `0 0 8 * * *` | Unsigned daily log reminder: 08:00 every day, Zagreb time. |
| `JOB_UNSIGNED_LOGS_LOOKBACK_DAYS` | `7` | Only logs of the last N days are reminded (at least 1, otherwise the application does not start). |

**One instance or several:** every instance fires its own trigger, and ShedLock lets only the
one that takes the job's row in `shedlock` run it; the others skip that run. This covers the
overlap of the old and the new instance during a deploy and a later scale-out, without changing
any setting. Do not turn the jobs off on one instance to "avoid duplicates"; the lock already does
that.

**Checking a run:** each run writes one line to the Render logs, logger `sitelog.jobs`:
`job_run job=overdue-corrective-actions day=... outcome=SUCCESS updated=... notified=... durationMs=...`.
In the Supabase SQL editor, `select * from shedlock;` shows when each job last took the lock
(`locked_at`, UTC) and on which instance (`locked_by`).

**Free plan:** a sleeping instance runs no trigger. If the Render instance is asleep at 00:15 or
08:00 (likely at night without traffic), that run does not happen and is not repeated when the
instance wakes. The overdue job catches up on the next run that does happen (every action due
before today); the reminder covers the last 7 days. On the free plan the jobs therefore only run
on days when the instance is awake at that time.

**Keep-alive and alerting (two external services, two jobs):**

| Service | Request | Role |
|---|---|---|
| cron-job.org | `GET https://sitelog-aq2e.onrender.com/actuator/health` every 10 minutes, timeout 30 s | **Keep-alive:** Render puts a free instance to sleep after 15 minutes without traffic, and a `GET` wakes a sleeping one, so the instance stays awake and the 00:15 and 08:00 triggers fire. |
| UptimeRobot | `HEAD` on the same URL every 5 minutes (the only method of the free plan) | **Alerting:** e-mail when the service is down and back up; its uptime page keeps the incident history. |

The health check also opens a database connection, so the Supabase project sees activity and
does not pause for inactivity. Setup: cron-job.org → *Create cronjob* → URL as above, every
10 minutes, *Advanced*: method `GET`, timeout 30 s, failure notifications off (UptimeRobot alerts),
"disabled because of too many failures" notification on. UptimeRobot → *Add New Monitor* → type
*HTTP(s)*, interval 5 minutes.

Why two: until 15 Dec 2026 UptimeRobot alone kept the instance awake. On 14 Dec 2026 at 21:31 UTC
the instance stopped (no event in Render's Events, no incident on Render's status page), and every
`HEAD` from then on got `502` with `X-Render-Routing: no-deploy`: a `HEAD` does not wake a
sleeping free instance. The service stayed down for about 7 hours, until one `GET` woke it in about
50 s. The cron-job.org job was added the next morning so a stopped instance is woken within
10 minutes. A free instance kept awake uses about 744 of the 750 free instance hours a
month, so this works for one always-on free service per workspace. The monitor was set up on 7 Dec 2026 with
e-mail alerts; its first checks found the instance waking up (`502 Bad Gateway` with
`X-Render-Routing: no-deploy` for about a minute) and it has been up since. The same short `502`
can appear while Render swaps the container during a deploy; it clears on the next check.

## Migrations V14 and V15 on an existing database

The week 16 fixes (14–15 Dec 2026) add two migrations that Flyway applies on the next boot, like
every other one; nothing is done by hand.

- **V14** (AI drafts reviewed by the site manager first) backfills the existing drafts: they are
  marked as sent by their author at their creation time, so the open ones stay in the
  supervisor's queue.
- **V15** backfills corrective actions already `DONE` with the note "Completed before completion
  notes were recorded." and adds the site-period triggers. The triggers do **not** re-check old
  rows. If production holds a daily log or an incident dated outside its site's period (the
  case that hid a site from the *All sites* compliance report), fix it in the application:
  the admin widens the site period (*Site settings*, the rule accepts a wider period) or the site
  manager corrects the log date. A query to find such logs in the Supabase SQL editor:

  ```sql
  select s.code, s.start_date, s.end_date, d.id, d.log_date
  from daily_log d join site s on s.id = d.site_id
  where d.log_date < s.start_date or (s.end_date is not null and d.log_date > s.end_date);
  ```

## Redeploy (rehearsal for the defence)

Two ways, both must be known:

1. **Commit on `main`**: `git push` to `main` → Render starts a build automatically (auto-deploy
   on commit). The old version keeps serving until the new one passes the health check.
2. **Manual Deploy** button: service page → **Manual Deploy → Deploy latest commit** (or
   *Clear build cache & deploy* if a dependency change behaves strangely).

Changing an environment variable on this Blueprint-managed service (dashboard versus
`render.yaml`) and checking the new value: [Deployment checklist — Redeploy and configuration
change](deployment-checklist.md#8-redeploy-and-configuration-change-defence-task).

Rehearsal: make a harmless change (for example a README line), push it, watch **Events** go from
*Deploy started* to *Deploy live*, and reload the site. Then repeat with the **Manual Deploy**
button. A changed environment variable also needs a redeploy (Render offers *Save, rebuild and
deploy*).

## Cold start and pausing

- **Render free instance** spins down after a period without traffic (Render documents 15
  minutes). The next request wakes it; the first page can take a few minutes (about 3 minutes in
  the local measurement above) while the container and the JVM start. This is expected on the
  free plan.
- **Supabase free project** is paused after a period of inactivity (Supabase documents one week).
  While paused, the application cannot start or answer (connection errors in the Render logs;
  health check fails).

Before the defence or any demo (do it the day before **and** about 30 minutes before):

1. Supabase dashboard → open the project. If it says *Paused*, click **Restore project** and wait
   until it is *Healthy* (it can take several minutes).
2. Open the Render URL `/actuator/health` and wait for `{"status":"UP"}`. If the service crashed
   while the database was paused, press **Manual Deploy → Deploy latest commit**.
3. Log in once with each role to warm up the pages.
4. Open `/swagger-ui.html` once while signed in and wait for the operations to appear: the
   OpenAPI document is generated on the first request after each start (about 26 s on the free
   instance, then cached), so the examiner does not wait for it. With the 75 % heap this request
   could restart the instance; with 40 % it stays below the limit in the local measurement
   ([Memory](#memory-oom-kill-on-the-first-v3api-docs)).

## Security checks done for this deployment

- No secret in the repository: `.env` is git-ignored, `.env.example` and `render.yaml` contain only
  variable names; values live in the Render dashboard. The Anthropic key is marked `sync: false`
  and is never logged (the adapter logs only that the key was rejected).
- No secret in the image: allow-list `.dockerignore`; checked with
  `docker run --rm --entrypoint sh sitelog-app:local -c 'find / -name ".env*"'` (nothing found)
  and `docker history --no-trunc` (only `PORT` and `JAVA_TOOL_OPTIONS` as `ENV`).
- No secret in responses: error pages and JSON errors never include stack trace or message;
  `/actuator/env`, `/actuator/configprops`, `/actuator/heapdump` return 404 even for a logged-in
  user; `/actuator/health` returns only the status.
- The container runs as a non-root user.

## Run the production image locally

```bash
cp .env.example .env        # set POSTGRES_PASSWORD
docker compose up --build   # PostgreSQL + the app with profile prod, http://localhost:8080
curl localhost:8080/actuator/health
docker compose down         # keeps the data volume (add -v to delete it)
```

The `app` service uses the same image and profile as Render; only the database differs (the local
container, with `sslmode=disable` because it has no TLS certificate). The session cookie is
`Secure`, which browsers accept on `http://localhost`.
