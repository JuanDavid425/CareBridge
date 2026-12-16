# Week 6 — Patient portal and first end-to-end demo

## Done

- Patient-account mapping (V9): a patient account stands for one synthetic patient and can only
  be linked to that patient's cases; `GET /api/v1/patient-portal/me/tasks` returns the latest
  published snapshot only. See [approved-tasks API](../portal/approved-tasks-api.md).
- `/patient/tasks`: mobile-first task view with the demo warning above everything, steps grouped
  by date and described in the reader's terms; Playwright `e2e/portal.spec.ts` checks drafts,
  proposals and other patients' cases never show.
- [Runbook](../operations/runbook.md): what gets deployed, configuration and secrets, start
  order and health checks, reset of database and note storage together, readiness checklist.
- `scripts/demo_walkthrough.py`: the end-to-end demo through the API with a check per step,
  including the manual fallback when the model proposes nothing.

## First end-to-end demo (2026-12-09)

Run on one machine: API jar on a freshly created PostgreSQL 17 database with the demo seed,
`AI_PROVIDER=mock`, no Redis. Runs 1 and 2 each started from a new database and note directory.

| Run | Note | Model run | Decisions | Published | Portal | Result |
|---|---|---|---|---|---|---|
| 1 | `discharge-summary-v1.md` | succeeded, 2 proposals, 0 refused | 1 accepted, 1 rejected with reason | v1, 1 task | patient + caregiver see the 1 task, rejected proposal and later draft hidden; Case 003 patient sees nothing of Case 008 | 19/19 checks |
| 2 | a synthetic note without task wording | succeeded, 0 proposals | manual fallback: 1 task by hand | v1, 1 task | as above | 16/16 checks |
| 3 | rerun on a database a demo already used (after an API restart) | — | — | — | — | refused, exit 2 "reset the demo first" (finding F1) |

The API logs of runs 1 and 2 were searched for lines of the sample note: none found.

## Findings and triage

| # | Finding | Decision |
|---|---|---|
| F1 | Restarting the API re-seeds Case 008 back to `open` but keeps its notes, proposals, tasks and publication, so the portal shows a published plan for an `open` case | Documented: restart is not a reset; the runbook resets database and notes together. A fixture reset command that clears demo-created rows is planned with the release work (week 8) |
| F2 | `/actuator/health/readiness` is `DOWN` without Redis although every request works | Kept: Redis is part of the target deployment; the runbook says readiness needs it |
| F3 | `AI_PROVIDER` set to anything but `mock` stops startup with a missing-bean error | Kept as fail-safe (no note can reach an unconfigured model); runbook explains the message. A hosted/local provider with timeouts is still open |
| F4 | A reviewer can still activate a case whose plan was never published ([ADR 0002](../adr/0002-care-plan-publication-record.md)) | Fixed in 1.0.0-rc.1: activation answers 409 `plan_not_published` until the plan has a publication |
| F5 | Model runs left `queued`/`running` by an API restart are never retried | Open; the walkthrough waits for its run before continuing |

## Not done

- No hosted staging environment: there are no cloud accounts for this project yet. The runbook
  lists what a deployment needs; the container steps have not been run (no Docker here either).
- Internal notifications and the due-date reminder scheduler.

## Next

- Approved-plan summaries with retrieval over demo educational snippets, reviewed before release.
