/** Wire types of the task-extraction API (`/api/v1/cases/{id}/extractions`, `…/proposals`). */
import type { TaskAudience, TaskKind } from '../careplan/types';
import type { CaseStatus } from '../cases/types';

export type JobStatus = 'queued' | 'running' | 'succeeded' | 'failed';
export type Confidence = 'low' | 'medium' | 'high';
export type ProposalStatus = 'pending' | 'accepted' | 'edited' | 'rejected' | 'superseded';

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
  /** The reviewer's decision; null while pending. */
  review?: ReviewView | null;
}

export type EditableField = 'kind' | 'title' | 'instructions' | 'audience' | 'dueDate';

export interface ReviewView {
  reviewer: string;
  reviewedAt: string;
  reason: string | null;
  supersededByVersion: number | null;
  taskId: string | null;
  approved: {
    kind: TaskKind;
    title: string;
    instructions: string;
    audience: TaskAudience;
    dueDate: string;
  } | null;
  /** One entry per field the reviewer changed; `proposed` is null when the model gave no value. */
  changes: { field: EditableField; proposed: string | null; approved: string }[];
}

/** Fields to change before an accept; absent fields keep the proposed value. */
export interface DecisionEdits {
  kind?: TaskKind;
  title?: string;
  instructions?: string;
  audience?: TaskAudience;
  dueDate?: string;
}

export type DecisionRequest =
  | { decision: 'accept'; sourceTextSha256: string; edits?: DecisionEdits }
  | { decision: 'reject'; sourceTextSha256: string; reason: string };

export interface DecisionResponse {
  proposal: ProposalView;
  taskId: string | null;
  planRevision: number | null;
}

export interface QueueItem {
  case: { id: string; reference: string; patientName: string; status: CaseStatus; dischargeDate: string };
  document: { id: string; title: string; version: number; currentVersion: number };
  pending: number;
  /** The note has a newer version; these proposals can only be superseded. */
  stale: boolean;
  oldestProposedAt: string;
}

export interface QueueView {
  /** Oldest first. */
  items: QueueItem[];
  pendingTotal: number;
  truncated: boolean;
}

export interface ProposalList {
  items: ProposalView[];
}
