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
| Incidents | Severity `LOW` · `MEDIUM` · `HIGH` · `CRITICAL`. Higher severities require extra fields (root cause, witnesses, medical treatment, authority notified) and a safety supervisor sign-off. Corrective actions with assignee and due date. |
| Compliance report | Per site and period: incidents by severity and category, corrective actions open / completed / overdue, share completed on time. |
| AI incident draft | A free-text shift note is turned into a structured incident draft (severity, category, affected crews, immediate action). A supervisor must review and sign it before it becomes an incident. |
| Scheduled jobs | Daily: flag overdue corrective actions; remind managers about unsigned daily logs. |

Roles: `ADMIN`, `SITE_MANAGER`, `SAFETY_SUPERVISOR`, `INSPECTOR` — see
[Domain model › Roles and capabilities](./architecture/domain-model.md#roles-and-capabilities).

## Technology

Spring Boot 4.1 (Java 25) · Spring Security 7 · Spring Data JPA / Hibernate 7 · Thymeleaf ·
PostgreSQL + Flyway · springdoc-openapi 3.x · Spring AI 2.x with Anthropic Claude (product AI
feature) · JUnit 6, Mockito, Testcontainers · Docker Compose · GitHub Actions.

Hosting: **Render** (application) + **Supabase** (managed PostgreSQL). This documentation
site is published separately on GitHub Pages.

## Status

Milestone M4 in progress (M1–M3 done; weeks 12 and 13 done). From M2: database (Flyway
`V1`–`V6`), JPA entities with Envers auditing, and the screens for sites, crews, daily logs (work
entries, crew rows, sign-off and lock) and notifications, in English and Croatian. From M3 week
9: login with the four roles, authorization on every service, user administration, profile and
password change, and the deployment on Render + Supabase
([Deployment](./operations/deployment.md)). From M3 week 10: the REST API with OpenAPI, the
audited reopen with revision history (AR1), the incident severity workflow with corrective
actions (AR2), the domain action aspect and the notifications for reopen requests and
high-severity incidents (`V7`). From M3 week 11: the AI incident draft (shift note → draft with
Claude or the stub, request cap, supervisor review that creates the signed incident, `V8`, `V10`),
stricter non-blank constraints (`V9`) and session expiry when an admin deactivates a user or
changes the role. From M4 week 12: the compliance report (AR3) on screens and REST, with
the indexes of `V11` and the N+1 fixes of the detail pages ([Performance](./performance.md)).
From M4 week 13: the two scheduled jobs with ShedLock (`V12`, `V13`,
[ADR-0004](./adr/0004-scheduling-lock.md)) and the i18n audit of every screen in English and
Croatian.

## Where to go next

- [Domain model](./architecture/domain-model.md) — entities, relations, roles, state machines.
- [Architecture overview](./architecture/overview.md) — system context, containers, packages, layering rules, profiles, request flows.
- [ADR-0001 Persistence model](./adr/0001-persistence-model.md) — database, migrations, mapping choices.
- [Database schema](./architecture/database.md) — tables, constraints, triggers, audit tables, demo data.
- [ADR-0002 AI integration](./adr/0002-ai-integration.md) — port and adapters, structured output, validation, request cap, supervisor review.
- [ADR-0003 Reopen audit trail](./adr/0003-reopen-audit-trail.md) — how changes to a reopened log are recorded (Hibernate Envers).
- [ADR-0004 Scheduled jobs and locking](./adr/0004-scheduling-lock.md) — ShedLock vs. Quartz JDBC, lock settings, idempotent jobs.
- [AI evaluation](./ai-evaluation.md) — test cases for the AI feature with the real model.
- Source code and `README.md` (how to run): [github.com/ceciliagalvaoo/SiteLog](https://github.com/ceciliagalvaoo/SiteLog).
