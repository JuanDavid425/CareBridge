# Proposal review

Extraction leaves model-proposed tasks as **pending** proposals. A proposal only reaches the care plan
when a reviewer on the case's care team accepts it. Nothing is published by a decision: the plan
still goes through the publication flow in [careplan/approval-and-labels.md](../careplan/approval-and-labels.md).

## States

```mermaid
stateDiagram-v2
    [*] --> pending: extraction run
    pending --> accepted: accept
    pending --> edited: accept with changes
    pending --> rejected: reject with a reason
    pending --> superseded: the note got a newer version
```

| Status | Plan task | Stored with the decision |
|---|---|---|
| `accepted` | created as proposed | reviewer, time, approved values |
| `edited` | created with the reviewer's values | reviewer, time, approved values, edited field names |
| `rejected` | none | reviewer, time, reason (one line, at most 500 characters) |
| `superseded` | none | the reviewer whose request found it stale, time, the newer note version |

A decision is final. The database refuses a second decision, any change to what the model
proposed, and deleting proposals (V8 trigger `task_proposals_guard`). Only accounts with the
reviewer role can be stored as the decider (foreign key to `users (id, role)`).

## Edit diff

The proposal row keeps the model's values; `approved_*` columns keep what the reviewer approved.
`GET /api/v1/cases/{caseId}/proposals/{proposalId}` returns `review.changes`, one entry per edited
field (`kind`, `title`, `instructions`, `audience`, `dueDate`) with the proposed and approved value.
The proposed due date is the discharge date plus the proposal's `dueInDays`; when the note gave no
timing it is `null` and the reviewer must choose one. Edits equal to the proposal count as a plain
accept.

The created task is audited as `task_from_proposal`, with the edited field names and the task's
content hash, in the same transaction as the task, the plan revision and the decision.

## Deciding

`POST /api/v1/cases/{caseId}/proposals/{proposalId}/decision`

```json
{ "decision": "accept", "sourceTextSha256": "<textSha256 of the note version read>",
  "edits": { "title": "Deliver a walking frame", "dueDate": "2026-03-05" } }
```

```json
{ "decision": "reject", "sourceTextSha256": "…", "reason": "Frame was delivered on the ward" }
```

Checks, in order:

1. The caller is a reviewer on the case's care team (`proposal.review`), else 403.
2. The body is complete: `decision`, a 64-hex `sourceTextSha256`, a reason for rejects, valid edits
   and a due date inside the discharge window for accepts, else 422 with one message per field.
3. The proposal is still pending, else 409 `proposal_decided` (or `proposal_stale` if superseded).
4. `sourceTextSha256` is the text the proposal was read from, else 409 `source_mismatch`.
5. The case is not closed (409 `case_closed`); an accept also needs a plan that is not waiting for
   publication (409 `plan_in_review`). Rejects are allowed during review.
6. The stored note version is re-hashed; a mismatch fails the request (500
   `integrity_check_failed`).
7. Under lock: if the note has a newer version than the proposal's, the proposal becomes
   `superseded` and the request gets 409 `proposal_stale`.

Concurrent decisions on one proposal lock its row: one wins, the others get 409 `proposal_decided`
and no second task is created.

`POST /api/v1/cases/{caseId}/proposals/supersede-stale` marks every pending proposal of the case
whose note has a newer version as superseded and returns `{ "superseded": n }`. Run extraction on
the new version to get fresh proposals.

Logs carry proposal, task and document ids, statuses and edited field names, never proposal or
note text.

## Review queue

`GET /api/v1/review-queue` (reviewers only; others get 403) lists, oldest first, the note versions
with pending proposals on the open cases the reviewer is on: case reference, patient name, case
status, discharge date, document title, the version the proposals were read from, the note's
current version, the pending count and `stale` when the note has moved on. The scope is applied in
the query, the same way as the case list, so a case outside the reviewer's units or care teams never
appears. It returns counts and labels only, no proposal or note text. At most 200 note versions are
listed (`truncated` says when more wait).

The web app shows it at **Review queue** (`/staff/review`). Each entry links to the note version
(`?v=`), where the proposals sit beside the text. Stale entries offer **Close outdated proposals**
(the `supersede-stale` call above) and a link to the current version instead.

## Workbench

On the note page the reviewer selects a proposal; its source span is highlighted in the text and a
decision group opens under it:

| Control | Key | What it sends |
|---|---|---|
| Accept | A | `accept` with no edits. A proposal without timing opens the editor on the due date instead, because the API would refuse it. |
| Edit… | E | The editor starts with the proposal's values. Only fields that differ after the API's own normalization are sent; an untouched form is a plain accept. It lists what changed. |
| Reject… | R | `reject` with the one-line reason (required, at most 500 characters). |
| — | J / ↓, K / ↑ | Next / previous proposal; focus follows the selection. |
| — | Esc | Closes the open form and returns focus to the proposal. |

Keys are ignored while typing in a field and with Ctrl, Alt, Meta or Shift held. The list of keys
is under **Keyboard shortcuts** in the panel.

- Decisions send the `textSha256` of the version on screen and stay disabled until the browser has
  checked the loaded text against it.
- While the plan waits for publication, Accept and Edit are disabled with an explanation; Reject
  still works.
- After a decision the next proposal is selected and focused, and a status line says what happened
  to the plan ("added to the plan as a draft task" / "nothing was added to the plan").
- A refused decision is explained in words. `proposal_decided`, `proposal_stale` and `case_closed`
  reload the list; `source_mismatch` asks for a page reload; field errors (422) show next to the
  field.
- Coordinators see the same list and highlights but no decision controls.

`apps/web/e2e/review.spec.ts` walks the queue and the keyboard flow with the mock model, and checks
that a second session deciding the same proposal gets the "decided first" message.
