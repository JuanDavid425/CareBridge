import { useEffect, useState, type FormEvent } from 'react';
import { Link, useNavigate } from 'react-router';
import { listDocuments, uploadDocument } from '../../documents/api';
import { documentKinds, type DocumentKind, type DocumentView } from '../../documents/types';
import {
  formatBytes,
  kindLabel,
  MAX_TITLE,
  precheckFile,
  uploadProblem,
  validateNewDocument,
  type NewDocumentErrors,
  type UploadProblem,
} from '../../documents/upload';
import { useApiFailure, type Failure } from '../../cases/useApiFailure';
import { FileField, UploadRefusal } from './UploadFields';

type Load = { status: 'loading' } | { status: 'ready'; items: DocumentView[] } | { status: 'failed'; failure: Failure };

export function documentPath(caseId: string, documentId: string): string {
  return `/staff/cases/${caseId}/documents/${documentId}`;
}

/** The documents section of a case page: what is attached, and an upload form for coordinators. */
export function CaseDocuments({ caseId, canUpload, closed }: { caseId: string; canUpload: boolean; closed: boolean }) {
  const toFailure = useApiFailure();
  const navigate = useNavigate();
  const [load, setLoad] = useState<Load>({ status: 'loading' });
  const [open, setOpen] = useState(false);
  const [file, setFile] = useState<File>();
  const [kind, setKind] = useState<DocumentKind | ''>('');
  const [title, setTitle] = useState('');
  const [errors, setErrors] = useState<NewDocumentErrors>({});
  const [problem, setProblem] = useState<UploadProblem>();
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    let cancelled = false;
    listDocuments(caseId)
      .then((list) => !cancelled && setLoad({ status: 'ready', items: list.items }))
      .catch((error: unknown) => {
        const failure = toFailure(error);
        if (!cancelled && failure) setLoad({ status: 'failed', failure });
      });
    return () => {
      cancelled = true;
    };
  }, [caseId, toFailure]);

  async function submit(event: FormEvent) {
    event.preventDefault();
    setProblem(undefined);
    const found = validateNewDocument({ file, kind, title });
    if (file && !found.file) {
      const fileProblem = await precheckFile(file);
      if (fileProblem) found.file = fileProblem;
    }
    setErrors(found);
    if (Object.keys(found).length > 0 || !file || !kind) return;
    setBusy(true);
    try {
      const created = await uploadDocument(caseId, file, kind, title.trim().replace(/\s+/g, ' '));
      navigate(documentPath(caseId, created.id), { state: { uploaded: true } });
    } catch (error) {
      const refusal = uploadProblem(error);
      if (refusal) {
        setProblem(refusal);
        setErrors(refusal.fields as NewDocumentErrors);
      } else {
        const failure = toFailure(error);
        if (failure) setLoad({ status: 'failed', failure });
      }
    } finally {
      setBusy(false);
    }
  }

  return (
    <section aria-labelledby="documents-title">
      <h2 id="documents-title">Source documents</h2>
      {load.status === 'loading' && (
        <p role="status" aria-live="polite">
          Loading documents…
        </p>
      )}
      {load.status === 'failed' && (
        <p className="form-error" role="alert">
          {load.failure.kind === 'denied'
            ? 'You cannot read the documents of this case.'
            : load.failure.kind === 'error'
              ? load.failure.message
              : 'Documents not found.'}
        </p>
      )}
      {load.status === 'ready' &&
        (load.items.length === 0 ? (
          <p className="muted">No documents yet.</p>
        ) : (
          <ul className="document-list">
            {load.items.map((doc) => (
              <li key={doc.id}>
                <Link to={documentPath(caseId, doc.id)}>{doc.title}</Link>
                <span className="muted">
                  {' '}
                  · {kindLabel[doc.kind]} · version {doc.currentVersion} · {doc.current.lineCount} lines ·{' '}
                  {formatBytes(doc.current.byteSize)} · {doc.current.uploadedBy}
                </span>
              </li>
            ))}
          </ul>
        ))}

      {closed && <p className="muted">This case is closed: its documents can be read, but no files can be added.</p>}
      {canUpload && !closed && !open && (
        <button type="button" className="button-secondary" onClick={() => setOpen(true)}>
          Upload a note
        </button>
      )}
      {canUpload && !closed && open && (
        <form className="case-form" onSubmit={submit} noValidate aria-labelledby="upload-title">
          <h3 id="upload-title">Upload a synthetic note</h3>
          {problem && <UploadRefusal problem={problem} />}
          <FileField
            id="upload-file"
            label="Note file"
            error={errors.file}
            disabled={busy}
            onChange={(chosen) => {
              setFile(chosen);
              setErrors({ ...errors, file: undefined });
              if (chosen && !title) setTitle(chosen.name.replace(/\.(txt|md)$/i, ''));
            }}
          />
          <label htmlFor="upload-kind">Kind</label>
          <select
            id="upload-kind"
            value={kind}
            aria-invalid={errors.kind ? true : undefined}
            aria-describedby={errors.kind ? 'upload-kind-error' : undefined}
            onChange={(event) => setKind(event.target.value as DocumentKind | '')}
          >
            <option value="">Choose…</option>
            {documentKinds.map((k) => (
              <option key={k} value={k}>
                {kindLabel[k]}
              </option>
            ))}
          </select>
          {errors.kind && (
            <p id="upload-kind-error" className="field-error">
              {errors.kind}
            </p>
          )}
          <label htmlFor="upload-title-input">Title</label>
          <input
            id="upload-title-input"
            value={title}
            maxLength={MAX_TITLE * 2}
            aria-invalid={errors.title ? true : undefined}
            aria-describedby={errors.title ? 'upload-title-error' : undefined}
            onChange={(event) => setTitle(event.target.value)}
          />
          {errors.title && (
            <p id="upload-title-error" className="field-error">
              {errors.title}
            </p>
          )}
          <div className="actions">
            <button type="submit" disabled={busy}>
              {busy ? 'Uploading…' : 'Upload'}
            </button>
            <button
              type="button"
              className="button-secondary"
              onClick={() => {
                setOpen(false);
                setProblem(undefined);
                setErrors({});
              }}
            >
              Cancel
            </button>
          </div>
        </form>
      )}
    </section>
  );
}
