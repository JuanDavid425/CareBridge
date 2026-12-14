# Follow-up report

The follow-up report lists the open care-plan tasks that need a coordinator's attention: tasks
past their due date and tasks with nobody assigned. It is a read-only view over the same cases the
case list shows; it never changes a task.

## Who can read it

| Role | Permission | What they see |
|---|---|---|
| Coordinator | `report.read` (unit) | Open tasks of open cases in their care units whose care team includes them |
| Reviewer | `report.read` (unit) | The same rule as coordinators |
| Patient, caregiver, admin | — | 403 `forbidden`; the staff navigation is not shown to them either |

The scope is applied in the SQL `WHERE` clause (care unit membership and the care-team row), the
same rule as the case list, so a row or a count never comes from a case the single-case check would
refuse. A role without the permission is refused instead of being shown an empty report, so an
empty report always means "nothing needs follow-up".

## What is counted

* Only tasks in `todo` or `in_progress`. Done and cancelled tasks need no follow-up and never appear.
* Only cases that are not `closed`.
* **Overdue** — due date before the report day. The report day is today in UTC, the same clock as
  the case list's overdue flag; `asOf` in the response names it.
* **Unassigned** — no assignee.
* **Needs follow-up** (`attention`) — overdue, unassigned, or both.

The counts always cover every open task the user can see; the selected tab only narrows the list.

## API

| Request | Result |
|---|---|
| `GET /api/v1/reports/tasks?kind=attention\|overdue\|unassigned&limit=1..100&cursor=…` | `{asOf, kind, counts{overdue, unassigned, attention}, items[], nextCursor}`, due date first, then task id |
| `GET /api/v1/reports/tasks/export?kind=…` | `text/csv` attachment `carebridge-tasks-<kind>-<asOf>.csv`, at most 5,000 rows |

Each item has the task id, the case (id, reference, care unit code, status), kind, title, audience,
status, due date, `daysOverdue`, `overdue`, `unassigned` and the assignee's display name. Patient
names, task instructions and note text are left out: the report says what needs follow-up and
where, the case page says the rest.

Paging is by keyset: `nextCursor` is an opaque token for the last row's due date and task id, so a
task that is completed between two pages does not shift the next page. Anything that is not a
cursor this API wrote is refused with 400 `invalid_parameter` (`cursor`), as are unknown kinds and
limits outside 1–100. The default is `kind=attention`, `limit=25`.

### CSV export

* Columns: `case_reference, care_unit, case_status, task_title, task_kind, audience, task_status,
  due_date, days_overdue, assignee, needs`. The header row is always present, also for an empty
  report.
* Every field is quoted, quotes are doubled and lines end with CRLF (RFC 4180).
* **Formula-safe:** a cell that starts with `=`, `+`, `-`, `@`, a tab or a carriage return (or the
  full-width `＝ ＋ － ＠`) gets a leading apostrophe, so a spreadsheet shows it as text and never
  evaluates it. Other control characters, including U+2028/U+2029, become a space so no value can
  start a new row.
* `Cache-Control: no-store`, `X-Content-Type-Options: nosniff`.
* `CareBridge-Export-Rows` gives the number of rows; `CareBridge-Export-Truncated: true` means
  more than 5,000 tasks matched and only the first 5,000 (earliest due) were written.

## Dashboard

`/staff/reports` (navigation "Follow-up report", shown when the account holds `report.read`):

* three tabs — Needs follow-up, Overdue, Unassigned — each with its count; the tab is kept in
  the URL (`?kind=`);
* one line with the report day and all three counts, and a **Download CSV** link for the current
  tab;
* a table (cards on phones) with the due date, task, case link, assignee and what the task needs
  in words ("3 days overdue · nobody assigned"), never colour alone;
* **Show more** appends the next page;
* an empty tab says what was checked and when, and points to the other tab when that one has tasks:
  "Nothing needs follow-up as of 14 Dec 2026: no open task in your cases is overdue or unassigned.
  Only to-do and in-progress tasks of open cases you are on are counted; done and cancelled tasks
  never appear."

## Storage

`V11__task_report.sql` adds the permission rows and the partial index
`care_plan_tasks_open_due_idx (care_unit_id, due_date, id) WHERE status IN ('todo', 'in_progress')`,
which matches the report's filter and order. Query plans and timings on a larger synthetic data set
are still to be measured.

## Tests

* `TaskReportApiTest` — scope (other units, other care teams, a coordinator with no cases), counts,
  kinds, cursor pages, refused roles and parameters, CSV headers and a formula title.
* `CsvCellsTest` — formula prefixes, quoting, control characters, cursor round trip and PostgreSQL
  uuid order.
* `TaskReportStoreIT` — the JDBC store on PostgreSQL with the demo seed: finished tasks and closed
  cases left out, keyset pages without gaps, and the partial index.
