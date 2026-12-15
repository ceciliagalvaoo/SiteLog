---
title: Design rationale
sidebar_position: 2
description: Why the SiteLog high-fidelity prototype looks and behaves the way it does — layout, palette, components, WCAG AA contrast check, Croatian labels, mobile, role-based layout and what changed from the wireframes.
---

# Design rationale

The high-fidelity prototype and component set were reviewed against the assignment, the
[domain model](./architecture/domain-model.md) and the Flyway migrations. The prototype was made
**before** the Thymeleaf screens. Review findings were corrected in Figma; the second revision
(darker text palette, date and time controls, expanded component set) is described in
[Design evolution: revision 2](#design-evolution-revision-2). What the implementation refines on
top of the prototype is listed in [From prototype to implementation](#from-prototype-to-implementation).

- **Figma prototype (presentation mode, starts at Flow 1 – Sites):**
  [open the prototype](https://www.figma.com/proto/OdFchbgQXPWVLw115Wc3iz/SiteLog?node-id=49-74&p=f&scaling=min-zoom&content-scaling=fixed&page-id=9%3A3&starting-point-node-id=49%3A74)
- **Figma file:** [SiteLog](https://www.figma.com/design/OdFchbgQXPWVLw115Wc3iz/SiteLog) — one file,
  three pages: `Wireframes` (low-fi), `Components`, `Screens`
- **Component set (Figma):** [Components page](https://www.figma.com/design/OdFchbgQXPWVLw115Wc3iz/SiteLog?node-id=9-2) ·
  **Screens (Figma):** [Screens page](https://www.figma.com/design/OdFchbgQXPWVLw115Wc3iz/SiteLog?node-id=9-3)
- **Export:** [`docs/prototype.pdf`](./prototype.pdf) — 46 pages, one screen per page in
  the order of the [screen index](#screen-index), the component set on the last page
  (raster export at 2×, so the file stays small enough for the repository)
- **Low-fi record:** [wireframes](./design/wireframes.md) and
  [`docs/prototype/wireframes.pdf`](./prototype/wireframes.pdf)

## Starting point and tool

The screens were designed in Figma from the low-fi wireframes and the domain model. No UI kit
was imported. Every screen follows the domain rules (field names from the migrations, the three
daily log states, the four incident statuses, AR3 KPIs only) and was checked field by field
against the model. The `Components` page holds Figma components with variants (component sets)
built from the elements the screens repeat.

## Layout: why a left sidebar and a parent-first structure

| Decision | Why | Rejected alternative |
|---|---|---|
| Persistent **left sidebar** (Sites, Incidents, Assisted reporting, Compliance; Admin: Users, Crews) with the user, role and language switcher at the bottom | Four to six top-level areas fit vertically and stay visible on a 1440 screen; the role is always visible, which matters because every role sees different actions | Top navigation bar: runs out of width once the Croatian labels ("Potpomognuto izvješćivanje") and the admin items are added |
| **Site is the entry point**; a site detail has tabs Overview / Daily logs / Incidents / Compliance | Mirrors the aggregate: `Site 1─* DailyLog 1─* WorkEntry`, `Site 1─* Incident`. Breadcrumbs (`Sites / Riverside Tower / DL-…`) show where a record belongs | Flat "all daily logs" list across sites: loses the site context the Site Manager works in |
| **One form for the whole daily log** (header + work entries + nested crew rows) | The examiner checks parent-child CRUD on screens; editing a log in one place matches one `@Transactional` save and one optimistic-lock version | One page per work entry: more round trips, and a half-saved log on a construction site is worse than a longer form |
| **Detail page owns the workflow actions** (Sign off, Request reopen, Approve/Reject, Start review, Close) | Actions depend on status and role; keeping them on the detail page makes the state machine visible and easy to hide with `sec:authorize` | Inline actions in list rows: too easy to sign off the wrong log |
| **Modal** only for short focused tasks (reopen reason, corrective action) | One field or three; the context behind stays visible | Separate pages: lose the record the user is correcting |
| **Two-column AI screen**: note on the left, draft on the right, with a permanent "Needs supervisor signature" banner | The user compares the source text with each proposed field before signing; the banner states that nothing is saved without a supervisor | Wizard with hidden source text: encourages accepting the draft without reading the note |

## Visual language

### Palette (design tokens)

The tokens below are the values measured in the exported prototype; they become CSS variables in
`static/css/app.css` with the same names.

| Token | Value | Use |
|---|---|---|
| `--color-accent` | `#C1410C` | Primary button, active nav marker, links on buttons — safety orange, readable with white text |
| `--color-accent-text` | `#9A3412` | Orange text on light backgrounds (breadcrumbs, links) |
| `--color-danger` | `#B91C1C` | Destructive button (delete, reject) |
| `--color-sidebar` | `#1C1816` | Sidebar and mobile header background (warm near-black) |
| `--color-bg` | `#F4F4F4` | Page background |
| `--color-surface` | `#FFFFFF` | Cards, tables, inputs |
| `--color-field` | `#FBFBFB` | Input, select and textarea background |
| `--color-text` | `#16211D` | Headings |
| `--color-text-body` | `#21312B` | Body text and strong table cells |
| `--color-text-field` | `#283633` | Value typed into a field |
| `--color-text-label` | `#4F605B` | Field labels and crew-row column labels |
| `--color-text-muted` | `#54625D` | Secondary text and table cells |
| `--color-text-eyebrow` | `#5D6B67` | Uppercase eyebrow labels and table headers (implementation value, see the contrast check) |
| `--color-placeholder` | `#677572` | Placeholders, including `dd/mm/yyyy` and `--:--` |
| `--color-success-text` | `#167059` | "+ Add another crew" and other additive links |
| `--color-error` | `#991B1B` | Validation messages, error borders |

Orange was chosen because it is the colour of safety signage and high-visibility clothing on
construction sites; it is used sparingly (one primary action per screen) so it keeps meaning
"do this". Status information never relies on colour alone: chips carry a text label and a dot,
flash messages an icon (✓ ! i) and a title.

### Typography and spacing

The prototype uses one typeface, **Manrope** (a geometric sans-serif, free on Google Fonts, with
the Latin Extended glyphs Croatian needs: č ć đ š ž), for everything, with uppercase letter-spaced "eyebrow" labels (`DAILY LOG ·
DL-…`, `LOG OVERVIEW`) above headings and large headings for the record being viewed (the date
of a daily log, the incident title). The prototype frames use a small type scale (body 10–12 px
at 1440); the implementation raises it to a 14 px base and 12 px minimum (chips, captions) for
readability on site tablets, keeping the same hierarchy. Spacing follows a 4 px grid (`--space-1`
= 4 px … `--space-6` = 32 px).

Column labels inside the crew assignment rows (Crew, Hours, Workers, Task) are sentence-case
semibold labels, the same style as every other field label, rather than tiny uppercase captions:
they are form labels, and on a phone they are the only thing that tells the fields apart. Uppercase
letter-spaced text is kept for eyebrows, table headers and chips.

## Components and variants

The `Components` page holds the reusable set (component sets drawn with the dashed purple
outline in Figma), in eight numbered sections. Each one maps to a Thymeleaf fragment in
`templates/fragments/`. The page holds **25 components**, and the library behind them defines
68 primitive colours, 80 semantic colour tokens (`color/bg/*`, `color/text/*`, `color/border/*`,
`color/status/<tone>/*`, `color/feedback/*`), 23 dimension tokens (spacing `space/*` and radii),
17 text styles in Manrope and 4 effect styles (primary button shadow, error ring, modal shadow,
focus ring). Every colour in a component is bound to a token and every text uses a text style;
composite components (chips, table, crew block, modal) are built from instances of the base
ones. States that the screens do not show (Focus, Disabled, switch Off, checked checkbox) are
added to the components for hand-off and marked as such in their description. Every component with text (button, form controls, table row, status
chips, flash messages, crew assignment row) uses **auto layout**: the button is a horizontal
auto-layout frame with 16 px side padding and a 7 px gap, sized to *hug* its label, so a longer
Croatian label widens the button instead of overflowing it. Icons are fixed-size vectors.

| Section | Component | Variants | Fragment |
|---|---|---|---|
| 00 Icons | Chevron, calendar, clock | — (used by select, date and time controls) | `icon` (sprite `static/img/icons.svg`) |
| 01 Actions | Button | primary / secondary / danger × default / hover / disabled | `button` |
| 02 Form controls | Text input, select, date input, textarea | default (placeholder) / filled / error (message below) / focused / disabled | `input` (`textField`, `selectField`, `enumSelectField`, `textareaField`) |
| 02 Form controls | Checkbox | checked / unchecked | `input` (`checkboxField`) |
| 03 Data table | Header cell, body cell, row | cell: muted / strong / accent (record link) / chip; row default and hover | `table-row` |
| 04 Status chips | Chip | 12 colour variants (neutral, teal, green, amber, blue, yellow, orange, red, cyan, grey, lavender, purple) | `chip` |
| 04 Status chips | Chip families | Daily log status, Incident status, Corrective action status, Severity, User status, User role, Site status, Assisted report status | `chip` (`status(family, value)`) |
| 05 Feedback | Flash message | success / info / error, dismissible | `flash` |
| 06 Crew assignment row | Cell, row, crew group | cell: input / select; row with remove "×"; group with column labels and "+ Add another crew" | daily log form (`fragments/crew-row`), built from `input` + `button` |
| 07 Toggles and modal | Toggle | on / off (user and crew Active) | `toggle` |
| 07 Toggles and modal | Modal | one instance (corrective action); its error state is drawn on the screens (pp. 7 and 21) | `modal` |
| Screens | Sidebar navigation, user menu, notification bell and panel | used on every desktop screen | `navbar`, `notifications` |

The second revision turned several one-off drawings into real variants: the date input and the
textarea now have the same five states as the text input, the button set gained an explicit hover
state, and the chips are one component with colour variants instead of separate drawings per
family, which is also how the CSS is organised (`.chip--<family>-<value>` mapped to a colour).

## Accessibility: WCAG AA contrast check

Ratios measured on the exported prototype (text colour against its own background, WCAG 2.x
relative luminance; colours sampled from the export and rounded to the palette value). Target: **4.5:1** for normal text, 3:1 for large text (≥ 24 px, or ≥ 18.66 px
bold). Every chip family uses a dark text on a light tint of the same hue, so the label is the
information and the colour only reinforces it.

| Element | Text | Background | Ratio | Result |
|---|---|---|---|---|
| Primary button | `#FFFFFF` | `#C1410C` | 5.21 | Pass |
| Danger button | `#FFFFFF` | `#B91C1C` | 6.52 | Pass |
| Secondary button | `#282423` | `#FFFFFF` | 15.36 | Pass |
| Chip Draft | `#4F605B` | `#F2F6F4` | 6.10 | Pass |
| Chip Signed off (daily log), Active | `#167059` | `#E8F6F2` | 5.40 | Pass |
| Chip Signed off (incident) / Done | `#14532D` | `#DCFCE7` | 8.34 | Pass |
| Chip Reopened | `#9C5918` | `#FFF6E6` | 5.08 | Pass |
| Chip High | `#9A3412` | `#FFEDD5` | 6.37 | Pass |
| Chip Reported / Open / Site Manager | `#1E3A8A` | `#DBEAFE` | 8.46 | Pass |
| Chip Under review / Medium / Safety Supervisor | `#713F12` | `#FEF3C7` | 7.76 | Pass |
| Chip Closed / Inactive | `#3F3F46` | `#E4E4E7` | 8.23 | Pass |
| Chip Overdue / Critical | `#7F1D1D` | `#FEE2E2` | 8.29 | Pass |
| Chip Low | `#164E63` | `#CFFAFE` | 8.20 | Pass |
| Chip Admin | `#581C87` | `#F3E8FF` | 9.25 | Pass |
| Chip AI draft | `#5E4BAA` | `#F2EFFF` | 6.06 | Pass |
| Flash success title | `#14532D` | `#F0FDF4` | 8.81 | Pass |
| Flash info title | `#1E3A8A` | `#EFF6FF` | 9.56 | Pass |
| Flash error title | `#7F1D1D` | `#FEF2F2` | 9.26 | Pass |
| Validation message | `#991B1B` | `#FFFFFF` | 8.34 | Pass |
| Breadcrumb link / record link in tables | `#9A3412` | `#F4F4F4` / `#FFFFFF` | 6.65 / 7.31 | Pass |
| Heading | `#16211D` | `#F4F4F4` | 15.04 | Pass |
| Field value | `#283633` | `#FBFBFB` | 12.18 | Pass |
| Field label | `#4F605B` | `#FFFFFF` | 6.65 | Pass (revision 1: `#678077`, 4.26) |
| Placeholder (incl. `dd/mm/yyyy`) | `#677572` | `#FBFBFB` | 4.65 | Pass (revision 1: `#929997`, 2.81) |
| Table cell (muted) | `#54625D` | `#FFFFFF` | 6.40 | Pass |
| Table header | `#64726E` | `#F6F9F8` | 4.75 | Pass |
| "+ Add another crew" | `#167059` | `#FFFFFF` | 6.01 | Pass |
| Sidebar item | `#A8BCB6` | `#1C1816` | 8.84 | Pass |
| Sidebar company name | `#85A099` | `#1C1816` | 6.28 | Pass |
| Sidebar section label | `#6E8A83` | `#1C1816` | 4.72 | Pass |
| Page lead text (prototype) | `#70807C` | `#F4F4F4` | 3.77 | **Fail** → `#54625D` = 5.82 |
| Card subtitle (prototype) | `#7B8985` | `#FFFFFF` | 3.65 | **Fail** → `#54625D` = 6.40 |
| Eyebrow label (prototype) | `#678077` | `#F4F4F4` | 3.87 | **Fail** → `#5D6B67` = 5.07 |
| Record code next to the eyebrow (prototype) | `#899591` | `#F4F4F4` | 2.82 | **Fail** → `#5D6B67` = 5.07 |
| Modal subtitle (prototype) | `#70807C` | `#FFFFFF` | 4.14 | **Fail** → `#54625D` = 6.40 |
| Disabled button | `#77706B` | `#E6E4E4` | 3.84 | Exempt (inactive control) |

Revision 2 fixed the two failures that matter most while filling in a form — field labels and
placeholders now pass in Figma — and darkened the sidebar, field values and table text. What still
fails in the prototype is secondary text (page leads, card subtitles, eyebrows, the modal
subtitle): the implementation does not copy those greys and uses the two muted tokens above instead.

Severity is the one place where colour is semantically loaded. The four severity chips use four
distinct hues (cyan, yellow, orange, red) so they can be told apart, and each still has its text
label, so the scale also works for colour-blind users and in greyscale print.

Other accessibility choices: visible focus state on inputs (orange border, see the input
variants), error messages placed under the field and repeated in a summary flash at the top of
the form, buttons and links with text (no icon-only actions except the remove "×", which gets an
`aria-label`), and the language set on `<html lang>` from the active locale.

## Croatian labels

The interface ships in English and Croatian, and Croatian labels are typically 20–40 % longer
("Save changes" → "Spremi promjene", "Worker count" → "Broj radnika", "End date of corrective
action" → "Datum završetka korektivne radnje"). The component set is built for that: buttons hug their label, form labels wrap above the control instead of truncating, and
crew-row columns have a minimum width rather than a fixed one. No text is placed in fixed-width
boxes, so the CSS uses `min-width`, wrapping and flex/grid instead of fixed widths.

**i18n audit.** Every screen was captured with Playwright at 390 and 1440 px in both languages,
with an automatic check for horizontal page scroll and for buttons, chips, tabs, table headers and
labels whose text is wider than their box: no overflow in either language. One deviation from the
prototype came out of it: in the mobile daily-log card the status chip sat in a fixed column next to
the date, so the longest Croatian status ("Ponovno otvoren") squeezed "28. 10. 2026." onto two
lines. The card row now wraps (flex-wrap): the date never breaks, and a chip that does not fit
moves under it, right-aligned. English and short Croatian statuses stay on one line, as drawn.
The Croatian role name of the Safety Supervisor is now "Voditelj zaštite na radu" everywhere (the
AI screens already used it; the rest said "Nadzornik sigurnosti").

## Mobile (390 px)

Site Managers fill daily logs on the site, often on a phone. The mobile frames cover the list and
the form required by the assignment, plus login and the sites list:

- the sidebar becomes a **bottom tab bar** (Sites, Incidents, Assist, Reports) and a dark header
  with a back arrow;
- the daily log **table becomes stacked cards** (date block, weather, entries, author, status chip)
  with status filter pills;
- the **form is one column**; each crew assignment row stacks its fields (Crew, then Hours worked
  and Worker count side by side, then Task) and the **Save button is sticky** at the bottom with
  the work entry count.

In CSS this is one breakpoint (`max-width: 640px`); the templates are the same at both widths.

## Layout by role

Actions the current user cannot perform are **not shown** (implemented with `sec:authorize` and
service checks, never only in the UI):

| Role | Sees |
|---|---|
| Site Manager | New daily log, Edit / Sign off on Draft and Reopened logs of own sites, Request reopen on signed-off logs, Report incident, Assisted reporting (write note, then *Discard · Save draft · Send to supervisor* on the own unsent draft), *Mark as done* on actions assigned to them |
| Safety Supervisor | Approve / Reject on a pending reopen, Sign off for High/Critical incidents, *Reject · Save draft · Sign and create incident* on an AI draft the site manager has sent, corrective actions |
| Inspector | Read-only screens and the Compliance report; no action buttons |
| Admin | Extra sidebar group *Admin* with Users and Crews; New site / Site settings |

The incident detail states the rule in the interface ("Sign off is available to Safety
Supervisors only") and the AI screen keeps the "Needs supervisor signature" banner on every sent
draft (an unsent one shows "With the site manager"), because AI output never becomes an incident
without a supervisor's review and signature.

## States covered

| State | Where |
|---|---|
| List with data | Site daily logs (p. 31), incidents (p. 15), users (p. 36), crews (p. 40), sites (p. 28) |
| Empty | Notifications panel "You're all caught up" (p. 44); daily logs list empty state "No daily logs yet" (p. 31b) |
| Loading | AI screen "Analysing note…" with the button disabled (p. 23) |
| Error | Form validation errors (pp. 3, 18, 21, 39, 42), reopen reason required (p. 7), assistant unavailable with manual fallback (p. 26), AI field not extracted (p. 25) |
| Locked | Signed-off daily log, read-only with "Request reopen" as the only action (p. 5) |
| Workflow | Daily log Draft (p. 10), reopen pending (p. 8), Reopened with reason and approver (p. 9) |

### Validation messages

The texts in the prototype are the real messages; they are copied unchanged into
`messages.properties` (and translated in `messages_hr.properties`):

`Date is required` · `A reason is required to reopen a signed-off log` ·
`Title is required` · `Occurrence date and time are required` · `Description is required` ·
`Root cause is required` · `Enter witnesses or "None"` · `Enter treatment or "None"` ·
`Select Yes or No` · `Action is required` · `Due date cannot be in the past` ·
`Email is already used` · `Name is already used` · `Hours worked must be between 0 and 24`
(from the brief; to be drawn on a crew row).

They live under `validation.*` keys (for example `validation.dailyLog.date.required`); the form
summaries drawn on the screens ("Daily log could not be saved — Complete the date and at least one
work entry.") live under `*.form.error.*`.

## What changed from the wireframes

| Wireframes (low-fi, rev. 3) | High fidelity | Reason |
|---|---|---|
| Greyscale boxes, one frame per screen with a "frame variant" bar | Every state is its own frame (46 exported pages) | States must be exportable and clickable; the bar hid Draft, Reopened and the modal error |
| Sidebar listed the wireframe screens 01–09 | Real app navigation, Admin group, user menu with EN / HR and Log out | Navigation becomes the implemented layout |
| Site detail with three tabs | Overview tab with the four KPI cards plus Daily logs / Incidents / Compliance tabs | Site Manager lands on what needs attention (awaiting sign-off, open incidents) |
| AI review panel empty ("No analysis yet") | Idle, loading, populated, needs-manual-input and unavailable states | The AI call can be slow or fail; each outcome needs a screen |
| Incident form only (Low) | Low, High with investigation fields, High with errors, incident detail with corrective actions and a corrective action modal | AR2 (severity workflow) and the corrective action child list |
| No profile, admin or notification screens | My profile, Users, Crews, Site form, notifications panel | Users are created by the Admin (no self-registration); scheduled jobs surface as in-app notifications |
| Compliance KPI caption "14 of 17 incidents" | Counts corrective actions | % closed on time is about actions, not incidents |

## Out of scope (deliberately not designed)

- **No self-registration and no "forgot password"**: there is no e-mail in the system; the Admin
  creates users with an initial password and users change it in My profile.
- **No e-mail notifications** and **no global search**: notifications are in-app (bell, panel and
  list); the sites list has its own filter.
- **No site status field and no safety supervisor per site**: a site is `code`, `name`, `address`,
  an optional `description`, `start_date`, optional `end_date` (a site with an end date shows as
  *Finished*) and its Site Manager.
- **No temperature, no shift supervisor, no priority, no incident location**: the domain model
  prevails (decided in the wireframe review).

## Design evolution: revision 2

A second pass over the screens (7 Nov 2026) kept every layout and the 46-page structure and
changed the details that matter on a site tablet:

| Area | Change | Pages |
|---|---|---|
| Text palette | Darker greys everywhere: field values `#283633`, labels `#4F605B`, placeholders `#677572`, table text `#54625D`, sidebar items `#A8BCB6`, active sidebar item white | all |
| Date and time fields | Date inputs show the `dd/mm/yyyy` placeholder with a calendar icon, time inputs `--:--` with a clock icon | 2, 3, 9, 14, 16–18, 20–21, 30, 34 |
| Crew rows | Column labels Crew / Hours / Workers / Task became normal field labels (larger, sentence case) | 2, 3, 9 |
| Log summary | The work entry count matches the entries on the form | 2, 3 |
| Notifications | The open bell is highlighted and each notification type has its own colour marker | 43, 44 |
| Mobile | Stronger text and the same date/time controls | 11–14 |
| Components | Icons section; hover state on buttons; five states for every form control; checkbox; chip as one component with 12 colour variants and four new families (User status, User role, Site status, Assisted report status); crew row split into cells, row and group; single modal instance | 45 |

## From prototype to implementation

Design and model evolved together. The high-fidelity review compared every frame with the migrations and
corrected the prototype in Figma (login without password recovery, site fields, site cards without
a progress figure, daily log timeline and weather values, profile fields, AI panel, compliance
caption), so the screens and the model now describe the same system. The influence also went the
other way:

**The prototype changed the model**

- **Site description**: the site form showed a description and it was worth keeping, so
  `site.description` (optional) was added to the schema.
- **In-app notifications**: the bell drawn in the top bar became a real feature — a
  `notification` table filled by the scheduled jobs and by workflow events, shown in the panel.

**The implementation refines the prototype**

| Topic | Prototype | Implementation | Reason |
|---|---|---|---|
| Navigation by role | Every frame shows the full sidebar, including the *Admin* group | The *Admin* group and admin actions are rendered only for the Admin (`sec:authorize`) | Each frame shows one screen; the template adapts to the signed-in role |
| Workflow actions | Incident detail shows Start review, Sign off and Close together | Only the next valid action for the status and role; *Sign off* disabled while AR2 fields are missing, with the list of missing fields | Actions follow the severity workflow (AR2) |
| Investigation section | Appears only when the severity is High | Always in the form: optional (grey) for Low / Medium, required (amber, `*`) for High / Critical; rendered by the server, switched live by a small script | The form works without JavaScript and a severity change never hides typed data |
| Corrective action | Modal over the incident detail | Own page with the modal's card | Needs the assignee list and shows its errors after the POST without JavaScript |
| Reopened log | Crew rows become inline inputs with *Save changes* | The usual *Edit log* form and per-row controls | One form = one optimistic-lock version and one audited revision |
| Daily log *Activity* card | Created / Signed off / Reopen requested / approved | *Reopen requests* card + a separate *Revision history* page (Envers before / after) | The full audit trail (AR1) needs more room than a side card |
| Incident list | KPI strip, search, site filter | Status and severity filters; KPIs in the compliance report | AR2 questions: what is open, what is serious |
| Change password | My profile shows the account fields | A *Change password* section is added to the profile | Users created by the Admin must replace their initial password |
| Contrast | Labels and placeholders pass since revision 2; page leads, card subtitles and eyebrows still use light greys (2.8–4.1:1) | All secondary text uses `#54625D` (5.8–6.4:1) or `#5D6B67` (≥ 5.07:1) | WCAG AA — see [contrast check](#accessibility-wcag-aa-contrast-check) |
| Date and time inputs | Drawn as text fields with `dd/mm/yyyy` / `--:--` and an icon | Native `type="date"` / `type="time"`: the browser shows the format and picker of the user's locale | Right keyboard and picker on phones; the value is sent as ISO and bound to `LocalDate` / `LocalTime` |
| Type size | 10–12 px body text at 1440 | 14 px base, 12 px minimum | Readability on site tablets |
| Data | Illustrative sites and people ("Riverside Tower") | Seed data (ZG-01 Lanište, ZG-02 Radnička, ST-01 Hotel Žnjan) | The demo runs on the real seed |

These rows are repeated, per screen, in the Figma frame → template table in the README.

## Screen index

PDF page → prototype frame → Thymeleaf template. The full mapping, with the implementation notes
per screen, is the Figma frame → template table in the README.

| Page | Frame | Template |
|---|---|---|
| 1 | Access – Login | `auth/login.html` |
| 2–3 | Daily logs – New daily log form, validation errors | `dailylog/form.html` |
| 4 | Site overview with "Daily log saved" flash | `site/detail.html` + `fragments/flash` |
| 5, 8–10 | Daily log detail – Signed off, reopen pending, Reopened, Draft | `dailylog/detail.html` (+ `dailylog/history.html`, `dailylog/reopen-requests.html`, no frame) |
| 6–7 | Request reopen modal, with error | `fragments/modal :: modalIcon` in `dailylog/detail.html` |
| 11–14 | Mobile 390 – login, sites, daily logs cards, daily log form | same templates, responsive CSS |
| 15 | Incidents list | `incident/list.html` |
| 16–18 | Report incident – Low, High, High with errors | `incident/form.html` |
| 19–21 | Incident detail, corrective action modal, with errors | `incident/detail.html`, `correctiveaction/form.html` |
| 22–26 | Assisted reporting – idle, loading, populated, manual input, unavailable | `ai/shift-note.html` (see [Assisted reporting](#assisted-reporting-frames-2226)) |
| — | Incident drafts (review queue, no frame) | `ai/drafts.html` |
| 27, 33 | Compliance report (global and site tab; frame 33 is PDF page 34) | `report/compliance.html` (see [Compliance report](#compliance-report-frames-27-and-33)) |
| 28 | Sites list | `site/list.html` |
| 29, 31, 31b | Site detail – overview, daily logs (with data and empty) | `site/detail.html` |
| 32 | Site detail – incidents | `incident/list.html` (site's list with the site tabs) |
| 30, 34 | Site settings, New site | `site/form.html` |
| 35 | My profile | `user/profile.html` |
| 36–39 | Users list, detail, form, form error | `user/list.html`, `user/form.html` (detail and edit on one page) |
| 40–42 | Crews list, form, form error | `crew/list.html`, `crew/form.html` |
| 43–44 | Notifications panel, empty | `fragments/notifications` |
| 45 | Component set | `fragments/*`, `static/css/app.css`, `static/img/icons.svg` |

## Assisted reporting (frames 22–26)

The AI screen keeps the frames' structure: the *Human review required* banner, step 1 (the note)
on the left, step 2 (the draft) on the right, the amber *Needs supervisor signature* notice above
*Reject · Save draft · Sign and create incident*. What the model proposed is drawn in its own
lavender **AI suggestion** box (the colour of the *AI draft* chip) with the model's rationale, so a
suggestion never looks like a signed record; the incident fields the signature creates (title,
time, description, daily log) and the investigation sit outside the box in the normal form style.

| Frame (PDF page) | Template | Deviation from the frame and reason |
|---|---|---|
| 22 Shift note – idle | `ai/shift-note.html` (`GET /assisted-reporting`) | Adds the **Site** select to step 1: a note belongs to one of the manager's sites, and the draft is created before any review. The line "Your note is processed securely within this workspace" is replaced by the daily AI usage ("17 of 20 AI drafts left today", with a bar) and an honest privacy line (the note *is* sent to the AI provider). When the daily cap is used up, an amber notice explains it and *Analyse note* is disabled. The *×* on the banner is removed: the review rule must stay visible. Other roles see the page without the form and a link to the drafts. |
| 23 Shift note – loading | `ai/shift-note.html` + `static/js/app.js` | Same spinner, *Analysing note…* text and skeleton lines. They are in the page from the start and shown when `app.js` sets `aria-busy` on the button and the panel (`data-loading-form`, `data-loading-target`); the button is disabled so the note is not analysed twice. Without JavaScript the form simply submits and the server answers when the model did. |
| 24 AI draft review – populated | `ai/shift-note.html` (`GET /assisted-reporting/drafts/{id}`) | A draft has its own URL (it is stored before review, it is the link in the supervisor's notification). Step 1 shows the note read-only, as written. **Since 14 Dec 2026 (V14) the draft has two editable states, not drawn in the prototype:** while `MANAGER_REVIEW` the editable panel is rendered **only for the Site Manager of the site**, with *Discard · Save draft · Send to supervisor* and a "Not sent yet" notice; once sent, **only for the Safety Supervisor**, pre-filled with what the manager sent, with *Reject · Save draft · Sign and create incident* and "Sent by … on …". Everyone else sees the values read-only ("With the site manager" or "Waiting for a safety supervisor to review it"). Under each AI value a line "Changed to: …" appears when a person changed it, so the AI's original stays visible. The severity select has the severity guide next to it. *Edit* became *Save draft* (the fields are always editable). The panel adds what the signature needs: *Incident to create* (title and description pre-filled from the note, time = when the note was written, optional daily log) and the incident form's **Investigation** section, required (amber) for High / Critical as in frames 17–18. *Site* is read-only: a draft cannot move to another site. *Reject* is a separate form (`form="draft-reject-form"`) shown in the same button row. On desktop the note stays in view (sticky) while the supervisor checks each field against it. |
| 25 AI draft review – needs manual input | `ai/shift-note.html` | Same "The assistant could not extract this field" under each field the model did not give (severity, category, immediate action), plus an info banner with the reason (incomplete answer, unknown crew, no incident found…). *Sign and create incident* is **not** disabled: the server validates the whole form at once and shows every missing field, which also works without JavaScript. |
| 26 Assistant unavailable – manual fallback | `ai/shift-note.html` | Same red state, reason (unavailable, rate limited, timeout) and *Open the manual incident form →*, the link only for the manager of the draft's site while the draft is not sent (the only role that may report an incident there). Since V14 the draft is stored as `MANAGER_REVIEW` with the reason: the site manager fills in the empty form from the note and sends it, or discards it and uses the manual form. |
| — Accepted / rejected / discarded draft (no frame) | `ai/shift-note.html` | Success notice "Incident created" with the reviewer, time and *Open the incident*; neutral notice for a rejected draft, and for a draft the site manager discarded ("It was never sent to a safety supervisor"). The values stay read-only under *Reviewed proposal*. No review panel for anyone. |
| — Incident drafts (no frame) | `ai/drafts.html` (`GET /assisted-reporting/drafts`) | Built from the incidents list (frame 15): excerpt of the note with site and author, written, proposed severity, category, status chips (grey for *With site manager* and *Discarded*); the whole row is the link; without a filter it is the caller's queue (the Site Manager's unsent drafts on his sites; for every other role the drafts sent for review), with a status filter; empty state; cards below 640 px. *Assisted reporting* in the menu opens it for every role except the Site Manager (who gets the shift note form, with a link to his drafts). |

Contrast of the new pairs (WCAG AA, same method as above): AI suggestion title `#5E4BAA` on
`#FBFAFF` 6.60:1 and rationale label on `#F2EFFF` 6.06:1; hint `#54625D` on `#FBFAFF` 6.16:1;
"could not extract" `#991B1B` on `#FBFAFF` 8.00:1; signature notice title `#8A4B0F` on `#FFF8EC`
6.43:1 and text `#54625D` 6.06:1. The amber left border (`#D97706`, 3.19:1) is a non-text
element (3:1 required).

## Compliance report (frames 27 and 33)

One template for both frames: `/reports/compliance` (sidebar *Compliance*, every site or one site
through the *Site* select) and `/sites/{id}/compliance` (the site's *Compliance* tab, which repeats
the site header and tab bar). Every role reads it; the page has no action buttons. The filter is a
GET form, so a report can be bookmarked and the pager and segments keep the period.

| Frame (PDF page) | Template | Deviation from the frame and reason |
|---|---|---|
| 27 Compliance report (p. 27) | `report/compliance.html` (`GET /reports/compliance`) | Same header, filter card (Site, From, To, *Apply filters*), four KPI cards (severity bars, categories, corrective actions Open / Done / Overdue, *Closed on time* with "5 of 6 actions" and the purple bar) and the corrective action table with *All / Open / Done / Overdue* segments. **Added:** the applied period under the filter ("1 Oct 2026 – 15 Nov 2026 (46 days)"), because empty dates mean the last 30 days; an *Incidents by status* strip (AR2 workflow); a **Daily logs** card (expected working days, logs recorded, signed off, awaiting sign-off, corrected after sign-off, days without a log) with a per-site table and an *All sites* total, because AR3 is also about log compliance and the frame draws none of it; the site code under the incident on the global page; "Closed 30 Oct 2026, on time / late" under a *Done* chip; a pager. **Changed:** the incident is shown as `INC-{id} · title` (there is no incident number column); severity bars show the share of the period's incidents (count / total), the number beside the bar is the value and the bar is decorative. **Export report** downloads the JSON of the existing REST endpoint `GET /api/v1/reports/compliance` with the same applied filter (`download="compliance-report-…json"`, labelled *JSON*): same service and figures, the browser session authenticates the call, and no new export endpoint is invented; a CSV or PDF export is not built. Empty dates of the frame (dd/mm/yyyy) are filled with the applied period. |
| 33 Site detail – compliance (p. 34) | `report/compliance.html` (`GET /sites/{id}/compliance`) | Same breadcrumbs, `ST-01 · Safety intelligence` eyebrow, tab bar with *Compliance* current and filter without *Site*. The tab counts of the frame ("Daily logs 18", "Incidents 3") were first left out (one more query per page); since week 16 the shared tab bar (`fragments/site-tabs.html`) shows the site's **total** daily logs and incidents on every site page, because the overview and the incident list had shown different numbers (see [Week 16](#week-16-additions-after-the-prototype)). The Daily logs card shows the site's figures without the per-site table (it would be one row). The export carries `siteId`. |
| — Invalid period (no frame) | `report/compliance.html` | "To must be on or after From" / "The period can be at most one year (366 days)" on the date field (`aria-invalid`, `aria-describedby`) and an error summary (*Check the period*) below the filter; no figures and no export while the period is invalid. |
| — Empty period (no frame) | `report/compliance.html` | Each card keeps its place and says why it is empty: "No incidents in this period.", "No action closed yet" with "–" instead of a percentage, "No site was active in this period.", "No corrective actions match this filter." |
| — 390 px (no frame) | `report/compliance.html` + `app.css` (compliance report block) | Filter fields and *Apply filters* in one column, KPI cards stacked, the daily log figures in a 2 × 2 grid, segments in a 2 × 2 grid, both tables as stacked cards (`table--stack`). No horizontal scroll at 390 px (checked in Chromium). |

Contrast of the new pairs (WCAG AA): active segment white on `#167059` 6.01:1, inactive segment
`#54625D` on `#FBFBFB` 6.2:1; alert figures (overdue, days without log) `#991B1B` on white 8.3:1;
bar labels `#21312B` on white 13.9:1. The orange severity bars and the purple progress line are
non-text and decorative: the value is always printed next to them.

## Week 16 additions after the prototype

End-to-end testing in week 16 (14–15 Dec 2026) led to four interface elements that the Figma
prototype does not draw. Each is built from existing components and tokens; no new colour was
added.

| Element | Template | Why | Built from |
|---|---|---|---|
| **Draft review form for the site manager** (`MANAGER_REVIEW`) | `ai/shift-note.html` | The manager who was on site completes the incident and the AR2 fields before a supervisor sees the draft ([ADR-0002 amendment](./adr/0002-ai-integration.md#amendment-2026-12-14-site-manager-reviews-the-draft-first)). | The supervisor's review panel of frame 24 with other buttons (*Discard · Save draft · Send to supervisor*) and a "Not sent yet" notice; "Changed to: …" under an AI value a person changed (amber text, the colour of the amber chip). |
| **Shared site tab bar with totals** | `fragments/site-tabs.html` in `site/detail.html`, `incident/list.html`, `report/compliance.html` | The overview counted the logs of the current page and the incident list counted the filtered incidents, so the same site showed different numbers on different tabs; the delete-site modal used the same wrong numbers. Now two `count` queries (`SiteService.tabCounts`) give the totals everywhere. | The tab bar of frames 29–33, with the counts the frames draw. |
| **Completion note modal** (*Mark as done*) | `incident/detail.html` (`fragments/modal :: modalIcon`) | A corrective action marked done must say what was done; the note is shown under the action, in the API and in the compliance report. | The Modal component (as the reopen request of frames 6–7): required textarea, error under the field after an invalid POST, the modal re-opened by the server so it works without JavaScript. |
| **Severity guide** | `fragments/severity-guide.html` in `incident/form.html` and the draft form | People chose severities inconsistently; the guide shows what `LOW` … `CRITICAL` mean and "when unsure, choose the higher one", the same definitions the AI prompt uses. | A muted card next to the select (eyebrow title, definition list). |

Contrast of the new pairs (WCAG AA, same method as above): severity guide title `#5D6B67` on
`#F6F9F8` 5.27:1, definitions `#21312B` on `#F6F9F8` 12.88:1; "Changed to: …" `#9C5918` on the AI
suggestion background `#FBFAFF` 5.24:1; "Sent by …" `#4F605B` 6.65:1 on white (6.41:1 on `#FBFAFF`); grey chip
(*With site manager*, *Discarded*) `#3F3F46` on `#E4E4E7` 8.23:1; completion note `#54625D` on white
6.40:1.

## Clickable flow

Presentation mode starts at **Flow 1 – Sites** on the Sites list
([open the prototype](https://www.figma.com/proto/OdFchbgQXPWVLw115Wc3iz/SiteLog?node-id=49-74&starting-point-node-id=49%3A74)).
All interactions are *On click → Navigate to* (407 in total, none pointing to a missing frame).

- **Global navigation, on every desktop screen:** the sidebar (Sites, Incidents, Assisted
  reporting, Compliance, Users, Crews), the avatar (My profile) and the bell (notifications panel).
- **Breadcrumbs and Cancel / × buttons** return to the previous list or detail.
- **Main path, the daily log CRUD:** Sites list → site card → **Site detail** → *New daily log* →
  **Daily log form** → *Save daily log* → **form with validation errors** → *Save daily log* →
  **Daily log saved** (success flash).
- **Other five-screen paths:** Sites list → site card → **Site detail** → *Incidents* tab →
  *Report incident* → **Incident form (High)**; and Sites list → **Site detail** → *View all logs*
  → **Daily logs tab** → a row → **Daily log detail (reopen pending)**.
- **Other branches:** New site and Site settings (save or cancel back to the list), New daily log
  from the site tabs, the incident detail from the incidents tab, and My profile → Log out → Login.

The other buttons that would change state (Sign in, Sign off, Request reopen,
Analyse note, Report incident, New user / New crew) are not wired: their result screens are
separate frames in the same section, shown in order in `docs/prototype.pdf`. The mobile frames
are static.
