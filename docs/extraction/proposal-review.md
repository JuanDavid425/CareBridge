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
