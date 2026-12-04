# Week 4 — Care plans & assignments

## Done

- Care plan schema (V6): one plan per case with a forward-only revision, manual tasks with their
  own version and status (to do → in progress → done, or cancelled with a reason), assignees
  limited to the case unit's coordinators and reviewers, an append-only audit trail that stores
  field names and content hashes instead of task text, and the table for AI proposals (week 5).
- Task create, edit, assign and move endpoints with `If-Match` versions; the plan is frozen while
  the case is with the reviewer and closed cases refuse every write.
- Publishing: only the case's reviewer publishes the revision they looked at. The publication is
  an append-only snapshot with a SHA-256 digest; incomplete plans are refused with one line per
  task, stale revisions with a reload prompt. See
  [ADR 0002](../adr/0002-care-plan-publication-record.md).
- Coordinator board on the case page: columns by status, due-date editor, assignee select, cancel
  with a reason, add-task form, and the publication state in words ("Changed since last
  publication: patients still see version 1").
- [Care plan approval and UX labels](../careplan/approval-and-labels.md) with no-AI screenshots;
  a Vitest check keeps its label tables equal to the UI.
- Playwright `e2e/careplan.spec.ts`: discharge case → planned tasks → refused publish → request
  changes → fixed plan published as version 1 → case activated → work on the active plan → stale
  reviewer page reloads → version 2 without the cancelled task; plus the board on a phone.

## Fixed

- The publish refusal showed its warning icon on a line of its own, above the message.
- Assignee selects and inline date fields on task cards used the browser's small default font,
  and once styled they widened the card past its column; the card grid now lets them shrink.

## Known gaps

- A reviewer can activate a case whose plan was never published; the case lifecycle should
  require a publication once the patient portal reads it (week 6).
- The board has no drag and drop; moves are buttons, which also keeps them keyboard friendly.
- Dev-only advisories from Vitest 3 are still open (Vitest 4 upgrade pending).

## Next (week 5)

- AI extraction contract with a mock provider: proposals tied to source note spans, reviewed by a
  person before they become tasks.
