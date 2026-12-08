import type { PreviewLine } from '../documents/preview';
import type { Confidence, JobView, ProposalView } from './types';

/**
 * Presentation helpers for model-proposed tasks. Spans are code-point offsets, like the preview
 * lines, so highlighting works on code points too (an emoji is one, not two).
 */

export const confidenceLabel: Record<Confidence, string> = {
  high: 'High confidence',
  medium: 'Medium confidence',
  low: 'Low confidence',
};

/** Said next to every label: it is the model's estimate, not a reason to skip review. */
export const CONFIDENCE_NOTE = "The model's own estimate. Every proposal still needs a reviewer.";

const failureText: Record<string, string> = {
  model_unavailable: 'The model could not be reached.',
  invalid_output: 'The model did not answer in the expected format.',
  queue_full: 'Too many notes are being read right now.',
  internal_error: 'Something went wrong while reading the note.',
};

const rejectionText: Record<string, string> = {
  unsupported_kind: 'a task kind that cannot be proposed',
  invalid_audience: 'an unknown audience',
  invalid_title: 'a missing or too long title',
  invalid_instructions: 'instructions that are too long',
  invalid_due: 'a due time outside 0–90 days',
  invalid_confidence: 'no confidence label',
  missing_span: 'no source span',
  span_out_of_range: 'a source span outside the note',
  span_too_long: 'a source span that is too long',
  quote_mismatch: 'a quote that does not match the note',
  duplicate: 'a duplicate',
  too_many: 'more proposals than allowed',
  missing_item: 'an empty item',
};

/** One sentence about a run, for the status line beside the note. */
export function jobSummary(job: JobView): string {
  switch (job.status) {
    case 'queued':
      return 'Waiting to read the note…';
    case 'running':
      return 'Reading the note…';
    case 'failed':
      return `Reading failed: ${failureText[job.failureCode ?? ''] ?? 'unknown reason.'} You can try again.`;
    case 'succeeded': {
      const found =
        job.proposalCount === 0
          ? 'No tasks found in this version.'
          : `${job.proposalCount} ${job.proposalCount === 1 ? 'task' : 'tasks'} proposed for review.`;
      return job.rejectedCount === 0 ? found : `${found} ${rejectedSummary(job)}`;
    }
  }
}

/** "2 suggestions were dropped: a quote that does not match the note (1), a duplicate (1)." */
export function rejectedSummary(job: Pick<JobView, 'rejectedCount' | 'rejectionCodes'>): string {
  if (job.rejectedCount === 0) return '';
  const counts = new Map<string, number>();
  for (const entry of job.rejectionCodes) {
    const code = entry.slice(entry.indexOf(':') + 1);
    counts.set(code, (counts.get(code) ?? 0) + 1);
  }
  const reasons = [...counts].map(([code, n]) => `${rejectionText[code] ?? code} (${n})`).join(', ');
  const noun = job.rejectedCount === 1 ? 'suggestion was' : 'suggestions were';
  return `${job.rejectedCount} ${noun} dropped: ${reasons}.`;
}

export function isRunning(job: JobView | undefined): boolean {
  return job !== undefined && (job.status === 'queued' || job.status === 'running');
}

/** The newest run over this document version, if any (jobs come newest first). */
export function latestJobFor(jobs: JobView[], documentId: string, version: number): JobView | undefined {
  return jobs.find((j) => j.documentId === documentId && j.sourceVersion === version);
}

export function dueText(dueInDays: number | null): string {
  if (dueInDays === null) return 'No time given';
  if (dueInDays === 0) return 'On the day of discharge';
  return `${dueInDays} ${dueInDays === 1 ? 'day' : 'days'} after discharge`;
}

/** Line numbers a span touches, for "lines 3–4". */
export function spanLines(span: { start: number; end: number }, lines: PreviewLine[]): number[] {
  return lines.filter((l) => l.start < span.end && span.start < Math.max(l.end, l.start + 1)).map((l) => l.number);
}

export function linesLabel(numbers: number[]): string {
  if (numbers.length === 0) return 'outside the text';
  const first = numbers[0];
  const last = numbers[numbers.length - 1];
  return first === last ? `line ${first}` : `lines ${first}–${last}`;
}

export interface Segment {
  text: string;
  marked: boolean;
}

/** A line split into unmarked and marked parts for a span (code points, end exclusive). */
export function highlightLine(line: PreviewLine, span: { start: number; end: number } | undefined): Segment[] {
  if (!span || span.end <= line.start || span.start >= line.end) return [{ text: line.text, marked: false }];
  const chars = Array.from(line.text);
  const from = Math.max(span.start, line.start) - line.start;
  const to = Math.min(span.end, line.end) - line.start;
  return [
    { text: chars.slice(0, from).join(''), marked: false },
    { text: chars.slice(from, to).join(''), marked: true },
    { text: chars.slice(to).join(''), marked: false },
  ].filter((s) => s.text !== '');
}

/** The exact text a span quotes from the note. */
export function quote(text: string, span: { start: number; end: number }): string {
  return Array.from(text).slice(span.start, span.end).join('');
}

/** Proposals for the shown version whose text hash still matches it; others cannot be highlighted. */
export function proposalsForVersion(items: ProposalView[], version: number, textSha256: string): ProposalView[] {
  return items.filter((p) => p.source.version === version && p.source.textSha256 === textSha256);
}
