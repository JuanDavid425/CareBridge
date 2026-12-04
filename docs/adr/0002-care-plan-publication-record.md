# ADR 0002: Care plans are published as reviewer-approved, immutable snapshots

- **Status:** Accepted
- **Date:** Week 4

## Context

A coordinator builds the care plan of a discharge case: tasks with a kind, who carries them out,
a due date and an assignee. Patients will read the plan in the portal (week 6), and later AI
proposals will feed it (week 5). ADR 0001 already decided that only a reviewer publishes a plan.
This record settles what a publication *is*, so that:

- a patient never sees a task a reviewer did not approve, even if the coordinator edits it a
  minute later;
- the reviewer approves exactly the revision they looked at, never a newer one that slipped in
  between loading the page and pressing the button;
- anyone can later prove what was approved, by whom and when, without the audit trail holding
  task text;
- the plan keeps working after publication (tasks are started, done, cancelled), without every
  change reaching patients unreviewed.

Options considered:

1. **Flag on the live plan** (`published = true`). Simple, but the patient view would follow every
   later edit, and nothing records what was approved.
2. **Approve each task separately.** Fine-grained, but the patient could see half of a reworked
   plan, and the reviewer no longer decides on the plan as a whole.
3. **Immutable snapshot per publication** of the whole plan at one revision. Chosen.

## Decision

1. **Every plan write bumps `care_plans.revision`** (forward only, guarded by a trigger), under
   the plan's row lock, in the same transaction as the task change and its audit event.
2. **Publishing is `POST /api/v1/cases/{id}/plan/publish {planRevision}`**, allowed only to a
   reviewer on the case's care team (`plan.publish` *and* the reviewer role), while the case is
   `review` (first publication) or `active` (re-publication after changes). Closed cases refuse.
3. **The rules run on the locked plan inside the publishing transaction**, in this order:
   no task left other than cancelled ones → 409 `plan_empty`; the revision sent is not the
   current one → 409 `stale_plan_revision`; this revision is already the latest publication →
   409 `already_published`; an open task without an assignee or with a due date outside the
   discharge window → 409 `plan_incomplete` with one field per task
   (`tasks.<id>.assigneeId`, `tasks.<id>.dueDate`). A racing task edit either commits first (and
   the publication is refused as stale) or waits until the publication is stored.
4. **The publication is a row in `care_plan_approvals`**: `version` (1, 2, … per plan), the plan
   revision, the reviewer, the time, the snapshot as a JSON array and its SHA-256. The snapshot
   holds every task that is not cancelled, exactly as approved (task id and version, kind, title,
   instructions, audience, due date, status, assignee, content hash). The table is append-only
   (trigger) and its reviewer column has a composite foreign key to `users (id, role)` with
   `role = 'reviewer'`, so the database refuses an approval by anyone else.
5. **The snapshot digest** is SHA-256 over one `taskId:taskVersion:contentSha256` line per task.
   Each content hash covers every approved field (`TaskContent.sha256()`), so the digest proves
   the whole snapshot; the `plan_published` audit event stores the digest and no task text.
6. **`care_plans.published_version` points at the latest publication.** The plan view derives
   `publishStatus`: `never_published`, `published` (the current revision is the published one)
   or `changed_since_publication`. Patients will read the latest snapshot, never the live tasks.
7. **Coordinators keep working on an active plan.** Changes raise the revision and set the plan to
   "Changed since last publication"; patients keep seeing the previous version until a reviewer
   publishes again. While the case is `review`, the plan is frozen (409 `plan_in_review`) so the
   reviewer decides on the plan they were sent; to fix it they use *Request changes*.
8. **No AI in this path.** Manual tasks are the baseline; AI proposals (week 5) will only become
   tasks through a reviewer's decision and are then published the same way.

## Consequences

- The patient view (week 6) is a read of one immutable row; it can be cached by version.
- Re-publication is cheap and explicit, and the history of versions is the decision record.
- The reviewer may have to reload: a stale publish is refused instead of guessed. The UI says so
  and offers *Reload the plan*.
- Approving the plan (publishing) and activating the case are two actions. A reviewer can still
  activate a case whose plan was never published; the case lifecycle will check for a
  publication once the patient portal reads it (tracked for week 6).
- Snapshots duplicate task text per version. Plans are small (tens of tasks), so this is accepted.

See [docs/careplan/approval-and-labels.md](../careplan/approval-and-labels.md) for the flow in the
UI and the exact labels.
