import { ApiRequestError } from '../api/client';
import type { DocumentKind } from './types';

/**
 * Checks the browser can make before sending a note, mirroring `NoteTextExtractor` on the API.
 * They only save a round trip: the server applies every rule again and is the one that decides.
 */

export const MAX_NOTE_BYTES = 256 * 1024;
export const MAX_FILE_NAME = 120;
export const MAX_TITLE = 120;
export const MARKER_WINDOW = 5;

const FILE_NAME = /^[A-Za-z0-9][A-Za-z0-9._ -]*\.(txt|md)$/;
const MARKER = /(?<![A-Za-z])SYNTHETIC(?![A-Za-z])|\(DEMO\)/i;

export const kindLabel: Record<DocumentKind, string> = {
  discharge_summary: 'Discharge summary',
  nursing_note: 'Nursing note',
  medication_list: 'Medication list',
  therapy_note: 'Therapy note',
  other: 'Other note',
};

/** "12.4 KiB" style sizes, in the units the limits are written in. */
export function formatBytes(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`;
  const kib = bytes / 1024;
  return `${kib < 10 ? kib.toFixed(1) : Math.round(kib)} KiB`;
}

/** The problem with a file's name or size, or undefined when it may be sent. */
export function checkFileMeta(file: { name: string; size: number }): string | undefined {
  const name = file.name.slice(Math.max(file.name.lastIndexOf('/'), file.name.lastIndexOf('\\')) + 1).trim();
  const dot = name.lastIndexOf('.');
  const extension = dot < 0 ? '' : name.slice(dot + 1).toLowerCase();
  if (extension !== 'txt' && extension !== 'md') return 'Upload a .txt or .md file.';
  const normalized = name.slice(0, dot + 1) + extension;
  if (normalized.length > MAX_FILE_NAME || !FILE_NAME.test(normalized)) {
    return `Rename the file using letters, digits, spaces, dots, hyphens and underscores (at most ${MAX_FILE_NAME} characters).`;
  }
  if (file.size === 0) return 'The file is empty.';
  if (file.size > MAX_NOTE_BYTES) return `The file is ${formatBytes(file.size)}; notes can be at most 256 KiB.`;
  return undefined;
}

/** True when one of the first five non-blank lines declares the note invented. */
export function hasSyntheticMarker(text: string): boolean {
  const lines = text
    .replace(/^﻿/, '')
    .split(/\r\n|\r|\n/)
    .filter((line) => line.trim() !== '')
    .slice(0, MARKER_WINDOW);
  return lines.some((line) => MARKER.test(line));
}

/** Everything the browser can check, reading the file only when its name and size pass. */
export async function precheckFile(file: File): Promise<string | undefined> {
  const problem = checkFileMeta(file);
  if (problem) return problem;
  const text = await file.text();
  if (!hasSyntheticMarker(text)) return markerAdvice;
  return undefined;
}

const markerAdvice =
  'Only invented notes can be uploaded. Put SYNTHETIC or (DEMO) in one of the first five lines, for example a first line "SYNTHETIC NOTE (DEMO)".';

/** What to tell people for each refusal code; the API message is kept for anything unknown. */
const guidance: Record<string, string> = {
  empty_file: 'The file has no text. Choose the note itself, not an empty file.',
  file_too_large: 'Notes can be at most 256 KiB. Split the note or remove pasted material.',
  unsupported_type: 'Upload a plain text (.txt) or Markdown (.md) file. Word, PDF and images are not accepted.',
  invalid_file_name: 'Rename the file using letters, digits, spaces, dots, hyphens and underscores.',
  not_utf8: 'The file is not UTF-8 text. Save it again as UTF-8 and retry.',
  binary_content: 'The file contains control characters, so it looks like a binary file renamed to .txt.',
  too_many_lines: 'Notes can have at most 5,000 lines.',
  line_too_long: 'One line is longer than 4,000 characters. Add line breaks and retry.',
  missing_synthetic_marker: markerAdvice,
  unchanged_content: 'This file has the same text as the current version, so no new version was added.',
  case_closed: 'This case is closed. Its documents can still be read, but no files can be added.',
};

export interface UploadProblem {
  message: string;
  /** Validation messages per form field (`file`, `kind`, `title`). */
  fields: Record<string, string>;
  /** A newer version exists: the person has to reload before adding one. */
  stale: boolean;
  requestId?: string;
}

/** Turns a failed upload into what the form shows. 401/403/404 are left to the page. */
export function uploadProblem(error: unknown): UploadProblem | undefined {
  if (!(error instanceof ApiRequestError)) {
    return { message: 'Something went wrong. Please try again.', fields: {}, stale: false };
  }
  if (error.status === 401 || error.status === 403 || error.status === 404) return undefined;
  if (error.status === 412) {
    return {
      message: 'Someone added a newer version since you opened this document. Reload it before uploading.',
      fields: {},
      stale: true,
      requestId: error.requestId,
    };
  }
  if (error.code === 'validation_failed') {
    return { message: 'Some fields need attention.', fields: error.fields, stale: false, requestId: error.requestId };
  }
  return {
    message: guidance[error.code] ?? error.message,
    fields: {},
    stale: false,
    requestId: error.requestId,
  };
}

export interface NewDocumentErrors {
  file?: string;
  kind?: string;
  title?: string;
}

export function validateNewDocument(values: { file?: File; kind: string; title: string }): NewDocumentErrors {
  const errors: NewDocumentErrors = {};
  if (!values.file) errors.file = 'Choose a file to upload.';
  if (!values.kind) errors.kind = 'Choose a document kind.';
  const title = values.title.trim().replace(/\s+/g, ' ');
  if (!title) errors.title = 'Enter a title.';
  else if (title.length > MAX_TITLE) errors.title = `Use at most ${MAX_TITLE} characters.`;
  return errors;
}
