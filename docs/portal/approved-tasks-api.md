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
