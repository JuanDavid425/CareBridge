import { describe, expect, it } from 'vitest';
import {
  addDays,
  boardColumns,
  dueDateProblem,
  dueState,
  publishProblems,
  publishStatusDetail,
  unassignedOpenTasks,
  validateNewTask,
} from './board';
import type { PlanView, TaskView } from './types';

function task(overrides: Partial<TaskView>): TaskView {
  return {
    id: 't1',
    origin: 'manual',
    kind: 'education',
    title: 'Task',
    instructions: '',
    audience: 'patient',
    dueDate: '2026-03-10',
    status: 'todo',
    statusReason: null,
    assignee: { id: 'u1', displayName: 'maya.coordinator (DEMO)' },
    version: 1,
    allowedStatuses: [],
    canEdit: true,
    canAssign: true,
    createdAt: '2026-03-01T09:00:00Z',
    updatedAt: '2026-03-01T09:00:00Z',
    completedAt: null,
    ...overrides,
  };
}

describe('boardColumns', () => {
  it('groups tasks by status in lifecycle order, earliest due first', () => {
    const columns = boardColumns([
      task({ id: 'a', title: 'B later', dueDate: '2026-03-12' }),
      task({ id: 'b', title: 'Done', status: 'done' }),
      task({ id: 'c', title: 'A sooner', dueDate: '2026-03-11' }),
      task({ id: 'd', title: 'Same day, A', dueDate: '2026-03-11' }),
    ]);
    expect(columns.map((c) => c.status)).toEqual(['todo', 'in_progress', 'done', 'cancelled']);
    expect(columns[0]!.tasks.map((t) => t.id)).toEqual(['c', 'd', 'a']);
    expect(columns[2]!.tasks.map((t) => t.id)).toEqual(['b']);
    expect(columns[3]!.tasks).toEqual([]);
  });
});

describe('dueState', () => {
  const today = '2026-03-10';
  it('marks open tasks by how close they are', () => {
    expect(dueState(task({ dueDate: '2026-03-09' }), today)).toBe('overdue');
    expect(dueState(task({ dueDate: '2026-03-10' }), today)).toBe('today');
    expect(dueState(task({ dueDate: '2026-03-17' }), today)).toBe('soon');
    expect(dueState(task({ dueDate: '2026-03-18' }), today)).toBe('later');
  });
  it('never flags finished tasks', () => {
    expect(dueState(task({ dueDate: '2026-03-01', status: 'done' }), today)).toBeUndefined();
    expect(dueState(task({ dueDate: '2026-03-01', status: 'cancelled' }), today)).toBeUndefined();
  });
});

describe('due dates', () => {
  it('adds days across months and leap years in UTC', () => {
    expect(addDays('2028-02-28', 1)).toBe('2028-02-29');
    expect(addDays('2026-12-31', 1)).toBe('2027-01-01');
    expect(addDays('2026-03-29', 90)).toBe('2026-06-27');
  });
  it('keeps due dates between discharge and 90 days after it', () => {
    expect(dueDateProblem('', '2026-03-10')).toBe('Enter a due date.');
    expect(dueDateProblem('2026-03-09', '2026-03-10')).toBe('A task cannot be due before discharge.');
    expect(dueDateProblem('2026-03-10', '2026-03-10')).toBeUndefined();
    expect(dueDateProblem('2026-06-08', '2026-03-10')).toBeUndefined();
    expect(dueDateProblem('2026-06-09', '2026-03-10')).toBe('Use a date within 90 days of discharge.');
  });
});

describe('validateNewTask', () => {
  it('reports every missing field at once', () => {
    expect(
      validateNewTask({ kind: '', title: '  ', instructions: '', audience: '', dueDate: '', assigneeId: '' }, '2026-03-10'),
    ).toEqual({
      kind: 'Choose a task kind.',
      audience: 'Choose who carries out the task.',
      title: 'Enter a short title.',
      dueDate: 'Enter a due date.',
    });
  });
  it('counts characters, not UTF-16 units, like the server', () => {
    const values = {
      kind: 'education' as const,
      title: '😀'.repeat(120),
      instructions: '',
      audience: 'patient' as const,
      dueDate: '2026-03-12',
      assigneeId: '',
    };
    expect(validateNewTask(values, '2026-03-10')).toEqual({});
    expect(validateNewTask({ ...values, title: '😀'.repeat(121) }, '2026-03-10').title).toBe(
      'Use at most 120 characters.',
    );
  });
});

describe('publication', () => {
  const plan: PlanView = {
    caseId: 'c',
    revision: 5,
    publishedVersion: 2,
    publishedRevision: 3,
    publishStatus: 'changed_since_publication',
    canEdit: true,
    canAssign: true,
    canPublish: false,
    tasks: [],
  };
  it('says in words what patients see', () => {
    expect(publishStatusDetail(plan)).toBe(
      'Patients still see version 2 (revision 3). The changes in revision 5 need a reviewer to publish them.',
    );
    expect(publishStatusDetail({ ...plan, publishStatus: 'never_published', publishedVersion: null })).toMatch(
      /Patients see nothing/,
    );
  });
  it('names the tasks a refused publication points at, in board order', () => {
    const tasks = [task({ id: 'a', title: 'Home visit' }), task({ id: 'b', title: 'Medicines' })];
    expect(
      publishProblems(
        { 'tasks.b.assigneeId': 'Assign someone before publishing.', 'tasks.a.dueDate': 'Too late.', other: 'x' },
        tasks,
      ),
    ).toEqual([
      { taskId: 'a', title: 'Home visit', message: 'Too late.' },
      { taskId: 'b', title: 'Medicines', message: 'Assign someone before publishing.' },
    ]);
  });
  it('lists open tasks without an assignee', () => {
    const tasks = [
      task({ id: 'a', assignee: null }),
      task({ id: 'b', assignee: null, status: 'cancelled' }),
      task({ id: 'c', assignee: null, status: 'in_progress' }),
      task({ id: 'd' }),
    ];
    expect(unassignedOpenTasks(tasks).map((t) => t.id)).toEqual(['a', 'c']);
  });
});
