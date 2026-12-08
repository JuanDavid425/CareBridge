import { useCallback, useEffect, useRef, useState, type FormEvent, type KeyboardEvent, type RefObject } from 'react';
import { ApiRequestError } from '../../api/client';
import { audienceLabel, kindLabel, MAX_INSTRUCTIONS, MAX_REASON, MAX_TITLE, type NewTaskErrors } from '../../careplan/board';
import { taskAudiences, taskKinds } from '../../careplan/types';
import { formatDate } from '../../cases/labels';
import { useApiFailure } from '../../cases/useApiFailure';
import type { PreviewLine } from '../../documents/preview';
import type { VersionView } from '../../documents/types';
import { decideProposal, getJob, listJobs, listProposals, startExtraction, supersedeStale } from '../../extraction/api';
import {
  CONFIDENCE_NOTE,
  confidenceLabel,
  dueText,
  isRunning,
  jobSummary,
  latestJobFor,
  linesLabel,
  proposalsForVersion,
  spanLines,
} from '../../extraction/proposals';
import {
  changedFields,
  conflictAdvice,
  decisionNotice,
  editsFrom,
  fieldLabel,
  initialReviewValues,
  neighbour,
  reasonProblem,
  REVIEW_KEYS,
  reviewAction,
  validateReview,
  type ReviewValues,
} from '../../extraction/review';
import type { DecisionRequest, JobView, ProposalView } from '../../extraction/types';

/** How often a running job is checked, and for how long before the page stops asking. */
const POLL_MS = 1000;
const MAX_POLLS = 120;

type ExtractionLoad =
  | { status: 'loading' }
  | { status: 'ready'; jobs: JobView[]; canRequest: boolean; proposals: ProposalView[] }
  | { status: 'failed'; message: string; requestId?: string };

/** Runs and pending proposals of one document; refreshes while a run of it is still going. */
export function useExtraction(caseId: string, documentId: string) {
  const toFailure = useApiFailure();
  const [load, setLoad] = useState<ExtractionLoad>({ status: 'loading' });
  const [attempt, setAttempt] = useState(0);
  const refresh = useCallback(() => setAttempt((n) => n + 1), []);

  useEffect(() => {
    let cancelled = false;
    Promise.all([listJobs(caseId), listProposals(caseId, { status: 'pending', documentId })])
      .then(([jobs, proposals]) => {
        if (cancelled) return;
        setLoad({
          status: 'ready',
          jobs: jobs.items.filter((j) => j.documentId === documentId),
          canRequest: jobs.canRequest,
          proposals: proposals.items,
        });
      })
      .catch((error: unknown) => {
        const failure = toFailure(error);
        if (cancelled || !failure) return;
        setLoad({
          status: 'failed',
          message: failure.kind === 'error' ? failure.message : 'You cannot see proposals for this case.',
          requestId: failure.kind === 'not-found' ? undefined : failure.requestId,
        });
      });
    return () => {
      cancelled = true;
    };
  }, [caseId, documentId, attempt, toFailure]);

  return { load, refresh };
}

/** Polls one job until it finishes, then calls `onFinished`. */
function usePolling(caseId: string, job: JobView | undefined, onFinished: () => void) {
  const running = isRunning(job);
  const jobId = job?.id;
  useEffect(() => {
    if (!running || !jobId) return;
    let cancelled = false;
    let polls = 0;
    let timer: ReturnType<typeof setTimeout>;
    const tick = () => {
      polls += 1;
      getJob(caseId, jobId)
        .then((latest) => {
          if (cancelled) return;
          if (!isRunning(latest)) onFinished();
          else if (polls < MAX_POLLS) timer = setTimeout(tick, POLL_MS);
        })
        .catch(() => {
          if (!cancelled && polls < MAX_POLLS) timer = setTimeout(tick, POLL_MS);
        });
    };
    timer = setTimeout(tick, POLL_MS);
    return () => {
      cancelled = true;
      clearTimeout(timer);
    };
  }, [caseId, jobId, running, onFinished]);
}

type ReviewMode =
  | { kind: 'edit'; values: ReviewValues; errors: NewTaskErrors }
  | { kind: 'reject'; reason: string; error?: string };

/** Who may decide, and what blocks a decision right now. */
export interface ReviewAccess {
  /** The account holds `proposal.review` and the case is not closed. */
  canReview: boolean;
  /** The case's plan waits for publication: accepting is refused until changes are requested. */
  planInReview: boolean;
  dischargeDate: string;
  /** The shown version is the note's current one. */
  isCurrentVersion: boolean;
}

/**
 * Tasks a model proposed from the shown version, beside its text. Selecting one highlights the
 * exact span it came from. Reviewers accept, edit or reject the selected one here (also by
 * keyboard); only an accept adds a task to the care plan, and only as a draft until publication.
 */
export function ProposalPanel({
  caseId,
  documentId,
  version,
  lines,
  closed,
  selectedId,
  onSelect,
  extraction,
  review,
}: {
  caseId: string;
  documentId: string;
  version: VersionView;
  /** Lines of the shown version once its text is verified; undefined while loading or unverified. */
  lines: PreviewLine[] | undefined;
  closed: boolean;
  selectedId: string | null;
  onSelect(id: string | undefined): void;
  extraction: ReturnType<typeof useExtraction>;
  review: ReviewAccess;
}) {
  const toFailure = useApiFailure();
  const { load, refresh } = extraction;
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string>();
  const [notice, setNotice] = useState<string>();
  const [mode, setMode] = useState<{ proposalId: string; mode: ReviewMode }>();
  const [deciding, setDeciding] = useState(false);
  const [decisionError, setDecisionError] = useState<string>();
  const firstField = useRef<HTMLInputElement & HTMLTextAreaElement>(null);
  const job = load.status === 'ready' ? latestJobFor(load.jobs, documentId, version.version) : undefined;
  usePolling(caseId, job, refresh);

  const openMode = mode && mode.proposalId === selectedId ? mode.mode : undefined;
  const openKind = openMode?.kind;
  useEffect(() => {
    if (openKind) firstField.current?.focus();
  }, [openKind, selectedId]);

  if (load.status === 'loading') {
    return (
      <aside className="proposal-panel" aria-label="Proposed tasks">
        <h2>Proposed tasks</h2>
        <p role="status">Loading proposals…</p>
      </aside>
    );
  }
  if (load.status === 'failed') {
    return (
      <aside className="proposal-panel" aria-label="Proposed tasks">
        <h2>Proposed tasks</h2>
        <p className="form-error" role="alert">
          Could not load proposals: {load.message}
          {load.requestId && <span className="denied__ref"> (reference {load.requestId})</span>}
        </p>
      </aside>
    );
  }

  const shown = proposalsForVersion(load.proposals, version.version, version.textSha256);
  const elsewhere = load.proposals.length - shown.length;
  const canStart = load.canRequest && !closed && (!job || job.status === 'failed');
  const ids = shown.map((p) => p.id);
  const selected = shown.find((p) => p.id === selectedId);
  // Decisions name the text hash the browser verified, so they wait for the verified text.
  const canDecide = review.canReview && lines !== undefined;

  function failureText(failed: unknown, fallback: string): string | undefined {
    const failure = toFailure(failed);
    if (!failure) return undefined;
    if (failure.kind === 'error') return `${failure.message}${failure.requestId ? ` (reference ${failure.requestId})` : ''}`;
    return fallback;
  }

  async function start() {
    setBusy(true);
    setError(undefined);
    try {
      await startExtraction(caseId, documentId, version.version);
      refresh();
    } catch (failed) {
      setError(failureText(failed, 'You cannot ask for proposals on this note.'));
    } finally {
      setBusy(false);
    }
  }

  async function closeStale() {
    setBusy(true);
    setError(undefined);
    try {
      const { superseded } = await supersedeStale(caseId);
      setNotice(
        superseded === 0
          ? 'No proposals from older versions were left.'
          : `Closed ${superseded} ${superseded === 1 ? 'proposal' : 'proposals'} from older note versions.`,
      );
      refresh();
    } catch (failed) {
      setError(failureText(failed, 'You cannot close these proposals.'));
    } finally {
      setBusy(false);
    }
  }

  /** A selection by the reviewer; an earlier refusal message no longer applies. */
  function select(id: string | undefined, focus = false) {
    setDecisionError(undefined);
    onSelect(id);
    if (focus && id) document.getElementById(`proposal-${id}`)?.focus();
  }

  async function decide(proposal: ProposalView, request: DecisionRequest) {
    if (deciding) return;
    setDeciding(true);
    setDecisionError(undefined);
    setNotice(undefined);
    try {
      const result = await decideProposal(caseId, proposal.id, request);
      const changes = result.proposal.review?.changes.length ?? 0;
      const title = result.proposal.review?.approved?.title ?? proposal.title;
      setNotice(decisionNotice(result.proposal.status, title, changes));
      setMode(undefined);
      const rest = ids.filter((id) => id !== proposal.id);
      const at = ids.indexOf(proposal.id);
      select(rest[Math.min(at, rest.length - 1)], true);
      refresh();
    } catch (failed) {
      if (failed instanceof ApiRequestError && failed.status === 422) {
        const fields = failed.fields;
        if (request.decision === 'reject') {
          setMode({
            proposalId: proposal.id,
            mode: { kind: 'reject', reason: request.reason, error: fields.reason ?? failed.message },
          });
        } else {
          const values =
            mode?.proposalId === proposal.id && mode.mode.kind === 'edit'
              ? mode.mode.values
              : initialReviewValues(proposal, review.dischargeDate);
          setMode({ proposalId: proposal.id, mode: { kind: 'edit', values, errors: fields as NewTaskErrors } });
        }
        return;
      }
      if (failed instanceof ApiRequestError && failed.status === 409) {
        const advice = conflictAdvice(failed.code);
        if (advice) {
          setDecisionError(advice.message);
          if (advice.reload) {
            setMode(undefined);
            onSelect(undefined);
            refresh();
          }
          return;
        }
      }
      setDecisionError(failureText(failed, 'You cannot decide on proposals of this case.'));
    } finally {
      setDeciding(false);
    }
  }

  function acceptAsProposed(proposal: ProposalView) {
    if (proposal.dueInDays === null) {
      // The API needs a due date the note did not give; ask for it instead of sending a refused request.
      setMode({
        proposalId: proposal.id,
        mode: {
          kind: 'edit',
          values: initialReviewValues(proposal, review.dischargeDate),
          errors: { dueDate: 'The note gave no timing for this task. Choose a due date.' },
        },
      });
      return;
    }
    void decide(proposal, { decision: 'accept', sourceTextSha256: version.textSha256 });
  }

  function openEdit(proposal: ProposalView) {
    setMode({
      proposalId: proposal.id,
      mode: { kind: 'edit', values: initialReviewValues(proposal, review.dischargeDate), errors: {} },
    });
  }

  function openReject(proposal: ProposalView) {
    setMode({ proposalId: proposal.id, mode: { kind: 'reject', reason: '' } });
  }

  function submitEdit(event: FormEvent, proposal: ProposalView, values: ReviewValues) {
    event.preventDefault();
    const errors = validateReview(values, review.dischargeDate);
    if (Object.keys(errors).length > 0) {
      setMode({ proposalId: proposal.id, mode: { kind: 'edit', values, errors } });
      return;
    }
    const edits = editsFrom(values, proposal, review.dischargeDate);
    void decide(proposal, {
      decision: 'accept',
      sourceTextSha256: version.textSha256,
      ...(Object.keys(edits).length > 0 ? { edits } : {}),
    });
  }

  function submitReject(event: FormEvent, proposal: ProposalView, reason: string) {
    event.preventDefault();
    const problem = reasonProblem(reason);
    if (problem) {
      setMode({ proposalId: proposal.id, mode: { kind: 'reject', reason, error: problem } });
      return;
    }
    void decide(proposal, {
      decision: 'reject',
      sourceTextSha256: version.textSha256,
      reason: reason.trim().replace(/\s+/g, ' '),
    });
  }

  function onKeyDown(event: KeyboardEvent<HTMLElement>) {
    if (event.key === 'Escape' && openMode) {
      event.preventDefault();
      setMode(undefined);
      if (selectedId) document.getElementById(`proposal-${selectedId}`)?.focus();
      return;
    }
    const action = reviewAction({
      key: event.key,
      altKey: event.altKey,
      ctrlKey: event.ctrlKey,
      metaKey: event.metaKey,
      shiftKey: event.shiftKey,
      target: event.target as HTMLElement,
    });
    if (!action || shown.length === 0) return;
    if (action === 'next' || action === 'previous') {
      event.preventDefault();
      select(neighbour(ids, selected ? selected.id : null, action), true);
      return;
    }
    if (!selected || !canDecide || deciding) return;
    event.preventDefault();
    if (action === 'reject') openReject(selected);
    else if (review.planInReview) setDecisionError(conflictAdvice('plan_in_review')?.message);
    else if (action === 'accept') acceptAsProposed(selected);
    else openEdit(selected);
  }

  return (
    <aside className="proposal-panel" aria-labelledby="proposals-title" onKeyDown={onKeyDown}>
      <h2 id="proposals-title">Proposed tasks</h2>
      <p className="muted">
        Suggestions read from version {version.version} of this synthetic note.{' '}
        {review.canReview
          ? 'Accept, edit or reject each one; an accepted task joins the plan as a draft.'
          : 'A reviewer decides on each one; none is in the care plan.'}
      </p>
      {job && (
        <p className={job.status === 'failed' ? 'form-error' : 'muted'} role="status" aria-live="polite">
          {jobSummary(job)}
        </p>
      )}
      {job && (
        <p className="muted proposal-panel__run">
          Prompt {job.promptVersion} · {job.provider} ({job.model}) · asked by {job.requestedBy}
        </p>
      )}
      {error && (
        <p className="form-error" role="alert">
          {error}
        </p>
      )}
      {decisionError && (
        <p className="form-error" role="alert">
          {decisionError}
        </p>
      )}
      <p className="notice proposal-panel__notice" role="status" aria-live="polite" hidden={!notice}>
        {notice}
      </p>
      {canStart && (
        <button type="button" onClick={() => void start()} disabled={busy}>
          {busy ? 'Starting…' : job ? 'Try again' : 'Find tasks in this note'}
        </button>
      )}
      {!job && !load.canRequest && <p className="muted">No one has asked for proposals from this version yet.</p>}
      {review.canReview && shown.length > 0 && lines === undefined && (
        <p className="field-hint">Decisions open once the note text above is loaded and its hash checked.</p>
      )}
      {review.canReview && review.planInReview && shown.length > 0 && (
        <p className="field-hint">
          The plan is waiting for publication, so proposals can only be rejected until changes are requested.
        </p>
      )}

      {shown.length > 0 && (
        <ol className="proposal-list">
          {shown.map((p) => {
            const isSelected = p.id === selectedId;
            const where = lines ? linesLabel(spanLines(p.source, lines)) : undefined;
            return (
              <li key={p.id}>
                <button
                  type="button"
                  id={`proposal-${p.id}`}
                  className={isSelected ? 'proposal proposal--selected' : 'proposal'}
                  aria-pressed={isSelected}
                  onClick={() => select(isSelected ? undefined : p.id)}
                >
                  <span className="proposal__head">
                    <span className="badge">{kindLabel[p.kind]}</span>
                    <span className={`confidence confidence--${p.confidence}`} title={CONFIDENCE_NOTE}>
                      {confidenceLabel[p.confidence]}
                    </span>
                  </span>
                  <strong className="proposal__title">{p.title}</strong>
                  <span className="muted">
                    {audienceLabel[p.audience]} · {dueText(p.dueInDays)}
                    {where && ` · from ${where}`}
                  </span>
                  {p.instructions && <span className="proposal__instructions">{p.instructions}</span>}
                </button>
                {isSelected && canDecide && (
                  <div className="proposal-review" aria-label={`Decision on ${p.title}`} role="group">
                    {!openMode && (
                      <div className="actions">
                        <button
                          type="button"
                          onClick={() => acceptAsProposed(p)}
                          disabled={deciding || review.planInReview}
                          aria-keyshortcuts="A"
                        >
                          Accept
                        </button>
                        <button
                          type="button"
                          className="button-secondary"
                          onClick={() => openEdit(p)}
                          disabled={deciding || review.planInReview}
                          aria-keyshortcuts="E"
                        >
                          Edit…
                        </button>
                        <button
                          type="button"
                          className="button-secondary"
                          onClick={() => openReject(p)}
                          disabled={deciding}
                          aria-keyshortcuts="R"
                        >
                          Reject…
                        </button>
                      </div>
                    )}
                    {openMode?.kind === 'edit' && (
                      <EditForm
                        proposal={p}
                        values={openMode.values}
                        errors={openMode.errors}
                        dischargeDate={review.dischargeDate}
                        busy={deciding}
                        firstField={firstField}
                        onChange={(values) =>
                          setMode({ proposalId: p.id, mode: { kind: 'edit', values, errors: openMode.errors } })
                        }
                        onSubmit={(event) => submitEdit(event, p, openMode.values)}
                        onCancel={() => setMode(undefined)}
                      />
                    )}
                    {openMode?.kind === 'reject' && (
                      <form className="case-form" onSubmit={(event) => submitReject(event, p, openMode.reason)} noValidate>
                        <label htmlFor={`reject-${p.id}`}>Why is this proposal rejected?</label>
                        <p className="field-hint" id={`reject-${p.id}-hint`}>
                          One line, kept with the decision. Synthetic wording only.
                        </p>
                        <textarea
                          id={`reject-${p.id}`}
                          ref={firstField}
                          rows={2}
                          maxLength={MAX_REASON * 2}
                          value={openMode.reason}
                          aria-invalid={openMode.error ? true : undefined}
                          aria-describedby={
                            openMode.error ? `reject-${p.id}-hint reject-${p.id}-error` : `reject-${p.id}-hint`
                          }
                          onChange={(event) =>
                            setMode({ proposalId: p.id, mode: { kind: 'reject', reason: event.target.value } })
                          }
                        />
                        <FieldError id={`reject-${p.id}-error`} message={openMode.error} />
                        <div className="actions">
                          <button type="submit" disabled={deciding}>
                            {deciding ? 'Rejecting…' : 'Reject proposal'}
                          </button>
                          <button type="button" className="button-secondary" onClick={() => setMode(undefined)}>
                            Cancel
                          </button>
                        </div>
                      </form>
                    )}
                  </div>
                )}
              </li>
            );
          })}
        </ol>
      )}
      {shown.length > 0 && <p className="muted proposal-panel__note">{CONFIDENCE_NOTE}</p>}
      {review.canReview && shown.length > 0 && (
        <details className="proposal-keys">
          <summary>Keyboard shortcuts</summary>
          <dl>
            {REVIEW_KEYS.map((k) => (
              <div key={k.keys}>
                <dt>
                  <kbd>{k.keys}</kbd>
                </dt>
                <dd>{k.action}</dd>
              </div>
            ))}
          </dl>
        </details>
      )}
      {elsewhere > 0 && (
        <p className="muted">
          {elsewhere} more {elsewhere === 1 ? 'proposal refers' : 'proposals refer'} to other versions of this note.
        </p>
      )}
      {elsewhere > 0 && review.canReview && review.isCurrentVersion && (
        <button type="button" className="button-secondary" onClick={() => void closeStale()} disabled={busy}>
          Close proposals from older versions
        </button>
      )}
    </aside>
  );
}

function FieldError({ id, message }: { id: string; message?: string }) {
  return message ? (
    <p id={id} className="field-error">
      {message}
    </p>
  ) : null;
}

/** Accept with changes: starts as the proposal; only the fields that differ are sent. */
function EditForm({
  proposal,
  values,
  errors,
  dischargeDate,
  busy,
  firstField,
  onChange,
  onSubmit,
  onCancel,
}: {
  proposal: ProposalView;
  values: ReviewValues;
  errors: NewTaskErrors;
  dischargeDate: string;
  busy: boolean;
  firstField: RefObject<(HTMLInputElement & HTMLTextAreaElement) | null>;
  onChange(values: ReviewValues): void;
  onSubmit(event: FormEvent): void;
  onCancel(): void;
}) {
  const id = (field: string) => `edit-${proposal.id}-${field}`;
  const describe = (field: keyof NewTaskErrors, hint?: string) =>
    [hint, errors[field] ? id(`${field}-error`) : undefined].filter(Boolean).join(' ') || undefined;
  const changed = changedFields(values, proposal, dischargeDate);
  return (
    <form className="case-form" onSubmit={onSubmit} noValidate aria-label="Edit, then accept">
      <label htmlFor={id('title')}>Title</label>
      <input
        id={id('title')}
        ref={firstField}
        value={values.title}
        maxLength={MAX_TITLE * 2}
        aria-invalid={errors.title ? true : undefined}
        aria-describedby={describe('title')}
        onChange={(event) => onChange({ ...values, title: event.target.value })}
      />
      <FieldError id={id('title-error')} message={errors.title} />
      <label htmlFor={id('kind')}>Kind</label>
      <select
        id={id('kind')}
        value={values.kind}
        aria-invalid={errors.kind ? true : undefined}
        aria-describedby={describe('kind')}
        onChange={(event) => onChange({ ...values, kind: event.target.value as ReviewValues['kind'] })}
      >
        {taskKinds.map((kind) => (
          <option key={kind} value={kind}>
            {kindLabel[kind]}
          </option>
        ))}
      </select>
      <FieldError id={id('kind-error')} message={errors.kind} />
      <label htmlFor={id('audience')}>Carried out by</label>
      <select
        id={id('audience')}
        value={values.audience}
        aria-invalid={errors.audience ? true : undefined}
        aria-describedby={describe('audience')}
        onChange={(event) => onChange({ ...values, audience: event.target.value as ReviewValues['audience'] })}
      >
        {taskAudiences.map((audience) => (
          <option key={audience} value={audience}>
            {audienceLabel[audience]}
          </option>
        ))}
      </select>
      <FieldError id={id('audience-error')} message={errors.audience} />
      <label htmlFor={id('due')}>Due date</label>
      <p className="field-hint" id={id('due-hint')}>
        Between discharge ({formatDate(dischargeDate)}) and 90 days after it.
        {proposal.dueInDays === null ? ' The note gave no timing.' : ` Proposed: ${dueText(proposal.dueInDays)}.`}
      </p>
      <input
        id={id('due')}
        type="date"
        value={values.dueDate}
        aria-invalid={errors.dueDate ? true : undefined}
        aria-describedby={describe('dueDate', id('due-hint'))}
        onChange={(event) => onChange({ ...values, dueDate: event.target.value })}
      />
      <FieldError id={id('dueDate-error')} message={errors.dueDate} />
      <label htmlFor={id('instructions')}>Instructions (optional)</label>
      <textarea
        id={id('instructions')}
        rows={3}
        maxLength={MAX_INSTRUCTIONS * 2}
        value={values.instructions}
        aria-invalid={errors.instructions ? true : undefined}
        aria-describedby={describe('instructions')}
        onChange={(event) => onChange({ ...values, instructions: event.target.value })}
      />
      <FieldError id={id('instructions-error')} message={errors.instructions} />
      <p className="field-hint" aria-live="polite">
        {changed.length === 0
          ? 'No changes: this accepts the task as proposed.'
          : `Changed: ${changed.map((f) => fieldLabel[f]).join(', ')}. The proposal keeps the model's values beside yours.`}
      </p>
      <div className="actions">
        <button type="submit" disabled={busy}>
          {busy ? 'Accepting…' : changed.length === 0 ? 'Accept' : 'Accept with changes'}
        </button>
        <button type="button" className="button-secondary" onClick={onCancel}>
          Cancel
        </button>
      </div>
    </form>
  );
}
