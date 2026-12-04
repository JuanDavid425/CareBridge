import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { ApiRequestError } from '../../api/client';
import { assignTask, changeDueDate, createTask, getPlan, listPublications, moveTask, planAssignees, publishPlan } from '../../careplan/api';
import {
  audienceLabel,
  boardColumns,
  dueDateProblem,
  dueState,
  dueStateLabel,
  kindLabel,
  MAX_INSTRUCTIONS,
  MAX_REASON,
  MAX_TITLE,
  moveLabel,
  publishProblems,
  publishStatusDetail,
  publishStatusLabel,
  taskStatusLabel,
  unassignedOpenTasks,
  validateNewTask,
  type NewTaskErrors,
  type NewTaskValues,
  type PublishProblem,
} from '../../careplan/board';
import {
  taskAudiences,
  taskKinds,
  type AssigneeView,
  type PlanView,
  type PublicationView,
  type TaskStatus,
  type TaskView,
} from '../../careplan/types';
import { todayIso } from '../../cases/form';
import { formatDate } from '../../cases/labels';
import { useApiFailure, type Failure } from '../../cases/useApiFailure';

type Load =
  | { status: 'loading' }
  | { status: 'ready'; plan: PlanView; assignees: AssigneeView[]; latest?: PublicationView }
  | { status: 'failed'; failure: Failure };

/** What went wrong with the last write, in terms the person can act on. */
type Problem =
  | { kind: 'stale'; message: string }
  | { kind: 'publish'; message: string; tasks: PublishProblem[] }
  | { kind: 'error'; message: string };

const emptyTask: NewTaskValues = { kind: '', title: '', instructions: '', audience: '', dueDate: '', assigneeId: '' };

/**
 * The care plan of a case: publication state in words, a task board by status with due-date and
 * assignee editing for coordinators, and the publish action for the case's reviewer.
 */
export function CarePlanSection({ caseId, dischargeDate }: { caseId: string; dischargeDate: string }) {
  const toFailure = useApiFailure();
  const [load, setLoad] = useState<Load>({ status: 'loading' });
  const [attempt, setAttempt] = useState(0);
  const [busy, setBusy] = useState(false);
  const [problem, setProblem] = useState<Problem>();
  const [notice, setNotice] = useState<string>();
  const [adding, setAdding] = useState<NewTaskValues>();
  const [addErrors, setAddErrors] = useState<NewTaskErrors>({});
  const today = todayIso();

  const reload = useCallback(() => setAttempt((n) => n + 1), []);

  useEffect(() => {
    let cancelled = false;
    (async () => {
      const plan = await getPlan(caseId);
      const [assignees, publications] = await Promise.all([
        plan.canAssign ? planAssignees(caseId).catch(() => [] as AssigneeView[]) : Promise.resolve([]),
        plan.publishedVersion ? listPublications(caseId).catch(() => [] as PublicationView[]) : Promise.resolve([]),
      ]);
      if (!cancelled) setLoad({ status: 'ready', plan, assignees, latest: publications[0] });
    })().catch((error: unknown) => {
      const failure = toFailure(error);
      if (!cancelled && failure) setLoad({ status: 'failed', failure });
    });
    return () => {
      cancelled = true;
    };
  }, [caseId, attempt, toFailure]);

  /** Runs a write, then reloads the plan; returns false when it was refused. */
  async function write(action: () => Promise<unknown>, done: string, plan?: PlanView): Promise<boolean> {
    setBusy(true);
    setProblem(undefined);
    setNotice(undefined);
    try {
      await action();
      setNotice(done);
      reload();
      return true;
    } catch (error) {
      if (error instanceof ApiRequestError) {
        if (error.status === 412) {
          setProblem({ kind: 'stale', message: 'This task changed since you opened the plan. Nothing was saved.' });
        } else if (error.code === 'stale_plan_revision') {
          setProblem({ kind: 'stale', message: 'The plan changed after you opened it. Look at the current revision before publishing.' });
        } else if (error.code === 'plan_incomplete' && plan) {
          setProblem({ kind: 'publish', message: error.message, tasks: publishProblems(error.fields, plan.tasks) });
        } else if (error.status === 409 || error.status === 422) {
          setProblem({ kind: 'error', message: Object.values(error.fields)[0] ?? error.message });
        } else {
          const failure = toFailure(error);
          if (failure) setProblem({ kind: 'error', message: failure.kind === 'error' ? failure.message : 'You cannot change this plan.' });
        }
      } else {
        setProblem({ kind: 'error', message: 'Something went wrong. Please try again.' });
      }
      return false;
    } finally {
      setBusy(false);
    }
  }

  async function submitTask(event: FormEvent) {
    event.preventDefault();
    if (!adding) return;
    const errors = validateNewTask(adding, dischargeDate);
    setAddErrors(errors);
    if (Object.keys(errors).length > 0 || !adding.kind || !adding.audience) return;
    const { kind, audience } = adding;
    const ok = await write(
      () =>
        createTask(caseId, {
          kind,
          audience,
          title: adding.title.trim().replace(/\s+/g, ' '),
          instructions: adding.instructions.trim(),
          dueDate: adding.dueDate,
          ...(adding.assigneeId ? { assigneeId: adding.assigneeId } : {}),
        }),
      'Task added.',
    );
    if (ok) setAdding(undefined);
  }

  if (load.status === 'loading') {
    return (
      <section aria-labelledby="plan-title">
        <h2 id="plan-title">Care plan</h2>
        <p role="status" aria-live="polite">
          Loading care plan…
        </p>
      </section>
    );
  }
  if (load.status === 'failed') {
    return (
      <section aria-labelledby="plan-title">
        <h2 id="plan-title">Care plan</h2>
        <p className="form-error" role="alert">
          {load.failure.kind === 'denied'
            ? 'You cannot read the care plan of this case.'
            : load.failure.kind === 'error'
              ? load.failure.message
              : 'Care plan not found.'}
        </p>
      </section>
    );
  }

  const { plan, assignees, latest } = load;
  const unassigned = unassignedOpenTasks(plan.tasks);
  return (
    <section aria-labelledby="plan-title" className="care-plan">
      <h2 id="plan-title">Care plan</h2>
      <p>
        <span className={`publish-state publish-state--${plan.publishStatus}`}>{publishStatusLabel[plan.publishStatus]}</span>
        <span className="muted"> · revision {plan.revision}</span>
      </p>
      <p>{publishStatusDetail(plan)}</p>
      {latest && (
        <p className="muted">
          Version {latest.version} (revision {latest.planRevision}, {latest.taskCount}{' '}
          {latest.taskCount === 1 ? 'task' : 'tasks'}) published by {latest.reviewer.displayName} on{' '}
          <time dateTime={latest.approvedAt}>{new Date(latest.approvedAt).toLocaleString('en-GB')}</time>.
        </p>
      )}

      {notice && (
        <p className="notice" role="status">
          {notice}
        </p>
      )}
      {problem?.kind === 'stale' && (
        <div className="form-error" role="alert">
          {problem.message}{' '}
          <button
            type="button"
            className="button-secondary"
            onClick={() => {
              setProblem(undefined);
              reload();
            }}
          >
            Reload the plan
          </button>
        </div>
      )}
      {problem?.kind === 'publish' && (
        <div className="form-error" role="alert">
          <p>{problem.message}</p>
          <ul>
            {problem.tasks.map((item) => (
              <li key={`${item.taskId}-${item.message}`}>
                {item.title}: {item.message}
              </li>
            ))}
          </ul>
        </div>
      )}
      {problem?.kind === 'error' && (
        <p className="form-error" role="alert">
          {problem.message}
        </p>
      )}

      {unassigned.length > 0 && (
        <p className="field-hint">
          {unassigned.length === 1 ? '1 open task has' : `${unassigned.length} open tasks have`} no assignee. A
          reviewer cannot publish the plan until every open task is assigned.
        </p>
      )}
      {plan.canPublish && (
        <div className="actions">
          <button
            type="button"
            disabled={busy}
            onClick={() => write(() => publishPlan(caseId, plan.revision), `Revision ${plan.revision} published.`, plan)}
          >
            Publish revision {plan.revision}
          </button>
          <span className="muted">Publishing shows these tasks to the patient exactly as they are now.</span>
        </div>
      )}

      {plan.tasks.length === 0 ? (
        <p className="muted">No tasks yet.</p>
      ) : (
        <div className="task-board">
          {boardColumns(plan.tasks).map((column) => (
            <section key={column.status} className="task-column" aria-labelledby={`column-${column.status}`}>
              <h3 id={`column-${column.status}`}>
                {column.label} <span className="muted">({column.tasks.length})</span>
              </h3>
              {column.tasks.length === 0 ? (
                <p className="muted">None.</p>
              ) : (
                <ul className="plain-list">
                  {column.tasks.map((task) => (
                    <TaskCard
                      key={task.id}
                      task={task}
                      today={today}
                      dischargeDate={dischargeDate}
                      assignees={assignees}
                      busy={busy}
                      onDueDate={(value) => write(() => changeDueDate(caseId, task, value), `Due date of “${task.title}” changed.`)}
                      onAssign={(id) =>
                        write(() => assignTask(caseId, task, id), id ? `“${task.title}” assigned.` : `“${task.title}” unassigned.`)
                      }
                      onMove={(status, reason) =>
                        write(() => moveTask(caseId, task, status, reason), `“${task.title}” moved to ${taskStatusLabel[status]}.`)
                      }
                    />
                  ))}
                </ul>
              )}
            </section>
          ))}
        </div>
      )}

      {plan.canEdit && !adding && (
        <button
          type="button"
          className="button-secondary"
          onClick={() => {
            setAddErrors({});
            setAdding(emptyTask);
          }}
        >
          Add a task
        </button>
      )}
      {plan.canEdit && adding && (
        <form className="case-form" onSubmit={submitTask} noValidate aria-labelledby="new-task-title">
          <h3 id="new-task-title">New task</h3>
          <label htmlFor="task-title">Title (synthetic text only)</label>
          <input
            id="task-title"
            value={adding.title}
            maxLength={MAX_TITLE * 2}
            aria-invalid={addErrors.title ? true : undefined}
            aria-describedby={addErrors.title ? 'task-title-error' : undefined}
            onChange={(event) => setAdding({ ...adding, title: event.target.value })}
          />
          <FieldError id="task-title-error" message={addErrors.title} />
          <label htmlFor="task-kind">Kind</label>
          <select
            id="task-kind"
            value={adding.kind}
            aria-invalid={addErrors.kind ? true : undefined}
            aria-describedby={addErrors.kind ? 'task-kind-error' : undefined}
            onChange={(event) => setAdding({ ...adding, kind: event.target.value as NewTaskValues['kind'] })}
          >
            <option value="">Choose…</option>
            {taskKinds.map((kind) => (
              <option key={kind} value={kind}>
                {kindLabel[kind]}
              </option>
            ))}
          </select>
          <FieldError id="task-kind-error" message={addErrors.kind} />
          <label htmlFor="task-audience">Carried out by</label>
          <select
            id="task-audience"
            value={adding.audience}
            aria-invalid={addErrors.audience ? true : undefined}
            aria-describedby={addErrors.audience ? 'task-audience-error' : undefined}
            onChange={(event) => setAdding({ ...adding, audience: event.target.value as NewTaskValues['audience'] })}
          >
            <option value="">Choose…</option>
            {taskAudiences.map((audience) => (
              <option key={audience} value={audience}>
                {audienceLabel[audience]}
              </option>
            ))}
          </select>
          <FieldError id="task-audience-error" message={addErrors.audience} />
          <label htmlFor="task-due">Due date</label>
          <p className="field-hint" id="task-due-hint">
            Between discharge ({formatDate(dischargeDate)}) and 90 days after it.
          </p>
          <input
            id="task-due"
            type="date"
            value={adding.dueDate}
            aria-invalid={addErrors.dueDate ? true : undefined}
            aria-describedby={addErrors.dueDate ? 'task-due-hint task-due-error' : 'task-due-hint'}
            onChange={(event) => setAdding({ ...adding, dueDate: event.target.value })}
          />
          <FieldError id="task-due-error" message={addErrors.dueDate} />
          {plan.canAssign && (
            <>
              <label htmlFor="task-assignee">Assignee (optional)</label>
              <select
                id="task-assignee"
                value={adding.assigneeId}
                onChange={(event) => setAdding({ ...adding, assigneeId: event.target.value })}
              >
                <option value="">Unassigned</option>
                {assignees.map((member) => (
                  <option key={member.id} value={member.id}>
                    {member.displayName}
                  </option>
                ))}
              </select>
            </>
          )}
          <label htmlFor="task-instructions">Instructions (optional)</label>
          <textarea
            id="task-instructions"
            rows={3}
            maxLength={MAX_INSTRUCTIONS * 2}
            value={adding.instructions}
            aria-invalid={addErrors.instructions ? true : undefined}
            aria-describedby={addErrors.instructions ? 'task-instructions-error' : undefined}
            onChange={(event) => setAdding({ ...adding, instructions: event.target.value })}
          />
          <FieldError id="task-instructions-error" message={addErrors.instructions} />
          <div className="actions">
            <button type="submit" disabled={busy}>
              Add task
            </button>
            <button type="button" className="button-secondary" onClick={() => setAdding(undefined)}>
              Cancel
            </button>
          </div>
        </form>
      )}
    </section>
  );
}

function FieldError({ id, message }: { id: string; message?: string }) {
  return message ? (
    <p id={id} className="field-error">
      {message}
    </p>
  ) : null;
}

function TaskCard({
  task,
  today,
  dischargeDate,
  assignees,
  busy,
  onDueDate,
  onAssign,
  onMove,
}: {
  task: TaskView;
  today: string;
  dischargeDate: string;
  assignees: AssigneeView[];
  busy: boolean;
  onDueDate(value: string): Promise<boolean>;
  onAssign(id: string | null): Promise<boolean>;
  onMove(status: TaskStatus, reason?: string): Promise<boolean>;
}) {
  const [due, setDue] = useState<string>();
  const [dueError, setDueError] = useState<string>();
  const [reason, setReason] = useState<string>();
  const [reasonError, setReasonError] = useState<string>();
  const state = dueState(task, today);
  const base = `task-${task.id}`;

  async function saveDue(event: FormEvent) {
    event.preventDefault();
    if (due === undefined) return;
    const found = dueDateProblem(due, dischargeDate);
    setDueError(found);
    if (found) return;
    if (await onDueDate(due)) setDue(undefined);
  }

  async function cancelTask(event: FormEvent) {
    event.preventDefault();
    const text = (reason ?? '').trim().replace(/\s+/g, ' ');
    const found = !text ? 'Say why the task is cancelled.' : [...text].length > MAX_REASON ? `Use at most ${MAX_REASON} characters.` : undefined;
    setReasonError(found);
    if (found) return;
    if (await onMove('cancelled', text)) setReason(undefined);
  }

  return (
    <li className="task-card" aria-labelledby={`${base}-title`}>
      <h4 id={`${base}-title`}>{task.title}</h4>
      <p className="muted">
        {kindLabel[task.kind]} · {audienceLabel[task.audience]}
      </p>
      <p>
        Due {formatDate(task.dueDate)}
        {state && <span className={`due-state due-state--${state}`}> · {dueStateLabel[state]}</span>}
      </p>
      <p>
        {task.assignee ? (
          <>Assigned to {task.assignee.displayName}</>
        ) : (
          <span className="unassigned">Unassigned</span>
        )}
      </p>
      {task.statusReason && <p className="muted">Reason: {task.statusReason}</p>}
      {task.instructions && <p className="task-instructions">{task.instructions}</p>}

      {task.canAssign && (
        <>
          <label htmlFor={`${base}-assignee`}>Assignee</label>
          <select
            id={`${base}-assignee`}
            value={task.assignee?.id ?? ''}
            disabled={busy}
            onChange={(event) => onAssign(event.target.value || null)}
          >
            <option value="">Unassigned</option>
            {assignees.map((member) => (
              <option key={member.id} value={member.id}>
                {member.displayName}
              </option>
            ))}
          </select>
        </>
      )}

      {task.canEdit && due === undefined && (
        <button type="button" className="button-secondary" onClick={() => { setDueError(undefined); setDue(task.dueDate); }}>
          Change due date
        </button>
      )}
      {due !== undefined && (
        <form onSubmit={saveDue} noValidate className="inline-form">
          <label htmlFor={`${base}-due`}>New due date</label>
          <input
            id={`${base}-due`}
            type="date"
            value={due}
            aria-invalid={dueError ? true : undefined}
            aria-describedby={dueError ? `${base}-due-error` : undefined}
            onChange={(event) => setDue(event.target.value)}
          />
          <FieldError id={`${base}-due-error`} message={dueError} />
          <div className="actions">
            <button type="submit" disabled={busy}>
              Save due date
            </button>
            <button type="button" className="button-secondary" onClick={() => setDue(undefined)}>
              Keep {formatDate(task.dueDate)}
            </button>
          </div>
        </form>
      )}

      {task.allowedStatuses.length > 0 && reason === undefined && (
        <div className="actions">
          {task.allowedStatuses.map((target) => (
            <button
              key={target}
              type="button"
              className={target === 'cancelled' ? 'button-secondary' : undefined}
              disabled={busy}
              onClick={() => (target === 'cancelled' ? (setReasonError(undefined), setReason('')) : onMove(target))}
            >
              {moveLabel[target]}
            </button>
          ))}
        </div>
      )}
      {reason !== undefined && (
        <form onSubmit={cancelTask} noValidate className="inline-form">
          <label htmlFor={`${base}-reason`}>Why is this task cancelled?</label>
          <input
            id={`${base}-reason`}
            value={reason}
            aria-invalid={reasonError ? true : undefined}
            aria-describedby={reasonError ? `${base}-reason-error` : undefined}
            onChange={(event) => setReason(event.target.value)}
          />
          <FieldError id={`${base}-reason-error`} message={reasonError} />
          <div className="actions">
            <button type="submit" disabled={busy}>
              Cancel task
            </button>
            <button type="button" className="button-secondary" onClick={() => setReason(undefined)}>
              Keep task
            </button>
          </div>
        </form>
      )}
    </li>
  );
}
