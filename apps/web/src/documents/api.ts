import { apiFetch } from '../api/client';
import { versionTag } from '../cases/api';
import type { DocumentDetailView, DocumentKind, DocumentList, DocumentView, PreviewView } from './types';

function base(caseId: string): string {
  return `/api/v1/cases/${encodeURIComponent(caseId)}/documents`;
}

export function listDocuments(caseId: string): Promise<DocumentList> {
  return apiFetch<DocumentList>(base(caseId));
}

export function getDocument(caseId: string, documentId: string): Promise<DocumentDetailView> {
  return apiFetch<DocumentDetailView>(`${base(caseId)}/${encodeURIComponent(documentId)}`);
}

export function previewVersion(caseId: string, documentId: string, version: number): Promise<PreviewView> {
  return apiFetch<PreviewView>(
    `${base(caseId)}/${encodeURIComponent(documentId)}/versions/${encodeURIComponent(String(version))}/preview`,
  );
}

/** Title and kind are sent once each: repeating a multipart param makes it a list on the server. */
export function uploadDocument(caseId: string, file: File, kind: DocumentKind, title: string): Promise<DocumentView> {
  const form = new FormData();
  form.append('file', file, file.name);
  form.append('kind', kind);
  form.append('title', title);
  return apiFetch<DocumentView>(base(caseId), { method: 'POST', body: form });
}

export function uploadVersion(caseId: string, documentId: string, currentVersion: number, file: File): Promise<DocumentView> {
  const form = new FormData();
  form.append('file', file, file.name);
  return apiFetch<DocumentView>(`${base(caseId)}/${encodeURIComponent(documentId)}/versions`, {
    method: 'POST',
    body: form,
    headers: { 'If-Match': versionTag(currentVersion) },
  });
}
