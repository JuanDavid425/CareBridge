import type { PlanView, PublishStatus, TaskAudience, TaskKind, TaskStatus, TaskView } from './types';

/** Mirrors the API: tasks fall between discharge and 90 days after it. */
export const DUE_WINDOW_DAYS = 90;
export const MAX_TITLE = 120;
export const MAX_INSTRUCTIONS = 1000;
export const MAX_REASON = 500;

export const kindLabel: Record<TaskKind, string> = {
  follow_up_appointment: 'Follow-up appointment',
  medication_review: 'Medication review',
  education: 'Education',
  home_care: 'Home care',
  equipment: 'Equipment',
  other: 'Other',
};

export const audienceLabel: Record<TaskAudience, string> = {
  patient: 'Patient',
  caregiver: 'Caregiver',
  care_team: 'Care team',
};

export const taskStatusLabel: Record<TaskStatus, string> = {
  todo: 'To do',
  in_progress: 'In progress',
  done: 'Done',
  cancelled: 'Cancelled',
};

/** Button text for moving a task to a status. */
export const moveLabel: Record<TaskStatus, string> = {
  todo: 'Back to to do',
  in_progress: 'Start',
  done: 'Mark done',
  cancelled: 'Cancel task',
};

/** Publication state in words; colour is only ever added on top of this text. */
export const publishStatusLabel: Record<PublishStatus, string> = {
  never_published: 'Draft · never published',
  published: 'Published',
  changed_since_publication: 'Changed since last publication',
};

export function publishStatusDetail(plan: PlanView): string {
  switch (plan.publishStatus) {
    case 'never_published':
      return 'Patients see nothing until a reviewer publishes this plan.';
    case 'published':
      return `Revision ${plan.revision} is published as version ${plan.publishedVersion}. Patients see these tasks.`;
    case 'changed_since_publication':
      return `Patients still see version ${plan.publishedVersion} (revision ${plan.publishedRevision}). The changes in revision ${plan.revision} need a reviewer to publish them.`;
  }
}

export interface BoardColumn {
  status: TaskStatus;
  label: string;
  tasks: TaskView[];
}

/** One column per status in lifecycle order; each sorted by due date, then title. */
export function boardColumns(tasks: TaskView[]): BoardColumn[] {
  return (['todo', 'in_progress', 'done', 'cancelled'] as const).map((status) => ({
    status,
    label: taskStatusLabel[status],
    tasks: tasks
      .filter((task) => task.status === status)
      .sort((a, b) => a.dueDate.localeCompare(b.dueDate) || a.title.localeCompare(b.title)),
  }));
}

export type DueState = 'overdue' | 'today' | 'soon' | 'later';

/** How close an open task is to its due date (ISO dates compare as strings). */
export function dueState(task: Pick<TaskView, 'dueDate' | 'status'>, today: string): DueState | undefined {
  if (task.status === 'done' || task.status === 'cancelled') return undefined;
  if (task.dueDate < today) return 'overdue';
  if (task.dueDate === today) return 'today';
  return task.dueDate <= addDays(today, 7) ? 'soon' : 'later';
}

export const dueStateLabel: Record<DueState, string> = {
  overdue: 'Overdue',
  today: 'Due today',
  soon: 'Due this week',
  later: 'Upcoming',
};

export function addDays(isoDate: string, days: number): string {
  const [year, month, day] = isoDate.split('-').map(Number);
  return new Date(Date.UTC(year!, month! - 1, day! + days)).toISOString().slice(0, 10);
}

/** The same rule as the API, so the person learns it before sending anything. */
export function dueDateProblem(value: string, dischargeDate: string): string | undefined {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) return 'Enter a due date.';
  if (value < dischargeDate) return 'A task cannot be due before discharge.';
  if (value > addDays(dischargeDate, DUE_WINDOW_DAYS)) return `Use a date within ${DUE_WINDOW_DAYS} days of discharge.`;
  return undefined;
}

export interface NewTaskValues {
  kind: TaskKind | '';
  title: string;
  instructions: string;
  audience: TaskAudience | '';
  dueDate: string;
  assigneeId: string;
}

export type NewTaskErrors = Partial<Record<'kind' | 'title' | 'instructions' | 'audience' | 'dueDate', string>>;

export function validateNewTask(values: NewTaskValues, dischargeDate: string): NewTaskErrors {
  const errors: NewTaskErrors = {};
  const title = values.title.trim().replace(/\s+/g, ' ');
  if (!values.kind) errors.kind = 'Choose a task kind.';
  if (!values.audience) errors.audience = 'Choose who carries out the task.';
  if (!title) errors.title = 'Enter a short title.';
  else if ([...title].length > MAX_TITLE) errors.title = `Use at most ${MAX_TITLE} characters.`;
  if ([...values.instructions.trim()].length > MAX_INSTRUCTIONS) {
    errors.instructions = `Use at most ${MAX_INSTRUCTIONS} characters.`;
  }
  const due = dueDateProblem(values.dueDate, dischargeDate);
  if (due) errors.dueDate = due;
  return errors;
}

export interface PublishProblem {
  taskId: string;
  title: string;
  message: string;
}

/**
 * Turns the fields of a 409 `plan_incomplete` (`tasks.<id>.assigneeId`) into one line per task,
 * named by title, in board order.
 */
export function publishProblems(fields: Record<string, string>, tasks: TaskView[]): PublishProblem[] {
  const problems: PublishProblem[] = [];
  for (const task of tasks) {
    for (const field of ['assigneeId', 'dueDate']) {
      const message = fields[`tasks.${task.id}.${field}`];
      if (message) problems.push({ taskId: task.id, title: task.title, message });
    }
  }
  return problems;
}

/** Open tasks that publishing would refuse, so the board can point at them before anyone tries. */
export function unassignedOpenTasks(tasks: TaskView[]): TaskView[] {
  return tasks.filter((task) => (task.status === 'todo' || task.status === 'in_progress') && !task.assignee);
}
