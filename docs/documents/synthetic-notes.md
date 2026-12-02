# Synthetic source notes

Coordinators attach invented clinical notes to a case. Later features (AI-drafted care plans) will
cite these notes by line and character offset, so a note is kept exactly as uploaded, every change
is a new version, and the text shown is checked against its recorded hashes each time.

## Allowed files

| Rule | Limit | Refusal code |
|---|---|---|
| Format | `.txt` (plain text) or `.md` (Markdown, shown as plain text, never rendered as HTML) | 415 `unsupported_type` |
| File name | Letters, digits, spaces, dots, hyphens, underscores; at most 120 characters; no leading dot | 422 `invalid_file_name` |
| Encoding | Strict UTF-8; a BOM is allowed and removed | 422 `not_utf8` |
| Characters | No control characters other than tab and line breaks (catches binaries renamed to `.txt`) | 422 `binary_content` |
| Size | At most 256 KiB, not empty | 413 `file_too_large`, 422 `empty_file` |
| Lines | At most 5,000 lines and 4,000 characters per line | 422 `too_many_lines`, `line_too_long` |
| Marker | `SYNTHETIC` or `(DEMO)` in one of the first five non-blank lines | 422 `missing_synthetic_marker` |
| New version | Must differ from the current text | 409 `unchanged_content` |
| Case | Closed cases take no new documents or versions, but stay readable | 409 `case_closed` |

Word, PDF, images and spreadsheets are refused on purpose: they can hide content the preview
would not show, and nothing in the demo needs them.

The browser checks the name, size and marker before sending, to save a round trip; the API
applies every rule again (`NoteTextExtractor`) and is the one that decides. Every refusal shows
what to change and the request id from the error envelope.

## Preview and offsets

The stored text has line endings converted to LF and Unicode normalized to NFC. Line offsets
count **Unicode code points** from the start of that text, end exclusive, without the newline:
an accented letter or an emoji counts as one, however many UTF-8 bytes or UTF-16 units it takes.

The document page (`/staff/cases/{caseId}/documents/{documentId}`) shows the versions next to the
text. Selecting a line number shows its offsets and puts `?line=` in the address; `?v=` picks a
version and `?compare=` puts a second version beside it with changed, removed and added lines
marked. After a new version is uploaded the page opens that comparison.

Each preview is checked twice: the API re-reads the stored bytes and must reproduce both hashes
(otherwise 500 `integrity_check_failed` and nothing is shown), and the browser hashes the text it
received and checks the line offsets against it. If either check fails the page says not to rely
on the text.

## Access

| Who | Can |
|---|---|
| Coordinator on the case's care team | Upload notes and new versions, read all versions |
| Reviewer on the case's care team | Read all versions; no upload |
| Anyone else (other units, patients, caregivers, admins) | Nothing: 403/404, no title or text |

See the [role matrix](../security/role-matrix.md).

## Retention assumptions

These hold for the demo; a real deployment would need its own retention policy.

- Versions are immutable and never deleted by the application (the V5 triggers refuse updates to
  identity columns and deletes). A mistake is corrected by uploading a new version.
- File bytes live in content-addressed storage (`CAREBRIDGE_DOCUMENT_DIR`, files `0600`, named by
  their SHA-256). Identical files share one object.
- Nothing is kept outside the database and that directory: no thumbnails, caches or search
  indexes. Previews are sent with `Cache-Control: no-store`.
- The demo is reset by dropping the database and emptying the document directory together.
- Logs carry document ids, sizes and hashes only, never file names or text. The document
  end-to-end tests turn off Playwright traces, screenshots and videos, so the report CI keeps on
  failure contains no note text.
- If a real note is ever uploaded, follow
  [If real data shows up](../security/synthetic-data-policy.md#if-real-data-shows-up): delete the
  rows and the stored object, and record what happened without repeating it.

## Sample notes

[`samples/`](samples/) holds invented notes for demos and the end-to-end tests:

| File | Shows |
|---|---|
| [`discharge-summary-v1.md`](samples/discharge-summary-v1.md) | Markdown discharge summary with an accented name (offsets in code points) |
| [`discharge-summary-v2.md`](samples/discharge-summary-v2.md) | The same summary corrected: one dose changed, one line edited, one added |
| [`nursing-note-night.txt`](samples/nursing-note-night.txt) | Plain text with Windows (CRLF) line endings, stored with LF |

Upload `v1`, then add `v2` as a new version to see the side-by-side comparison.
