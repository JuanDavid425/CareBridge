import { useEffect, useState } from 'react';
import { homePath } from '../../auth/access';
import { useMe } from '../../auth/AuthProvider';
import { formatDate } from '../../cases/labels';
import { useApiFailure, type Failure } from '../../cases/useApiFailure';
import type { NavItem } from '../../navigation';
import { getMyTasks } from '../../portal/api';
import type { PortalCase, PortalRole, PortalTask, PortalTasks } from '../../portal/types';
import { audienceText, emptyCaseText, groupTasks, kindTag, localToday, relativeDue, statusText } from '../../portal/view';
import { AccessDenied } from '../AccessDenied';

type Load = { status: 'loading' } | { status: 'ready'; data: PortalTasks } | { status: 'failed'; failure: Failure };

function formatApproved(iso: string): string {
  return new Date(iso).toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' });
}

/** Always shown above the tasks, whatever the API returned: nothing here is real care advice. */
function DemoWarning({ notice }: { notice?: string }) {
  return (
    <div className="portal-warning" role="note" aria-labelledby="portal-warning-title">
      <p id="portal-warning-title" className="portal-warning__title">
        Demo only — not a real care plan
      </p>
      <p>{notice ?? 'Demo only: synthetic data, not medical advice.'}</p>
      <p>The people, dates and steps below are invented. In a real emergency, call your local emergency number.</p>
    </div>
  );
}

function TaskItem({ task, role, today }: { task: PortalTask; role: PortalRole; today: string }) {
  const tag = kindTag(task.kind);
  const state = statusText(task);
  return (
    <li className={`portal-task${task.status === 'done' ? ' portal-task--done' : ''}`} aria-label={task.title}>
      <h4 className="portal-task__title">{task.title}</h4>
      <p className="portal-task__meta">
        <span className="portal-task__who">{audienceText(task.audience, role)}</span>
        {tag && <span className="portal-task__tag">{tag}</span>}
        {state && <span className="portal-task__state">{state}</span>}
      </p>
      <p className="portal-task__due">
        By <time dateTime={task.dueDate}>{formatDate(task.dueDate)}</time>
        {task.status !== 'done' && <> ({relativeDue(task.dueDate, today)})</>}
      </p>
      {task.instructions && <p className="portal-task__instructions">{task.instructions}</p>}
      {task.assignee && <p className="muted">Contact: {task.assignee.displayName}</p>}
    </li>
  );
}

function CaseCard({ linked, role, today }: { linked: PortalCase; role: PortalRole; today: string }) {
  const headingId = `portal-case-${linked.caseId}`;
  const empty = emptyCaseText(linked);
  return (
    <article className="portal-case" aria-labelledby={headingId}>
      <h2 id={headingId}>Your stay at {linked.careUnitName}</h2>
      <dl className="portal-case__facts">
        <div>
          <dt>Going home</dt>
          <dd>{formatDate(linked.dischargeDate)}</dd>
        </div>
        <div>
          <dt>Follow-up by</dt>
          <dd>{formatDate(linked.followUpDue)}</dd>
        </div>
        {linked.coordinator && (
          <div>
            <dt>Your coordinator</dt>
            <dd>{linked.coordinator.displayName}</dd>
          </div>
        )}
        <div>
          <dt>Reference</dt>
          <dd>{linked.reference}</dd>
        </div>
      </dl>
      {linked.plan && (
        <p className="muted">
          Approved by your care team on{' '}
          <time dateTime={linked.plan.approvedAt}>{formatApproved(linked.plan.approvedAt)}</time>. Changes appear here
          only after they are approved again.
        </p>
      )}
      {empty ? (
        <p className="empty-state">{empty}</p>
      ) : (
        groupTasks(linked.tasks, today).map((group) => (
          <section key={group.key} className="portal-group" aria-labelledby={`${headingId}-${group.key}`}>
            <h3 id={`${headingId}-${group.key}`}>
              {group.label} <span className="muted">({group.tasks.length})</span>
            </h3>
            <ul className="portal-tasks">
              {group.tasks.map((task) => (
                <TaskItem key={task.id} task={task} role={role} today={today} />
              ))}
            </ul>
          </section>
        ))
      )}
    </article>
  );
}

/**
 * The patient or caregiver's next steps: only tasks from the latest plan a reviewer published for
 * their linked cases. Drafts, AI proposals and source notes are not part of the portal API, so this
 * page cannot show them.
 */
export function PatientTasksPage({ item }: { item: NavItem }) {
  const me = useMe();
  const toFailure = useApiFailure();
  const [load, setLoad] = useState<Load>({ status: 'loading' });
  const [attempt, setAttempt] = useState(0);
  const today = localToday();

  useEffect(() => {
    let cancelled = false;
    getMyTasks()
      .then((data) => !cancelled && setLoad({ status: 'ready', data }))
      .catch((error: unknown) => {
        const failure = toFailure(error);
        if (!cancelled && failure) setLoad({ status: 'failed', failure });
      });
    return () => {
      cancelled = true;
    };
  }, [attempt, toFailure]);

  if (load.status === 'failed' && load.failure.kind === 'denied') {
    return <AccessDenied reason="server" home={homePath(me)} requestId={load.failure.requestId} />;
  }

  return (
    <section className="portal" aria-labelledby="portal-title">
      <h1 id="portal-title">{item.label}</h1>
      <DemoWarning notice={load.status === 'ready' ? load.data.notice : undefined} />
      {load.status === 'loading' && (
        <p role="status" aria-live="polite">
          Loading your steps…
        </p>
      )}
      {load.status === 'failed' && (
        <div className="form-error" role="alert">
          <p>
            Could not load your steps:{' '}
            {load.failure.kind === 'error' ? load.failure.message : 'they were not found.'}
          </p>
          <button type="button" className="button-secondary" onClick={() => setAttempt((n) => n + 1)}>
            Try again
          </button>
        </div>
      )}
      {load.status === 'ready' && load.data.cases.length === 0 && (
        <p className="empty-state">Your account is not linked to a hospital stay yet. Ask your care team to link it.</p>
      )}
      {load.status === 'ready' &&
        load.data.cases.map((linked) => (
          <CaseCard key={linked.caseId} linked={linked} role={load.data.role} today={today} />
        ))}
    </section>
  );
}
