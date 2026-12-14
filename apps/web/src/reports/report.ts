import { reportKinds, type ReportCounts, type ReportItem, type ReportKind } from './types';

export const kindTabLabel: Record<ReportKind, string> = {
  attention: 'Needs follow-up',
  overdue: 'Overdue',
  unassigned: 'Unassigned',
};

/** The tab in the URL, or the default when it is missing or not one we know. */
export function parseKind(value: string | null): ReportKind {
  return reportKinds.find((k) => k === value) ?? 'attention';
}

export function countFor(kind: ReportKind, counts: ReportCounts): number {
  return counts[kind];
}

/** What a task needs, in words; never colour alone. */
export function needsLabel(item: Pick<ReportItem, 'overdue' | 'unassigned' | 'daysOverdue'>): string {
  const parts: string[] = [];
  if (item.overdue) parts.push(item.daysOverdue === 1 ? '1 day overdue' : `${item.daysOverdue} days overdue`);
  if (item.unassigned) parts.push('nobody assigned');
  return parts.join(' · ');
}

const scopeNote =
  'Only to-do and in-progress tasks of open cases you are on are counted; done and cancelled tasks never appear.';

/**
 * Why the list is empty. An empty report has to say what was checked, so "nothing to follow up"
 * is never mistaken for "the report did not run".
 */
export function emptyStateText(kind: ReportKind, counts: ReportCounts, asOfLabel: string): string {
  if (counts.attention === 0) {
    return `Nothing needs follow-up as of ${asOfLabel}: no open task in your cases is overdue or unassigned. ${scopeNote}`;
  }
  if (kind === 'overdue') {
    return `No task is overdue as of ${asOfLabel}. ${counts.unassigned} ${
      counts.unassigned === 1 ? 'task still has' : 'tasks still have'
    } nobody assigned — see the Unassigned tab. ${scopeNote}`;
  }
  return `Every open task has someone assigned. ${counts.overdue} ${
    counts.overdue === 1 ? 'task is' : 'tasks are'
  } overdue — see the Overdue tab. ${scopeNote}`;
}
