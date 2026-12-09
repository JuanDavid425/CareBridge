# Patient portal: approved tasks API

The demo patient portal shows a patient or caregiver account the care-plan tasks a reviewer has
published for the cases it is linked to, and nothing else. All data is synthetic.

## Accounts and cases

| Table | Rule |
|---|---|
| `users.patient_id` | A patient account stands for one synthetic patient; only `patient` accounts have one, and each patient has at most one account |
| `case_portal_links` | Which cases a patient or caregiver account may see. A patient account can only be linked to its own patient's cases (trigger `case_portal_links_patient_match`) |
| Guards | Remapping a linked patient account, or moving a case with a linked patient account to another patient, is refused until the link is removed |

The demo seed maps `alvarez.patient` → DEMO-PT-008 (Case 008), `case003.patient` → DEMO-PT-003
(Case 003); `alvarez.caregiver` has no patient of its own and is linked to Case 008.

## `GET /api/v1/patient-portal/me/tasks`

Patient and caregiver accounts only (`plan.read_published`, `own_case` scope); staff and
administrators get the shared 403, anonymous callers 401. Sent with `Cache-Control: no-store`.

```json
{
  "role": "patient",
  "notice": "Demo only: synthetic data, not medical advice. …",
  "cases": [{
    "caseId": "…", "reference": "DEMO-CASE-008", "status": "active",
    "dischargeDate": "…", "followUpDue": "…",
    "careUnitName": "Cardiology Step-Down (DEMO)",
    "coordinator": {"displayName": "Maya Lindqvist (DEMO)"},
    "plan": {"version": 1, "approvedAt": "…", "snapshotSha256": "…", "taskCount": 1},
    "tasks": [{
      "id": "…", "kind": "follow_up_appointment", "title": "Book follow-up visit",
      "instructions": "…", "audience": "patient", "dueDate": "…", "status": "todo",
      "assignee": {"displayName": "Maya Lindqvist (DEMO)"}
    }]
  }]
}
```

- `plan` is `null` and `tasks` empty until a reviewer publishes the case's plan.
- Tasks come from the **latest publication snapshot** (`care_plan_approvals`), ordered by due
  date. Draft tasks, edits made after the publication, cancelled tasks and AI proposals never
  appear; a change reaches the portal only through the next publication.
- `status` is the task's status when the plan was approved.
- Left out on purpose: the case summary, patient record fields, source documents, proposals,
  origin/provenance details and account ids.

## Web view: `/patient/tasks`

`PatientTasksPage` (`apps/web/src/pages/portal/`) is the only screen a patient or caregiver
account reaches. It calls this endpoint and nothing else, so drafts, proposals and source notes
cannot be shown even by mistake.

- A **demo warning** box ("Demo only — not a real care plan", with the API's `notice`) sits above
  every stay, before any task, also while loading or after an error.
- One card per linked stay: care unit, discharge and follow-up dates, coordinator, reference and
  the approval date. Without a publication the card says the care team has not shared any steps yet.
- Tasks are grouped by the browser's local date: Past the date, Today, In the next 7 days, Later,
  Already done (`src/portal/view.ts`). Each task says who does it in the reader's terms ("For
  you", "For the patient", "Your care team does this"), a plain kind tag, the due date with
  "in N days", the instructions and the contact person. No codes, revisions or staff wording.
- Mobile-first: one column with large text and wrapping long words; checked at 390 px wide.
- `e2e/portal.spec.ts` publishes a plan for Case 008, adds a later draft, and checks that the
  patient and caregiver see the published step only, behind the warning, without horizontal
  scrolling; `case003.patient` sees only Case 003.
