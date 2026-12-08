/** Wire types of the task-extraction API (`/api/v1/cases/{id}/extractions`, `…/proposals`). */
import type { TaskAudience, TaskKind } from '../careplan/types';

export type JobStatus = 'queued' | 'running' | 'succeeded' | 'failed';
export type Confidence = 'low' | 'medium' | 'high';
export type ProposalStatus = 'pending' | 'accepted' | 'edited' | 'rejected';

export interface JobView {
  id: string;
  documentId: string;
  sourceVersion: number;
  sourceTextSha256: string;
  promptVersion: string;
  promptSha256: string;
  provider: string;
  model: string;
  status: JobStatus;
  proposalCount: number;
  rejectedCount: number;
  /** `<index>:<code>` per refused model item, e.g. `2:quote_mismatch`. */
  rejectionCodes: string[];
  failureCode?: string | null;
  requestedBy: string;
  createdAt: string;
  startedAt?: string | null;
  finishedAt?: string | null;
}

export interface JobList {
  canRequest: boolean;
  /** Newest first. */
  items: JobView[];
}

/** Code-point offsets into the text of `version`, end exclusive. */
export interface SourceView {
  documentId: string;
  version: number;
  textSha256: string;
  start: number;
  end: number;
}

export interface ProposalView {
  id: string;
  jobId: string;
  status: ProposalStatus;
  kind: TaskKind;
  title: string;
  instructions: string;
  audience: TaskAudience;
  dueInDays: number | null;
  confidence: Confidence;
  source: SourceView;
  createdAt: string;
}

export interface ProposalList {
  items: ProposalView[];
}
