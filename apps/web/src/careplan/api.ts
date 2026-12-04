import { apiFetch } from '../api/client';
import { versionTag } from '../cases/api';
import type { AssigneeView, NewTaskRequest, PlanView, PublicationView, TaskStatus, TaskView } from './types';

function planPath(caseId: string): string {
  return `/api/v1/cases/${encodeURIComponent(caseId)}/plan`;
}

function taskPath(caseId: string, taskId: string): string {
  return `${planPath(caseId)}/tasks/${encodeURIComponent(taskId)}`;
}

export function getPlan(caseId: string): Promise<PlanView> {
  return apiFetch<PlanView>(planPath(caseId));
}

export function createTask(caseId: string, request: NewTaskRequest): Promise<TaskView> {
  return apiFetch<TaskView>(`${planPath(caseId)}/tasks`, { method: 'POST', body: request });
}

export function changeDueDate(caseId: string, task: TaskView, dueDate: string): Promise<TaskView> {
  return apiFetch<TaskView>(taskPath(caseId, task.id), {
    method: 'PATCH',
    body: { dueDate },
    headers: { 'If-Match': versionTag(task.version) },
  });
}

export function assignTask(caseId: string, task: TaskView, assigneeId: string | null): Promise<TaskView> {
  return apiFetch<TaskView>(`${taskPath(caseId, task.id)}/assignee`, {
    method: 'PUT',
    body: { assigneeId },
    headers: { 'If-Match': versionTag(task.version) },
  });
}

export function moveTask(caseId: string, task: TaskView, status: TaskStatus, reason?: string): Promise<TaskView> {
  return apiFetch<TaskView>(`${taskPath(caseId, task.id)}/status`, {
    method: 'POST',
    body: reason === undefined ? { status } : { status, reason },
    headers: { 'If-Match': versionTag(task.version) },
  });
}

export function planAssignees(caseId: string): Promise<AssigneeView[]> {
  return apiFetch<AssigneeView[]>(`${planPath(caseId)}/assignees`);
}

/** Publishes the revision the reviewer looked at; the server refuses any other. */
export function publishPlan(caseId: string, planRevision: number): Promise<PublicationView> {
  return apiFetch<PublicationView>(`${planPath(caseId)}/publish`, { method: 'POST', body: { planRevision } });
}

export function listPublications(caseId: string): Promise<PublicationView[]> {
  return apiFetch<PublicationView[]>(`${planPath(caseId)}/publications`);
}
