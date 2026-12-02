# Week 3 — Synthetic case registry and source documents

## Done

- Synthetic patients and discharge cases (V4) with a status lifecycle where each move needs its
  own permission, an append-only case history, and versioned updates (`ETag` / `If-Match`).
- Case list scoped in the query (search, status, due date, paging), create form, detail page with
  the next allowed steps and edit form; 12 seeded demo cases.
- Tests for every illegal status move and for two tabs racing on the same case, on PostgreSQL
  too; [case lifecycle](../cases/lifecycle.md) with screenshots.
- Source documents (V5): immutable, gap-free versions with content and text SHA-256, files in
  content-addressed storage, strict text extraction with code-point line offsets, and previews
  that re-verify both hashes.
- Upload form on the case page, and a document page with versions beside the numbered text,
  line offsets on selection, and a side-by-side comparison of two versions. Refused files say
  what to change; the browser re-checks the text hash and offsets before showing a note.
- [Synthetic notes](../documents/synthetic-notes.md): allowed formats, access, retention
  assumptions and sample notes used by the end-to-end tests.
- End-to-end tests for upload, preview offsets, new versions, comparison, refused files,
  reviewer read-only access, another unit's coordinator getting nothing, and the phone layout.
- CI: `pnpm audit --prod` on the web app; document tests keep note text out of the Playwright
  report.

## Fixed

- A status change from a stale tab was answered with 409 instead of 412, so the page could not
  offer a reload. If-Match is now checked before the transition.

## Known gaps

- Dev-only tooling has open advisories (Vitest 3 pulls `tinypool` and `@vitest/mocker`); the
  fix is the Vitest 4 upgrade. Nothing shipped to browsers is affected.
- Markdown notes are shown as plain text; there is no rendered view.

## Next (week 4)

- Care plans and task assignments built from the case and its source notes.
