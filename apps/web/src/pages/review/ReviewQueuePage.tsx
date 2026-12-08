import { useEffect, useState } from 'react';
import { Link } from 'react-router';
import { homePath } from '../../auth/access';
import { useMe } from '../../auth/AuthProvider';
import { formatDate, statusLabel } from '../../cases/labels';
import { useApiFailure, type Failure } from '../../cases/useApiFailure';
import { getReviewQueue, supersedeStale } from '../../extraction/api';
import { queueItemLink, queueItemSummary } from '../../extraction/review';
import type { QueueView } from '../../extraction/types';
import type { NavItem } from '../../navigation';
import { AccessDenied } from '../AccessDenied';

type Load = { status: 'loading' } | { status: 'ready'; queue: QueueView } | { status: 'failed'; failure: Failure };

function formatTime(iso: string): string {
  return new Date(iso).toLocaleString('en-GB', { dateStyle: 'medium', timeStyle: 'short' });
}

/**
 * The reviewer's queue: per note version, how many proposed tasks wait, oldest first. It shows
 * counts and labels only; the proposals are read and decided beside their source text.
 */
export function ReviewQueuePage({ item }: { item: NavItem }) {
  const me = useMe();
  const toFailure = useApiFailure();
  const [load, setLoad] = useState<Load>({ status: 'loading' });
  const [attempt, setAttempt] = useState(0);
  const [busyCase, setBusyCase] = useState<string>();
  const [message, setMessage] = useState<{ text: string; error: boolean }>();

  useEffect(() => {
    let cancelled = false;
    getReviewQueue()
      .then((queue) => !cancelled && setLoad({ status: 'ready', queue }))
      .catch((error: unknown) => {
        const failure = toFailure(error);
        if (!cancelled && failure) setLoad({ status: 'failed', failure });
      });
    return () => {
      cancelled = true;
    };
  }, [attempt, toFailure]);

  async function closeStale(caseId: string, reference: string) {
    setBusyCase(caseId);
    setMessage(undefined);
    try {
      const { superseded } = await supersedeStale(caseId);
      setMessage({
        text: `Closed ${superseded} outdated ${superseded === 1 ? 'proposal' : 'proposals'} on ${reference}.`,
        error: false,
      });
      setAttempt((n) => n + 1);
    } catch (error) {
      const failure = toFailure(error);
      if (failure) {
        setMessage({
          text: failure.kind === 'error' ? failure.message : 'You cannot close proposals on this case.',
          error: true,
        });
      }
    } finally {
      setBusyCase(undefined);
    }
  }

  if (load.status === 'failed' && load.failure.kind === 'denied') {
    return <AccessDenied reason="server" home={homePath(me)} requestId={load.failure.requestId} />;
  }

  return (
    <section aria-labelledby="queue-title">
      <h1 id="queue-title">{item.label}</h1>
      <p className="section__lead">{item.description}</p>
      {message && (
        <p className={message.error ? 'form-error' : 'notice'} role={message.error ? 'alert' : 'status'}>
          {message.text}
        </p>
      )}
      {load.status === 'loading' && (
        <p role="status" aria-live="polite">
          Loading the review queue…
        </p>
      )}
      {load.status === 'failed' && (
        <div className="form-error" role="alert">
          <p>
            Could not load the review queue:{' '}
            {load.failure.kind === 'error' ? load.failure.message : 'it was not found.'}
          </p>
          <button type="button" className="button-secondary" onClick={() => setAttempt((n) => n + 1)}>
            Try again
          </button>
        </div>
      )}
      {load.status === 'ready' && load.queue.items.length === 0 && (
        <p className="empty-state">Nothing is waiting for review on your cases.</p>
      )}
      {load.status === 'ready' && load.queue.items.length > 0 && (
        <>
          <p role="status">
            {load.queue.pendingTotal} {load.queue.pendingTotal === 1 ? 'proposal waits' : 'proposals wait'} on{' '}
            {load.queue.items.length} {load.queue.items.length === 1 ? 'note' : 'notes'}, oldest first.
            {load.queue.truncated && ' Only the oldest notes are listed; decide on these to see the rest.'}
          </p>
          <ol className="review-queue">
            {load.queue.items.map((entry) => (
              <li
                key={`${entry.document.id}-${entry.document.version}`}
                className={entry.stale ? 'review-queue__stale' : undefined}
              >
                <strong>
                  {entry.stale ? (
                    entry.document.title
                  ) : (
                    <Link to={queueItemLink(entry)}>{entry.document.title}</Link>
                  )}
                </strong>
                <span>
                  {entry.case.reference} · {entry.case.patientName} ·{' '}
                  {statusLabel[entry.case.status]} · discharge{' '}
                  {formatDate(entry.case.dischargeDate)}
                </span>
                <span className="muted">
                  {queueItemSummary(entry)} Oldest proposed{' '}
                  <time dateTime={entry.oldestProposedAt}>{formatTime(entry.oldestProposedAt)}</time>.
                </span>
                {entry.stale && (
                  <span>
                    <button
                      type="button"
                      className="button-secondary"
                      disabled={busyCase === entry.case.id}
                      onClick={() => void closeStale(entry.case.id, entry.case.reference)}
                    >
                      Close outdated proposals
                    </button>{' '}
                    <Link
                      to={`/staff/cases/${encodeURIComponent(entry.case.id)}/documents/${encodeURIComponent(entry.document.id)}`}
                    >
                      Open the current version
                    </Link>
                  </span>
                )}
              </li>
            ))}
          </ol>
        </>
      )}
    </section>
  );
}
