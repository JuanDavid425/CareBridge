import { apiFetch } from '../api/client';
import type {
  DecisionRequest,
  DecisionResponse,
  JobList,
  JobView,
  ProposalList,
  ProposalStatus,
  QueueView,
} from './types';

function base(caseId: string): string {
  return `/api/v1/cases/${encodeURIComponent(caseId)}`;
}

export function listJobs(caseId: string): Promise<JobList> {
  return apiFetch<JobList>(`${base(caseId)}/extractions`);
}

export function getJob(caseId: string, jobId: string): Promise<JobView> {
  return apiFetch<JobView>(`${base(caseId)}/extractions/${encodeURIComponent(jobId)}`);
}

/** 202 for a new run; 200 with the existing run when this version was already read. */
export function startExtraction(caseId: string, documentId: string, version: number): Promise<JobView> {
  return apiFetch<JobView>(`${base(caseId)}/extractions`, {
    method: 'POST',
    body: { documentId, version },
  });
}

export function listProposals(
  caseId: string,
  filter: { status?: ProposalStatus; documentId?: string } = {},
): Promise<ProposalList> {
  const query = new URLSearchParams();
  if (filter.status) query.set('status', filter.status);
  if (filter.documentId) query.set('documentId', filter.documentId);
  const suffix = query.size > 0 ? `?${query.toString()}` : '';
  return apiFetch<ProposalList>(`${base(caseId)}/proposals${suffix}`);
}

/** Accept (optionally with edits) or reject one pending proposal; reviewers only. */
export function decideProposal(caseId: string, proposalId: string, request: DecisionRequest): Promise<DecisionResponse> {
  return apiFetch<DecisionResponse>(`${base(caseId)}/proposals/${encodeURIComponent(proposalId)}/decision`, {
    method: 'POST',
    body: request,
  });
}

/** Marks pending proposals read from an older note version as superseded. */
export function supersedeStale(caseId: string): Promise<{ superseded: number }> {
  return apiFetch<{ superseded: number }>(`${base(caseId)}/proposals/supersede-stale`, { method: 'POST' });
}

/** Pending proposals per note version over the reviewer's open cases, oldest first. */
export function getReviewQueue(): Promise<QueueView> {
  return apiFetch<QueueView>('/api/v1/review-queue');
}
