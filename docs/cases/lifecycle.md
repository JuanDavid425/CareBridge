# Case lifecycle

How a discharge case moves from intake to closure, who may move it, and what happens when two
people work on the same case at once. Everything here, including the story below, is synthetic.

## States and moves

```mermaid
stateDiagram-v2
  [*] --> open: coordinator opens the case
  open --> planning: Start planning (case.update)
  planning --> review: Send for review (case.update)
  review --> planning: Request changes (plan.publish)
  review --> active: Approve and activate (plan.publish)
  active --> closed: Close case (case.update)
  closed --> [*]
```

| From | To | Button | Permission | Held by |
|---|---|---|---|---|
| `open` | `planning` | Start planning | `case.update` | coordinators on the care team |
| `planning` | `review` | Send for review | `case.update` | coordinators on the care team |
| `review` | `planning` | Request changes | `plan.publish` | reviewers on the care team |
| `review` | `active` | Approve and activate | `plan.publish` | reviewers on the care team |
| `active` | `closed` | Close case | `case.update` | coordinators on the care team |

These five moves are the whole lifecycle (`CaseStatus`). The other 20 pairs, including staying in
place, reopening and leaving `closed`, answer **409 `invalid_transition`**. A closed case also
refuses edits (**409 `case_closed`**). Whoever plans a case never approves it: coordinators do not
hold `plan.publish`, reviewers do not hold `case.update`.

The detail page only offers the moves the signed-in account may make now
(`allowedTransitions`); the API checks again on every request.

## Order of checks

For `POST /api/v1/cases/{id}/status`:

1. Signed in, CSRF token, care-team access to the case (`case.read`) → 401 / 403 / 404.
2. `If-Match` present → **428 `precondition_required`**.
3. Target is a known status → **422** with `fields.status`.
4. `If-Match` matches the current version → otherwise **412 `stale_version`** with the current
   `ETag`.
5. The move is part of the lifecycle → otherwise **409 `invalid_transition`**.
6. The account holds the move's permission → otherwise **403 `forbidden`**.
7. Moving to `active` needs a published care plan ([ADR 0002](../adr/0002-care-plan-publication-record.md))
   → otherwise **409 `plan_not_published`** ("Publish the care plan before activating the case.").
   Patients only ever read published plans, so a case cannot go live without one. Sending a case
   back to planning needs no publication.

The version is checked before the move on purpose: a screen that missed a change made elsewhere
gets the reload prompt, not "cannot move" for a status it never showed. For example, if a reviewer
approves a case in one tab and then presses Request changes in an older tab, the second request is
answered with 412 and the page offers **Reload the case**.

## Concurrent edits

Every write (`PATCH`, status change) names the version it was based on. The store updates the row
only `WHERE version = :expected` (and, for status changes, `AND status = :from`) and appends one
`case_events` row with the new version in the same transaction. So:

- Of several writers starting from the same version, exactly one wins; the rest get 412 and nothing
  is written (`CaseStoreIT` races 8 mixed edits and status changes, and 6 conflicting review
  decisions, on PostgreSQL).
- The history has one event per version, numbered 1, 2, 3, … without gaps, and the case row
  carries the last one.
- Refused writes (409, 412, 403, 422) leave the case, its version and its history unchanged
  (`CaseTransitionApiTest`).

`case_events` is append-only: a trigger rejects `UPDATE` and `DELETE`. Events store field names and
statuses, never the text that changed.

## A sample synthetic story

Greta Holm (DEMO), age band 70–79, is going home from Cardiology Step-Down (DEMO) tomorrow.

1. **Maya Lindqvist (DEMO)**, coordinator, opens the case with a follow-up due seven days after
   discharge and puts **Dr. Chidi Okafor (DEMO)** on the care team as reviewer. Version 1,
   status *Open*.

   ![New case form](screenshots/01-new-case-form.png)

2. Maya starts planning (v2) and sends the case for review (v3). She cannot approve it herself.
3. Dr. Okafor sees *Request changes* and *Approve and activate*. He publishes the care plan, then
   approves (v4, *Active plan*).

   ![Reviewer decision](screenshots/02-reviewer-decision.png)

4. In a second tab Maya moves the nurse visit to Thursday (v5). Her first tab still shows v4, so
   **Close case** there is refused with 412 and the page asks her to reload. Nothing was written.

   ![Stale tab](screenshots/03-stale-tab.png)

5. After reloading she sees the Thursday change and closes the case (v6). The case can no longer
   be edited or moved, and the history lists every step with who made it and the version.

   ![Closed case with history](screenshots/04-closed-with-history.png)

On a phone the case list turns into one card per case:

![Case list on a 390 px wide screen](screenshots/05-case-list-phone.png)

## Tests

| Test | What it covers |
|---|---|
| `CaseStatusTest` | the five legal moves and their permissions; all 20 other pairs rejected |
| `CaseTransitionApiTest` | every illegal move through the API, as coordinator and reviewer, leaves no trace; stale, forbidden and invalid writes write no event; two-tab races |
| `CaseStoreIT` | concurrent writers on PostgreSQL: one winner, gap-free history, status checked in the `UPDATE` |
| `apps/web/e2e/cases.spec.ts` | open → planning → review → active → closed by the right people in the browser; stale tab reload; list, form and detail at 390 px |

Screenshots were taken with Playwright against the demo seed (`maya.coordinator`,
`okafor.reviewer`).
