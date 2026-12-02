import type { UploadProblem } from '../../documents/upload';

/** File input with the accepted formats spelled out and its own error line. */
export function FileField({
  id,
  label,
  error,
  disabled,
  onChange,
}: {
  id: string;
  label: string;
  error?: string;
  disabled?: boolean;
  onChange(file: File | undefined): void;
}) {
  return (
    <>
      <label htmlFor={id}>{label}</label>
      <input
        id={id}
        name="file"
        type="file"
        accept=".txt,.md,text/plain,text/markdown"
        disabled={disabled}
        aria-invalid={error ? true : undefined}
        aria-describedby={`${id}-hint${error ? ` ${id}-error` : ''}`}
        onChange={(event) => onChange(event.target.files?.[0])}
      />
      <p id={`${id}-hint`} className="muted field-hint">
        Invented notes only: .txt or .md, UTF-8, at most 256 KiB, with SYNTHETIC or (DEMO) in the first five lines.
      </p>
      {error && (
        <p id={`${id}-error`} className="field-error">
          {error}
        </p>
      )}
    </>
  );
}

/** The refusal from the server, with the request id support can look up. */
export function UploadRefusal({ problem, onReload }: { problem: UploadProblem; onReload?: () => void }) {
  return (
    <div className="form-error" role="alert">
      {problem.message}
      {problem.stale && onReload && (
        <>
          {' '}
          <button type="button" className="button-secondary" onClick={onReload}>
            Reload the document
          </button>
        </>
      )}
      {problem.requestId && <span className="denied__ref"> (reference {problem.requestId})</span>}
    </div>
  );
}
