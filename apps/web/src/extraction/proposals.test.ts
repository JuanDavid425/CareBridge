import { describe, expect, it } from 'vitest';
import { prepareLines } from '../documents/preview';
import {
  dueText,
  highlightLine,
  jobSummary,
  latestJobFor,
  linesLabel,
  proposalsForVersion,
  quote,
  rejectedSummary,
  spanLines,
} from './proposals';
import type { JobView, ProposalView } from './types';

const TEXT = 'SYNTHETIC 🙂 note\nBook a follow-up within 7 days.\n';
// Line 1 is 16 code points ("🙂" is one), so line 2 starts at 17.
const LINES = prepareLines(TEXT, [
  { number: 1, start: 0, end: 16 },
  { number: 2, start: 17, end: 48 },
]).lines;

function job(overrides: Partial<JobView> = {}): JobView {
  return {
    id: 'j1',
    documentId: 'd1',
    sourceVersion: 1,
    sourceTextSha256: 'a'.repeat(64),
    promptVersion: 'extract-tasks.v1',
    promptSha256: 'b'.repeat(64),
    provider: 'mock',
    model: 'm',
    status: 'succeeded',
    proposalCount: 2,
    rejectedCount: 0,
    rejectionCodes: [],
    requestedBy: 'Maya',
    createdAt: '2026-03-02T09:00:00Z',
    ...overrides,
  };
}

function proposal(overrides: Partial<ProposalView> = {}): ProposalView {
  return {
    id: 'p1',
    jobId: 'j1',
    status: 'pending',
    kind: 'follow_up_appointment',
    title: 'Book a follow-up',
    instructions: '',
    audience: 'patient',
    dueInDays: 7,
    confidence: 'high',
    source: { documentId: 'd1', version: 1, textSha256: 'a'.repeat(64), start: 17, end: 33 },
    createdAt: '2026-03-02T09:00:00Z',
    ...overrides,
  };
}

describe('highlighting by code points', () => {
  it('quotes and marks the span on its line', () => {
    expect(quote(TEXT, { start: 17, end: 33 })).toBe('Book a follow-up');
    expect(highlightLine(LINES[1]!, { start: 17, end: 33 })).toEqual([
      { text: 'Book a follow-up', marked: true },
      { text: ' within 7 days.', marked: false },
    ]);
    expect(highlightLine(LINES[0]!, { start: 17, end: 33 })).toEqual([{ text: 'SYNTHETIC 🙂 note', marked: false }]);
  });

  it('counts an emoji as one code point', () => {
    expect(highlightLine(LINES[0]!, { start: 10, end: 11 })).toEqual([
      { text: 'SYNTHETIC ', marked: false },
      { text: '🙂', marked: true },
      { text: ' note', marked: false },
    ]);
  });

  it('marks a span across lines on each line it touches', () => {
    const span = { start: 12, end: 21 };
    expect(spanLines(span, LINES)).toEqual([1, 2]);
    expect(linesLabel(spanLines(span, LINES))).toBe('lines 1–2');
    expect(highlightLine(LINES[0]!, span).find((s) => s.marked)?.text).toBe('note');
    expect(highlightLine(LINES[1]!, span).find((s) => s.marked)?.text).toBe('Book');
    expect(linesLabel([2])).toBe('line 2');
    expect(linesLabel([])).toBe('outside the text');
  });
});

describe('run summaries', () => {
  it('describes each status in words', () => {
    expect(jobSummary(job({ status: 'queued' }))).toMatch(/Waiting/);
    expect(jobSummary(job({ status: 'running' }))).toMatch(/Reading the note/);
    expect(jobSummary(job())).toBe('2 tasks proposed for review.');
    expect(jobSummary(job({ proposalCount: 0 }))).toBe('No tasks found in this version.');
    expect(jobSummary(job({ status: 'failed', failureCode: 'model_unavailable' }))).toBe(
      'Reading failed: The model could not be reached. You can try again.',
    );
  });

  it('groups dropped suggestions by reason', () => {
    const dropped = job({ proposalCount: 1, rejectedCount: 3, rejectionCodes: ['0:quote_mismatch', '2:duplicate', '4:quote_mismatch'] });
    expect(rejectedSummary(dropped)).toBe(
      '3 suggestions were dropped: a quote that does not match the note (2), a duplicate (1).',
    );
    expect(jobSummary(dropped)).toBe(`1 task proposed for review. ${rejectedSummary(dropped)}`);
  });

  it('finds the newest run of a version', () => {
    const jobs = [job({ id: 'new', sourceVersion: 2 }), job({ id: 'old' }), job({ id: 'older' })];
    expect(latestJobFor(jobs, 'd1', 1)?.id).toBe('old');
    expect(latestJobFor(jobs, 'd2', 1)).toBeUndefined();
  });
});

describe('proposals for a version', () => {
  it('keeps only proposals whose version and text hash match', () => {
    const items = [
      proposal(),
      proposal({ id: 'p2', source: { ...proposal().source, version: 2 } }),
      proposal({ id: 'p3', source: { ...proposal().source, textSha256: 'c'.repeat(64) } }),
    ];
    expect(proposalsForVersion(items, 1, 'a'.repeat(64)).map((p) => p.id)).toEqual(['p1']);
  });

  it('words due times', () => {
    expect(dueText(null)).toBe('No time given');
    expect(dueText(0)).toBe('On the day of discharge');
    expect(dueText(1)).toBe('1 day after discharge');
    expect(dueText(14)).toBe('14 days after discharge');
  });
});
