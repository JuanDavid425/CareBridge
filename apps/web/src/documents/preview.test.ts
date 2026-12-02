import { describe, expect, it } from 'vitest';
import { checkPreview, diffLines, prepareLines, selectedLine, sha256Hex, type PreviewLine } from './preview';
import type { LineView, PreviewView } from './types';

/** Offsets as the API computes them: code points, end exclusive, no newline, no extra last line. */
function spans(text: string): LineView[] {
  const cps = Array.from(text);
  const lines: LineView[] = [];
  let start = 0;
  for (let i = 0; i <= cps.length; i++) {
    if (i === cps.length || cps[i] === '\n') {
      if (i === cps.length && start === cps.length && lines.length > 0) break;
      lines.push({ number: lines.length + 1, start, end: i });
      start = i + 1;
    }
  }
  return lines;
}

function lines(...texts: string[]): PreviewLine[] {
  let start = 0;
  return texts.map((text, i) => {
    const line = { number: i + 1, start, end: start + Array.from(text).length, text };
    start = line.end + 1;
    return line;
  });
}

async function preview(text: string): Promise<PreviewView> {
  return {
    documentId: 'd',
    version: 1,
    mediaType: 'text/plain',
    contentSha256: 'c'.repeat(64),
    textSha256: await sha256Hex(text),
    offsetUnit: 'code_point',
    charCount: Array.from(text).length,
    text,
    lines: spans(text),
  };
}

describe('prepareLines', () => {
  it('cuts lines by code points, so astral characters do not shift later lines', () => {
    const text = 'SYNTHETIC 🩺 note\nsecond line\n';
    const { lines: prepared, offsetProblems } = prepareLines(text, spans(text));
    expect(offsetProblems).toEqual([]);
    expect(prepared.map((l) => l.text)).toEqual(['SYNTHETIC 🩺 note', 'second line']);
    expect(prepared[1]?.start).toBe(17);
  });

  it('keeps blank lines', () => {
    const text = 'a\n\nb';
    expect(prepareLines(text, spans(text)).lines.map((l) => l.text)).toEqual(['a', '', 'b']);
  });

  it('reports offsets counted in UTF-16 units instead of code points', () => {
    const text = '🩺 a\nb';
    const utf16 = [
      { number: 1, start: 0, end: 4 },
      { number: 2, start: 5, end: 6 },
    ];
    expect(prepareLines(text, utf16).offsetProblems.length).toBeGreaterThan(0);
  });

  it('reports gaps, overlaps and uncovered text', () => {
    const text = 'one\ntwo\nthree';
    expect(prepareLines(text, [{ number: 1, start: 0, end: 3 }]).offsetProblems).toContain(
      'Text after the last line is not covered by any line.',
    );
    expect(
      prepareLines(text, [
        { number: 1, start: 0, end: 3 },
        { number: 2, start: 3, end: 7 },
      ]).offsetProblems[0],
    ).toMatch(/starts at 3/);
  });
});

describe('checkPreview', () => {
  it('verifies an untouched preview', async () => {
    const p = await preview('SYNTHETIC\nline two\n');
    expect(await checkPreview(p, p.textSha256)).toBe('verified');
  });

  it('flags text that no longer matches the recorded hash', async () => {
    const p = await preview('SYNTHETIC\nline two\n');
    expect(await checkPreview({ ...p, text: 'SYNTHETIC\nline 2!\n' }, p.textSha256)).toBe('hash-mismatch');
    expect(await checkPreview(p, 'f'.repeat(64))).toBe('hash-mismatch');
  });

  it('flags offsets that do not match the text', async () => {
    const p = await preview('SYNTHETIC\nline two\n');
    expect(await checkPreview({ ...p, lines: [{ number: 1, start: 0, end: 4 }] }, p.textSha256)).toBe(
      'offset-mismatch',
    );
    expect(await checkPreview({ ...p, charCount: 3 }, p.textSha256)).toBe('offset-mismatch');
  });

  it('hashes UTF-8 like the server', async () => {
    expect(await sha256Hex('abc')).toBe('ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad');
  });
});

describe('diffLines', () => {
  const kinds = (rows: ReturnType<typeof diffLines>) => rows.map((r) => r.kind);

  it('marks identical versions as the same throughout', () => {
    expect(kinds(diffLines(lines('a', 'b'), lines('a', 'b')))).toEqual(['same', 'same']);
  });

  it('pairs an edited line as changed and keeps the rest aligned', () => {
    const rows = diffLines(lines('SYNTHETIC', 'Dose 5 mg', 'Call Friday'), lines('SYNTHETIC', 'Dose 10 mg', 'Call Friday'));
    expect(kinds(rows)).toEqual(['same', 'changed', 'same']);
    expect(rows[1]?.left?.text).toBe('Dose 5 mg');
    expect(rows[1]?.right?.text).toBe('Dose 10 mg');
    expect(rows[2]?.left?.number).toBe(3);
  });

  it('shows inserted and removed lines on their own side', () => {
    expect(kinds(diffLines(lines('a', 'c'), lines('a', 'b', 'c')))).toEqual(['same', 'added', 'same']);
    expect(kinds(diffLines(lines('a', 'b', 'c'), lines('a', 'c')))).toEqual(['same', 'removed', 'same']);
  });

  it('keeps every line of both sides exactly once, in order', () => {
    const left = lines('x', 'a', 'b', 'c', 'd');
    const right = lines('a', 'y', 'c', 'd', 'z', 'w');
    const rows = diffLines(left, right);
    expect(rows.flatMap((r) => (r.left ? [r.left.number] : []))).toEqual([1, 2, 3, 4, 5]);
    expect(rows.flatMap((r) => (r.right ? [r.right.number] : []))).toEqual([1, 2, 3, 4, 5, 6]);
  });

  it('handles empty sides', () => {
    expect(kinds(diffLines([], lines('a')))).toEqual(['added']);
    expect(kinds(diffLines(lines('a'), []))).toEqual(['removed']);
  });
});

describe('selectedLine', () => {
  it('accepts only line numbers inside the preview', () => {
    expect(selectedLine('3', 10)).toBe(3);
    expect(selectedLine('11', 10)).toBeUndefined();
    expect(selectedLine('0', 10)).toBeUndefined();
    expect(selectedLine('2e1', 10)).toBeUndefined();
    expect(selectedLine(null, 10)).toBeUndefined();
  });
});
