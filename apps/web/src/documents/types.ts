/** Wire types of the source document API (`/api/v1/cases/{id}/documents`). Every note is synthetic. */

export const documentKinds = ['discharge_summary', 'nursing_note', 'medication_list', 'therapy_note', 'other'] as const;
export type DocumentKind = (typeof documentKinds)[number];

export interface VersionView {
  version: number;
  fileName: string;
  mediaType: 'text/plain' | 'text/markdown';
  byteSize: number;
  /** SHA-256 of the uploaded bytes. */
  contentSha256: string;
  /** SHA-256 of the normalized text the offsets refer to. */
  textSha256: string;
  /** Unicode code points. */
  charCount: number;
  lineCount: number;
  uploadedBy: string;
  uploadedAt: string;
}

export interface DocumentView {
  id: string;
  caseId: string;
  kind: DocumentKind;
  title: string;
  currentVersion: number;
  current: VersionView;
  createdAt: string;
  updatedAt: string;
}

export interface DocumentList {
  items: DocumentView[];
}

export interface DocumentDetailView {
  document: DocumentView;
  /** Newest first. */
  versions: VersionView[];
}

/** Code-point offsets into `PreviewView.text`, end exclusive, without the newline. */
export interface LineView {
  number: number;
  start: number;
  end: number;
}

export interface PreviewView {
  documentId: string;
  version: number;
  mediaType: string;
  contentSha256: string;
  textSha256: string;
  offsetUnit: 'code_point';
  charCount: number;
  text: string;
  lines: LineView[];
}
