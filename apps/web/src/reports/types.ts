import type { TaskAudience, TaskKind } from '../careplan/types';
import type { CaseStatus } from '../cases/types';

export const reportKinds = ['attention', 'overdue', 'unassigned'] as const;
export type ReportKind = (typeof reportKinds)[number];

export interface ReportCounts {
  overdue: number;
  unassigned: number;
  /** Open tasks that are overdue, unassigned, or both. */
  attention: number;
}

export interface ReportItem {
  taskId: string;
  case: { id: string; reference: string; careUnitCode: string; status: Exclude<CaseStatus, 'closed'> };
  kind: TaskKind;
  title: string;
  audience: TaskAudience;
  status: 'todo' | 'in_progress';
  dueDate: string;
  daysOverdue: number;
  overdue: boolean;
  unassigned: boolean;
  assigneeName: string | null;
}

export interface ReportView {
  /** The day the report was computed for (UTC). */
  asOf: string;
  kind: ReportKind;
  counts: ReportCounts;
  items: ReportItem[];
  nextCursor: string | null;
}
