import { addDays, MAX_REASON, validateNewTask, type NewTaskErrors } from '../careplan/board';
import type { TaskAudience, TaskKind } from '../careplan/types';
import type { DecisionEdits, EditableField, ProposalView, QueueItem } from './types';

/**
 * Rules and wording of the reviewer's decisions on proposed tasks. They mirror the API
 * (`POST …/proposals/{id}/decision`), so the reviewer learns a problem before anything is sent;
 * the server checks everything again.
 */

/** What the reviewer may change before accepting. Starts as the proposal. */
export interface ReviewValues {
  kind: TaskKind | '';
  title: string;
  instructions: string;
  audience: TaskAudience | '';
  dueDate: string;
}

/** The due date a proposal implies: discharge plus its days, or empty when the note gave no timing. */
export function proposedDueDate(proposal: Pick<ProposalView, 'dueInDays'>, dischargeDate: string): string {
  return proposal.dueInDays === null ? '' : addDays(dischargeDate, proposal.dueInDays);
}

export function initialReviewValues(proposal: ProposalView, dischargeDate: string): ReviewValues {
  return {
    kind: proposal.kind,
    title: proposal.title,
    instructions: proposal.instructions,
    audience: proposal.audience,
    dueDate: proposedDueDate(proposal, dischargeDate),
  };
}

export function validateReview(values: ReviewValues, dischargeDate: string): NewTaskErrors {
  return validateNewTask({ ...values, assigneeId: '' }, dischargeDate);
}

function normalTitle(value: string): string {
  return value.trim().replace(/\s+/g, ' ');
}

function normalInstructions(value: string): string {
  return value.replace(/\r\n?/g, '\n').trim();
}

/** Fields whose value differs from the proposal after the same normalization the API applies. */
export function changedFields(values: ReviewValues, proposal: ProposalView, dischargeDate: string): EditableField[] {
  const changed: EditableField[] = [];
  if (values.kind !== proposal.kind) changed.push('kind');
  if (normalTitle(values.title) !== proposal.title) changed.push('title');
  if (normalInstructions(values.instructions) !== proposal.instructions) changed.push('instructions');
  if (values.audience !== proposal.audience) changed.push('audience');
  if (values.dueDate !== proposedDueDate(proposal, dischargeDate)) changed.push('dueDate');
  return changed;
}

/** Only the changed fields are sent, so an untouched form is a plain accept. */
export function editsFrom(values: ReviewValues, proposal: ProposalView, dischargeDate: string): DecisionEdits {
  const edits: DecisionEdits = {};
  for (const field of changedFields(values, proposal, dischargeDate)) {
    if (field === 'kind' && values.kind) edits.kind = values.kind;
    if (field === 'audience' && values.audience) edits.audience = values.audience;
    if (field === 'title') edits.title = normalTitle(values.title);
    if (field === 'instructions') edits.instructions = normalInstructions(values.instructions);
    if (field === 'dueDate') edits.dueDate = values.dueDate;
  }
  return edits;
}

export const fieldLabel: Record<EditableField, string> = {
  kind: 'kind',
  title: 'title',
  instructions: 'instructions',
  audience: 'carried out by',
  dueDate: 'due date',
};

export function reasonProblem(reason: string): string | undefined {
  const value = reason.trim().replace(/\s+/g, ' ');
  if (!value) return 'Say why the proposal is rejected.';
  if ([...value].length > MAX_REASON) return `Use at most ${MAX_REASON} characters on one line.`;
  return undefined;
}

export type ReviewAction = 'next' | 'previous' | 'accept' | 'edit' | 'reject';

/** Keys the proposal list answers to; listed beside it so they can be discovered. */
export const REVIEW_KEYS: { keys: string; action: string }[] = [
  { keys: 'J or ↓', action: 'next proposal' },
  { keys: 'K or ↑', action: 'previous proposal' },
  { keys: 'A', action: 'accept as proposed' },
  { keys: 'E', action: 'edit, then accept' },
  { keys: 'R', action: 'reject with a reason' },
  { keys: 'Esc', action: 'close the open form' },
];

const actionByKey: Record<string, ReviewAction> = {
  j: 'next',
  ArrowDown: 'next',
  k: 'previous',
  ArrowUp: 'previous',
  a: 'accept',
  e: 'edit',
  r: 'reject',
};

/**
 * The action for a key press, or undefined. Typing in a field, modifier chords and the browser's
 * own shortcuts are never taken over.
 */
export function reviewAction(event: {
  key: string;
  altKey: boolean;
  ctrlKey: boolean;
  metaKey: boolean;
  shiftKey: boolean;
  target: { tagName?: string; isContentEditable?: boolean } | null;
}): ReviewAction | undefined {
  if (event.altKey || event.ctrlKey || event.metaKey || event.shiftKey) return undefined;
  const tag = event.target?.tagName?.toUpperCase();
  if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || event.target?.isContentEditable) return undefined;
  return actionByKey[event.key.length === 1 ? event.key.toLowerCase() : event.key];
}

/** The id after or before `selectedId`; the first one when nothing is selected. Stops at the ends. */
export function neighbour(ids: string[], selectedId: string | null, direction: 'next' | 'previous'): string | undefined {
  if (ids.length === 0) return undefined;
  const at = selectedId === null ? -1 : ids.indexOf(selectedId);
  if (at === -1) return direction === 'next' ? ids[0] : ids[ids.length - 1];
  const next = direction === 'next' ? Math.min(at + 1, ids.length - 1) : Math.max(at - 1, 0);
  return ids[next];
}

/** What a refused decision means for the reviewer, and whether the list must be reloaded. */
export function conflictAdvice(code: string): { message: string; reload: boolean } | undefined {
  switch (code) {
    case 'proposal_decided':
      return { message: 'Someone decided on this proposal first. The list was reloaded.', reload: true };
    case 'proposal_stale':
      return {
        message: 'The note has a newer version, so this proposal was closed. Run extraction on the new version.',
        reload: true,
      };
    case 'source_mismatch':
      return { message: 'The note changed while you read it. Reload the page before deciding.', reload: false };
    case 'plan_in_review':
      return {
        message: 'The plan is waiting for publication. Request changes on the case before adding tasks.',
        reload: false,
      };
    case 'case_closed':
      return { message: 'The case is closed; its proposals can no longer be decided.', reload: true };
    default:
      return undefined;
  }
}

/** One line after a decision, for the status region. */
export function decisionNotice(status: ProposalView['status'], title: string, changes: number): string {
  if (status === 'rejected') return `Rejected “${title}”; nothing was added to the plan.`;
  if (status === 'edited') {
    return `Accepted “${title}” with ${changes} ${changes === 1 ? 'change' : 'changes'}; added to the plan as a draft task.`;
  }
  return `Accepted “${title}”; added to the plan as a draft task.`;
}

/** Where the queue sends the reviewer: the note version the proposals were read from. */
export function queueItemLink(item: QueueItem): string {
  return `/staff/cases/${encodeURIComponent(item.case.id)}/documents/${encodeURIComponent(item.document.id)}?v=${item.document.version}`;
}

export function queueItemSummary(item: QueueItem): string {
  const count = `${item.pending} ${item.pending === 1 ? 'proposal' : 'proposals'}`;
  if (item.stale) {
    return `${count} from version ${item.document.version}; the note is at version ${item.document.currentVersion} now, so they can only be closed.`;
  }
  return `${count} from version ${item.document.version} waiting for a decision.`;
}
