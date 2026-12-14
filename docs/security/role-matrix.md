# Role matrix

Every account has exactly one role. What a role may do is stored in the `role_permissions` table
(migrations `V3__role_permissions.sql` and `V4__discharge_cases.sql`), and the API reads it from there; the React app only uses
it to decide which links to show. `RoleMatrixDocTest` fails the build if the table below and the
migration disagree.

## Scopes

| Scope | Meaning |
|---|---|
| `unit` | Only cases in a care unit where the account has an **active membership** and where it is **on the case's care team** (coordinator or reviewer of the case). Unit membership alone is not enough. |
| `own_case` | Only the case the portal account is linked to (patients and caregivers). |
| `global` | Instance-wide administration. A global permission never opens case content. |

## Permissions

<!-- role-matrix:start -->
| Role | Permission | Scope |
|---|---|---|
| coordinator | case.read | unit |
| coordinator | case.create | unit |
| coordinator | case.update | unit |
| coordinator | document.upload | unit |
| coordinator | document.read | unit |
| coordinator | proposal.request | unit |
| coordinator | task.edit | unit |
| coordinator | task.assign | unit |
| coordinator | summary.request | unit |
| coordinator | report.read | unit |
| coordinator | audit.read | unit |
| reviewer | case.read | unit |
| reviewer | document.read | unit |
| reviewer | proposal.review | unit |
| reviewer | plan.publish | unit |
| reviewer | summary.review | unit |
| reviewer | report.read | unit |
| reviewer | audit.read | unit |
| patient | plan.read_published | own_case |
| caregiver | plan.read_published | own_case |
| admin | user.manage | global |
| admin | unit.manage | global |
| admin | audit.read | global |
<!-- role-matrix:end -->

What is deliberately missing:

- Coordinators cannot `proposal.review` or `plan.publish`: whoever writes a plan does not approve it.
  They can ask a model to read a note (`proposal.request`), but its proposals wait for a reviewer.
- Reviewers cannot `case.create`, `case.update`, `document.upload` or `task.edit`; they correct
  proposals through review and decide whether a case leaves review (`plan.publish`).
- Patients and caregivers hold nothing with `unit` scope, so no staff screen or draft is reachable.
- Administrators have no `case.read`. They manage accounts and units and read the audit trail,
  but never see case content.

## Where each check happens

| Request | Check | Denied response |
|---|---|---|
| Anything except health, OpenAPI, `GET /api/v1/system/info`, `GET /api/v1/auth/csrf`, `POST /api/v1/auth/login` | Signed in | 401 `unauthenticated` |
| `/api/v1/admin/**` | Role `admin` | 403 `forbidden` |
| `GET /api/v1/me/units` | Role `coordinator` or `reviewer` | 403 `forbidden` |
| `/api/v1/cases/**`, `/api/v1/care-units/**` | Role `coordinator` or `reviewer` | 403 `forbidden` |
| `GET /api/v1/cases` | Only cases in the caller's units where the caller is on the care team (`case.read` scope as the WHERE clause) | — (filtered) |
| `GET/PATCH /api/v1/cases/{id}`, `POST …/status`, `GET …/events` | `CaseAuthorizationService`: `case.read`, then `case.update` (edits, intake/planning moves, closing), `plan.publish` (leaving review) or `audit.read` (history) on that case | 403 `forbidden` (404 `not_found` for unknown ids) |
| `GET /api/v1/cases/{id}/plan`, `GET …/plan/tasks/{taskId}`, `GET …/plan/events` | `case.read` on that case; `audit.read` for the trail. Patients and caregivers never see a draft plan | 403 `forbidden` (404 `not_found` for unknown case or task ids) |
| `POST …/plan/tasks`, `PATCH …/plan/tasks/{taskId}`, `POST …/status` | `task.edit` on that case (plus `task.assign` when creating with an assignee); refused while the case is in review (409 `plan_in_review`) or closed (409 `case_closed`) | 403 `forbidden` |
| `PUT …/plan/tasks/{taskId}/assignee`, `GET …/plan/assignees` | `task.assign` on that case; the assignee must be an active coordinator or reviewer of the case's unit | 403 `forbidden` (422 for other assignees) |
| `POST …/plan/publish` | `plan.publish` on that case and the reviewer role (the approvals table repeats it with a foreign key to `users (id, role)`); case in review or active, body names the reviewed `planRevision` (409 `stale_plan_revision`, `already_published`, `plan_empty`, `plan_incomplete` with one field per task, `plan_not_in_review`) | 403 `forbidden` |
| `GET …/plan/publications`, `GET …/plan/publications/{version}` | `case.read` on that case; the snapshot holds the tasks exactly as approved | 403 `forbidden` (404 `not_found` for unknown versions) |
| `POST …/extractions` | `proposal.request` on that case, then `document.read` for the note (the stored bytes are re-hashed first); refused for closed cases (409 `case_closed`) | 403 `forbidden` (404 `not_found` for unknown documents or versions) |
| `GET …/extractions`, `GET …/extractions/{jobId}`, `GET …/proposals` | `case.read` on that case; proposals stay `pending` until a reviewer decides | 403 `forbidden` (404 `not_found` for unknown runs) |
| `POST …/plan/summaries` | `summary.request` on that case; only the latest publication is summarized (409 `plan_not_published`, `plan_too_large`, `summary_stale`, `case_closed`); the model sees the publication snapshot and reviewed snippets only, and an answer that fails citation checks is not stored (502 `summary_output_invalid`) | 403 `forbidden` |
| `GET …/plan/summaries`, `GET …/plan/summaries/{summaryId}` | `case.read` on that case; each summary says whether the plan was published again since (`stale`) | 403 `forbidden` (404 `not_found` for unknown summaries) |
| `POST …/plan/summaries/{summaryId}/decision` | `summary.review` on that case and the reviewer role (the summaries table repeats it with a foreign key to `users (id, role)`); body names the `contentSha256` read (409 `summary_mismatch`, `summary_decided`, `summary_stale` for accepts, `case_closed`) | 403 `forbidden` |
| `GET /api/v1/reports/tasks`, `GET /api/v1/reports/tasks/export` | `report.read`; rows and counts come only from open tasks of cases in the user's units whose care team includes them (the case list's rule, applied in the query); other roles are refused rather than shown an empty report; the CSV is spreadsheet-safe and not cached | 403 `forbidden` (400 `invalid_parameter` for an unknown kind, limit or cursor) |
| `POST /api/v1/cases`, `GET /api/v1/care-units/{id}/reviewers` | `case.create` with an active membership in that unit | 403 `forbidden` |
| State-changing request without a matching `X-XSRF-TOKEN` header | CSRF | 403 `csrf_token_invalid` |

A case denial returns exactly the same 403 envelope as a role denial; the reason (not a member,
not on the care team, not linked, permission missing) is logged with the request id and never
sent to the client.

## In the web app

| Area | Roles | Links shown when the account holds |
|---|---|---|
| `/staff` | coordinator, reviewer | Cases and Care plans: `case.read`; Review queue: `proposal.review` |
| `/patient` | patient, caregiver | Your next steps: `plan.read_published` |
| `/admin` | admin | Role matrix: `user.manage` |

Opening another area's URL shows "You don't have access to this page" instead of the page, and
`?next=` after sign-in is ignored when it points somewhere the account may not go. These are
conveniences; `apps/web/e2e/permissions.spec.ts` checks both the screens and that the API refuses
the same calls.

## Demo accounts

| Handle | Role | Care units |
|---|---|---|
| `maya.coordinator` | coordinator | DEMO-UNIT-01 |
| `omar.coordinator` | coordinator | DEMO-UNIT-02, DEMO-UNIT-03 |
| `okafor.reviewer` | reviewer | DEMO-UNIT-01 |
| `reyes.reviewer` | reviewer | DEMO-UNIT-02, DEMO-UNIT-03 |
| `lee.admin` | admin | — |
| `alvarez.patient` | patient | linked to DEMO-CASE-008 |
| `alvarez.caregiver` | caregiver | linked to DEMO-CASE-008 |
| `case003.patient` | patient | linked to DEMO-CASE-003 |

They share one password, `CAREBRIDGE_DEMO_PASSWORD`, which is only ever read from the
environment (see [threat-model.md](threat-model.md#demo-accounts)).
