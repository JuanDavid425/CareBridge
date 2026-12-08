import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { Link, useLocation, useParams, useSearchParams } from 'react-router';
import { ApiRequestError } from '../../api/client';
import { homePath } from '../../auth/access';
import { useMe } from '../../auth/AuthProvider';
import { getCase } from '../../cases/api';
import type { CaseView } from '../../cases/types';
import { useApiFailure, type Failure } from '../../cases/useApiFailure';
import { getDocument, previewVersion, uploadVersion } from '../../documents/api';
import {
  checkPreview,
  diffLines,
  prepareLines,
  selectedLine,
  shortHash,
  type DiffRow,
  type PreviewLine,
  type TextCheck,
} from '../../documents/preview';
import type { DocumentDetailView, PreviewView, VersionView } from '../../documents/types';
import { formatBytes, kindLabel, precheckFile, uploadProblem, type UploadProblem } from '../../documents/upload';
import { AccessDenied } from '../AccessDenied';
import { highlightLine, linesLabel, spanLines } from '../../extraction/proposals';
import { ProposalPanel, useExtraction } from './ProposalPanel';
import { FileField, UploadRefusal } from './UploadFields';

type Load =
  | { status: 'loading' }
  | { status: 'ready'; caseData: CaseView; detail: DocumentDetailView }
  | { status: 'failed'; failure: Failure };

type PreviewLoad =
  | { status: 'loading' }
  | { status: 'ready'; preview: PreviewView; lines: PreviewLine[]; check: TextCheck }
  | { status: 'failed'; message: string; requestId?: string };

function versionParam(raw: string | null, versions: VersionView[]): VersionView | undefined {
  if (!raw || !/^[1-9][0-9]{0,5}$/.test(raw)) return undefined;
  return versions.find((v) => v.version === Number(raw));
}

function formatTime(iso: string): string {
  return new Date(iso).toLocaleString('en-GB', { dateStyle: 'medium', timeStyle: 'short' });
}

/**
 * One source document: its versions on one side and the selected version's text on the other,
 * with line numbers and code-point offsets. `?v=` picks the version, `?compare=` shows a second one
 * next to it with changed lines marked, and `?line=` highlights a line, so a view can be linked.
 */
export function DocumentPage() {
  const { caseId = '', documentId = '' } = useParams();
  const me = useMe();
  const location = useLocation();
  const toFailure = useApiFailure();
  const [params, setParams] = useSearchParams();
  const [load, setLoad] = useState<Load>({ status: 'loading' });
  const [attempt, setAttempt] = useState(0);
  const [notice, setNotice] = useState<string | undefined>(
    (location.state as { uploaded?: boolean } | null)?.uploaded ? 'Note uploaded as version 1.' : undefined,
  );

  const reload = useCallback(() => setAttempt((n) => n + 1), []);
  const extraction = useExtraction(caseId, documentId);
  const [shownLines, setShownLines] = useState<PreviewLine[]>();

  useEffect(() => {
    let cancelled = false;
    Promise.all([getCase(caseId), getDocument(caseId, documentId)])
      .then(([caseData, detail]) => !cancelled && setLoad({ status: 'ready', caseData, detail }))
      .catch((error: unknown) => {
        const failure = toFailure(error);
        if (!cancelled && failure) setLoad({ status: 'failed', failure });
      });
    return () => {
      cancelled = true;
    };
  }, [caseId, documentId, attempt, toFailure]);

  if (load.status === 'loading') {
    return (
      <p role="status" aria-live="polite">
        Loading document…
      </p>
    );
  }
  if (load.status === 'failed') {
    if (load.failure.kind === 'denied') {
      return <AccessDenied reason="server" home={homePath(me)} requestId={load.failure.requestId} />;
    }
    return (
      <section>
        <h1>{load.failure.kind === 'not-found' ? 'Document not found' : 'Could not load this document'}</h1>
        <p className="form-error" role="alert">
          {load.failure.kind === 'not-found' ? 'There is no document at this address.' : load.failure.message}
        </p>
        <Link to={`/staff/cases/${caseId}`}>Back to the case</Link>
      </section>
    );
  }

  const { caseData, detail } = load;
  const { document: doc, versions } = detail;
  const shown = versionParam(params.get('v'), versions) ?? versions[0] ?? doc.current;
  const compared = versionParam(params.get('compare'), versions);
  const other = compared && compared.version !== shown.version ? compared : undefined;
  const canUpload = me.permissions.includes('document.upload') && caseData.status !== 'closed';
  const proposalId = params.get('proposal');
  const selectedProposal =
    extraction.load.status === 'ready'
      ? extraction.load.proposals.find(
          (p) => p.id === proposalId && p.source.version === shown.version && p.source.textSha256 === shown.textSha256,
        )
      : undefined;

  function update(changes: Record<string, string | undefined>) {
    const next = new URLSearchParams(params);
    for (const [key, value] of Object.entries(changes)) {
      if (value === undefined) next.delete(key);
      else next.set(key, value);
    }
    setParams(next, { replace: true });
  }

  return (
    <article className="document-page" aria-labelledby="document-title">
      <p>
        <Link to={`/staff/cases/${caseId}`}>
          ← {caseData.reference} · {caseData.patient.displayName}
        </Link>
      </p>
      <h1 id="document-title">{doc.title}</h1>
      <p className="section__lead">
        {kindLabel[doc.kind]} · synthetic note · version {doc.currentVersion} is current
      </p>
      {notice && (
        <p className="notice" role="status">
          {notice}
        </p>
      )}

      <div className={other ? 'document-layout' : 'document-layout document-layout--with-proposals'}>
        <aside className="document-side" aria-label="Versions">
          <h2>Versions</h2>
          <ol className="version-list" reversed>
            {versions.map((v) => (
              <li key={v.version}>
                <button
                  type="button"
                  className={v.version === shown.version ? 'version version--selected' : 'version'}
                  aria-current={v.version === shown.version ? 'true' : undefined}
                  onClick={() => update({ v: String(v.version), line: undefined, proposal: undefined })}
                >
                  <strong>Version {v.version}</strong>
                  {v.version === doc.currentVersion && <span className="badge">current</span>}
                  <span className="muted">
                    {v.fileName} · {formatBytes(v.byteSize)} · {v.lineCount} lines
                  </span>
                  <span className="muted">
                    {v.uploadedBy} · <time dateTime={v.uploadedAt}>{formatTime(v.uploadedAt)}</time>
                  </span>
                </button>
              </li>
            ))}
          </ol>

          {versions.length > 1 && (
            <>
              <label htmlFor="compare-with">Compare with</label>
              <select
                id="compare-with"
                value={other ? String(other.version) : ''}
                onChange={(event) => update({ compare: event.target.value || undefined })}
              >
                <option value="">No comparison</option>
                {versions
                  .filter((v) => v.version !== shown.version)
                  .map((v) => (
                    <option key={v.version} value={v.version}>
                      Version {v.version}
                    </option>
                  ))}
              </select>
            </>
          )}

          <VersionFacts version={shown} />

          {canUpload && (
            <NewVersionForm
              caseId={caseId}
              documentId={doc.id}
              currentVersion={doc.currentVersion}
              onAdded={(version) => {
                setNotice(`Version ${version} added.`);
                update({ v: String(version), compare: String(version - 1), line: undefined });
                reload();
              }}
              onStale={reload}
            />
          )}
          {caseData.status === 'closed' && <p className="muted">The case is closed, so no new versions can be added.</p>}
        </aside>

        {other ? (
          <ComparePane caseId={caseId} documentId={doc.id} left={other} right={shown} />
        ) : (
          <>
            <PreviewPane
              caseId={caseId}
              documentId={doc.id}
              version={shown}
              line={params.get('line')}
              onLine={(line) => update({ line: line === undefined ? undefined : String(line), proposal: undefined })}
              highlight={selectedProposal?.source}
              onLines={setShownLines}
            />
            <ProposalPanel
              caseId={caseId}
              documentId={doc.id}
              version={shown}
              lines={shownLines}
              closed={caseData.status === 'closed'}
              selectedId={selectedProposal?.id ?? null}
              onSelect={(id) => update({ proposal: id, line: undefined })}
              extraction={extraction}
              review={{
                canReview: me.permissions.includes('proposal.review') && caseData.status !== 'closed',
                planInReview: caseData.status === 'review',
                dischargeDate: caseData.dischargeDate,
                isCurrentVersion: shown.version === doc.currentVersion,
              }}
            />
          </>
        )}
      </div>
    </article>
  );
}

function VersionFacts({ version }: { version: VersionView }) {
  return (
    <dl className="facts facts--compact">
      <dt>File</dt>
      <dd>{version.fileName}</dd>
      <dt>Format</dt>
      <dd>{version.mediaType === 'text/markdown' ? 'Markdown, shown as plain text' : 'Plain text'}</dd>
      <dt>Size</dt>
      <dd>
        {formatBytes(version.byteSize)} · {version.charCount.toLocaleString('en-GB')} characters
      </dd>
      <dt>File hash</dt>
      <dd>
        <code title={version.contentSha256}>{shortHash(version.contentSha256)}…</code>
      </dd>
      <dt>Text hash</dt>
      <dd>
        <code title={version.textSha256}>{shortHash(version.textSha256)}…</code>
      </dd>
    </dl>
  );
}

/** Loads one preview and checks it again in the browser before showing it. */
function usePreview(caseId: string, documentId: string, version: VersionView): PreviewLoad {
  const toFailure = useApiFailure();
  const [state, setState] = useState<PreviewLoad>({ status: 'loading' });
  useEffect(() => {
    let cancelled = false;
    setState({ status: 'loading' });
    previewVersion(caseId, documentId, version.version)
      .then(async (preview) => {
        const check = await checkPreview(preview, version.textSha256);
        const { lines } = prepareLines(preview.text, preview.lines);
        if (!cancelled) setState({ status: 'ready', preview, lines, check });
      })
      .catch((error: unknown) => {
        if (cancelled) return;
        if (error instanceof ApiRequestError && error.code === 'integrity_check_failed') {
          setState({
            status: 'failed',
            message: 'the stored file no longer matches the hashes recorded at upload, so it is not shown.',
            requestId: error.requestId,
          });
          return;
        }
        const failure = toFailure(error);
        if (!failure) return;
        if (failure.kind === 'error') {
          setState({ status: 'failed', message: failure.message, requestId: failure.requestId });
        } else {
          setState({ status: 'failed', message: failure.kind === 'denied' ? 'you cannot read this note.' : 'not found.' });
        }
      });
    return () => {
      cancelled = true;
    };
  }, [caseId, documentId, version.version, version.textSha256, toFailure]);
  return state;
}

function PreviewState({ state, label }: { state: Exclude<PreviewLoad, { status: 'ready' }>; label: string }) {
  if (state.status === 'loading') {
    return (
      <p role="status" aria-live="polite">
        Loading {label}…
      </p>
    );
  }
  return (
    <p className="form-error" role="alert">
      Could not show {label}: {state.message}
      {state.requestId && <span className="denied__ref"> (reference {state.requestId})</span>}
    </p>
  );
}

function CheckNotice({ check }: { check: TextCheck }) {
  if (check === 'verified') {
    return <p className="muted check check--ok">Text and line offsets match the hashes recorded at upload.</p>;
  }
  return (
    <p className="form-error" role="alert">
      {check === 'hash-mismatch'
        ? 'This text does not match the hash recorded at upload. Do not rely on it; report the document.'
        : 'The line offsets do not match the text. Do not cite lines from this view; report the document.'}
    </p>
  );
}

function PreviewPane({
  caseId,
  documentId,
  version,
  line,
  onLine,
  highlight,
  onLines,
}: {
  caseId: string;
  documentId: string;
  version: VersionView;
  line: string | null;
  onLine(line: number | undefined): void;
  /** A proposal's source span (code points) to mark in the text. */
  highlight?: { start: number; end: number };
  /** Lines of this version once the text is verified, so the proposal list can name them. */
  onLines?(lines: PreviewLine[] | undefined): void;
}) {
  const state = usePreview(caseId, documentId, version);
  const label = `version ${version.version}`;
  const verifiedLines = state.status === 'ready' && state.check === 'verified' ? state.lines : undefined;
  useEffect(() => {
    onLines?.(verifiedLines);
  }, [verifiedLines, onLines]);
  // Spans are only marked on text whose hash and offsets checked out.
  const span = verifiedLines ? highlight : undefined;
  const spanStart = span?.start;
  useEffect(() => {
    if (spanStart === undefined) return;
    const marked = document.querySelector('.note-line--source');
    if (marked && typeof marked.scrollIntoView === 'function') marked.scrollIntoView({ block: 'nearest' });
  }, [spanStart]);
  if (state.status !== 'ready') {
    return (
      <section className="preview" aria-label={`Text of ${label}`}>
        <PreviewState state={state} label={label} />
      </section>
    );
  }
  const selected = selectedLine(line, state.lines.length);
  const chosen = selected ? state.lines[selected - 1] : undefined;
  const sourceLines = span ? spanLines(span, state.lines) : [];
  return (
    <section className="preview" aria-label={`Text of ${label}`}>
      <CheckNotice check={state.check} />
      <p className="muted" aria-live="polite">
        {span
          ? `Proposal source: characters ${span.start}–${span.end} on ${linesLabel(sourceLines)} (code points, end exclusive).`
          : chosen
            ? `Line ${chosen.number}: characters ${chosen.start}–${chosen.end} (code points, end exclusive).`
            : 'Select a line number to see its source offsets.'}
      </p>
      <ol className="note-lines">
        {state.lines.map((l) => (
          <li
            key={l.number}
            className={
              sourceLines.includes(l.number)
                ? 'note-line note-line--source'
                : l.number === selected
                  ? 'note-line note-line--selected'
                  : 'note-line'
            }
          >
            <button
              type="button"
              className="note-line__number"
              aria-label={`Line ${l.number}`}
              aria-pressed={l.number === selected}
              onClick={() => onLine(l.number === selected ? undefined : l.number)}
            >
              {l.number}
            </button>
            <span className="note-line__text">
              {highlightLine(l, span).map((segment, index) =>
                segment.marked ? <mark key={index}>{segment.text}</mark> : <span key={index}>{segment.text}</span>,
              )}
            </span>
          </li>
        ))}
      </ol>
    </section>
  );
}

const diffLabel: Record<DiffRow['kind'], string> = {
  same: '',
  changed: 'Changed',
  removed: 'Removed',
  added: 'Added',
};

function ComparePane({
  caseId,
  documentId,
  left,
  right,
}: {
  caseId: string;
  documentId: string;
  left: VersionView;
  right: VersionView;
}) {
  const before = usePreview(caseId, documentId, left);
  const after = usePreview(caseId, documentId, right);
  if (before.status !== 'ready') return <PreviewState state={before} label={`version ${left.version}`} />;
  if (after.status !== 'ready') return <PreviewState state={after} label={`version ${right.version}`} />;
  const rows = diffLines(before.lines, after.lines);
  const changes = rows.filter((r) => r.kind !== 'same').length;
  return (
    <section className="preview" aria-label={`Version ${left.version} and version ${right.version} side by side`}>
      <CheckNotice check={before.check === 'verified' ? after.check : before.check} />
      <p className="muted">
        {changes === 0 ? 'The texts are identical.' : `${changes} ${changes === 1 ? 'line differs' : 'lines differ'}.`}
      </p>
      <div className="compare-scroll">
        <table className="compare">
          <thead>
            <tr>
              <th scope="col" colSpan={2}>
                Version {left.version}
              </th>
              <th scope="col" colSpan={2}>
                Version {right.version}
              </th>
            </tr>
          </thead>
          <tbody>
            {rows.map((row, index) => (
              <tr key={index} className={`compare__row compare__row--${row.kind}`}>
                <td className="compare__number">{row.left?.number ?? ''}</td>
                <td className="compare__text">
                  {row.left?.text}
                  {row.kind !== 'same' && row.left && <span className="visually-hidden"> ({diffLabel[row.kind]})</span>}
                </td>
                <td className="compare__number">{row.right?.number ?? ''}</td>
                <td className="compare__text">
                  {row.right?.text}
                  {row.kind !== 'same' && row.right && <span className="visually-hidden"> ({diffLabel[row.kind]})</span>}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </section>
  );
}

function NewVersionForm({
  caseId,
  documentId,
  currentVersion,
  onAdded,
  onStale,
}: {
  caseId: string;
  documentId: string;
  currentVersion: number;
  onAdded(version: number): void;
  onStale(): void;
}) {
  const toFailure = useApiFailure();
  const [file, setFile] = useState<File>();
  const [error, setError] = useState<string>();
  const [problem, setProblem] = useState<UploadProblem>();
  const [busy, setBusy] = useState(false);
  const [formKey, setFormKey] = useState(0);

  async function submit(event: FormEvent) {
    event.preventDefault();
    setProblem(undefined);
    const found = file ? await precheckFile(file) : 'Choose a file to upload.';
    setError(found);
    if (found || !file) return;
    setBusy(true);
    try {
      const updated = await uploadVersion(caseId, documentId, currentVersion, file);
      setFile(undefined);
      setFormKey((k) => k + 1);
      onAdded(updated.currentVersion);
    } catch (failed) {
      const refusal = uploadProblem(failed);
      if (refusal) {
        setProblem(refusal);
        setError(refusal.fields.file);
      } else {
        const failure = toFailure(failed);
        setProblem({
          message: failure?.kind === 'denied' ? 'You cannot add versions to this document.' : 'Document not found.',
          fields: {},
          stale: false,
        });
      }
    } finally {
      setBusy(false);
    }
  }

  return (
    <form key={formKey} className="case-form" onSubmit={submit} noValidate aria-labelledby="new-version-title">
      <h2 id="new-version-title">Add a version</h2>
      {problem && (
        <UploadRefusal
          problem={problem}
          onReload={() => {
            setProblem(undefined);
            onStale();
          }}
        />
      )}
      <FileField
        id="version-file"
        label="Corrected note file"
        error={error}
        disabled={busy}
        onChange={(chosen) => {
          setFile(chosen);
          setError(undefined);
        }}
      />
      <div className="actions">
        <button type="submit" disabled={busy}>
          {busy ? 'Uploading…' : `Upload as version ${currentVersion + 1}`}
        </button>
      </div>
    </form>
  );
}
