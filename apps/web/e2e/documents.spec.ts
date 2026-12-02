import { readFileSync } from 'node:fs';
import { expect, test, type Browser, type Page } from '@playwright/test';

/**
 * Source document flows against the real API: a coordinator uploads the synthetic sample notes,
 * sees the verified preview with line offsets, adds a corrected version and compares both side by
 * side; refused files explain why; the assigned reviewer can read but not upload; a coordinator of
 * another unit gets nothing. Each test opens its own synthetic case.
 *
 * Traces, screenshots and videos are off here: they would copy note text into the HTML report that
 * CI keeps as an artifact when a run fails (docs/security/synthetic-data-policy.md, rule 6).
 */
test.use({ trace: 'off', screenshot: 'off', video: 'off' });

const password = process.env.CAREBRIDGE_DEMO_PASSWORD ?? '';
const samples = new URL('../../../docs/documents/samples/', import.meta.url);

function sample(name: string) {
  return { name, mimeType: name.endsWith('.md') ? 'text/markdown' : 'text/plain', buffer: readFileSync(new URL(name, samples)) };
}

test.beforeAll(() => {
  if (password.length < 12) {
    throw new Error('Set CAREBRIDGE_DEMO_PASSWORD to the password the API seeded the demo accounts with.');
  }
});

async function signedIn(browser: Browser, handle: string, viewport?: { width: number; height: number }) {
  const context = await browser.newContext(viewport ? { viewport } : {});
  const page = await context.newPage();
  await page.goto('/sign-in');
  await page.getByLabel('Handle').fill(handle);
  await page.getByLabel('Password').fill(password);
  await page.getByRole('button', { name: 'Sign in' }).click();
  await expect(page.getByRole('button', { name: 'Sign out' })).toBeVisible();
  return page;
}

function isoDate(daysFromToday: number): string {
  const date = new Date();
  date.setUTCDate(date.getUTCDate() + daysFromToday);
  return date.toISOString().slice(0, 10);
}

/** Opens a case in Maya's unit with Dr. Okafor as reviewer; returns its page URL. */
async function openCase(page: Page): Promise<string> {
  const letters = 'abcdefghijklmnopqrstuvwxyz';
  const tag = Array.from({ length: 6 }, () => letters[Math.floor(Math.random() * letters.length)]).join('');
  await page.goto('/staff/cases/new');
  await page.getByLabel('Patient name (invented)').fill(`Notes ${tag.charAt(0).toUpperCase()}${tag.slice(1)}`);
  await page.getByLabel('Age band').selectOption('70-79');
  await page.getByLabel('Discharge date').fill(isoDate(1));
  await page.getByLabel('Follow-up due').fill(isoDate(8));
  const reviewer = page.getByLabel('Clinical reviewer (optional)');
  await expect(reviewer).toBeEnabled();
  await reviewer.selectOption({ label: 'Dr. Chidi Okafor (DEMO)' });
  await page.getByRole('button', { name: 'Open case' }).click();
  await expect(page).toHaveURL(/\/staff\/cases\/[0-9a-f-]{36}$/);
  return page.url();
}

async function uploadNote(page: Page, file: ReturnType<typeof sample>, kind: string, title: string) {
  const section = page.getByRole('region', { name: 'Source documents' });
  const openForm = section.getByRole('button', { name: 'Upload a note' });
  const fileInput = page.getByLabel('Note file');
  // Either the form is still open from an earlier refusal, or the section offers to open it.
  await expect(openForm.or(fileInput)).toBeVisible();
  if (await openForm.isVisible()) await openForm.click();
  await fileInput.setInputFiles(file);
  await page.getByLabel('Kind').selectOption({ label: kind });
  await page.getByLabel('Title').fill(title);
  await page.getByRole('button', { name: 'Upload', exact: true }).click();
}

test('a note is uploaded, previewed with offsets, corrected and compared side by side', async ({ browser }) => {
  const maya = await signedIn(browser, 'maya.coordinator');
  const caseUrl = await openCase(maya);
  await expect(maya.getByRole('region', { name: 'Source documents' })).toContainText('No documents yet.');

  await uploadNote(maya, sample('discharge-summary-v1.md'), 'Discharge summary', 'Discharge summary (DEMO)');
  await expect(maya).toHaveURL(/\/documents\/[0-9a-f-]{36}$/);
  const documentUrl = maya.url();
  await expect(maya.getByRole('heading', { level: 1 })).toHaveText('Discharge summary (DEMO)');
  await expect(maya.getByRole('status').filter({ hasText: 'Note uploaded as version 1.' })).toBeVisible();
  await expect(maya.getByText('Text and line offsets match the hashes recorded at upload.')).toBeVisible();

  // Line 6 follows "Tomás" (one code point, two UTF-8 bytes): offsets count code points.
  const lines = maya.locator('.note-line');
  await expect(lines).toHaveCount(22);
  await expect(lines.nth(0)).toContainText('# SYNTHETIC DISCHARGE SUMMARY (DEMO)');
  await maya.getByRole('button', { name: 'Line 6', exact: true }).click();
  await expect(maya).toHaveURL(/[?&]line=6\b/);
  await expect(maya.getByText(/^Line 6: characters \d+–\d+/)).toBeVisible();
  const offsets = await maya.evaluate(async (url) => {
    const preview = await (await fetch(`/api/v1${url.replace(/^.*\/staff/, '')}/versions/1/preview`)).json();
    const line = preview.lines[5];
    return { start: line.start, end: line.end, text: Array.from(preview.text as string).slice(line.start, line.end).join('') };
  }, new URL(documentUrl).pathname);
  await expect(maya.getByText(`Line 6: characters ${offsets.start}–${offsets.end}`)).toBeVisible();
  expect(offsets.text).toBe('Unit: Cardiology step-down (DEMO)');

  // The same text again is refused as unchanged; the corrected note becomes version 2.
  await maya.getByLabel('Corrected note file').setInputFiles(sample('discharge-summary-v1.md'));
  await maya.getByRole('button', { name: 'Upload as version 2' }).click();
  await expect(maya.getByRole('alert')).toContainText('same text as the current version');

  await maya.getByLabel('Corrected note file').setInputFiles(sample('discharge-summary-v2.md'));
  await maya.getByRole('button', { name: 'Upload as version 2' }).click();
  await expect(maya.getByRole('status').filter({ hasText: 'Version 2 added.' })).toBeVisible();
  const compare = maya.getByRole('region', { name: 'Version 1 and version 2 side by side' });
  await expect(compare).toBeVisible();
  await expect(compare.getByText('3 lines differ.')).toBeVisible();
  await expect(compare.locator('.compare__row--changed')).toHaveCount(2);
  await expect(compare.locator('.compare__row--added')).toContainText('Blood test (kidney function)');
  await expect(compare.locator('.compare__row--changed').first()).toContainText('Furosemide 20 mg');
  await expect(compare.locator('.compare__row--changed').first()).toContainText('Furosemide 40 mg');

  await maya.getByLabel('Compare with').selectOption('');
  await expect(maya.getByRole('region', { name: 'Text of version 2' })).toBeVisible();
  await expect(maya.getByRole('button', { name: /Version 2/ })).toHaveAttribute('aria-current', 'true');

  // The assigned reviewer reads both versions but is offered no upload.
  const okafor = await signedIn(browser, 'okafor.reviewer');
  await okafor.goto(caseUrl);
  const section = okafor.getByRole('region', { name: 'Source documents' });
  await expect(section.getByRole('link', { name: 'Discharge summary (DEMO)' })).toBeVisible();
  await expect(section.getByRole('button', { name: 'Upload a note' })).toHaveCount(0);
  await section.getByRole('link', { name: 'Discharge summary (DEMO)' }).click();
  await expect(okafor.getByText('Text and line offsets match the hashes recorded at upload.')).toBeVisible();
  await expect(okafor.getByRole('heading', { name: 'Add a version' })).toHaveCount(0);

  // A coordinator of another unit gets neither the page nor the text.
  const omar = await signedIn(browser, 'omar.coordinator');
  const apiPath = `/api/v1${new URL(documentUrl).pathname.replace(/^\/staff/, '')}`;
  for (const path of [apiPath, `${apiPath}/versions/1/preview`]) {
    const response = await omar.request.get(path);
    expect([403, 404], path).toContain(response.status());
    expect(await response.text()).not.toContain('Furosemide');
  }
  await omar.goto(documentUrl);
  await expect(omar.locator('.note-line')).toHaveCount(0);
  await expect(omar.getByRole('heading', { level: 1 })).toHaveText(/access to this page|not found/i);
});

test('refused files say why, in the browser and from the server', async ({ browser }) => {
  const maya = await signedIn(browser, 'maya.coordinator');
  await openCase(maya);
  const form = maya.getByRole('form', { name: 'Upload a synthetic note' });

  // Caught before sending.
  await uploadNote(maya, { name: 'scan.pdf', mimeType: 'application/pdf', buffer: Buffer.from('%PDF-1.7') }, 'Other note', 'Scan');
  await expect(form.getByText('Upload a .txt or .md file.')).toBeVisible();
  await uploadNote(maya, { name: 'note.txt', mimeType: 'text/plain', buffer: Buffer.from('Real-looking note\n') }, 'Other note', 'Unmarked');
  await expect(form.getByText(/Only invented notes can be uploaded/)).toBeVisible();

  // Only the server can tell: bytes that are not UTF-8 text, and control characters.
  await uploadNote(
    maya,
    { name: 'latin1.txt', mimeType: 'text/plain', buffer: Buffer.from([...Buffer.from('SYNTHETIC (DEMO)\nCaf'), 0xe9, 0x0a]) },
    'Other note',
    'Latin-1 note',
  );
  await expect(form.getByRole('alert')).toContainText('not UTF-8 text');
  await expect(form.getByRole('alert')).toContainText('reference');
  await uploadNote(
    maya,
    { name: 'renamed.txt', mimeType: 'text/plain', buffer: Buffer.from('SYNTHETIC (DEMO)\n\u0000\u0001binary') },
    'Other note',
    'Renamed binary',
  );
  await expect(form.getByRole('alert')).toContainText('looks like a binary file');
  await expect(maya.getByRole('region', { name: 'Source documents' })).toContainText('No documents yet.');

  // CRLF plain text is accepted and shown with LF line ends.
  await uploadNote(maya, sample('nursing-note-night.txt'), 'Nursing note', 'Night shift (DEMO)');
  await expect(maya.getByText('Text and line offsets match the hashes recorded at upload.')).toBeVisible();
  await expect(maya.locator('.note-line')).toHaveCount(6);
});

test('the document page fits a phone screen', async ({ browser }) => {
  const maya = await signedIn(browser, 'maya.coordinator', { width: 390, height: 844 });
  await openCase(maya);
  await uploadNote(maya, sample('discharge-summary-v1.md'), 'Discharge summary', 'Phone check (DEMO)');
  await maya.getByLabel('Corrected note file').setInputFiles(sample('discharge-summary-v2.md'));
  await maya.getByRole('button', { name: 'Upload as version 2' }).click();
  await expect(maya.getByRole('region', { name: 'Version 1 and version 2 side by side' })).toBeVisible();
  for (const compareWith of ['1', '']) {
    await maya.getByLabel('Compare with').selectOption(compareWith);
    const overflow = await maya.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
    expect(overflow).toBeLessThanOrEqual(0);
  }
});
