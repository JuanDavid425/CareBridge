import { apiFetch } from '../api/client';
import type { ReportKind, ReportView } from './types';

const BASE = '/api/v1/reports/tasks';

export function getTaskReport(kind: ReportKind, cursor?: string): Promise<ReportView> {
  const query = new URLSearchParams({ kind });
  if (cursor) query.set('cursor', cursor);
  return apiFetch<ReportView>(`${BASE}?${query.toString()}`);
}

/** Same-origin download link; the browser sends the session cookie and saves the attachment. */
export function exportUrl(kind: ReportKind): string {
  return `${BASE}/export?${new URLSearchParams({ kind }).toString()}`;
}
