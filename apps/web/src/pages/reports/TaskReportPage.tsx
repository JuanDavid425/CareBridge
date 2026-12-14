import { useEffect, useState } from 'react';
import { Link, useSearchParams } from 'react-router';
import { homePath } from '../../auth/access';
import { useMe } from '../../auth/AuthProvider';
import { audienceLabel, kindLabel, taskStatusLabel } from '../../careplan/board';
import { formatDate, statusLabel } from '../../cases/labels';
import { useApiFailure, type Failure } from '../../cases/useApiFailure';
import type { NavItem } from '../../navigation';
import { exportUrl, getTaskReport } from '../../reports/api';
import { countFor, emptyStateText, kindTabLabel, needsLabel, parseKind } from '../../reports/report';
import { reportKinds, type ReportItem, type ReportKind, type ReportView } from '../../reports/types';
import { AccessDenied } from '../AccessDenied';

type Load =
  | { status: 'loading' }
  | { status: 'ready'; report: ReportView; items: ReportItem[]; loadingMore: boolean; moreFailed?: string }
  | { status: 'failed'; failure: Failure };

/**
 * Coordinator follow-up report: open tasks of the user's cases that are overdue or have nobody
 * assigned, due date first, with a spreadsheet-safe CSV export of the same list. Counts cover all
 * of the user's open tasks; the list pages through the selected tab.
 */
export function TaskReportPage({ item }: { item: NavItem }) {
  const me = useMe();
  const toFailure = useApiFailure();
  const [params, setParams] = useSearchParams();
  const kind = parseKind(params.get('kind'));
  const [load, setLoad] = useState<Load>({ status: 'loading' });
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    let cancelled = false;
    setLoad({ status: 'loading' });
    getTaskReport(kind)
      .then((report) => !cancelled && setLoad({ status: 'ready', report, items: report.items, loadingMore: false }))
      .catch((error: unknown) => {
        const failure = toFailure(error);
        if (!cancelled && failure) setLoad({ status: 'failed', failure });
      });
    return () => {
      cancelled = true;
    };
  }, [kind, attempt, toFailure]);

  async function loadMore() {
    if (load.status !== 'ready' || !load.report.nextCursor) return;
    const current = load;
    setLoad({ ...current, loadingMore: true, moreFailed: undefined });
    try {
      const next = await getTaskReport(kind, current.report.nextCursor ?? undefined);
      setLoad({ status: 'ready', report: next, items: [...current.items, ...next.items], loadingMore: false });
    } catch (error) {
      const failure = toFailure(error);
      if (failure) {
        setLoad({
          ...current,
          loadingMore: false,
          moreFailed: failure.kind === 'error' ? failure.message : 'Could not load more tasks.',
        });
      }
    }
  }

  function selectKind(next: ReportKind) {
    const updated = new URLSearchParams(params);
    if (next === 'attention') updated.delete('kind');
    else updated.set('kind', next);
    setParams(updated, { replace: true });
  }

  if (load.status === 'failed' && load.failure.kind === 'denied') {
    return <AccessDenied reason="server" home={homePath(me)} requestId={load.failure.requestId} />;
  }

  const ready = load.status === 'ready' ? load : undefined;

  return (
    <section aria-labelledby="report-title">
      <h1 id="report-title">{item.label}</h1>
      <p className="section__lead">{item.description}</p>

      <nav className="report-tabs" aria-label="Report views">
        {reportKinds.map((k) => (
          <button
            key={k}
            type="button"
            className={k === kind ? 'report-tabs__tab report-tabs__tab--current' : 'report-tabs__tab'}
            aria-pressed={k === kind}
            onClick={() => selectKind(k)}
          >
            {kindTabLabel[k]}
            {ready && <span className="report-tabs__count"> ({countFor(k, ready.report.counts)})</span>}
          </button>
        ))}
      </nav>

      {load.status === 'loading' && (
        <p role="status" aria-live="polite">
          Loading the report…
        </p>
      )}
      {load.status === 'failed' && (
        <div className="form-error" role="alert">
          <p>
            Could not load the report:{' '}
            {load.failure.kind === 'error' ? load.failure.message : 'it was not found.'}
          </p>
          <button type="button" className="button-secondary" onClick={() => setAttempt((n) => n + 1)}>
            Try again
          </button>
        </div>
      )}

      {ready && (
        <>
          <p className="report-summary" role="status">
            As of {formatDate(ready.report.asOf)} (UTC): {ready.report.counts.overdue} overdue,{' '}
            {ready.report.counts.unassigned} unassigned, {ready.report.counts.attention} needing follow-up in total.{' '}
            <a className="button-secondary" href={exportUrl(kind)} download>
              Download CSV ({kindTabLabel[kind]})
            </a>
          </p>
          {ready.items.length === 0 ? (
            <p className="empty-state">
              {emptyStateText(kind, ready.report.counts, formatDate(ready.report.asOf))}
            </p>
          ) : (
            <>
              <table className="case-table report-table">
                <caption className="visually-hidden">
                  {kindTabLabel[kind]}: open tasks, earliest due date first
                </caption>
                <thead>
                  <tr>
                    <th scope="col">Due</th>
                    <th scope="col">Task</th>
                    <th scope="col">Case</th>
                    <th scope="col">Assignee</th>
                    <th scope="col">Needs</th>
                  </tr>
                </thead>
                <tbody>
                  {ready.items.map((task) => (
                    <tr key={task.taskId}>
                      <td data-label="Due">{formatDate(task.dueDate)}</td>
                      <td data-label="Task">
                        <span className="report-table__value">
                          {task.title}
                          <span className="muted">
                            {' '}
                            · {kindLabel[task.kind]} · {audienceLabel[task.audience]} ·{' '}
                            {taskStatusLabel[task.status]}
                          </span>
                        </span>
                      </td>
                      <td data-label="Case">
                        <span className="report-table__value">
                          <Link to={`/staff/cases/${encodeURIComponent(task.case.id)}`}>{task.case.reference}</Link>
                          <span className="muted">
                            {' '}
                            · {task.case.careUnitCode} · {statusLabel[task.case.status]}
                          </span>
                        </span>
                      </td>
                      <td data-label="Assignee">{task.assigneeName ?? <em>Nobody assigned</em>}</td>
                      <td data-label="Needs" className={task.overdue ? 'overdue' : undefined}>
                        {needsLabel(task)}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
              <p className="muted">
                Showing {ready.items.length} of {countFor(kind, ready.report.counts)}.
              </p>
              {ready.moreFailed && (
                <p className="form-error" role="alert">
                  {ready.moreFailed}
                </p>
              )}
              {ready.report.nextCursor && (
                <button
                  type="button"
                  className="button-secondary"
                  disabled={ready.loadingMore}
                  onClick={() => void loadMore()}
                >
                  {ready.loadingMore ? 'Loading…' : 'Show more'}
                </button>
              )}
            </>
          )}
        </>
      )}
    </section>
  );
}
