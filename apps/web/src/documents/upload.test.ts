import { describe, expect, it } from 'vitest';
import { ApiRequestError } from '../api/client';
import {
  checkFileMeta,
  formatBytes,
  hasSyntheticMarker,
  MAX_NOTE_BYTES,
  precheckFile,
  uploadProblem,
  validateNewDocument,
} from './upload';

describe('checkFileMeta', () => {
  it('accepts plain .txt and .md names within the size limit', () => {
    expect(checkFileMeta({ name: 'discharge-summary.md', size: 10 })).toBeUndefined();
    expect(checkFileMeta({ name: 'Nursing note 2.TXT', size: MAX_NOTE_BYTES })).toBeUndefined();
  });

  it('refuses other types before reading the file', () => {
    expect(checkFileMeta({ name: 'scan.pdf', size: 10 })).toMatch(/\.txt or \.md/);
    expect(checkFileMeta({ name: 'note', size: 10 })).toMatch(/\.txt or \.md/);
    expect(checkFileMeta({ name: 'note.txt.exe', size: 10 })).toMatch(/\.txt or \.md/);
  });

  it('refuses names the API would not store', () => {
    expect(checkFileMeta({ name: '.hidden.txt', size: 10 })).toMatch(/Rename/);
    expect(checkFileMeta({ name: 'note<script>.txt', size: 10 })).toMatch(/Rename/);
    expect(checkFileMeta({ name: `${'a'.repeat(118)}.txt`, size: 10 })).toMatch(/Rename/);
  });

  it('refuses empty and oversized files', () => {
    expect(checkFileMeta({ name: 'a.txt', size: 0 })).toBe('The file is empty.');
    expect(checkFileMeta({ name: 'a.txt', size: MAX_NOTE_BYTES + 1 })).toMatch(/256 KiB/);
  });
});

describe('hasSyntheticMarker', () => {
  it('finds the marker in the first five non-blank lines, in any case', () => {
    expect(hasSyntheticMarker('﻿\n\nSynthetic note\nbody')).toBe(true);
    expect(hasSyntheticMarker('a\nb\nc\nd\nAna Ruiz (DEMO)')).toBe(true);
  });

  it('does not accept the marker later or inside a word', () => {
    expect(hasSyntheticMarker('a\nb\nc\nd\ne\nSYNTHETIC')).toBe(false);
    expect(hasSyntheticMarker('NONSYNTHETICS only')).toBe(false);
    expect(hasSyntheticMarker('DEMO without brackets')).toBe(false);
  });
});

describe('precheckFile', () => {
  it('reads the text only when name and size pass', async () => {
    expect(await precheckFile(new File(['SYNTHETIC NOTE (DEMO)\nok'], 'n.txt'))).toBeUndefined();
    expect(await precheckFile(new File(['A real-looking note'], 'n.txt'))).toMatch(/Only invented notes/);
    expect(await precheckFile(new File(['SYNTHETIC'], 'n.docx'))).toMatch(/\.txt or \.md/);
  });
});

describe('uploadProblem', () => {
  it('explains each refusal code and keeps the request id', () => {
    const problem = uploadProblem(new ApiRequestError(422, 'not_utf8', 'server text', 'req-1'));
    expect(problem).toEqual({ message: expect.stringMatching(/UTF-8/), fields: {}, stale: false, requestId: 'req-1' });
  });

  it('falls back to the server message for unknown codes', () => {
    expect(uploadProblem(new ApiRequestError(409, 'something_new', 'Server says no.'))?.message).toBe('Server says no.');
  });

  it('marks a stale version so the page can offer a reload', () => {
    expect(uploadProblem(new ApiRequestError(412, 'stale_version', 'x'))?.stale).toBe(true);
  });

  it('passes field errors through', () => {
    const problem = uploadProblem(new ApiRequestError(422, 'validation_failed', 'x', undefined, { title: 'Enter a title.' }));
    expect(problem?.fields).toEqual({ title: 'Enter a title.' });
  });

  it('leaves sign-in, access and missing documents to the page', () => {
    for (const status of [401, 403, 404]) {
      expect(uploadProblem(new ApiRequestError(status, 'x', 'x'))).toBeUndefined();
    }
  });
});

describe('validateNewDocument', () => {
  const file = new File(['SYNTHETIC'], 'n.txt');

  it('needs a file, a kind and a title', () => {
    expect(validateNewDocument({ kind: '', title: '  ' })).toEqual({
      file: 'Choose a file to upload.',
      kind: 'Choose a document kind.',
      title: 'Enter a title.',
    });
    expect(validateNewDocument({ file, kind: 'nursing_note', title: 'Day 2' })).toEqual({});
  });

  it('measures the title after collapsing whitespace, like the API', () => {
    expect(validateNewDocument({ file, kind: 'other', title: `a${' '.repeat(200)}b` })).toEqual({});
    expect(validateNewDocument({ file, kind: 'other', title: 'a'.repeat(121) }).title).toMatch(/120/);
  });
});

describe('formatBytes', () => {
  it('uses KiB like the limits', () => {
    expect(formatBytes(512)).toBe('512 B');
    expect(formatBytes(1536)).toBe('1.5 KiB');
    expect(formatBytes(256 * 1024)).toBe('256 KiB');
  });
});
