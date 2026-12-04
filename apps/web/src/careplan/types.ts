/** Wire types of the care-plan API (`/api/v1/cases/{id}/plan`). Every task is invented demo content. */

export const taskKinds = [
  'follow_up_appointment',
  'medication_review',
  'education',
  'home_care',
  'equipment',
  'other',
] as const;
export type TaskKind = (typeof taskKinds)[number];

export const taskAudiences = ['patient', 'caregiver', 'care_team'] as const;
export type TaskAudience = (typeof taskAudiences)[number];

export const taskStatuses = ['todo', 'in_progress', 'done', 'cancelled'] as const;
export type TaskStatus = (typeof taskStatuses)[number];

export type PublishStatus = 'never_published' | 'published' | 'changed_since_publication';

export interface AssigneeView {
  id: string;
  displayName: string;
}

export interface TaskView {
  id: string;
  origin: 'manual' | 'proposal';
  kind: TaskKind;
  title: string;
  instructions: string;
  audience: TaskAudience;
  dueDate: string;
  status: TaskStatus;
  statusReason: string | null;
  assignee: AssigneeView | null;
  version: number;
  allowedStatuses: TaskStatus[];
  canEdit: boolean;
  canAssign: boolean;
  createdAt: string;
  updatedAt: string;
  completedAt: string | null;
}

export interface PlanView {
  caseId: string;
  revision: number;
  publishedVersion: number | null;
  publishedRevision: number | null;
  publishStatus: PublishStatus;
  canEdit: boolean;
  canAssign: boolean;
  canPublish: boolean;
  tasks: TaskView[];
}

export interface NewTaskRequest {
  kind: TaskKind;
  title: string;
  instructions: string;
  audience: TaskAudience;
  dueDate: string;
  assigneeId?: string;
}

export interface PublishedTaskView {
  id: string;
  version: number;
  kind: TaskKind;
  title: string;
  dueDate: string;
  status: TaskStatus;
  assignee: AssigneeView | null;
}

export interface PublicationView {
  version: number;
  planRevision: number;
  reviewer: AssigneeView;
  taskCount: number;
  snapshotSha256: string;
  approvedAt: string;
  tasks?: PublishedTaskView[] | null;
}
