# Plan summaries

A plan summary explains a **published** care plan in plain language, for the patient and their
caregiver. It is written by a model (the deterministic `mock` by default), grounded in two sources
only, and nobody outside the care team should rely on it until a reviewer has accepted it.

All content here is synthetic demo data. The educational snippets are invented and have not been
reviewed by real clinicians.

## Flow

```
coordinator  POST /api/v1/cases/{id}/plan/summaries        (summary.request)
               ├─ 409 plan_not_published / plan_too_large / case_closed
               ├─ 200 an equal draft or accepted summary already exists (no model call)
               ├─ 502 summary_output_invalid  (refusal codes, nothing stored)
               ├─ 503 model_unavailable
               └─ 201 draft
reviewer     POST …/summaries/{summaryId}/decision           (summary.review, reviewer role)
               ├─ accept  → accepted; the previously accepted summary becomes superseded
               └─ reject + reason → rejected
```

The reviewer sends the `contentSha256` of the summary they read (409 `summary_mismatch` otherwise).
A summary belongs to the publication it was written from: once the plan is published again it is
`stale`, cannot be accepted (409 `summary_stale`) and should be replaced by a new one. Generation
and decisions lock the plan row, the same lock publication takes, so this also holds for a
publication that lands while the model is answering.

## What the model sees

| Source | Where it comes from | Reference stored |
|---|---|---|
| Approved tasks | The latest publication snapshot (`care_plan_approvals`) of a case the caller may work on. Never live tasks, notes or proposals | `publication_version`, `publication_sha256` |
| Reviewed snippets | `apps/api/src/main/resources/education/approved-snippets.v1.json` (`education-library.v1`), approved snippets only | `plan_summary_resources`: id, version, SHA-256 of title + text |

Retrieval (`keyword-kind-v1`, `SnippetRetriever`): candidates are approved snippets of the task's
kind; the one sharing most keywords with the task's title and instructions wins, else the kind's
`general` snippet. At most one snippet per task and four per summary; `other` tasks get none.
Retired snippets stay in the file so old summaries can still be traced, but are never retrieved.

The prompt (`prompts/plan-summary.v1.txt`) carries tasks and snippets as one JSON object per line
with `<` and `>` escaped, so their text cannot close a data block or fill a placeholder.

## Validation (`SummaryValidator`)

The answer is stored only if every statement passes; one failure refuses the whole summary, because
a partial explanation could leave out the step that matters.

| Code | Meaning |
|---|---|
| `output:no_statements`, `output:too_many_statements` | Nothing usable, or more than 30 statements |
| `text_missing`, `text_too_long`, `control_characters` | Empty, over 500 characters, line breaks or invisible format characters |
| `link_not_allowed` | URLs, `www.`, e-mail addresses |
| `no_task_citation`, `unknown_task`, `unknown_resource`, `duplicate_citation` | Every statement cites at least one published task; ids must be from this publication and the snippets given |
| `date_not_in_cited_task` | A `YYYY-MM-DD` that is not the due date of a task the statement cites |
| `number_not_in_evidence` | Any other number not written in a cited task or snippet (doses, phone numbers, durations) |
| `plan:task_not_covered` | A published task that no statement mentions |

Refusals are returned and logged as `<index>:<code>` only, never with model text.

## Storage (V10)

`plan_summaries` keeps the statements (`jsonb`), their SHA-256, prompt and library versions,
provider and model. Its trigger keeps content immutable, allows only draft → accepted | rejected |
superseded and accepted → superseded, and records a decision once; a partial unique index allows
one accepted summary per case. The reviewer is a composite foreign key to `users (id, role)` with
role `reviewer`. `plan_summary_resources` is append-only.

Not done yet: the staff and patient-portal screens (preview, revision diff, approval status).
