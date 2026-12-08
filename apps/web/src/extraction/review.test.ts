import { describe, expect, it } from 'vitest';
import {
  changedFields,
  conflictAdvice,
  decisionNotice,
  editsFrom,
  initialReviewValues,
  neighbour,
  proposedDueDate,
  queueItemLink,
  queueItemSummary,
  reasonProblem,
  reviewAction,
  validateReview,
} from './review';
import type { ProposalView, QueueItem } from './types';

const DISCHARGE = '2026-03-04';

function proposal(overrides: Partial<ProposalView> = {}): ProposalView {
  return {
    id: 'p1',
    jobId: 'j1',
    status: 'pending',
    kind: 'follow_up_appointment',
    title: 'Book follow-up appointment',
    instructions: 'Falls clinic (DEMO).',
    audience: 'patient',
    dueInDays: 14,
    confidence: 'high',
    source: { documentId: 'd1', version: 1, textSha256: 'a'.repeat(64), start: 10, end: 40 },
    createdAt: '2026-03-02T09:00:00Z',
    review: null,
    ...overrides,
  };
}

function key(k: string, target: { tagName?: string; isContentEditable?: boolean } | null = { tagName: 'BUTTON' }) {
  return { key: k, altKey: false, ctrlKey: false, metaKey: false, shiftKey: false, target };
}

describe('review values', () => {
  it('start as the proposal, with the due date counted from discharge', () => {
    expect(initialReviewValues(proposal(), DISCHARGE)).toEqual({
      kind: 'follow_up_appointment',
      title: 'Book follow-up appointment',
      instructions: 'Falls clinic (DEMO).',
      audience: 'patient',
      dueDate: '2026-03-18',
    });
    expect(proposedDueDate({ dueInDays: 0 }, DISCHARGE)).toBe(DISCHARGE);
    expect(proposedDueDate({ dueInDays: null }, DISCHARGE)).toBe('');
  });

  it('an untouched form sends no edits, so it is a plain accept', () => {
    const p = proposal();
    const values = initialReviewValues(p, DISCHARGE);
    expect(changedFields(values, p, DISCHARGE)).toEqual([]);
    expect(editsFrom(values, p, DISCHARGE)).toEqual({});
  });

  it('whitespace the API would normalize away is not a change', () => {
    const p = proposal();
    const values = { ...initialReviewValues(p, DISCHARGE), title: '  Book   follow-up appointment ', instructions: 'Falls clinic (DEMO).\r\n' };
    expect(changedFields(values, p, DISCHARGE)).toEqual([]);
  });

  it('sends only the changed fields, normalized, in the API order', () => {
    const p = proposal();
    const values = {
      ...initialReviewValues(p, DISCHARGE),
      title: ' Book  falls clinic visit ',
      audience: 'caregiver' as const,
      dueDate: '2026-03-11',
    };
    expect(changedFields(values, p, DISCHARGE)).toEqual(['title', 'audience', 'dueDate']);
    expect(editsFrom(values, p, DISCHARGE)).toEqual({
      title: 'Book falls clinic visit',
      audience: 'caregiver',
      dueDate: '2026-03-11',
    });
  });

  it('a proposal without timing needs a due date before it can be accepted', () => {
    const p = proposal({ dueInDays: null });
    const values = initialReviewValues(p, DISCHARGE);
    expect(validateReview(values, DISCHARGE).dueDate).toBe('Enter a due date.');
    expect(editsFrom({ ...values, dueDate: '2026-03-05' }, p, DISCHARGE)).toEqual({ dueDate: '2026-03-05' });
  });

  it('applies the plan rules to edited values', () => {
    const values = { ...initialReviewValues(proposal(), DISCHARGE), title: '   ', dueDate: '2026-03-03' };
    expect(validateReview(values, DISCHARGE)).toEqual({
      title: 'Enter a short title.',
      dueDate: 'A task cannot be due before discharge.',
    });
    expect(validateReview({ ...values, title: 'x', dueDate: '2026-06-03' }, DISCHARGE).dueDate).toBe(
      'Use a date within 90 days of discharge.',
    );
  });
});

describe('reject reason', () => {
  it('is required and limited to 500 characters on one line', () => {
    expect(reasonProblem('  ')).toBe('Say why the proposal is rejected.');
    expect(reasonProblem('x'.repeat(501))).toMatch(/at most 500/);
    expect(reasonProblem('🙂'.repeat(500))).toBeUndefined();
    expect(reasonProblem('Frame was delivered\non the ward')).toBeUndefined();
  });
});

describe('keyboard', () => {
  it('maps review keys and ignores them while typing or with modifiers', () => {
    expect(reviewAction(key('j'))).toBe('next');
    expect(reviewAction(key('ArrowDown'))).toBe('next');
    expect(reviewAction(key('K'))).toBe('previous');
    expect(reviewAction(key('a'))).toBe('accept');
    expect(reviewAction(key('e'))).toBe('edit');
    expect(reviewAction(key('r'))).toBe('reject');
    expect(reviewAction(key('x'))).toBeUndefined();
    expect(reviewAction(key('a', { tagName: 'textarea' }))).toBeUndefined();
    expect(reviewAction(key('j', { tagName: 'INPUT' }))).toBeUndefined();
    expect(reviewAction(key('ArrowDown', { tagName: 'SELECT' }))).toBeUndefined();
    expect(reviewAction(key('r', { tagName: 'DIV', isContentEditable: true }))).toBeUndefined();
    expect(reviewAction({ ...key('r'), ctrlKey: true })).toBeUndefined();
    expect(reviewAction({ ...key('a'), metaKey: true })).toBeUndefined();
    expect(reviewAction({ ...key('A'), shiftKey: true })).toBeUndefined();
  });

  it('moves through the list and stops at its ends', () => {
    const ids = ['a', 'b', 'c'];
    expect(neighbour(ids, null, 'next')).toBe('a');
    expect(neighbour(ids, null, 'previous')).toBe('c');
    expect(neighbour(ids, 'a', 'next')).toBe('b');
    expect(neighbour(ids, 'c', 'next')).toBe('c');
    expect(neighbour(ids, 'a', 'previous')).toBe('a');
    expect(neighbour(ids, 'gone', 'next')).toBe('a');
    expect(neighbour([], 'a', 'next')).toBeUndefined();
  });
});

describe('decision outcomes', () => {
  it('explains refused decisions and says when the list is out of date', () => {
    expect(conflictAdvice('proposal_decided')).toMatchObject({ reload: true });
    expect(conflictAdvice('proposal_stale')?.message).toMatch(/newer version/);
    expect(conflictAdvice('source_mismatch')).toMatchObject({ reload: false });
    expect(conflictAdvice('plan_in_review')?.message).toMatch(/Request changes/);
    expect(conflictAdvice('case_closed')).toMatchObject({ reload: true });
    expect(conflictAdvice('stale_version')).toBeUndefined();
  });

  it('says what happened to the plan', () => {
    expect(decisionNotice('accepted', 'Book', 0)).toBe('Accepted “Book”; added to the plan as a draft task.');
    expect(decisionNotice('edited', 'Book', 2)).toMatch(/with 2 changes/);
    expect(decisionNotice('edited', 'Book', 1)).toMatch(/with 1 change;/);
    expect(decisionNotice('rejected', 'Book', 0)).toMatch(/nothing was added/);
  });
});

describe('queue', () => {
  const item: QueueItem = {
    case: { id: 'c 1', reference: 'DEMO-CASE-008', patientName: 'T (DEMO)', status: 'planning', dischargeDate: DISCHARGE },
    document: { id: 'd/1', title: 'Discharge summary', version: 2, currentVersion: 2 },
    pending: 1,
    stale: false,
    oldestProposedAt: '2026-03-02T09:00:00Z',
  };

  it('links to the note version the proposals were read from', () => {
    expect(queueItemLink(item)).toBe('/staff/cases/c%201/documents/d%2F1?v=2');
  });

  it('summarizes pending and stale groups', () => {
    expect(queueItemSummary(item)).toBe('1 proposal from version 2 waiting for a decision.');
    expect(queueItemSummary({ ...item, pending: 3, stale: true, document: { ...item.document, currentVersion: 3 } })).toBe(
      '3 proposals from version 2; the note is at version 3 now, so they can only be closed.',
    );
  });
});
