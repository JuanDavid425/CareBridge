/// <reference types="node" />
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { audienceLabel, dueStateLabel, kindLabel, moveLabel, publishStatusLabel, taskStatusLabel } from './board';

/**
 * docs/careplan/approval-and-labels.md lists the words the care plan UI shows. This keeps each
 * table equal to the label maps in board.ts, in both directions.
 */
const doc = readFileSync(fileURLToPath(new URL('../../../../docs/careplan/approval-and-labels.md', import.meta.url)), 'utf8');

/** `| \`code\` | Label |` rows of the table under the given `### heading`. */
function table(heading: string): Record<string, string> {
  const start = doc.indexOf(`### ${heading}\n`);
  if (start < 0) throw new Error(`No "### ${heading}" section in the labels doc`);
  const rest = doc.slice(start + heading.length + 5);
  const end = rest.search(/\n#{2,3} /);
  const rows: Record<string, string> = {};
  for (const line of (end < 0 ? rest : rest.slice(0, end)).split('\n')) {
    const match = /^\| `([a-z_]+)` \| (.+?) \|$/.exec(line.trim());
    if (match) rows[match[1]!] = match[2]!;
  }
  return rows;
}

describe('care plan labels doc', () => {
  it.each([
    ['Publication state', publishStatusLabel],
    ['Task status', taskStatusLabel],
    ['Task moves (buttons)', moveLabel],
    ['Task kind', kindLabel],
    ['Carried out by', audienceLabel],
    ['Due state (open tasks only)', dueStateLabel],
  ] as const)('%s matches the UI', (heading, labels) => {
    expect(table(heading)).toEqual({ ...labels });
  });
});
