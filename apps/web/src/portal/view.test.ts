import { describe, expect, it } from 'vitest';
import type { PortalCase, PortalTask } from './types';
import { audienceText, emptyCaseText, groupTasks, kindTag, localToday, relativeDue, statusText } from './view';

const TODAY = '2026-03-10';

function task(overrides: Partial<PortalTask>): PortalTask {
  return {
    id: overrides.title ?? 't',
    kind: 'home_care',
    title: 't',
    instructions: '',
    audience: 'patient',
    dueDate: TODAY,
    status: 'todo',
    assignee: null,
    ...overrides,
  };
}

const linked: PortalCase = {
  caseId: 'c',
  reference: 'DEMO-CASE-008',
  status: 'active',
  dischargeDate: '2026-03-01',
  followUpDue: '2026-03-20',
  careUnitName: 'Unit (DEMO)',
  coordinator: null,
  plan: null,
  tasks: [],
};

describe('groupTasks', () => {
  it('puts open tasks by how close they are and done tasks last, skipping empty groups', () => {
    const tasks = [
      task({ title: 'late', dueDate: '2026-03-09' }),
      task({ title: 'now', dueDate: TODAY }),
      task({ title: 'week edge', dueDate: '2026-03-17' }),
      task({ title: 'later', dueDate: '2026-03-18' }),
      task({ title: 'finished', dueDate: '2026-03-01', status: 'done' }),
      task({ title: 'started late', dueDate: '2026-03-02', status: 'in_progress' }),
    ];
    expect(groupTasks(tasks, TODAY).map((g) => [g.key, g.tasks.map((t) => t.title)])).toEqual([
      ['overdue', ['late', 'started late']],
      ['today', ['now']],
      ['week', ['week edge']],
      ['later', ['later']],
      ['done', ['finished']],
    ]);
    expect(groupTasks([task({ dueDate: '2026-04-01' })], TODAY).map((g) => g.label)).toEqual(['Later']);
    expect(groupTasks([], TODAY)).toEqual([]);
  });
});

describe('wording', () => {
  it('speaks to the reader by role', () => {
    expect(audienceText('patient', 'patient')).toBe('For you');
    expect(audienceText('patient', 'caregiver')).toBe('For the patient');
    expect(audienceText('caregiver', 'caregiver')).toBe('For you');
    expect(audienceText('caregiver', 'patient')).toBe('For your caregiver');
    expect(audienceText('care_team', 'patient')).toBe('Your care team does this');
  });

  it('never shows raw codes', () => {
    expect(kindTag('medication_review')).toBe('Medicines');
    expect(kindTag('other')).toBeUndefined();
    expect(kindTag('something_new')).toBeUndefined();
    expect(statusText(task({ status: 'todo' }))).toBeUndefined();
    expect(statusText(task({ status: 'in_progress' }))).toBe('Already started');
  });

  it('explains an unpublished or empty plan', () => {
    expect(emptyCaseText(linked)).toMatch(/not shared any steps/);
    const plan = { version: 1, approvedAt: '2026-03-02T10:00:00Z', snapshotSha256: 'x', taskCount: 0 };
    expect(emptyCaseText({ ...linked, plan })).toMatch(/no steps for now/);
    expect(emptyCaseText({ ...linked, plan, tasks: [task({})] })).toBeUndefined();
  });

  it('says due dates relative to today', () => {
    expect(relativeDue(TODAY, TODAY)).toBe('today');
    expect(relativeDue('2026-03-11', TODAY)).toBe('tomorrow');
    expect(relativeDue('2026-03-09', TODAY)).toBe('yesterday');
    expect(relativeDue('2026-03-15', TODAY)).toBe('in 5 days');
    expect(relativeDue('2026-03-05', TODAY)).toBe('5 days ago');
    // Across the European clock change: whole calendar days, not 23-hour days.
    expect(relativeDue('2026-03-31', '2026-03-28')).toBe('in 3 days');
  });

  it('uses the local calendar date', () => {
    expect(localToday(new Date(2026, 0, 5, 23, 30))).toBe('2026-01-05');
  });
});
