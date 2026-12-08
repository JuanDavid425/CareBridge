import { useCallback, useEffect, useState } from 'react';
import { audienceLabel, kindLabel } from '../../careplan/board';
import { useApiFailure } from '../../cases/useApiFailure';
import type { PreviewLine } from '../../documents/preview';
import type { VersionView } from '../../documents/types';
import { getJob, listJobs, listProposals, startExtraction } from '../../extraction/api';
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
import type { JobView, ProposalView } from '../../extraction/types';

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

/**
 * Tasks a model proposed from the shown version, beside its text. Selecting one highlights the
 * exact span it came from. Nothing here changes the care plan: proposals wait for a reviewer.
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
}) {
  const toFailure = useApiFailure();
  const { load, refresh } = extraction;
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string>();
  const job = load.status === 'ready' ? latestJobFor(load.jobs, documentId, version.version) : undefined;
  usePolling(caseId, job, refresh);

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

  async function start() {
    setBusy(true);
    setError(undefined);
    try {
      await startExtraction(caseId, documentId, version.version);
      refresh();
    } catch (failed) {
      const failure = toFailure(failed);
      if (failure) {
        setError(
          failure.kind === 'error'
            ? `${failure.message}${failure.requestId ? ` (reference ${failure.requestId})` : ''}`
            : 'You cannot ask for proposals on this note.',
        );
      }
    } finally {
      setBusy(false);
    }
  }

  return (
    <aside className="proposal-panel" aria-labelledby="proposals-title">
      <h2 id="proposals-title">Proposed tasks</h2>
      <p className="muted">
        Suggestions read from version {version.version} of this synthetic note. A reviewer decides on each one; none
        is in the care plan.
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
      {canStart && (
        <button type="button" onClick={() => void start()} disabled={busy}>
          {busy ? 'Starting…' : job ? 'Try again' : 'Find tasks in this note'}
        </button>
      )}
      {!job && !load.canRequest && <p className="muted">No one has asked for proposals from this version yet.</p>}

      {shown.length > 0 && (
        <ol className="proposal-list">
          {shown.map((p) => {
            const selected = p.id === selectedId;
            const where = lines ? linesLabel(spanLines(p.source, lines)) : undefined;
            return (
              <li key={p.id}>
                <button
                  type="button"
                  className={selected ? 'proposal proposal--selected' : 'proposal'}
                  aria-pressed={selected}
                  onClick={() => onSelect(selected ? undefined : p.id)}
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
              </li>
            );
          })}
        </ol>
      )}
      {shown.length > 0 && <p className="muted proposal-panel__note">{CONFIDENCE_NOTE}</p>}
      {elsewhere > 0 && (
        <p className="muted">
          {elsewhere} more {elsewhere === 1 ? 'proposal refers' : 'proposals refer'} to other versions of this note.
        </p>
      )}
    </aside>
  );
}
