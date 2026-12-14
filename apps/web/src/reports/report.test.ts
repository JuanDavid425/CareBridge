import { describe, expect, it } from 'vitest';
import { emptyStateText, needsLabel, parseKind } from './report';

describe('task report helpers', () => {
  it('falls back to the follow-up tab for unknown or missing kinds', () => {
    expect(parseKind(null)).toBe('attention');
    expect(parseKind('late')).toBe('attention');
    expect(parseKind('overdue')).toBe('overdue');
    expect(parseKind('unassigned')).toBe('unassigned');
  });

  it('says what a task needs in words', () => {
    expect(needsLabel({ overdue: true, unassigned: true, daysOverdue: 3 })).toBe('3 days overdue · nobody assigned');
    expect(needsLabel({ overdue: true, unassigned: false, daysOverdue: 1 })).toBe('1 day overdue');
    expect(needsLabel({ overdue: false, unassigned: true, daysOverdue: 0 })).toBe('nobody assigned');
  });

  it('explains an empty report with the date and what was checked', () => {
    const none = { overdue: 0, unassigned: 0, attention: 0 };
    expect(emptyStateText('attention', none, '2 Mar 2026')).toMatch(
      /^Nothing needs follow-up as of 2 Mar 2026: .*done and cancelled tasks never appear\.$/,
    );
  });

  it('points to the other tab when only that one has tasks', () => {
    expect(emptyStateText('overdue', { overdue: 0, unassigned: 2, attention: 2 }, '2 Mar 2026')).toContain(
      '2 tasks still have nobody assigned — see the Unassigned tab.',
    );
    expect(emptyStateText('unassigned', { overdue: 1, unassigned: 0, attention: 1 }, '2 Mar 2026')).toContain(
      '1 task is overdue — see the Overdue tab.',
    );
  });
});
