---
title: AI usage log
sidebar_position: 5
description: My design and implementation work on SiteLog and the tasks where AI assisted.
---

# AI usage log

I designed SiteLog, defined its business rules and domain model, chose its architecture and technologies, and planned the implementation. I used Claude Code to help prepare routine setup files and first drafts of documentation, database migrations, and selected tests. I used Figma AI and Figma Make to generate initial screen layouts from my specifications.

I defined the requirements for each task, reviewed the output against the assignment and the domain model, and decided what to incorporate. Each milestone records my own work, where AI assisted, what I corrected, and what I verified.

The AI feature within SiteLog is evaluated separately in `docs/ai-evaluation.md` from M3 onwards.

## Week 5 — M1: project setup, domain model, and wireframes

### My decisions and work

- **Domain model.** I defined the two branches of the aggregate, the four roles and their permissions, and the state machines for daily logs and incidents. I modelled `CrewAssignment` as an association entity that records hours, worker count, and task. Each work entry can have multiple crew assignments.
- **Architecture and tools.** I chose Render for application hosting, Supabase for PostgreSQL, Anthropic Claude through Spring AI 2.x for the product's AI feature, and Docusaurus for documentation. I selected `hr.algebra.sitelog` as the package name and kept the documentation site and its content in the existing `docs/` directory. I chose Supabase in part because Render's free database would expire before the defence.
- **Reopen audit trail.** I compared Hibernate Envers with a custom audit table and chose Envers to capture changes and deletions in work entries and crew assignments. I planned to formalise this choice in ADR-0003.
- **Security and tests.** I implemented the temporary `SecurityConfig` and wrote three Testcontainers smoke tests covering the Flyway schema version, the public health endpoint, and the redirect to login.
- **Screen coverage.** I walked through the user workflows and identified gaps in the initial wireframes. I added incident details with corrective actions, a corrective action form, a site form, crews, users, and a profile page to the high-fidelity design plan. I specified password change and a preferred language stored on the user record.

### Where AI assisted

- **Project setup.** Claude Code helped prepare the Spring Boot 4.1 and Java 25 scaffold and draft the application YAML files, Docker Compose configuration, Flyway baseline, and GitHub Actions workflow.
- **Documentation.** Claude Code helped configure Docusaurus and turn my model and decision notes into first drafts of the domain-model page, diagrams, ADR-0001, and README.
- **Wireframes.** Figma AI generated initial layouts from the screen list, fields, roles, and statuses I supplied. I reviewed the frames against the domain model and provided corrections across three revisions.

### What I reviewed and corrected

- **Concurrency.** I found that the first ADR draft assumed that updating a child entity would increment the daily log's `@Version` automatically. I revised the planned approach to use `LockModeType.OPTIMISTIC_FORCE_INCREMENT` on the daily log when a child changes and documented the additional root update this requires. This strategy still needed implementation-level verification at the end of M1; the week 7 tests verified it.
- **Signed-off content.** The draft protection covered only `daily_log`. I identified that signed-off content also lives in `work_entry` and `crew_assignment`, so I expanded the planned trigger coverage to both child tables.
- **Wireframes.** The generated frames added temperature, a shift supervisor, inspections, and a compliance score. They also limited work entries to one crew and used incident statuses that differed from my state machine. I checked the frames field by field, requested corrections, and checked revision 3 against the model. I also identified screen 04 as the daily log form despite the misspelling in the export name.
- **Scaffold.** I corrected the Spring Boot parent version from `4.1.2.RELEASE` to `4.1.2` and replaced the default `contextLoads` test with the three smoke tests I wrote.

### What I verified

- `./mvnw verify` passed with Testcontainers and PostgreSQL 17.
- The application started with the `dev` profile against the Docker database, and `/actuator/health` reported `UP`.
- The documentation site built with broken links configured to fail the build.
- I checked in the Supabase dashboard that the project used PostgreSQL 17.11, the same major version as the local and test databases.

### Representative AI prompts (summarised)

1. **Project configuration.** Draft the application YAML, Docker Compose configuration, and Flyway baseline for the stack and package name I selected. Keep the scope to setup files. I am implementing security and tests myself.
2. **CI workflow.** Draft a minimal GitHub Actions workflow using Java 25 to run my existing `./mvnw verify` command on pushes and pull requests.
3. **Documentation setup.** Configure Docusaurus to use the existing `docs/` directory, preserve the assignment's required paths, and fail the build on broken links.
4. **Domain-model documentation.** Draft a page and diagrams from my model. Preserve the supplied entities, relationships, roles, and state transitions. Flag ambiguities for review.
5. **ADR-0001.** Turn my decision notes into an ADR covering context, decision, alternatives, and consequences. Preserve my choices and mark assumptions for review.
6. **README.** Organise my notes into a README covering SiteLog's purpose, stack, local setup, and commands. Use the information I supplied.
7. **Initial wireframes.** Generate layouts from my screen list and domain model. Support multiple crew assignments per work entry and use only the specified fields, roles, and statuses.
8. **Wireframe revisions.** Apply my review notes. Remove temperature, shift supervisor, inspections, and compliance scores. Support multiple crew assignments and use the incident statuses I supplied.

### Review outcome

- **`.env` import in `application-dev.yml`.** Kept: Docker Compose and the application read the same git-ignored file, so the local credentials cannot drift apart. I verified it in the local setup.
- **ADR-0001 rationale.** I reviewed the reasons for Flyway over Liquibase, the surrogate key for `CrewAssignment`, and Supabase over other hosts, and kept them as written.

## Week 6 — M2: architecture, database design, and high-fidelity prototype

### My decisions and work

- **Signed-off daily logs.** I specified two layers of protection. The service rejects edits, and database triggers enforce the rules on `daily_log`, `work_entry`, and `crew_assignment`. I defined the permitted reopen transition and its conditions.
- **Reopen transition tests.** I wrote integration tests to verify that a signed-off daily log can be reopened when its revision increases by one and its content stays unchanged. I also tested that the database rejects a reopen operation that attempts to change the log's content.
- **Schema and constraints.** I used the fields in my domain model and added an optional `site.description` after reviewing the prototype. I specified `CHECK` constraints for incident categories and weather values to match the Java enums.
- **Audit trail.** I confirmed Hibernate Envers in ADR-0003 and decided that `revinfo` and the `*_aud` tables should reject `UPDATE`, `DELETE`, and `TRUNCATE`. I recorded this decision on 2026-11-04. Migration V5 enforces it.
- **Demo data.** I kept a second site manager assigned to a different site so I could demonstrate that managers can access only their own sites.
- **Prototype rules.** I specified that administrators create accounts, users receive in-app notifications, and weather remains optional. I left self-registration and password recovery out of scope. I chose Manrope and used the domain model as the source of truth when the prototype and model differed.
- **Prototype assembly.** I assembled the screens in Figma, organised them into sections, built the component set and its variants by hand, wired the clickable flow, added the missing daily log empty state, and corrected the screens after the review so they match the model (login, site form and cards, daily log timeline and weather, profile fields, AI panel, compliance caption).

### Where AI assisted

- **Database migrations and tests.** Claude Code helped translate my schema, trigger, audit, and seed specifications into initial SQL for migrations V2–V5 and draft selected integration tests in `src/test/java/hr/algebra/sitelog/db/`. I wrote the reopen transition tests described above.
- **Technical documentation.** Claude Code prepared first drafts of the architecture overview, database schema page, and ADR-0003 from my decisions and the accepted domain model.
- **Prototype drafts and exports.** Figma Make generated initial screens from my prompts for the design system, daily logs, incidents and compliance, and site, profile, and admin flows. Claude Code helped compare my exports with the model and assignment, assemble them into `docs/prototype.pdf`, and draft `docs/design-rationale.md`, including the contrast measurements. I reviewed the rationale.

### What I reviewed and corrected

- **Envers schema.** I checked the draft against the source for the Hibernate Envers version in use. The audit schema uses the `_aud` suffix, `rev`, and `revtype`. The `revtype` column maps to `smallint` on PostgreSQL. The `@Version` column is excluded from auditing.
- **Audit strategy.** I kept the default Envers strategy because it inserts new audit rows. `ValidityAuditStrategy` updates the previous row to set `REVEND`, which conflicts with the append-only rule.
- **Flyway smoke test.** I replaced the M1 assertion that pinned the schema version to `"1"` with a check that no migration is pending. This lets the test remain valid as migrations are added.
- **Trigger locking.** The trigger reads the parent log status with a plain `SELECT`. I kept concurrency control with the application's optimistic locking strategy because a `FOR SHARE` lock could conflict with the root version update when two editors work concurrently.
- **`TRUNCATE` protection.** I checked that each audit table had a statement-level trigger for `TRUNCATE`, which row-level triggers do not cover.

### What I verified

- `./mvnw verify` passed 56 tests against PostgreSQL 17 using Testcontainers.
- Migrations V1–V5 applied to a clean PostgreSQL 17 database.
- The new diagrams parsed with the Mermaid version used by the documentation site.
- The documentation site built with broken links configured to fail the build.

### Representative AI prompts (summarised)

1. **Signed-off logs.** Draft PostgreSQL triggers that reject `INSERT`, `UPDATE`, and `DELETE` on work entries and crew assignments belonging to a signed-off daily log. For the daily log itself, implement the reopen conditions I specify.
2. **Envers schema.** Draft the audit tables using the table names, column names, and types expected by the Hibernate Envers version in the project. Check these against that version's source.
3. **Append-only audit tables.** Draft a migration that rejects `UPDATE`, `DELETE`, and `TRUNCATE` on the revision and audit tables.

### Review outcome

- **`CHECK` constraints.** Value rules that a single row can check (enumerations, ranges, date order, lower-case e-mail) stay in the database as well as in the service; rules that need other tables, such as the site manager's role, stay in the service.
- **Demo password.** Kept in every environment: the deployed instance is a demo for grading, and its accounts and password are documented in the README.
- **Second site manager.** Kept, so the rule that managers see only their own sites can be demonstrated.

## Week 7 — M2: persistence mapping, MVC screens, and prototype revision 2

### My decisions and work

This week, I focused on integrating persistence with the MVC screens and completing the second prototype revision. I defined the business rules, reviewed the implementation, and checked data integrity, concurrency, query performance, and consistency with the Figma design.

- **Deletion rules.** I defined deletion policies that preserve historical records. A site can be deleted only if it has no daily logs or incidents; otherwise, the application asks the user to set an end date. A daily log can be deleted only in `DRAFT`, together with its work entries and crew assignments. A crew can be deleted only if it has never been used; otherwise, it must be deactivated.

- **Business rules confirmed after review.** I confirmed that a site appears as `Finished` when its end date is on or before today, daily logs cannot have future dates, and sign-off requires at least one work entry. An inactive crew remains on logs where it was previously assigned but cannot be selected for a new assignment.

- **Persistence and auditing.** I worked through the JPA mappings for migrations V1–V6, including notifications, lazy associations, versioned aggregate roots, and Envers auditing with a custom `revinfo` entity that records the username. I reviewed the repository queries, ordered child collections, and HikariCP configuration.

- **Services and MVC.** I structured the application flow around services, nested form objects, and controllers using Post/Redirect/Get with flash messages. I incorporated the deletion rules, shared notification-bell data through `ControllerAdvice`, HTTP 409 handling for optimistic-lock conflicts, and a cookie-based `LocaleResolver`.

- **Concurrency control.** I applied `OPTIMISTIC_FORCE_INCREMENT` when a daily log’s child records change, so updates to work entries and crew assignments also participate in the parent’s version checks. I checked the locking query’s scope and the timing of the version increment.

- **Bilingual notifications.** I chose to store notification message keys and arguments instead of preformatted text. This allows the same notification to be displayed in English or Croatian according to each user’s language.

- **Prototype revision 2.** I revised the Figma prototype to improve readability and component consistency. I darkened labels and placeholders, added icons to date and time inputs, labelled crew rows, and adjusted notification colours. I reorganised the components into icons, a 3×3 button set, form controls with five states, a cell-based table, chips with 12 variants and four additional families, and a crew row composed of reusable parts.

### Where AI assisted

I used Claude Code to support implementation within the requirements and technical constraints I specified. It helped draft repetitive code, suggest query structures, and prepare tests and documentation. I reviewed the generated output and corrected issues through testing and runtime checks.

- **Persistence.** AI assisted with drafts of migration V6, entity mappings, the Envers revision entity, repositories, and connection-pool configuration.
- **Services and MVC.** AI helped translate my rules into service methods, nested form handling, controllers, and concurrency and localisation configuration.
- **Templates.** AI supported drafting the Thymeleaf layout, parameterised fragments, CSS based on the Figma tokens, and initial English and Croatian message bundles.
- **Prototype documentation.** AI assisted with revision comparisons, contrast calculations, regeneration of `docs/prototype.pdf`, and updates to `docs/design-rationale.md`.
- **Tests.** AI helped draft 63 repository tests, SQL statement-count checks through Hibernate Statistics, aggregate-flow tests, PRG tests, and the N+1 regression test.

### What I reviewed and corrected

- **Duplicated work entries.** A test exposed duplicated work entries when nested fetch joins loaded child collections mapped as Hibernate bags. I changed the collections from `List` to `Set`, with `@OrderBy` to preserve their display order.

- **Force-increment lock scope.** The initial locking query also fetched the `Site`, causing Hibernate to attempt to lock an entity without `@Version`. I restricted the query to the `DailyLog`, which is the entity whose version must increase.

- **Version increment timing.** I verified that the forced version increment occurs at transaction commit rather than at flush and accounted for this when reviewing the concurrency tests.

- **Fragment names.** Names such as `select`, `button`, and `textarea` conflicted with HTML element names in Thymeleaf’s fragment selector. I renamed the fragments to make their selection unambiguous.

- **Daily log list performance.** I measured 64 SQL statements for the list page and reduced this to two using a `GROUP BY` projection. I rejected a paginated collection fetch join because Hibernate would apply pagination in memory.

### What I verified

- `./mvnw verify` passed all 137 tests against PostgreSQL 17 using Testcontainers.
- The repository tests checked query statement counts and database constraint enforcement.
- The documentation site built successfully with broken links configured to fail the build.
- The templates rendered in the running application in both English and Croatian.

### Representative AI prompts (summarised)

My prompts specified the expected behaviour and implementation constraints before requesting supporting drafts.

1. **Entity mapping.** Map migrations V1–V6 to JPA entities using lazy associations, `@Version` on the daily log and incident roots, a `CrewAssignment` entity with its own identifier, and an Envers revision entity recording the username. Validate the mappings with `ddl-auto=validate`.
2. **Repository queries.** Draft queries for the screen requirements: a daily log list without N+1 queries, a detail query fetching work entries, crew assignments and crews, site KPI counts, and existence checks supporting the deletion rules.
3. **Services and controllers.** Draft CRUD flows for sites, crews and daily logs, including nested form lists, PRG, flash messages, the specified deletion policies, and a forced parent version increment when daily log children change.
4. **Layout and localisation.** Translate the Figma components into a Thymeleaf layout and parameterised fragments, using the defined typography, spacing and colour tokens, with English and Croatian validation messages.
5. **Repository tests.** Draft PostgreSQL integration tests that check single-statement detail queries and verify that database constraints reject invalid data.

### Review outcome

- **`DailyLogAssembler`.** I reviewed the synchronisation of nested form lists: existing rows are updated by identifier, new rows are added, and omitted rows are removed.
- **Business rules.** I completed the review of site status, daily log dates, sign-off requirements, and the treatment of inactive crews.
- **Fragments and CSS.** I checked the fragments against the Figma components and reviewed the design tokens in `app.css`.
- **Croatian translations.** I reviewed `messages_hr.properties` for consistency with the construction vocabulary, including *gradilište*, *dnevnik*, *ekipa*, and *unos rada*.

## Week 8 — M2: aggregate screens, error pages, tests, and documentation

### My decisions and work

This week, I completed the M2 screens for the daily log aggregate, tested the service and web layers, and aligned the documentation with the code. I set the requirements, made the implementation decisions, and verified the result against the Figma prototype and the checkpoint requirements.

- **Figma links.** I linked the *Components* and *Screens* pages directly from the README so the evaluator can open either page without searching the Figma file.
- **Prototype as visual reference.** I used the hi-fi prototype as the visual reference for each screen. I compared the finished templates with their Figma frames and documented each deviation and its reason in the README’s Figma frame → template table.
- **Screens.** I defined the behaviour of the sites list with its *Active / Finished* filter, the nested daily log form, the detail page with its lock notice, the delete and sign-off confirmation modals, and the crew and notification pages. I chose server-side submissions to add and remove form rows without JavaScript. I also specified what the error pages could display and verified that they exposed no internal details.
- **Tests and documentation.** I defined the business rules and expected outcomes for the tests, including PRG, validation, conflict and not-found handling, and rendering in English and Croatian. I checked the architecture, database schema, and domain model documentation against the migrations and the current code.

### Where AI assisted

I used Claude Code for repetitive drafting where I could provide a clear pattern and check the output against the project. I supplied the Figma references, expected behaviour, and validation criteria, then reviewed and tested the drafts before incorporating them.

- **Thymeleaf screens.** I used AI to draft repeated markup for forms, confirmation modals, and error pages based on the components and behaviours I specified.
- **Localisation.** AI helped draft 208 new message keys in English and Croatian using the project’s existing message bundle format. I checked the messages in the rendered screens.
- **README table.** AI helped draft the frame-to-template table. I checked each entry against the Figma frame and the implemented template and verified the reason for each deviation.
- **Tests.** AI helped draft repeated test setup and cases from the scenarios I defined. I reviewed the assertions for the bilingual rendering tests, service unit tests, and `@WebMvcTest` controller tests, then ran the suite.
- **Documentation.** AI helped with wording and formatting updates across the domain model, architecture overview, database schema, ADR-0003, and README. I verified the technical details against the code and migrations.

### What I reviewed and corrected

- **Enter key in the daily log form.** Pressing Enter activated the first submit button, which removed a row. I added a visually hidden *Save* submit button at the top of the form and verified that Enter saves the log.
- **Error pages and the database.** The advice that supplied layout data queried the database even on error pages, which prevented the 500 page from rendering during a database outage. I restricted the advice to the application’s package so Spring Boot’s error controller could render without querying the database.
- **Site status filter.** The draft applied the *Active / Finished* filter in the controller after fetching a page. This could produce incorrect counts and partly empty pages. I moved the filter into the repository query so it applies before pagination.
- **Stale compiled classes.** I traced misleading failures to invalid `.class` files written by the IDE into `target/`. I ran `./mvnw clean verify` and documented the command in the README.
- **Decimal hours.** The hours field rejected values such as `7.5`. I set `step="any"` on the number input and checked that server-side range validation still applied.
- **Flash message overload.** A call to `Flash.success` with a site name as its single `String` argument selected the overload that expected a `detailKey`. The page then displayed `??name??`. I renamed that overload to `successWithDetail` and added a regression test in `FlashTests` to verify that the site name is stored as a message argument.

### What I verified

- I ran the full test suite against PostgreSQL 17 using Testcontainers. The 147 service unit tests contributed to **99.8% service-layer line coverage** and **90.9% overall line coverage**. Maven generates the JaCoCo report, which is committed in `docs/jacoco/`.
- I checked the results of all 20 rendering tests for the English and Croatian screens.
- I ran the application with demo data and navigated every screen at **1440 px** and **390 px**. None required horizontal scrolling.
- I verified that the documentation site built successfully with broken links configured to fail the build.

### Representative AI prompts (summarised)

I gave Claude Code specific drafting tasks with requirements I could verify in the resulting markup or tests.

1. **Aggregate screens.** Draft the repeated form, detail, and confirmation markup using the specified Figma components. Use submit buttons for adding and removing rows without JavaScript. Flag deviations for the README table.
2. **Error pages.** Draft the 403, 404, 409, and 500 templates using the empty-state and button components. Use translated messages and omit stack traces and exception details. The pages must render when the database is unavailable.
3. **Rendering test.** Draft a test that renders each screen in English and Croatian and fails if a translation key is missing or a template fails to render.
4. **Service tests.** Draft unit test cases for the rules I confirmed for finished sites, future log dates, sign-off with at least one work entry, inactive crews, and deletion. Target at least 80% service-layer line coverage.
5. **Controller tests.** Draft `@WebMvcTest` cases for PRG redirects with flash messages, forms re-rendered with field errors, and HTTP 409 and 404 responses.

### Review outcome

- **Screens.** I compared each template with its Figma frame and confirmed that every deviation has a reason in the README.
- **Keyboard and input behaviour.** I confirmed that Enter saves the daily log and that decimal hours are accepted and validated.
- **Error handling.** I confirmed that error pages render without database queries and show no internal details.
- **Flash messages.** I confirmed that success messages display the site name correctly and that the regression test covers the single-`String` case.
- **Tests.** I checked that the service tests exercise the confirmed business rules and that the controller tests cover PRG, validation, conflicts, and not-found responses.
- **Documentation.** I checked that the architecture, database schema, and domain model pages match migrations V1–V6 and the current packages.

## Week 9 — M3: Security, Roles, User Administration, and Deployment Setup

### My decisions and work

This week, I replaced the fixed M2 user with authentication and authorization, introduced user administration, and prepared the application for production deployment. My main focus was ensuring that security requirements were consistently enforced across the application while maintaining a scalable and maintainable architecture.

- **Security architecture.** I designed a two-layer authorization mechanism, placing business-level permissions in the services through `@PreAuthorize` so they can also be reused by the future REST API. I used the `SecurityFilterChain` for public paths, administrative endpoints, and crew forms. I separated `@EnableMethodSecurity` into a dedicated `MethodSecurityConfig` to avoid interference with `@WebMvcTest` slices.
- **Site ownership.** I established that site managers can modify daily logs, work entries, and crew rows only within their assigned sites. I introduced a dedicated `SiteAccess` bean to centralize ownership verification and decided that unknown identifiers should reach the resource lookup, ensuring that missing resources return 404 rather than a misleading 403.
- **Authorization model.** I analysed the role descriptions and established a restrictive permission model based on the principle of least privilege. Admins cannot write daily logs, authenticated users can read all sites, Safety Supervisors and Inspectors remain read-only until their workflows are implemented, and users are deactivated rather than deleted. I documented these assumptions as provisional and scheduled their reassessment for week 10.
- **Authentication and user administration.** I defined the account lifecycle, authentication behaviour, and validation requirements. Inactive accounts cannot authenticate, administrators cannot deactivate their own accounts or modify their own roles, and each site must have exactly one manager. I established password requirements of at least 12 characters and a maximum of 72 bytes, respecting BCrypt's input limit. I also incorporated the user's preferred language into the login workflow.
- **Deployment strategy.** I evaluated deployment alternatives and selected a Render Blueprint (`render.yaml`) to version the infrastructure configuration alongside the application. I chose a multi-stage Dockerfile to ensure consistency between local and production environments. For database connectivity, I selected the Supabase session pooler with mandatory TLS, considering the IPv6 limitation of the direct connection and the prepared-statement limitations of the transaction pooler.
- **User interface.** I reviewed the login, profile, and user administration screens against the high-fidelity Figma frames, evaluated their consistency with the original designs, and documented the deviations and their respective justifications in the README.

### Where AI assisted

I used Claude Code selectively to reduce repetitive development effort, working from the technical requirements and implementation constraints I had already established.

- **Boilerplate and implementation support.** AI assisted with initial code drafts, standard Spring Security patterns, repetitive authorization annotations, form structures, and Thymeleaf templates.
- **Test automation.** AI helped generate repetitive HTTP test cases based on my permission matrix, endpoint definitions, and expected results.
- **Configuration and benchmarking.** AI assisted with configuration file syntax, container setup drafts, and the execution and collection of startup performance measurements.
- **Documentation refinement.** AI helped improve the wording, formatting, and organization of technical documentation.

I reviewed the generated contributions, adapted them where necessary, and verified their behaviour before incorporating them into the project.

### What I reviewed and corrected

During implementation and testing, I identified several issues that required technical investigation and adjustments.

- **Incomplete authorization of creation forms.** I identified that protecting save operations was insufficient because unauthorized users could still access the creation forms. I extended the authorization mechanism to `SiteService.getSummaryForNewLog` and restricted crew forms and POST requests to administrators, ensuring consistent access control throughout the workflow.
- **Duplicate password validation messages.** I identified that empty password fields triggered both required-field and minimum-length errors. I resolved this by introducing a composed `@PasswordLength` constraint with `@ReportAsSingleViolation`, ensuring that each field displays a single validation message.
- **Thymeleaf security restrictions.** I investigated an incompatibility between the login template and Thymeleaf 3.1's restrictions on accessing request parameters inside `th:attr`. I corrected the implementation by computing the condition through `th:with` and reusing the resulting variable.
- **Production startup performance.** I analysed the application's startup behaviour under Render's free-tier resource constraints of 0.1 CPU and 512 MB of memory. The initial startup time was 349 seconds. I selected the JVM options `-XX:TieredStopAtLevel=1` and `-XX:+UseSerialGC`, reducing startup time to 168 seconds, an improvement of approximately 52%. I documented the resulting trade-off between startup performance and peak throughput.

### What I verified

I established the acceptance criteria and validated the implementation through automated tests, integration tests, and deployment checks.

- Executed `./mvnw clean verify` against PostgreSQL 17 using Testcontainers, obtaining 689 tests with zero failures.
- Achieved at least 99% line coverage in every service package and 93% overall coverage.
- Validated the permission matrix across more than 20 endpoints using all five demonstration accounts and anonymous access.
- Confirmed that unauthorized requests return 403 responses without modifying database records.
- Verified CSRF protection, inactive account restrictions, logout behaviour, session fixation protection, and localized error messages.
- Built and executed the application and database using a single `docker compose up` command.
- Confirmed that the production image contains no `.env` file and that `/actuator/health` is the only exposed Actuator endpoint.
- Verified that the documentation site builds successfully with strict broken-link validation enabled.

### Representative AI prompts (summarised)

I used focused prompts to accelerate specific implementation tasks without delegating the underlying technical decisions.

1. **Implementation support.** Provide standard Spring Security implementation patterns following my predefined authentication requirements, permission rules, and account restrictions.
2. **Test automation.** Generate repetitive HTTP test cases using my permission matrix and expected results. Include valid request bodies and CSRF tokens to isolate authorization behaviour.
3. **Deployment configuration.** Assist with the configuration syntax for my selected deployment architecture, respecting environment variable requirements, container security constraints, and production resource limits.
4. **Performance measurement.** Execute the container startup benchmark under the specified CPU and memory constraints and report the measured startup time.
5. **Documentation refinement.** Improve the clarity and formatting of the technical documentation without changing the architectural decisions or their justifications.

### Review outcome

By the end of the week, I had established a validated security architecture, a functional user administration workflow, and a reproducible deployment setup.

I reviewed the authorization expressions against the permission matrix, confirmed consistent access restrictions across forms and operations, validated authentication and password policies, and assessed the production configuration for security and performance concerns.

The provisional authorization rules remain documented for reassessment during the implementation of the week 10 workflows.

My use of AI followed a targeted approach: I delegated repetitive coding patterns, test generation, configuration assistance, and documentation refinement while retaining responsibility for architectural decisions, business logic, technical problem-solving, integration, and final validation. This allowed me to improve development efficiency while maintaining technical ownership and accountability for the delivered solution.

## Week 10 (done early, 24–25 Nov 2026) — M3: REST API, Audited Reopen, Incident Workflow, and Domain Action Aspect

### My decisions and work

This week, I developed the REST API of the aggregate and the two advanced M3 workflows: the audited reopening of signed-off daily logs (AR1) and the incident severity workflow with corrective actions (AR2). I also finalized the authorization model established provisionally in week 9, focusing on consistency between business rules, security, data integrity, and API behaviour.

- **Authorization model.** I finalized the permission model on 2026-11-24, applying the principle of least privilege. I established that administrators manage sites, crews, and users without writing logs or incidents. Authenticated users can read records, while Site Managers can write logs, sign them off, request reopens, and report incidents only within their assigned sites. I restricted reopen decisions, `HIGH` / `CRITICAL` incident sign-offs, and corrective action management to the Safety Supervisor. Inspectors remain read-only, and user accounts are deactivated rather than deleted.

- **Incident workflow.** I defined the incident lifecycle, state transitions, severity restrictions, and editing permissions. Site Managers can review, sign off, and close `LOW` / `MEDIUM` incidents within their assigned sites, while only the Safety Supervisor can lower `HIGH` / `CRITICAL` severity levels. I restricted editing according to the incident state and established that only reported incidents without corrective actions can be deleted. I also required all corrective actions to be `DONE` before an incident can be closed.

- **Business validation and data integrity.** I established that the four mandatory AR2 fields must be validated during reporting, editing, and sign-off, with the V3 database `CHECK` constraint providing an additional integrity guarantee. For corrective actions, I defined eligible assignees, due-date restrictions, and completion permissions. I deliberately reserved the automatic `OVERDUE` status for the M4 scheduled job.

- **Audited reopen workflow.** I designed the approval and rejection rules, allowing an optional note for approval while requiring a justification for rejection. To prevent inconsistent decisions caused by concurrent requests, I selected pessimistic locking through `SELECT ... FOR UPDATE`.

- **REST API architecture.** I designed the API to reuse the existing service layer, authorization rules, and session authentication. I retained CSRF protection through `GET /api/v1/csrf` and the `X-CSRF-TOKEN` header. I evaluated and rejected `CookieCsrfTokenRepository` because it would modify token storage across the existing screens and expose the token to scripts.

- **API conventions and error handling.** I established consistent REST conventions, including workflow transitions as `POST` requests on sub-resources, optimistic locking through a version field in the request body, and HTTP 409 for version conflicts. I selected bounded pagination, validation of sorting properties, and RFC 9457 `ProblemDetail` responses for API errors, including authentication and authorization failures.

- **Domain audit architecture.** I designed the third audit layer using the `@AuditedAction` annotation and a domain aspect. I defined the events, recorded fields, and possible outcomes, covering sign-offs, reopen decisions, incident transitions, and corrective action changes. I positioned the aspect as the outermost advice to capture authorization failures and transaction commit failures. I also established an append-only audit table through migration V7, maintaining consistency with the existing Envers audit tables.

- **User interface.** I reviewed the incident list, incident form and detail, corrective action form, daily log reopen states, revision history, and supervisor's reopen queue against the high-fidelity Figma frames. I evaluated and documented each deviation and its justification in the README.

### Where AI assisted

I used Claude Code selectively to accelerate implementation tasks based on the architecture, business rules, and technical conventions I had already established.

- **Boilerplate and implementation support.** AI assisted with initial code drafts for REST controllers, request and response records, workflow services, authorization annotations, audit components, and repetitive Thymeleaf structures, following my predefined specifications.

- **Test automation.** AI helped generate repetitive controller and service test cases from the scenarios, permission rules, state transitions, and expected results I defined.

- **Technical syntax and consistency.** AI assisted with OpenAPI annotations, database migration syntax, localized message keys, and recurring implementation patterns across the new components.

- **Documentation refinement.** AI helped improve the wording, formatting, and organization of the architecture, database, and domain model documentation.

I reviewed the generated contributions against the business requirements, adapted the implementation where necessary, and verified the results through the automated test suite.

### What I reviewed and corrected

During implementation and integration testing, I identified several issues involving Spring AOP, security configuration, authorization, template processing, and localization.

- **Aspect binding at the highest precedence.** I investigated the `JoinPointMatch was NOT bound` error that occurred when the audit aspect was positioned as the outermost advice. I identified that annotation argument binding depended on Spring's `ExposeInvocationInterceptor` running first. I resolved the issue by retrieving the annotation directly from the intercepted method through reflection, preserving the required advice order.

- **Thymeleaf preprocessing.** I identified that expressions containing `__` were interpreted as Thymeleaf preprocessing, breaking the incident status timeline. I corrected the implementation by introducing the CSS classes `is-current` and `is-done`, maintaining the intended visual behaviour without conflicting with template processing.

- **Authentication behaviour across API and screens.** I identified that registering the API entry point through `defaultAuthenticationEntryPointFor` caused some screen requests to return HTTP 401 instead of redirecting users to the login page. I redesigned the error-handling configuration using a single authentication entry point and access-denied handler that distinguish requests by path. API requests receive JSON responses, while screen requests retain login redirects and HTML 403 pages.

- **Unauthorized access to the reopen queue.** I identified an inconsistency between the confirmed permission model and the implementation: pending reopen requests were accessible to all authenticated users. I corrected the service-level authorization through `@PreAuthorize`, restricting the queue to the Safety Supervisor.

- **Revision history localization.** I identified that the revision history displayed raw numerical values and ISO-formatted dates. I adjusted the presentation layer to format values according to the reader's preferred language while preserving typed JSON values in the REST API.

- **Incident conflict messages.** I identified that incident version conflicts reused the daily log's error message. I introduced a dedicated message key for the incident aggregate, improving the accuracy and consistency of error reporting.

### What I verified

I established the validation criteria and verified the implementation through automated tests, real HTTP integration tests, and documentation checks.

- Executed `./mvnw clean verify` against PostgreSQL 17 using Testcontainers, obtaining **1,082 tests, 0 failures, 0 errors, and 0 skipped tests**.

- Achieved **99.6% line coverage across the service packages**, with each service package reaching at least 99.3%, and **97.8% overall line coverage**, as reported by JaCoCo in `docs/jacoco/`.

- Validated the complete `HIGH` severity incident workflow through `RestApiHttpTests` on a real server, confirming the following expected behaviour:
  - Reporting without the four mandatory AR2 fields returns 422.
  - Reporting with the required fields returns 201.
  - Starting the review returns 200.
  - Attempting sign-off as a Site Manager returns 403.
  - Signing off as the Safety Supervisor returns 200.
  - Attempting to close an incident with an open corrective action returns 409.
  - Closing the incident after completing the corrective action returns 200.

- Verified that unauthenticated API requests return HTTP 401 while unauthenticated screen requests continue to redirect to `/login`.

- Confirmed that requests without the required CSRF header return HTTP 403 and that the OpenAPI documentation is accessible only to authenticated users.

- Verified that the documentation site builds successfully with strict broken-link validation enabled.

### Representative AI prompts (summarised)

I used focused prompts to accelerate implementation and reduce repetitive work, providing the technical decisions, constraints, and expected behaviour beforehand.

1. **REST implementation support.** Assist with controller and DTO structures for the existing service commands, following my REST conventions, response status codes, resource locations, and version-handling strategy.
2. **Workflow implementation support.** Assist with initial service method drafts and authorization annotations based on my predefined incident, corrective action, and reopen rules, including state restrictions and concurrency requirements.
3. **Audit and configuration support.** Assist with the Spring AOP structure, annotation handling, audit persistence, and API security configuration according to my specified advice order, recorded fields, and authentication requirements.
4. **Test automation.** Generate repetitive HTTP and service test cases using my predefined permission matrix, workflow scenarios, expected status codes, and validation requirements.
5. **Technical documentation.** Improve the consistency and readability of the OpenAPI annotations, architecture documentation, and database descriptions without modifying the established technical decisions.

### Review outcome

- **Authorization.** I reviewed the `@PreAuthorize` expressions against the finalized permission matrix and confirmed that the screens and REST API consistently enforce the same service-level authorization rules.

- **Workflows.** I validated the incident lifecycle, corrective action requirements, reopen decisions, concurrency protection, and database integrity constraints against the established business requirements.

- **REST API.** I confirmed that the response status codes, `ProblemDetail` structures, validation behaviour, and authentication mechanisms follow the API conventions while preserving the existing screen behaviour.

- **Domain aspect.** I verified the intercepted methods, advice execution order, and recorded outcomes, confirming that authorization failures and transaction failures are captured without modifying the original operation's result.

- **Technical corrections.** I confirmed that the identified integration, security, localization, and template-processing issues were resolved and covered by the test suite.

- **Documentation.** I reviewed the architecture, database schema, domain model, ADR-0003, and README to ensure consistency with migration V7 and the current application structure.

By the end of the week, I had completed the advanced M3 workflows, finalized the authorization model, and established a consistent REST API and domain audit architecture.

AI assistance was used to reduce repetitive implementation effort and accelerate test generation and documentation. The architectural decisions, business rules, security requirements, technical investigations, corrective decisions, integration, and final validation remained under my responsibility.

## Week 11 (done early, 29 Nov – 1 Dec 2026) — M3: AI Incident Drafts, Supervisor Review, and Security Fixes

### My decisions and work

This week, I developed the AI-assisted incident reporting feature and completed the M3 test package. I designed the feature to convert a Site Manager’s free-text shift note into a structured draft, with mandatory Safety Supervisor review before it becomes an incident. I also addressed security and data-integrity defects identified during integration testing.

- **AI architecture.** I designed the integration around the `IncidentDraftExtractor` port, separating the application’s business logic from the external provider. I selected a Claude adapter using Spring AI structured output, enabled only through the `ai` profile, and a deterministic stub for other environments. This allows tests, CI, and deployments without an API key to operate without provider calls.

- **Human review and incident creation.** I established that model output must remain a draft until a Safety Supervisor reviews and accepts it. Acceptance creates an incident already signed off, applying the same AR2 requirements as manual reporting within a single transaction. I rejected creating an intermediate `REPORTED` incident because that would introduce AI-generated content into the incident records before supervisor approval.

- **Concurrent review protection.** I selected pessimistic locking through `SELECT ... FOR UPDATE` for draft decisions. This ensures that concurrent acceptance requests cannot create multiple incidents from the same draft.

- **Validation and failure handling.** I treated model output as untrusted input and defined validation against the required fields, allowed values, and crew identifiers supplied in the request. Invalid responses, missing information, provider errors, and timeouts produce a `NEEDS_MANUAL_INPUT` draft with an explanatory reason, preserving the reporting flow.

- **Prompt design.** I reviewed the extraction prompt section by section, covering the role, task, allowed severities and categories, severity selection, crew references, free-text fields, and output structure. I separated the shift note from the instructions by placing it in the user message within `<shift_note>` tags as a defence against prompt injection.

- **Cost and resource management.** I selected a configurable Haiku model, a limited token budget, a 20-second timeout, one retry, and a database-backed allowance of 20 requests per user per day. I required the allowance to be checked and counted before the provider call, with HTTP 429 when exhausted. I kept the external call outside a database transaction to avoid holding one of the five pooled connections while waiting for the model.

- **Session security.** I established that deactivating a user or changing their role must invalidate their existing sessions after the transaction commits. This prevents open sessions from retaining access based on outdated account permissions.

- **Database integrity.** I required database constraints to reject whitespace-only text consistently with Java validation, including values containing tabs and line breaks.

- **User interface and privacy.** I reviewed the assisted reporting screens and draft list against Figma frames 22–26. I kept the AI proposal visually separate from the values approved by the supervisor and documented deviations in the design rationale and README. I also added English and Croatian guidance asking users to describe roles rather than include people’s names in notes sent to the provider.

### Where AI assisted

I used Claude Code selectively to accelerate implementation tasks based on the architecture, business rules, and technical constraints I had established.

- **Boilerplate and implementation support.** AI assisted with initial drafts of adapter structures, entity mappings, service methods, MVC and REST controllers, migration syntax, and recurring Thymeleaf markup, following my specifications.

- **Test automation.** AI helped expand the validation scenarios, permission rules, concurrency cases, and expected HTTP responses into repetitive test cases and fixtures.

- **Technical syntax and consistency.** AI assisted with structured-output integration, configuration properties, localized message keys, and recurring implementation patterns.

- **Documentation refinement.** AI helped draft and organise ADR-0002, the evaluation cases, and updates to the architecture, database, and deployment documentation.

I reviewed the generated contributions against the requirements, adapted the implementation where necessary, and verified the integrated behaviour through automated tests, real HTTP requests, and model evaluation.

### What I reviewed and corrected

During implementation and integration testing, I identified issues involving session lifecycle, database validation, controller responsibilities, template behaviour, and timestamp precision.

- **Open sessions after deactivation.** A new integration test showed that deactivated users could continue working through existing sessions. I added a session registry and invalidated the affected sessions after the account change commits. Screen requests redirect to `/login?expired`, while API requests receive HTTP 401.

- **Whitespace-only database values.** I identified that `btrim(x) <> ''` removed spaces but still allowed text consisting of tabs and line breaks. I corrected the constraints through migration V9 using `x ~ '\S'`, preserving their existing names.

- **Concurrency guarantees.** I verified reopen decisions and daily log sign-offs using two real threads against PostgreSQL. I confirmed that concurrent attempts produce exactly one successful decision and one conflict.

- **Selected crew highlighting.** I traced missing selection highlights to the hidden input generated by `th:field`, which interrupted the CSS selector. I corrected the selector on the incident and draft forms.

- **Controller responsibilities.** I identified permission decisions in the draft screen controller and list-filtering lookups in two REST controllers. I moved these responsibilities into `IncidentDraftScreen`, `CorrectiveActionService.getAction`, and `LogReopenService.getRequest`, keeping business decisions and record retrieval in the service layer.

- **API language documentation.** I corrected the OpenAPI description to reflect that draft language comes from the `lang` cookie or `?lang=`, rather than `Accept-Language`.

- **Timestamp precision.** I investigated a repository test failure caused by the difference between Java nanosecond precision and PostgreSQL microsecond precision. I resolved it by truncating draft creation timestamps to microseconds.

### What I verified

I established the validation criteria and checked the implementation through automated tests, real HTTP integration tests, provider-failure checks, and documented model evaluation.

- Executed `./mvnw clean verify` against PostgreSQL 17 using Testcontainers, obtaining **1,412 tests, 0 failures, 0 errors, and 0 skipped tests**.

- Confirmed **99.5% line coverage across the service packages** and **97.7% overall line coverage**, as reported by JaCoCo.

- Validated the assisted reporting workflow over real HTTP using the deterministic stub:
  - A Site Manager can create a draft without creating an incident.
  - A Site Manager attempting to accept a draft receives 403.
  - A supervisor accepting a `HIGH` draft without the four mandatory AR2 fields receives 422, with nothing stored.
  - Providing the required fields creates a signed-off incident.
  - A second acceptance attempt returns 409.
  - With a configured allowance of two requests, the third note returns 429.

- Verified that the application starts with the `ai` profile using a test key and an unreachable provider address, and that the failed call produces a `NEEDS_MANUAL_INPUT` draft instead of an error page.

- Ran the evaluation cases in `docs/ai-evaluation.md` against the real model and recorded the outputs and my assessment. Run 1 gave 6 Pass, 1 Partial and 1 Fail; the two weaker cases show where the prompt can improve.

- Checked the real cost in the Anthropic Console: USD 0.00053 for the eight calls, recorded in ADR-0002.

- Verified that the documentation site builds successfully with strict broken-link validation.

### Representative AI prompts (summarised)

I used focused prompts to support implementation and reduce repetitive work, supplying the decisions, constraints, and expected behaviour beforehand.

1. **Adapter implementation support.** Assist with the port and adapter structures using my profile selection, structured-output requirements, and configurable model, timeout, retry, and token limits.
2. **Validation support.** Draft validation routines based on my required fields, allowed enums, supplied crew identifiers, and manual-input fallback rules.
3. **Review workflow support.** Assist with service method drafts following my supervisor permissions, AR2 requirements, transaction boundary, and pessimistic-locking strategy.
4. **Test automation.** Generate repetitive test cases from my validation scenarios, permission matrix, request limits, concurrency requirements, session rules, and expected status codes.
5. **Technical documentation.** Improve the structure and consistency of ADR-0002, evaluation cases, and supporting documentation without changing the established design decisions.

### Review outcome

- **AI boundary.** I confirmed that supervisor acceptance is the only path from a draft to an incident, enforced through `@PreAuthorize`, AR2 validation, and a row lock. I verified this boundary through real HTTP tests.

- **Failure handling and resource limits.** I confirmed that invalid responses and provider failures lead to manual-input drafts, while exhausted allowances return 429. I also checked that the model, token budget, timeout, and daily allowance are configurable through environment variables.

- **Security and integrity.** I confirmed that account deactivation and role changes invalidate open sessions and that the revised database constraints reject whitespace-only values. Both behaviours are covered by tests.

- **Application structure.** I reviewed the separation between controllers, services, provider adapters, and domain validation, moving misplaced decisions and lookups into the appropriate services.

- **Documentation.** I reviewed ADR-0002, evaluation results, architecture, database schema, domain model, deployment guide, and README against the implementation.

By the end of the week, I had completed the M3 scope: role-based security, the REST API, both advanced workflows, and the AI-assisted reporting feature with provider isolation, a deterministic stub, and documented evaluation.

AI assistance reduced repetitive coding, test preparation, and documentation effort. The architectural decisions, business rules, prompt review, security requirements, technical investigations, corrections, integration, and final validation remained under my responsibility.

## Week 12 (done early, 2–3 Dec 2026) — M4: Compliance Report, Performance Measurement, and Prompt Engineering

### My decisions and work

This week, I developed the compliance report (AR3), measured the impact of two performance optimisations, and refined the incident extraction prompt through controlled evaluation. I focused on defining accurate reporting rules, verifying database behaviour with reproducible measurements, and accepting prompt changes based on observed results.

- **Compliance report requirements.** I defined the report figures according to prototype frames 27 and 33: expected and recorded daily logs, incidents grouped by severity, status and category, and corrective actions that are open, overdue or completed on time. I established that all application roles may read the report.

- **Reporting rules.** I defined expected logs as working days within the site’s active period. Corrective actions are included through incidents belonging to the selected period. Completion dates are interpreted in the Zagreb time zone before comparison with due dates, and the on-time percentage is calculated from actions rather than incidents.

- **Aggregation architecture.** I designed the report around database aggregate queries and record projections, avoiding entity loading for summary calculations. I established a fixed query budget of three SQL statements, independent of the number of records included.

- **Performance evaluation.** I selected two areas for measurement: N+1 behaviour on the daily log and incident detail screens, and the effect of composite indexes on report queries. I ran the measurement script against a disposable database containing 200 sites, approximately 118,000 daily logs, 50,000 incidents and 150,000 corrective actions, and recorded the results in `docs/performance.md`.

- **Index strategy.** I evaluated index choices using execution plans, elapsed times and buffer usage. I selected indexes according to the actual filtering patterns and retained changes supported by the measurements, documenting alternatives that provided no measurable benefit.

- **Prompt engineering.** I used the first evaluation run to identify weaknesses and defined revisions involving explicit rules, few-shot examples and stronger grounding in the supplied note. I kept the same ten-note evaluation set to compare behaviour across revisions. When version 2 introduced a language regression, I investigated the cause and developed a third revision.

### Where AI assisted

I used Claude Code selectively to support implementation based on the reporting rules, query strategy, measurement criteria and evaluation findings I had established.

- **Implementation drafts.** AI assisted with initial query and service drafts, record and controller structures, repetitive template markup, and migration syntax. I reviewed these contributions against the reporting rules and measured database behaviour.

- **Measurement tooling.** AI helped prepare dataset-generation routines, recurring `EXPLAIN (ANALYZE, BUFFERS)` commands, and SQL statement-count test structures. I ran the measurements and interpreted the results.

- **Prompt editing support.** AI helped draft revised wording and examples from the failures I identified. I evaluated each revision and decided which changes to retain.

- **Documentation refinement.** AI helped organise the performance procedure, result tables, evaluation sections, and architecture and database updates.

I integrated and checked the supporting drafts through code review, automated tests, execution-plan analysis and real-model evaluation.

### What I reviewed and corrected

During implementation and measurement, I identified issues involving query structure, index selection, repeated authorisation checks and prompt-example consistency.

- **Index-unfriendly optional filtering.** I identified that the condition `(? is null or site_id = ?)` prevented the site filter from becoming an index condition in a generic prepared plan. The measured plan removed 1,569 rows through filtering. I split the implementation into separate queries for a selected site and for all sites, eliminating those filtered rows in the measured comparison.

- **Index selection and redundancy.** I retained the composite index `(site_id, occurred_at)`, placing the equality-filtered column first, and added an `occurred_at` index for reports across all sites. I removed the redundant single-column site index and rejected a covering index on corrective actions because it produced no measurable improvement.

- **Hidden N+1 on incident details.** SQL statement counts exposed an authorisation query for every corrective action displayed. I changed the check to use information already loaded. The page now executes eight statements with either two or twelve actions.

- **Prompt regression in version 2.** Although the second prompt fixed the invented crew in case 2, two Croatian cases received English answers. I traced the regression to a few-shot example pairing a Croatian note with an English response. I corrected the examples so they follow every rule and placed the language instruction last in version 3.

- **Incomplete evaluation input.** I identified an incomplete paste in the first attempt at case 9. I repeated the evaluation with the full note before assessing the result.

### What I verified

I checked reporting correctness, query counts, performance changes and prompt behaviour using automated tests and reproducible evaluation procedures.

- Executed `./mvnw clean verify` against PostgreSQL 17 using Testcontainers. All tests passed, and the JaCoCo coverage requirement was met.

- Ran `scripts/perf/measure.sh` on my laptop and compared execution plans before and after the index migration. The incident report queries reduced buffer usage from **230 to 18 pages for one site** and from **1,602 to 51 pages for all sites**, with execution times improving by up to **4.6 times**.

- Confirmed that the control query remained unchanged. I also documented that the two all-site corrective-action queries continued to use sequential scans under the measured conditions, reflecting the planner’s cost estimates.

- Verified the daily log detail optimisation through statement-count tests. The baseline required **17 statements with 10 work entries** and **27 with 20**; the optimised query required **one statement**.

- Verified that the incident detail query count remains constant as corrective actions are added, and that the compliance report executes three SQL statements.

- Evaluated both revised prompts against the same ten cases using the real model. On cases 1–8, version 2 produced **4 Pass, 2 Partial and 2 Fail**, while version 3 produced **8 Pass**. Version 3 also passed case 9 and received Partial on case 10.

- Verified that the documentation site builds successfully with strict broken-link validation.

### Representative AI prompts (summarised)

I supplied the technical decisions and expected behaviour before requesting implementation or editing support.

1. **Report implementation support.** Assist with query drafts, projection records and recurring controller structures using my report figures, period rules, time-zone interpretation and percentage calculation.
2. **Measurement tooling.** Help prepare dataset-loading routines and repeated measurement commands for my before-and-after procedure, including median execution times and buffer usage.
3. **Statement-count tests.** Draft repetitive fixtures and assertions for the child-row counts and query budgets I specified.
4. **Prompt editing.** Suggest wording and example revisions addressing the evaluation failures I identified, preserving the cases and assessment scale.
5. **Documentation.** Organise the procedure and result tables so I can record my measurements, interpretations and evaluation judgements alongside the supporting evidence.

### Review outcome

- **Report correctness.** I reviewed the figures against the prototype and confirmed the expected-log calculation, incident groupings, corrective-action scope, Zagreb date interpretation and on-time percentage.

- **Access and query budget.** I confirmed that every application role can read the report and that its aggregation requires three SQL statements.

- **Performance.** I verified the improvements from my own measurements, including the reduced buffer usage and constant detail-screen query counts. I documented the queries that did not improve and the index alternative I rejected.

- **Prompt quality.** I compared the evaluation runs case by case and retained version 3. It resolved the failures observed in the earlier runs while preserving successful cases. The remaining severity assessment in case 10 is documented as a candidate for further refinement.

- **Documentation.** I reviewed the performance page, evaluation records, architecture and database updates against the implementation and measured results.

By the end of the week, I had completed the compliance report, verified both performance optimisations, and selected a prompt revision supported by comparative evaluation.

AI assistance reduced repetitive coding, measurement setup and documentation effort. The reporting rules, query and index decisions, execution and interpretation of measurements, investigation of regressions, evaluation judgements, integration and final validation remained under my responsibility.

## Week 13 (done early, 7 Dec 2026) — M4: Scheduled Jobs with ShedLock and the Internationalisation Audit

### My decisions and work

This week, I implemented the two scheduled jobs required by the assignment and completed the English/Croatian internationalisation audit. I wrote the configuration, migrations, repository queries, system services, scheduled methods and automated tests. I defined the scheduling, locking, notification and recovery rules and verified their behaviour through concurrency and idempotency tests.

- **Locking architecture.** I evaluated ShedLock and Quartz JDBC and selected ShedLock for the two daily jobs. It uses one lock table in the existing PostgreSQL database and works with standard `@Scheduled` methods. Quartz would introduce approximately eleven tables and a separate job/trigger model without a corresponding need in this scope. I documented the comparison and decision in ADR-0004.

- **Overdue corrective actions.** I implemented a daily run at 00:15 in the Zagreb time zone, outside the daylight-saving transition period. Open actions past their due date become `OVERDUE`, with notifications sent to the Safety Supervisors and the assignee. I restricted notifications to rows changed by that execution, preventing duplicate notices on repeated runs.

- **Unsigned daily log reminders.** I implemented an 08:00 reminder for managers of active sites with draft or reopened logs from previous days. I limited the search to a seven-day window and enforced at most one reminder per log per day.

- **System execution boundary.** I implemented dedicated system services for scheduled operations, without exposing them over HTTP. I rejected a simulated “system” login because an automated operation should not appear as a human user in the audit trail.

- **Idempotency and concurrency.** I established separate guarantees for overlapping executions and repeated runs. I configured ShedLock to protect concurrent execution and implemented update and notification rules to prevent duplicate effects when a job runs again.

- **Internationalisation audit.** I wrote automated checks for matching message-bundle keys, fixed visible text in templates, unresolved keys and unintended language mixing. I integrated the Croatian translations and checked their technical consistency across screens, validation messages and REST responses.

- **Deployment behaviour.** I assessed the effect of Render’s free-plan sleeping behaviour on scheduling. I documented that missed executions do not run while the instance sleeps, that the overdue job processes outstanding actions on its next execution, and that reminders cover the preceding seven days.

### Where AI assisted

I used Claude Code for Croatian translation and documentation editing. I implemented the application changes and automated tests myself.

- **Croatian translation.** As I do not speak Croatian, I used Claude Code to translate all user-facing text into Croatian from the English source messages I supplied. This included interface labels, notifications, validation messages, error messages and role and domain terminology.

- **Terminology consistency.** AI helped identify and unify competing Croatian translations for the same concepts. I applied the translations and checked that each concept used the same message keys and terminology throughout the application.

- **Documentation wording.** AI helped improve the grammar, clarity and organisation of technical notes I had written for ADR-0004 and the architecture, database, deployment and README updates. I supplied and verified the technical content.

- **Presentation consistency.** AI helped check headings, terminology and formatting across the documentation. I reviewed the suggested edits before incorporating them.

My verification of the Croatian version covered translation completeness, rendering, message resolution and technical consistency. It did not constitute an independent linguistic review by a fluent Croatian speaker.

### What I reviewed and corrected

During integration and the internationalisation audit, I identified issues involving numerical precision, terminology consistency, validation messages and query performance.

- **Rounded work-entry hours.** I found that values such as 7.25 appeared as 7.3. I corrected the presentation to preserve two decimal places where needed and apply language-specific formatting, such as `7.25 hrs` and `7,25 h`. I also aligned percentage formatting with each language’s typography: `83%` and `83 %`.

- **Inconsistent Croatian terminology.** The translation review identified competing terms for the Safety Supervisor role and corrective actions. I used Claude Code to propose consistent translations and applied the resulting terminology across the screens.

- **Untranslated REST validation detail.** I found that field validation messages were localised while the general REST error `detail` remained a fixed English sentence. I changed it to resolve through the request’s language.

- **Unused keys and conversion errors.** I removed sixteen unused message keys and added translated fallback messages for conversion failures, replacing Spring’s technical text.

- **Overdue-query performance.** I measured the overdue scan before and after adding a partial index on open corrective actions by due date. Buffer usage fell from approximately **2,000 pages to 17**, supporting the decision to retain the index.

- **Recovery limits on free hosting.** I distinguished idempotent recovery from guaranteed execution at the scheduled time. I documented that catch-up occurs on a subsequent scheduled run and that reminders outside the seven-day window are not covered.

### What I verified

I validated my implementation through PostgreSQL integration tests, concurrent execution tests, automated language audits and documentation checks.

- Executed `./mvnw clean verify` against PostgreSQL 17 using Testcontainers, obtaining **1,547 tests, 0 failures, 0 errors and 0 skipped tests**. The JaCoCo coverage requirement was met.

- Verified that two executors competing for the same ShedLock lock allow only one execution of the protected job.

- Verified that running each job twice on the same day produces no duplicate notifications.

- Checked the schedules, Zagreb time-zone configuration, recipient selection and reminder window against the rules I defined.

- Verified through `MessageBundleAuditTests` and `I18nRenderingAuditTests` that approximately **63 screens**, together with error pages, form errors and REST problem details, render in English and Croatian without unresolved message keys.

- Checked that the English and Croatian bundles have matching keys and that the supplied translations are consistently integrated across the application.

- Verified that the documentation site builds successfully with strict broken-link validation.

### Representative AI prompts (summarised)

I limited AI requests to translation, language support and presentation improvements based on content I supplied.

1. **Croatian translation.** Translate the supplied English user-facing messages into Croatian, preserving message keys, placeholders and formatting syntax.
2. **Terminology consistency.** Use consistent Croatian terms for roles, daily logs, incidents and corrective actions, and flag competing translations of the same concept.
3. **ADR wording.** Improve the grammar and readability of my ShedLock decision notes without adding technical claims or changing the comparison and conclusions.
4. **Deployment documentation.** Make my explanation of sleeping instances, subsequent job execution and the reminder window clearer while preserving the stated limitations.
5. **Documentation consistency.** Check headings, terminology and formatting across the supplied architecture, database, deployment and README sections.

### Review outcome

- **Scheduled behaviour.** I confirmed the schedules, notification recipients, reminder window and system-service boundaries against the requirements.

- **Concurrency and idempotency.** I confirmed that the lock protects concurrent execution and that repeated runs do not duplicate notifications.

- **Performance.** I retained the partial index based on the measured reduction in buffer usage.

- **Internationalisation.** I confirmed message-bundle consistency, bilingual rendering and localised formatting and validation responses. The Croatian translations were produced with Claude Code; my checks verified their technical integration rather than independently certifying their linguistic accuracy.

- **Deployment and documentation.** I reviewed ADR-0004 and the architecture, database, deployment and README updates against the code, including the limits of scheduling on a sleeping instance.

By the end of the week, I had implemented and verified the scheduled jobs and completed the internationalisation audit, closing the remaining LO7 requirements.

AI assistance was limited to Croatian translation, terminology consistency, wording and formatting. I carried out the architecture, application and test implementation, technical investigations, corrections, measurements, integration and final validation.

## Week 14 (done early, 7 Dec 2026) — M4: Verified Production Deployment, Memory Sizing, and Final M4 Tests

### My decisions and work

This week, I completed the M4 implementation and verified the production deployment against the assignment’s checklist. I investigated a memory-related restart, adjusted the JVM configuration, completed the API error contract, and wrote the remaining integration tests.

- **Production verification.** I defined and checked the deployment criteria against the live application: HTTPS, application health, restricted Actuator endpoints, error responses without exposed secrets, allowed and forbidden operations for each demo role, and a real AI request with its usage counter. I recorded the evidence in `docs/operations/deployment-checklist.md`.

- **Memory investigation.** When the first OpenAPI document request restarted the free instance, I investigated the failure under the same resource limits: 512 MB of memory and 0.1 CPU. I compared heap settings using container measurements and JVM native memory tracking. The measurements indicated a sizing problem: a heap allowance of 75% of container memory, combined with approximately 240 MB outside the heap, exceeded the available memory.

- **JVM configuration.** I selected a maximum heap percentage of 40% after comparing the measured behaviour of several settings. This kept the observed peak at approximately 465 MB under the tested load. I documented both the memory margin and the remaining latency of the first OpenAPI request.

- **API error contract.** I implemented consistent, localised `ProblemDetail` responses with stable error codes across the API. I covered unknown routes, unsupported methods, malformed JSON and unsupported content types while preserving HTML error pages for screen requests.

- **Daily log lifecycle test.** I wrote an end-to-end integration test covering creation, sign-off, protection against editing, reopening, correction, a second sign-off and revision history.

- **Concurrent child edits.** I added integration tests for concurrent changes to different children of the same daily log, checking that the aggregate’s version strategy prevents conflicting edits from succeeding silently.

### Where AI assisted

I used Claude Code for supporting explanations, evidence organisation and documentation editing. I implemented the application changes, configuration adjustments and automated tests myself.

- **Evidence presentation.** AI helped organise the production-check results into a readable checklist using the observations and evidence I supplied.

- **Technical explanations.** AI helped clarify JVM memory terminology and the distinction between heap, non-heap and total container usage. I checked these explanations against the measurements before documenting my conclusions.

- **Documentation wording.** AI helped improve the clarity and formatting of my deployment, architecture and README notes without changing the technical decisions.

- **Evaluation summary formatting.** AI helped organise the existing evaluation results into a consistent presentation. I checked the judgements and ordering against the recorded runs.

### What I reviewed and corrected

- **Out-of-memory restart.** I reproduced the failure with the original heap setting and confirmed `OOMKilled` with exit code 137. A 50% heap setting still approached the container limit. I changed the setting to 40%, which left approximately 70 MB of headroom during the repeated-load measurement.

- **First OpenAPI request latency.** I identified class loading as a contributor to the slow first request under the 0.1 CPU limit. I documented the limitation rather than moving the work into the already lengthy application start-up.

- **API errors outside the contract.** I found that unsupported methods and unknown API routes returned Spring Boot’s default JSON. Request-format errors also lacked stable codes and had English-only details. I implemented the missing handlers and localised messages so these responses follow the same API contract.

- **Outdated evaluation summary.** I found that the AI evaluation summary still presented the first run’s judgements. I updated it to include runs 1, 2 and 3, with the current result shown first.

- **Validation responsibilities.** I clarified that incident controllers select the high-severity validation group for form handling, while the service independently enforces the underlying rule for both screens and the REST API.

### What I verified

I validated the changes through PostgreSQL integration tests, production HTTP checks, container memory measurements and documentation checks.

- Executed `./mvnw clean verify` against PostgreSQL 17 using Testcontainers, obtaining **1,569 tests, 0 failures, 0 errors and 0 skipped tests**.

- Confirmed JaCoCo line coverage of **97.9% overall** and **at least 98.8% in every service package**.

- Checked the production requirements against [the deployed application](https://sitelog-aq2e.onrender.com) and recorded the evidence in `docs/operations/deployment-checklist.md`.

- Compared the memory measurements for the tested heap settings before selecting 40%, checking both the container outcome and the observed memory usage.

- Verified the daily log lifecycle and concurrent child-edit behaviour through the new integration tests.

- Verified that API routing and request-format errors follow the localised `ProblemDetail` contract while screen requests retain HTML error pages.

- Verified that the documentation site builds successfully with strict broken-link validation.

### Representative AI prompts (summarised)

I limited AI requests to explanations and presentation improvements based on the implementation, measurements and observations I supplied.

1. **Checklist presentation.** Organise my production-check observations into a clear evidence table without adding checks or claiming results that are not recorded.
2. **Memory terminology.** Explain the distinction between JVM heap, non-heap memory and total container usage so I can check the wording of my measurement notes.
3. **Deployment documentation.** Improve the readability of my explanation of the heap-setting change and first-request latency without altering the measurements or conclusions.
4. **Evaluation summary.** Format the supplied results from runs 1, 2 and 3 consistently, preserving the recorded judgements and showing the current result first.
5. **Documentation consistency.** Check the wording and formatting of the deployment guide, architecture page and README limitations against the notes I supplied.

### Review outcome

- **Deployment.** I confirmed the recorded production-check results and completed the two operational checks after the deployment: I rehearsed the configuration change on Render (the AI cap from 20 to 25, visible in the API, then back to 20), and I found both scheduled jobs in the production log with `outcome=SUCCESS`.

- **Memory.** I confirmed that the reproduced restart was consistent with the container exceeding its memory limit. I selected the 40% heap setting from the measured results and documented the limits of the tested workload.

- **API behaviour.** I confirmed that the newly covered API errors follow the same localised response contract without changing the HTML behaviour of the screens.

- **Integration tests.** I confirmed that the new tests exercise the complete daily log lifecycle and the aggregate’s concurrency rules.

- **Documentation.** I checked the deployment evidence, memory explanation, evaluation summary and validation-responsibility notes against the implementation and recorded results.

By the end of the week, milestone M4 was complete on the code side. Production verification evidence was recorded, including the configuration-change rehearsal and the first scheduled job runs.

AI assistance was limited to supporting explanations, evidence organisation, wording and formatting. I carried out the implementation, test development, production checks, memory investigation, configuration decisions, corrections and final validation.

## Week 15 (done early, 8 Dec 2026) — Final: README, Documentation Site, and Preparation for the Recording and the Defence

### My decisions and work

This week, I finalised the written deliverables, reviewed the project against the assignment requirements, and prepared the recording and defence. I updated the documentation myself and checked that it accurately describes the implemented application.

- **README.** I reviewed every item of the assignment’s README requirements and completed the missing information. I placed the live application link at the top, added a profiles table covering `dev`, `prod`, `ai` and `stub`, linked the coverage report, and updated the milestone status table.

- **Documentation site.** I aligned the introduction page with the requirement to keep progress reporting in the README. I checked the documentation structure and verified that the site builds without broken links.

- **AI usage log.** I standardised the section titles, list formatting and spacing across the weekly entries without changing their recorded content.

- **Recording preparation.** I planned the ten-minute recording scene by scene using the deployed application. I selected the workflows, demonstration accounts and data needed to show the required behaviour within the available time.

- **Defence preparation.** I prepared an eight-minute presentation and personal study notes covering the architecture, implementation decisions, likely questions and eight live-modification tasks. I kept these preparation materials outside the repository.

- **Final rubric review.** I checked the repository against the full grading rubric, mapped the available evidence to each learning outcome, and assessed whether any outcome risked falling below half of its available points. I identified the recording as the remaining artifact to add before submission.

### Where AI assisted

I used Claude Code for editorial support and practice suggestions. I made the documentation changes, selected the demonstration content and carried out the final checks myself.

- **README wording.** AI suggested clearer wording and formatting for sections based on the project information I supplied. I checked the text against the assignment and implementation before applying it.

- **Recording structure.** AI suggested ways to organise and shorten my scene outline. I selected the final sequence and checked its feasibility in the deployed application.

- **Practice questions.** AI suggested possible defence questions for self-assessment. I prepared and checked my answers against the code.

- **Presentation consistency.** AI helped identify inconsistent headings, spacing and terminology in the written material. I applied the final edits.

### What I reviewed and corrected

- **Outdated milestone status.** I found that the README still marked M2 and M3 as in progress. I updated the table to reflect the professor’s feedback and the implemented scope.

- **Inconsistent log formatting.** I corrected the prompt-section titles and spacing in weeks 5–8 to match the later entries while preserving their content.

- **Recording plan and demo data.** I checked that the planned screens, buttons and records exist in the deployed application. I adjusted the compliance-report demonstration to use a period starting in October because the relevant demo data is from October.

- **Preparation notes and implementation.** I checked the presentation explanations and practice answers against the current code so the defence material reflects the application’s actual behaviour.

### What I verified

- Verified that the documentation site builds successfully with strict broken-link validation.

- Checked that the README’s local links point to existing files.

- Confirmed that the continuous integration and documentation workflows are green on the main branch.

- Confirmed that the personal preparation files are excluded from the repository.

- Checked the required deliverables against the repository and recorded the remaining recording task.

### Representative AI prompts (summarised)

I limited AI requests to wording, organisation and practice suggestions based on material I supplied.

1. **README wording.** Improve the clarity and formatting of these sections without adding features, results or completion claims.

2. **Recording structure.** Suggest how to organise my scene outline within ten minutes, preserving the workflows I selected.

3. **Defence practice.** Suggest questions an examiner might ask about the supplied architectural decisions so I can prepare and verify my own answers.

4. **Documentation consistency.** Identify inconsistent headings, spacing and terminology without changing the technical content or weekly records.

### Review outcome

- **Written deliverables.** I confirmed that the README, documentation site, ADRs, AI usage log, AI evaluation, prototype and coverage report are present and aligned with the implemented project.

- **Recording.** I completed the recording plan and checked it against the deployed application. Producing and adding the recording remains the final submission task.

- **Defence.** I prepared the presentation and study notes, checked the explanations against the code, and identified the live-modification tasks to practise before the defence.

- **Submission readiness.** My review found the project ready for submission once the recording is added. This assessment records my checks against the rubric rather than predicting the examiner’s final marks.

By the end of the week, the written deliverables and preparation materials were complete, with the recording remaining before submission.

AI assistance was limited to wording, formatting, organisational suggestions and practice questions. I carried out the documentation updates, requirements review, demonstration planning, preparation of technical explanations and final verification.

## Week 16 (done early, 14–15 Dec 2026) — Final: Bug Fixes from End-to-End Testing, Manager Review of AI Drafts, and Keep-Alive

### My decisions and work

This week, I tested the application end to end, role by role, both locally and on the deployed instance. I investigated the problems I found, defined the corrections, and implemented the changes, migrations and tests myself. I also updated the documentation to reflect the revised behaviour.

- **Manager review of AI drafts.** While testing the supervisor workflow, I found that accepting a `HIGH` draft required investigation details that the supervisor might not know, while the Site Manager who wrote the note could not supply them. I introduced a manager review step with *Save draft*, *Send to supervisor* and *Discard*. The manager completes the incident information and the four AR2 fields for `HIGH` / `CRITICAL` before sending it for supervisor review. I recorded the change in an amendment to ADR-0002 and migration V14.

- **Submission and access rules.** I implemented the same required-field, AR2 and date checks for *Send to supervisor* as for sign-off. Supervisors are notified only after submission. I introduced `DISCARDED` for drafts withdrawn by the manager, preserving `REJECTED` for supervisor decisions. Access to an unsent draft returns 403 for supervisors, while an operation on a draft whose status has already changed returns 409.

- **Preserving the AI proposal.** I kept the original model output unchanged alongside the manager’s edited values. This makes the differences visible and preserves the distinction between the AI suggestion and the information submitted for approval.

- **Severity guidance.** I added the same five severity definitions used in the extraction prompt beside every severity selector and in the OpenAPI description. This gives users and API clients the same guidance supplied to the model, including choosing the higher severity when uncertain.

- **Site-period validation.** I investigated a missing site in the *All sites* compliance report and traced it to daily logs dated before the site’s start date. I implemented checks requiring daily logs and incidents to fall within the site’s period and preventing site-date changes that would exclude existing records. Migration V15 adds database protection for daily log dates. I documented that existing out-of-period records require a site-period correction.

- **Consistent site counts.** I corrected inconsistent daily log and incident totals across the overview, incident list, compliance tab and delete-site dialog. I introduced a shared tab bar using the site’s total counts.

- **Notifications.** I added `CORRECTIVE_ACTION_ASSIGNED` notifications for assignees and supervisor notifications for every manually reported incident. I retained separate notification types for `LOW` / `MEDIUM` and `HIGH` / `CRITICAL`, excluded the acting user, and preserved the existing AR2 permissions.

- **Corrective-action completion notes.** I implemented a required note for *Mark as done*, stored with the completing user and displayed in the incident detail, API and compliance report. For previously completed actions, I selected a neutral system note rather than allowing empty completion text.

- **Keep-alive configuration.** I investigated the approximately seven-hour outage beginning at 21:31 UTC on 14 December. My checks showed that the UptimeRobot `HEAD` request did not wake the sleeping instance, while a `GET` request did. I configured cron-job.org to send a `GET` every ten minutes and retained UptimeRobot for alerts.

- **Documentation.** I updated the ADR, domain model, database schema, architecture, AI evaluation notes, design rationale, deployment guide, README and Figma frame-to-template table.

### Where AI assisted

I used Claude Code as a supporting tool for explanations and documentation editing. I carried out the application implementation, migrations, tests and deployment changes myself.

- **Technical clarification.** AI helped discuss concepts and terminology relevant to my investigation. I checked explanations against the code, logs and observed behaviour before using them.

- **Documentation wording.** AI helped improve the clarity and organisation of notes I supplied about the revised workflows, corrections and deployment behaviour.

- **Consistency suggestions.** AI helped flag potentially outdated terminology and descriptions in the supplied documentation. I checked each suggestion against the implementation and made the final edits.

- **Croatian translation.** As I do not speak Croatian, I used Claude Code to translate the new user-facing messages. I integrated them and verified message resolution, placeholders and rendering rather than independently certifying their linguistic accuracy.

### What I reviewed and corrected

- **Status meaning.** I preserved `NEEDS_MANUAL_INPUT` for existing supervisor-side cases. New drafts with unusable model responses enter `MANAGER_REVIEW` with an explanatory reason, allowing the manager to complete the missing information.

- **Legacy notifications.** I retained `AI_DRAFT_CREATED` as an allowed legacy database value so notifications created before the workflow change continue to render.

- **Historical completion attribution.** I left the completing user empty for actions completed before V15 rather than inferring a person from the incident timeline, which does not establish who completed an individual action.

- **Incident date validation.** I kept the incident-period rule in the service because determining an incident’s day requires the application’s time zone. Database triggers protect daily logs, whose dates are stored as plain dates.

- **Duplicate notifications.** I ensured that signing a `LOW` / `MEDIUM` AI draft does not send another report notification, since supervisors were already notified when the manager submitted it. I also excluded the user who performed the operation.

- **Supervisor approval boundary.** I retained mandatory supervisor acceptance for all AI drafts, including `LOW` / `MEDIUM`. The permission allowing managers to sign certain manual incidents does not bypass this requirement.

- **Documentation history.** I aligned current test, coverage and migration figures across the documentation while preserving historical production-check and evaluation results with explanatory notes.

### What I verified

- Executed `./mvnw clean verify` against PostgreSQL 17 using Testcontainers, obtaining **1,689 tests, 0 failures, 0 errors and 0 skipped tests**.

- Confirmed JaCoCo line coverage of **97.9% overall** and **99.5% across the service packages**, covering **1,746 of 1,755 lines**, with the report updated in `docs/jacoco/`.

- Repeated the previously failing end-to-end scenarios: manager review and supervisor acceptance of AI drafts, the all-sites compliance report, shared tab counts, completion with and without a note, and notification delivery for each role.

- Verified the draft access and status-conflict cases, repeated submission behaviour, site-period constraints and completion-note requirements.

- Verified that the deployed instance remains available under the configured cron-job.org `GET` checks and that UptimeRobot continues to provide alerts.

- Verified that the documentation site builds successfully with strict broken-link validation.

### Representative AI prompts (summarised)

I limited AI requests to explanations, translation and documentation support based on the findings and decisions I supplied.

1. **Workflow wording.** Improve the clarity of my description of manager review and supervisor acceptance without changing the states, permissions or validation rules.

2. **Technical clarification.** Explain the relevant concepts so I can check my investigation notes against the implementation and observed behaviour.

3. **Croatian translation.** Translate the supplied messages while preserving keys, placeholders and formatting syntax.

4. **Documentation consistency.** Flag potentially outdated descriptions in these pages for me to check against my changes, preserving historical results.

5. **Deployment explanation.** Improve the readability of my outage and keep-alive notes without adding unsupported causes or guarantees.

### Review outcome

- **AI drafts.** I confirmed that drafts pass through manager review before supervisor acceptance, notifications occur on submission, access and conflict responses follow the defined rules, and the original AI proposal remains visible.

- **Corrections.** I confirmed the reporting behaviour after site-period corrections, consistent totals across site pages, notification recipients and mandatory completion notes.

- **Database.** I verified that V14 and V15 apply to the existing schema with the selected backfills and constraints. I documented how existing out-of-period records are corrected.

- **Deployment.** I recorded the outage investigation, keep-alive change and observed behaviour after the change.

- **Documentation.** I checked the updated descriptions against the implementation and preserved the distinction between current behaviour and historical evidence.

By the end of the week, I had implemented, tested and documented the corrections identified through end-to-end testing and prepared the project for submission and defence.

AI assistance was limited to supporting explanations, Croatian translation, wording and documentation consistency suggestions. I performed the testing, investigation, technical decisions, application and test implementation, migrations, deployment changes and final verification.