# CareBridge v1 — acceptance scope

Version: `1.0.0-rc.1`

This page freezes what version 1 is. From this release candidate on, the routes and the database
schema below only change through a bug fix that keeps them compatible; anything new goes to the
[v1.1 backlog](#v11-backlog). `ReleaseScopeTest` keeps this page honest: the version must match
`VERSION`, `apps/api/pom.xml`, `package.json` and `apps/web/package.json`; the route list must
equal the routes the API registers (through the authorization audit table); the latest migration
must be the newest file in `apps/api/src/main/resources/db/migration`; every evidence file named in
the acceptance table must exist; and `CHANGELOG.md` must have a section for this version.

CareBridge stays educational software on invented data: no real patient data, no clinical decision
support, no certification claims ([scope](../product/scope.md), [no real PHI](../security/no-real-phi.md)).

## Acceptance criteria

Status is **met** (shipped and covered by the evidence), **partial** (shipped with a stated gap)
or **v1.1** (not in this release).

<!-- acceptance:start -->
| # | Criterion | Status | Evidence |
|---|---|---|---|
| A1 | A discharge case moves open → planning → review → active → closed, each move by the role that owns it, every move recorded | met | `apps/api/src/test/java/org/carebridge/api/cases/CaseTransitionApiTest.java`, `apps/web/e2e/cases.spec.ts` |
| A2 | A case only becomes active once its care plan has a reviewer-approved publication | met | `apps/api/src/test/java/org/carebridge/api/cases/CaseTransitionApiTest.java`, `docs/cases/lifecycle.md` |
| A3 | Synthetic notes are stored with a version and content hash; previews re-check both hashes | met | `apps/api/src/test/java/org/carebridge/api/documents/DocumentApiTest.java`, `docs/documents/synthetic-notes.md` |
| A4 | AI proposals link to an exact source span; invalid spans and unsupported kinds are refused | met | `apps/api/src/test/java/org/carebridge/api/extraction/SourceSpanValidatorTest.java`, `apps/api/src/test/java/org/carebridge/api/extraction/ExtractionFailureApiTest.java` |
| A5 | No AI proposal reaches a plan without a reviewer's decision; decisions are made once | met | `apps/api/src/test/java/org/carebridge/api/review/ProposalReviewApiTest.java`, `apps/api/src/test/java/org/carebridge/api/review/ProposalReviewStoreIT.java` |
| A6 | Patients and caregivers see only published tasks of their own cases, behind a demo warning | met | `apps/api/src/test/java/org/carebridge/api/portal/PortalApiTest.java`, `apps/web/e2e/portal.spec.ts` |
| A7 | Plan summaries cite approved snippets only; unsupported claims and stale plans are refused | partial — no staff or portal screen for summaries | `apps/api/src/test/java/org/carebridge/api/summary/SummaryClaimsTest.java`, `docs/summary/plan-summaries.md` |
| A8 | Synthetic FHIR R4 bundles map to Patient/Encounter/Task under stated rules, all or nothing | partial — mapping only, no import endpoint | `apps/api/src/test/java/org/carebridge/api/interop/fhir/FhirBundleMapperTest.java`, `docs/interop/fhir-mapping.md` |
| A9 | Coordinators see overdue, unassigned and attention tasks in their scope and export them safely | met | `apps/api/src/test/java/org/carebridge/api/report/TaskReportApiTest.java`, `docs/reports/follow-up-report.md` |
| A10 | Every route is gated as documented; off-team and other-unit accounts are refused with nothing changed | met | `apps/api/src/test/java/org/carebridge/api/security/AuthorizationAuditTest.java`, `docs/security/authorization-audit.md` |
| A11 | Hostile input on every route answers a 4xx envelope without echo; dependencies are scanned | met | `apps/api/src/test/java/org/carebridge/api/security/PenetrationStyleTest.java`, `docs/security/penetration-tests.md` |
| A12 | The Case 008 walkthrough runs end to end through the API, with a manual fallback | met | `scripts/demo_walkthrough.py`, `docs/operations/runbook.md` |
| A13 | Proposal quality is measured on 40 annotated synthetic notes and reported as numbers | v1.1 | `docs/extraction/proposal-review.md` |
| A14 | The public demo runs over HTTPS with the mock model, says synthetic-only on every response and refuses unsafe hosted settings at startup | partial — configured and checked on one machine, not applied to a hosted account | `apps/api/src/test/java/org/carebridge/api/config/DeploymentChecksTest.java`, `scripts/demo_smoke.py`, `infra/public-demo/tests/public_demo.tftest.hcl`, `docs/operations/public-demo.md` |
<!-- acceptance:end -->

## Frozen API

Base path `/api/v1`, JSON error envelope `{ "error": { "code", "message", … } }`, session cookie +
CSRF header for writes. Who may call each route is in the
[authorization audit](../security/authorization-audit.md).

<!-- api:start -->
| Method | Path |
|---|---|
| GET | `/api/v1/system/info` |
| GET | `/api/v1/auth/csrf` |
| POST | `/api/v1/auth/login` |
| GET | `/api/v1/auth/me` |
| GET | `/api/v1/me/units` |
| GET | `/api/v1/admin/role-matrix` |
| GET | `/api/v1/review-queue` |
| GET | `/api/v1/patient-portal/me/tasks` |
| GET | `/api/v1/reports/tasks` |
| GET | `/api/v1/reports/tasks/export` |
| GET | `/api/v1/cases` |
| POST | `/api/v1/cases` |
| GET | `/api/v1/care-units/{careUnitId}/reviewers` |
| GET | `/api/v1/cases/{caseId}` |
| PATCH | `/api/v1/cases/{caseId}` |
| POST | `/api/v1/cases/{caseId}/status` |
| GET | `/api/v1/cases/{caseId}/events` |
| GET | `/api/v1/cases/{caseId}/documents` |
| POST | `/api/v1/cases/{caseId}/documents` |
| GET | `/api/v1/cases/{caseId}/documents/{documentId}` |
| POST | `/api/v1/cases/{caseId}/documents/{documentId}/versions` |
| GET | `/api/v1/cases/{caseId}/documents/{documentId}/versions/{version}/preview` |
| POST | `/api/v1/cases/{caseId}/extractions` |
| GET | `/api/v1/cases/{caseId}/extractions` |
| GET | `/api/v1/cases/{caseId}/extractions/{jobId}` |
| GET | `/api/v1/cases/{caseId}/proposals` |
| GET | `/api/v1/cases/{caseId}/proposals/{proposalId}` |
| POST | `/api/v1/cases/{caseId}/proposals/{proposalId}/decision` |
| POST | `/api/v1/cases/{caseId}/proposals/supersede-stale` |
| GET | `/api/v1/cases/{caseId}/plan` |
| POST | `/api/v1/cases/{caseId}/plan/publish` |
| GET | `/api/v1/cases/{caseId}/plan/publications` |
| GET | `/api/v1/cases/{caseId}/plan/publications/{version}` |
| POST | `/api/v1/cases/{caseId}/plan/tasks` |
| GET | `/api/v1/cases/{caseId}/plan/tasks/{taskId}` |
| PATCH | `/api/v1/cases/{caseId}/plan/tasks/{taskId}` |
| PUT | `/api/v1/cases/{caseId}/plan/tasks/{taskId}/assignee` |
| POST | `/api/v1/cases/{caseId}/plan/tasks/{taskId}/status` |
| GET | `/api/v1/cases/{caseId}/plan/events` |
| GET | `/api/v1/cases/{caseId}/plan/assignees` |
| GET | `/api/v1/cases/{caseId}/plan/summaries` |
| POST | `/api/v1/cases/{caseId}/plan/summaries` |
| GET | `/api/v1/cases/{caseId}/plan/summaries/{summaryId}` |
| POST | `/api/v1/cases/{caseId}/plan/summaries/{summaryId}/decision` |
<!-- api:end -->

Latest migration: `V11__task_report.sql`

## Behaviour changes in this release candidate

- A hosted API (`CAREBRIDGE_ENV` = `staging` or `demo`) refuses to start without secure cookies,
  `CAREBRIDGE_FORWARD_HEADERS=native`, TLS to a remote database and a 16+ character demo password;
  `demo` also requires `AI_PROVIDER=mock` ([public demo](../operations/public-demo.md#startup-guard)).
- `POST /api/v1/cases/{id}/status` to `active` answers **409 `plan_not_published`** until the care
  plan has a publication (finding F4 in [week 6](../progress/week-06.md)). The role check still
  comes first, so a coordinator gets 403 whatever the plan's state.

## Release notes

[`CHANGELOG.md`](../../CHANGELOG.md) is generated from the `--no-ff` merges on `main`:

```sh
python3 scripts/changelog.py          # rewrite CHANGELOG.md
python3 scripts/changelog.py --check  # exit 1 when it is out of date
```

Merges after the newest `v*` tag are listed under the version in `VERSION`. Tag the merge that
ends the release work (`v1.0.0-rc.1`) and regenerate the changelog on `main`.

## Known limits

- Synthetic data only; the demo has no account self-service, password reset or sign-in throttling.
- One API instance: sessions live in process memory and are lost on restart; the note disk
  attaches to that one instance.
- The public demo has no scheduled reset: a reset drops the database and empties the note disk by
  hand ([public demo](../operations/public-demo.md#deploy)).
- `/actuator/health/readiness` is `DOWN` without Redis although requests work (F2).
- Only the mock model provider exists; any other `AI_PROVIDER` stops startup on purpose (F3).
- Extraction runs left queued or running by a restart are not retried (F5).
- An API restart re-seeds Case 008 but keeps demo-created notes and tasks: restart is not a reset (F1).
- Two spring-webmvc advisories without a 6.2 fix are accepted until 2027-03-31
  (`apps/api/.trivyignore`, guarded by `DependencyExposureTest`).

## v1.1 backlog

| Item | Why it is not in v1 |
|---|---|
| Hosted or local model provider with timeouts and quotas | v1 runs the deterministic mock only |
| 40-note proposal evaluation and summary evaluation with published scores | Fixtures and scoring not written yet |
| Staff and portal screens for plan summaries | API and review exist; no UI |
| FHIR bundle import endpoint and invalid-reference tests | Mapping rules exist; nothing stores imported data |
| Task notifications and reminder scheduler | Portal shows tasks; no delivery channel |
| Retry and dead letters for interrupted extraction runs | F5 |
| Metrics, tracing, per-unit AI quotas, upload retention | Operability work after v1 |
| Database restore rehearsal and incident checklist | Documented runbook only |
| Scheduled demo reset and onboarding polish | v1 resets by hand |
| Report benchmark on a large synthetic data set | Indexes exist; no measured baseline |
