/**
 * Wire types of `GET /api/v1/patient-portal/me/tasks`. The response carries only what a reviewer
 * published for the signed-in patient's or caregiver's linked cases: no drafts, proposals,
 * source documents or staff fields. Every value is synthetic demo data.
 */

export type PortalRole = 'patient' | 'caregiver';
export type PortalCaseStatus = 'open' | 'planning' | 'review' | 'active' | 'closed';
export type PortalAudience = 'patient' | 'caregiver' | 'care_team';
/** Status when the plan was approved; cancelled tasks are never published. */
export type PortalTaskStatus = 'todo' | 'in_progress' | 'done';

export interface PortalPerson {
  displayName: string;
}

export interface PortalTask {
  id: string;
  kind: string;
  title: string;
  instructions: string;
  audience: PortalAudience;
  dueDate: string;
  status: PortalTaskStatus;
  assignee: PortalPerson | null;
}

export interface PortalPlan {
  version: number;
  approvedAt: string;
  snapshotSha256: string;
  taskCount: number;
}

export interface PortalCase {
  caseId: string;
  reference: string;
  status: PortalCaseStatus;
  dischargeDate: string;
  followUpDue: string;
  careUnitName: string;
  coordinator: PortalPerson | null;
  plan: PortalPlan | null;
  tasks: PortalTask[];
}

export interface PortalTasks {
  role: PortalRole;
  notice: string;
  cases: PortalCase[];
}
