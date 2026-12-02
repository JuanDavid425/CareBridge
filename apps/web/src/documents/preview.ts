import type { LineView, PreviewView } from './types';

/**
 * Turns a preview into numbered lines using the server's offsets, which count Unicode code points
 * (not UTF-16 units), and checks that the text, offsets and hash still agree before anything is
 * shown as the source of a statement.
 */

export interface PreviewLine extends LineView {
  text: string;
}

export interface PreparedPreview {
  lines: PreviewLine[];
  /** Problems with the offsets themselves; empty when every line lines up with the text. */
  offsetProblems: string[];
}

export function prepareLines(text: string, lines: LineView[]): PreparedPreview {
  const codePoints = Array.from(text);
  const problems: string[] = [];
  let expectedStart = 0;
  const prepared = lines.map((line, index) => {
    if (line.number !== index + 1) problems.push(`Line ${index + 1} is numbered ${line.number}.`);
    if (line.start !== expectedStart) problems.push(`Line ${line.number} starts at ${line.start}, expected ${expectedStart}.`);
    if (line.end < line.start || line.end > codePoints.length) {
      problems.push(`Line ${line.number} ends outside the text.`);
    }
    const slice = codePoints.slice(line.start, line.end).join('');
    if (slice.includes('\n')) problems.push(`Line ${line.number} contains a line break.`);
    if (line.end < codePoints.length && codePoints.at(line.end) !== '\n') {
      problems.push(`Line ${line.number} does not end at a line break.`);
    }
    expectedStart = line.end + 1;
    return { ...line, text: slice };
  });
  const coveredTo = lines.at(-1)?.end ?? 0;
  const tail = codePoints.slice(coveredTo).join('');
  if (tail !== '' && tail !== '\n') problems.push('Text after the last line is not covered by any line.');
  return { lines: prepared, offsetProblems: problems };
}

export async function sha256Hex(text: string): Promise<string> {
  const digest = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(text));
  return Array.from(new Uint8Array(digest), (byte) => byte.toString(16).padStart(2, '0')).join('');
}

export type TextCheck = 'verified' | 'hash-mismatch' | 'offset-mismatch';

/** Re-checks in the browser what the server verified: text hash and line offsets. */
export async function checkPreview(preview: PreviewView, expectedTextSha256: string): Promise<TextCheck> {
  const hash = await sha256Hex(preview.text);
  if (hash !== preview.textSha256 || hash !== expectedTextSha256) return 'hash-mismatch';
  if (Array.from(preview.text).length !== preview.charCount) return 'offset-mismatch';
  return prepareLines(preview.text, preview.lines).offsetProblems.length === 0 ? 'verified' : 'offset-mismatch';
}

/** The first 12 hex digits, enough to tell versions apart on screen. */
export function shortHash(hash: string): string {
  return hash.slice(0, 12);
}

export type DiffKind = 'same' | 'changed' | 'removed' | 'added';

export interface DiffRow {
  kind: DiffKind;
  left?: PreviewLine;
  right?: PreviewLine;
}

/** Above this many cells the middle of a diff is shown as one changed block instead. */
const MAX_DIFF_CELLS = 2_000_000;

/** Index access for arrays the loops below never read past. */
function at<T>(items: readonly T[], index: number): T {
  const item = items[index];
  if (item === undefined) throw new RangeError(`No item at ${index}`);
  return item;
}

/**
 * Pairs the lines of two versions for a side-by-side view: equal lines side by side, removed and
 * added lines on their own side, and a removed line directly followed by an added one as a change.
 */
export function diffLines(left: PreviewLine[], right: PreviewLine[]): DiffRow[] {
  const text = (lines: PreviewLine[], i: number) => at(lines, i).text;
  let prefix = 0;
  while (prefix < left.length && prefix < right.length && text(left, prefix) === text(right, prefix)) prefix++;
  let suffix = 0;
  while (
    suffix < left.length - prefix &&
    suffix < right.length - prefix &&
    text(left, left.length - 1 - suffix) === text(right, right.length - 1 - suffix)
  ) {
    suffix++;
  }
  const a = left.slice(prefix, left.length - suffix);
  const b = right.slice(prefix, right.length - suffix);

  const rows: DiffRow[] = left.slice(0, prefix).map((line, i) => ({ kind: 'same', left: line, right: at(right, i) }));
  rows.push(...pairChanges(middleOps(a, b)));
  for (let i = 0; i < suffix; i++) {
    rows.push({ kind: 'same', left: at(left, left.length - suffix + i), right: at(right, right.length - suffix + i) });
  }
  return rows;
}

type Op =
  | { op: 'same'; left: PreviewLine; right: PreviewLine }
  | { op: 'del'; left: PreviewLine }
  | { op: 'add'; right: PreviewLine };

function middleOps(a: PreviewLine[], b: PreviewLine[]): Op[] {
  if (a.length * b.length > MAX_DIFF_CELLS) {
    return [...a.map((left): Op => ({ op: 'del', left })), ...b.map((right): Op => ({ op: 'add', right }))];
  }
  const aText = a.map((line) => line.text);
  const bText = b.map((line) => line.text);
  // Longest common subsequence, filled from the end so the walk below goes forwards.
  const width = b.length + 1;
  const table = new Uint32Array((a.length + 1) * width);
  const cell = (i: number, j: number) => table[i * width + j] ?? 0;
  for (let i = a.length - 1; i >= 0; i--) {
    for (let j = b.length - 1; j >= 0; j--) {
      table[i * width + j] =
        aText[i] === bText[j] ? cell(i + 1, j + 1) + 1 : Math.max(cell(i + 1, j), cell(i, j + 1));
    }
  }
  const ops: Op[] = [];
  let i = 0;
  let j = 0;
  while (i < a.length && j < b.length) {
    if (aText[i] === bText[j]) ops.push({ op: 'same', left: at(a, i++), right: at(b, j++) });
    else if (cell(i + 1, j) >= cell(i, j + 1)) ops.push({ op: 'del', left: at(a, i++) });
    else ops.push({ op: 'add', right: at(b, j++) });
  }
  while (i < a.length) ops.push({ op: 'del', left: at(a, i++) });
  while (j < b.length) ops.push({ op: 'add', right: at(b, j++) });
  return ops;
}

/** Runs of removals followed by additions become "changed" rows, paired line by line. */
function pairChanges(ops: Op[]): DiffRow[] {
  const rows: DiffRow[] = [];
  let removed: PreviewLine[] = [];
  let added: PreviewLine[] = [];
  const flush = () => {
    const paired = Math.min(removed.length, added.length);
    for (let p = 0; p < paired; p++) rows.push({ kind: 'changed', left: at(removed, p), right: at(added, p) });
    for (const line of removed.slice(paired)) rows.push({ kind: 'removed', left: line });
    for (const line of added.slice(paired)) rows.push({ kind: 'added', right: line });
    removed = [];
    added = [];
  };
  for (const op of ops) {
    if (op.op === 'same') {
      flush();
      rows.push({ kind: 'same', left: op.left, right: op.right });
    } else if (op.op === 'del') {
      // A removal after additions starts a new run.
      if (added.length > 0) flush();
      removed.push(op.left);
    } else {
      added.push(op.right);
    }
  }
  flush();
  return rows;
}

/** `?line=` from the URL as a line number of this preview, or undefined. */
export function selectedLine(raw: string | null, lineCount: number): number | undefined {
  if (!raw || !/^[1-9][0-9]{0,4}$/.test(raw)) return undefined;
  const line = Number(raw);
  return line <= lineCount ? line : undefined;
}
