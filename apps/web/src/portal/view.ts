import { addDays } from '../careplan/board';
import type { PortalAudience, PortalCase, PortalRole, PortalTask } from './types';

/**
 * Plain-language wording and grouping for the patient portal. Only data the portal API returns is
 * used; staff words (revision, proposal, reviewer queue) never appear here.
 */

export type TaskGroupKey = 'overdue' | 'today' | 'week' | 'later' | 'done';

export interface TaskGroup {
  key: TaskGroupKey;
  label: string;
  tasks: PortalTask[];
}

export const groupLabel: Record<TaskGroupKey, string> = {
  overdue: 'Past the date',
  today: 'Today',
  week: 'In the next 7 days',
  later: 'Later',
  done: 'Already done',
};

const groupOrder: TaskGroupKey[] = ['overdue', 'today', 'week', 'later', 'done'];

export function groupKey(task: PortalTask, today: string): TaskGroupKey {
  if (task.status === 'done') return 'done';
  if (task.dueDate < today) return 'overdue';
  if (task.dueDate === today) return 'today';
  return task.dueDate <= addDays(today, 7) ? 'week' : 'later';
}

/** Non-empty groups in reading order; tasks keep the API's order (due date, then title). */
export function groupTasks(tasks: PortalTask[], today: string): TaskGroup[] {
  return groupOrder
    .map((key) => ({ key, label: groupLabel[key], tasks: tasks.filter((task) => groupKey(task, today) === key) }))
    .filter((group) => group.tasks.length > 0);
}

/** Who does the task, said to the person reading. */
export function audienceText(audience: PortalAudience, role: PortalRole): string {
  switch (audience) {
    case 'patient':
      return role === 'patient' ? 'For you' : 'For the patient';
    case 'caregiver':
      return role === 'caregiver' ? 'For you' : 'For your caregiver';
    case 'care_team':
      return 'Your care team does this';
  }
}

const kindText: Record<string, string> = {
  follow_up_appointment: 'Appointment',
  medication_review: 'Medicines',
  education: 'Learning',
  home_care: 'Care at home',
  equipment: 'Equipment',
};

/** Unknown or "other" kinds get no tag rather than a technical code. */
export function kindTag(kind: string): string | undefined {
  return kindText[kind];
}

export function statusText(task: PortalTask): string | undefined {
  if (task.status === 'in_progress') return 'Already started';
  if (task.status === 'done') return 'Done';
  return undefined;
}

/** Why a case has no tasks to show, or undefined when it has some. */
export function emptyCaseText(linked: PortalCase): string | undefined {
  if (!linked.plan) return 'Your care team has not shared any steps for this stay yet. They will appear here once approved.';
  if (linked.tasks.length === 0) return 'Your approved plan has no steps for now.';
  return undefined;
}

/** Today's date in the browser's own time zone as yyyy-mm-dd, which is how due dates are written. */
export function localToday(now: Date = new Date()): string {
  const month = String(now.getMonth() + 1).padStart(2, '0');
  const day = String(now.getDate()).padStart(2, '0');
  return `${now.getFullYear()}-${month}-${day}`;
}

/** Due date in words relative to today, e.g. "in 3 days" or "2 days ago". */
export function relativeDue(dueDate: string, today: string): string {
  const days = Math.round((Date.parse(`${dueDate}T00:00:00Z`) - Date.parse(`${today}T00:00:00Z`)) / 86_400_000);
  if (Number.isNaN(days)) return '';
  if (days === 0) return 'today';
  if (days === 1) return 'tomorrow';
  if (days === -1) return 'yesterday';
  return days > 0 ? `in ${days} days` : `${-days} days ago`;
}
