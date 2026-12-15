---
title: Overview
sidebar_position: 1
slug: /
description: What SiteLog is, who uses it and where the documentation lives.
---

# SiteLog

SiteLog is a web application for construction sites. Site managers record **daily logs**
(work done, crews on site, hours), and **safety incidents** follow a controlled workflow
from report to sign-off and closure.

Individual project for the course *Rapid Development of Java Applications Using Programming
Frameworks* (Algebra Bernays University, 2026/27), topic P42 — Construction site logs and safety.

## The problem it addresses

A daily log must be **legally final after sign-off** and still **correctable through a
defensible process**. SiteLog locks a log when it is signed off; changing it afterwards
requires a reopen request with a reason, approved by a safety supervisor, and every change
is audited.

## Main capabilities

| Capability | Summary |
|---|---|
| Daily logs | Per site and day: work entries and the crews assigned to each entry (hours worked, worker count, task). Locks after sign-off; audited reopen with a reason. |
| Incidents | Severity `LOW` · `MEDIUM` · `HIGH` · `CRITICAL`, with a severity guide on the form. Higher severities require extra fields (root cause, witnesses, medical treatment, authority notified) and a safety supervisor sign-off. Every report notifies the safety supervisors. Corrective actions with assignee (notified) and due date; marking one done needs a completion note. Logs and incidents must lie within the site's period. |
| Compliance report | Per site and period: daily log compliance, incidents by severity, category and status, corrective actions open / completed / overdue, share completed on time, with the completion notes. |
| AI incident draft | A free-text shift note is turned into a structured incident draft (severity, category, affected crews, immediate action). The site manager reviews and completes it and sends it to the safety supervisors; a supervisor must review and sign it before it becomes an incident. |
| Scheduled jobs | Daily: flag overdue corrective actions; remind managers about unsigned daily logs. |

Roles: `ADMIN`, `SITE_MANAGER`, `SAFETY_SUPERVISOR`, `INSPECTOR` — see
[Domain model › Roles and capabilities](./architecture/domain-model.md#roles-and-capabilities).

## Technology

Spring Boot 4.1 (Java 25) · Spring Security 7 · Spring Data JPA / Hibernate 7 · Thymeleaf ·
PostgreSQL + Flyway · ShedLock · springdoc-openapi 3.x · Spring AI 2.x with Anthropic Claude (product AI
feature) · JUnit 6, Mockito, Testcontainers · Docker Compose · GitHub Actions.

Hosting: **Render** (application) + **Supabase** (managed PostgreSQL). This documentation
site is published separately on GitHub Pages.

## Live instance

The application runs at [sitelog-aq2e.onrender.com](https://sitelog-aq2e.onrender.com)
(Render + Supabase, free plans: the first request after a pause can take 1–3 minutes, see
[Deployment — Cold start and pausing](./operations/deployment.md#cold-start-and-pausing)).
Demo accounts per role, how to run it locally and the milestone status table are in the
[`README.md`](https://github.com/ceciliagalvaoo/SiteLog#readme).

## Where to go next

- [Domain model](./architecture/domain-model.md) — entities, relations, roles, state machines.
- [Architecture overview](./architecture/overview.md) — system context, containers, packages, layering rules, profiles, request flows.
- [ADR-0001 Persistence model](./adr/0001-persistence-model.md) — database, migrations, mapping choices.
- [Database schema](./architecture/database.md) — tables, constraints, triggers, audit tables, demo data.
- [ADR-0002 AI integration](./adr/0002-ai-integration.md) — port and adapters, structured output, validation, request cap, site manager and supervisor review.
- [ADR-0003 Reopen audit trail](./adr/0003-reopen-audit-trail.md) — how changes to a reopened log are recorded (Hibernate Envers).
- [ADR-0004 Scheduled jobs and locking](./adr/0004-scheduling-lock.md) — ShedLock vs. Quartz JDBC, lock settings, idempotent jobs.
- [AI evaluation](./ai-evaluation.md) — test cases for the AI feature with the real model.
- [Performance](./performance.md) — N+1 fixes and indexes, measured before and after.
- [Deployment](./operations/deployment.md) — Render + Supabase, environment variables, redeploy; [checklist verified against production](./operations/deployment-checklist.md).
- Source code and `README.md` (how to run): [github.com/ceciliagalvaoo/SiteLog](https://github.com/ceciliagalvaoo/SiteLog).
