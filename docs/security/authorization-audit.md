# Authorization audit

Every HTTP route of the API, the gate that `SecurityConfig` puts in front of it, and the case
permission the service checks after that. `AuthorizationAuditTest` keeps this page honest:

- the routes table below must list exactly the routes the API registers (method and path), so a
  new endpoint cannot ship without a row;
- every route is called signed out and as each role (admin, patient, caregiver, coordinator,
  reviewer) through the real filter chain, and the result must match the **Gate** column;
- every route under `/api/v1/cases/{caseId}` and `/api/v1/care-units/{careUnitId}` is called by a
  coordinator of another unit and by a coordinator of the same unit who is not on the case's care
  team; each call must be refused (403 or 404) and the case must be unchanged afterwards;
- a session must lose its role's routes as soon as the account is deactivated or given another role.

The permissions themselves and their scopes are in [role-matrix.md](role-matrix.md).

## Gates

| Gate | Who passes | Everyone else |
|---|---|---|
| `public` | Anyone, signed in or not | — |
| `signed-in` | Any active account | 401 `unauthenticated` |
| `admin` | Role `admin` | 401 signed out, 403 `forbidden` |
| `care-team` | Roles `coordinator` and `reviewer` | 401 signed out, 403 `forbidden` |
| `reviewer` | Role `reviewer` | 401 signed out, 403 `forbidden` |
| `portal` | Roles `patient` and `caregiver` | 401 signed out, 403 `forbidden` |

Passing the gate is not access to a case. Behind a `care-team` gate the service asks
`CaseAuthorizationService` for the listed permission on that case: the caller needs an active
membership in the case's unit **and** a seat on its care team. A refusal there is the same 403
envelope as a gate refusal; unknown ids are 404.

## Routes

<!-- routes:start -->
| Method | Path | Gate | Case permission |
|---|---|---|---|
| GET | /api/v1/system/info | public | — |
| GET | /api/v1/auth/csrf | public | — |
| POST | /api/v1/auth/login | public | — |
| GET | /api/v1/auth/me | signed-in | — |
| GET | /api/v1/me/units | care-team | — |
| GET | /api/v1/admin/role-matrix | admin | — |
| GET | /api/v1/review-queue | reviewer | proposal.review (filtered) |
| GET | /api/v1/patient-portal/me/tasks | portal | plan.read_published (own case) |
| GET | /api/v1/reports/tasks | care-team | report.read (filtered) |
| GET | /api/v1/reports/tasks/export | care-team | report.read (filtered) |
| GET | /api/v1/cases | care-team | case.read (filtered) |
| POST | /api/v1/cases | care-team | case.create (unit) |
| GET | /api/v1/care-units/{careUnitId}/reviewers | care-team | case.create (unit) |
| GET | /api/v1/cases/{caseId} | care-team | case.read |
| PATCH | /api/v1/cases/{caseId} | care-team | case.update |
| POST | /api/v1/cases/{caseId}/status | care-team | case.update or plan.publish |
| GET | /api/v1/cases/{caseId}/events | care-team | audit.read |
| GET | /api/v1/cases/{caseId}/documents | care-team | document.read |
| POST | /api/v1/cases/{caseId}/documents | care-team | document.upload |
| GET | /api/v1/cases/{caseId}/documents/{documentId} | care-team | document.read |
| POST | /api/v1/cases/{caseId}/documents/{documentId}/versions | care-team | document.upload |
| GET | /api/v1/cases/{caseId}/documents/{documentId}/versions/{version}/preview | care-team | document.read |
| POST | /api/v1/cases/{caseId}/extractions | care-team | proposal.request + document.read |
| GET | /api/v1/cases/{caseId}/extractions | care-team | case.read |
| GET | /api/v1/cases/{caseId}/extractions/{jobId} | care-team | case.read |
| GET | /api/v1/cases/{caseId}/proposals | care-team | case.read |
| GET | /api/v1/cases/{caseId}/proposals/{proposalId} | care-team | case.read |
| POST | /api/v1/cases/{caseId}/proposals/{proposalId}/decision | care-team | proposal.review |
| POST | /api/v1/cases/{caseId}/proposals/supersede-stale | care-team | proposal.review |
| GET | /api/v1/cases/{caseId}/plan | care-team | case.read |
| POST | /api/v1/cases/{caseId}/plan/publish | care-team | plan.publish |
| GET | /api/v1/cases/{caseId}/plan/publications | care-team | case.read |
| GET | /api/v1/cases/{caseId}/plan/publications/{version} | care-team | case.read |
| POST | /api/v1/cases/{caseId}/plan/tasks | care-team | task.edit (+ task.assign) |
| GET | /api/v1/cases/{caseId}/plan/tasks/{taskId} | care-team | case.read |
| PATCH | /api/v1/cases/{caseId}/plan/tasks/{taskId} | care-team | task.edit |
| PUT | /api/v1/cases/{caseId}/plan/tasks/{taskId}/assignee | care-team | task.assign |
| POST | /api/v1/cases/{caseId}/plan/tasks/{taskId}/status | care-team | task.edit |
| GET | /api/v1/cases/{caseId}/plan/events | care-team | audit.read |
| GET | /api/v1/cases/{caseId}/plan/assignees | care-team | task.assign |
| GET | /api/v1/cases/{caseId}/plan/summaries | care-team | case.read |
| POST | /api/v1/cases/{caseId}/plan/summaries | care-team | summary.request |
| GET | /api/v1/cases/{caseId}/plan/summaries/{summaryId} | care-team | case.read |
| POST | /api/v1/cases/{caseId}/plan/summaries/{summaryId}/decision | care-team | summary.review |
<!-- routes:end -->

Not in the table because they are not controller routes: `POST /api/v1/auth/logout` (a Spring
Security filter; CSRF-protected, 204 for anyone), `/actuator/health` (public, no details; every
other actuator endpoint is denied) and the OpenAPI document under `/v3/api-docs`.

## Sessions follow the account

The session stores the role authority granted at sign-in, and the URL gates above read only that
authority. Until session 8 a deactivated administrator could keep reading
`/api/v1/admin/role-matrix`, and an account moved from coordinator to patient kept the care-team
gates, until the session expired (case checks were already read fresh, so case content stayed
closed). `SessionAccountFilter` now re-reads the account before any gate:

| Change since sign-in | Next request |
|---|---|
| Account deleted, deactivated or without a password | Session invalidated, 401 `unauthenticated` |
| Account given another role | Session invalidated, 401 `unauthenticated`; sign in again |
| Same role, permissions changed in the role matrix | Session authorities replaced with the current ones |

Only the account id is logged when a session is ended or refreshed.
