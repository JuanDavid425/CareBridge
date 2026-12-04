# Care plan approval and UX labels

How a manual care plan goes from the coordinator's board to a version patients can see, and the
exact words the UI uses on the way. The decision behind it is
[ADR 0002](../adr/0002-care-plan-publication-record.md). No AI is involved anywhere in this flow;
every task, name and date below is synthetic.

## The flow

```mermaid
sequenceDiagram
  actor C as Coordinator
  actor R as Reviewer
  participant API
  C->>API: Start planning, add tasks, assign, set due dates (revision +1 each)
  C->>API: Send for review (plan frozen: 409 plan_in_review)
  R->>API: Publish revision N
  alt an open task has no assignee / due date outside the window
    API-->>R: 409 plan_incomplete, one line per task
    R->>API: Request changes (case back to planning)
  else the plan moved on since R loaded it
    API-->>R: 409 stale_plan_revision → Reload the plan
  else ready
    API-->>R: 201 version V (snapshot + SHA-256)
    R->>API: Approve and activate
  end
  C->>API: Start / Mark done / Cancel task on the active plan
  Note over C,API: "Changed since last publication": patients keep version V
  R->>API: Publish revision M → version V+1
```

| Step | Who | What the screen shows |
|---|---|---|
| Plan the tasks | Coordinator, case in `planning` | The board by status, **Add a task**, assignee select and **Change due date** on each card, a hint when an open task has no assignee |
| Send for review | Coordinator | The plan is read-only until the reviewer decides; no publish button for coordinators |
| Publish | Reviewer, case in `review` or `active` | **Publish revision N** with "Publishing shows these tasks to the patient exactly as they are now." |
| Refused: incomplete | Reviewer | "Some tasks are not ready to publish." and one line per task, named by title |
| Refused: stale | Reviewer | "The plan changed after you opened it. Look at the current revision before publishing." with **Reload the plan** |
| Published | Everyone on the care team | "Revision N is published as version V. Patients see these tasks." and who published which version when |
| Changed afterwards | Everyone on the care team | "Patients still see version V (revision N). The changes in revision M need a reviewer to publish them." |

Cancelled tasks are left out of the published copy; open and done tasks are published as they
are. Publishing the revision that is already published is refused (409 `already_published`), so
the button is only offered when there is something new to publish.

## Screenshots

Taken by `apps/web/e2e/careplan.spec.ts` against the demo seed (`maya.coordinator`,
`okafor.reviewer`) with `CAREBRIDGE_DOC_SCREENSHOTS=docs/careplan/screenshots`.

1. The coordinator's board while planning: one task still unassigned.
   ![Coordinator board](screenshots/01-coordinator-board.png)
2. The reviewer's publish is refused and names the task to fix.
   ![Publish refused](screenshots/02-publish-refused.png)
3. Version 1 published, with who published it and when.
   ![Published plan](screenshots/03-published.png)
4. Work on the active plan: a task started, one cancelled with a reason.
   ![Changed since publication](screenshots/04-changed-since-publication.png)
5. A reviewer page opened before that change is told to reload instead of publishing.
   ![Stale publish](screenshots/05-stale-publish.png)
6. The board on a 390 px wide screen.
   ![Board on a phone](screenshots/06-board-phone.png)

## Labels

The tables below are the words the web app shows for each code. `src/careplan/labelsDoc.test.ts`
compares them with `src/careplan/board.ts`, so a renamed label fails the tests until this page
follows. Rules for every label:

- **State is always written out.** Colour and the warning icon are only added on top of the text
  (publication badge, "Unassigned", "Overdue"), never instead of it.
- **Say what patients see.** Every publication state sentence answers "what does the patient see
  right now?" in plain words; "revision" and "version" are always given with their number.
- **Buttons are verbs for one action** ("Publish revision 4", "Mark done"), and a destructive one
  asks for its reason before anything is sent ("Why is this task cancelled?", **Keep task**).
- **Refusals name the task and the fix** ("Review the medication list: Assign someone before
  publishing."), not field ids or status codes.

### Publication state

| Code | Label |
|---|---|
| `never_published` | Draft · never published |
| `published` | Published |
| `changed_since_publication` | Changed since last publication |

### Task status

| Code | Label |
|---|---|
| `todo` | To do |
| `in_progress` | In progress |
| `done` | Done |
| `cancelled` | Cancelled |

### Task moves (buttons)

| Code | Label |
|---|---|
| `todo` | Back to to do |
| `in_progress` | Start |
| `done` | Mark done |
| `cancelled` | Cancel task |

The API offers To do → In progress → Done, and Cancel task from to do or in progress; done and
cancelled tasks are final, so their cards show no buttons. *Back to to do* is kept for the label
set but no move offers it today.

### Task kind

| Code | Label |
|---|---|
| `follow_up_appointment` | Follow-up appointment |
| `medication_review` | Medication review |
| `education` | Education |
| `home_care` | Home care |
| `equipment` | Equipment |
| `other` | Other |

### Carried out by

| Code | Label |
|---|---|
| `patient` | Patient |
| `caregiver` | Caregiver |
| `care_team` | Care team |

### Due state (open tasks only)

| Code | Label |
|---|---|
| `overdue` | Overdue |
| `today` | Due today |
| `soon` | Due this week |
| `later` | Upcoming |

"Due this week" means within 7 days of today; dates are shown as "6 Dec 2026", without
time-zone shifts.

## Error codes behind the messages

| Code | When | Message in the UI |
|---|---|---|
| 412 `stale_version` | A task changed since the page loaded | This task changed since you opened the plan. Nothing was saved. + **Reload the plan** |
| 409 `stale_plan_revision` | The plan changed since the reviewer loaded it | The plan changed after you opened it. … + **Reload the plan** |
| 409 `plan_incomplete` | An open task has no assignee or a due date outside the window | Some tasks are not ready to publish. + one line per task |
| 409 `plan_in_review` | A coordinator writes while the case is with the reviewer | The care plan is with a reviewer. It can change again once they request changes. |
| 409 `plan_not_in_review` | Publishing before the coordinator sent the plan | The coordinator has not sent this plan for review yet. |
| 409 `plan_empty` | Only cancelled tasks, or none | The plan has no tasks to publish. |
| 409 `already_published` | The current revision is already the latest version | Revision N of this plan is already published. |
| 409 `task_closed` | Changing a done or cancelled task | A done task cannot be changed. (or cancelled) |
