import { readFileSync } from 'node:fs';
import { expect, test, type Browser, type Page } from '@playwright/test';

/**
 * Reviewer workbench against the real API with the mock model: a coordinator asks for proposals
 * on a synthetic note, the reviewer finds it in the review queue and decides with the keyboard
 * (accept, edit then accept, reject), and the decisions reach the care plan as draft tasks only.
 * The coordinator never gets decision controls.
 *
 * The mock reads discharge-summary-v1.md as two proposals, in note order: a medicine review with
 * no timing ("Stop: ibuprofen …") and a clinic visit due 7 days after discharge.
 *
 * Traces, screenshots and videos are off: they would copy note text into CI artifacts.
 */
test.use({ trace: 'off', screenshot: 'off', video: 'off' });

const password = process.env.CAREBRIDGE_DEMO_PASSWORD ?? '';
const samples = new URL('../../../docs/documents/samples/', import.meta.url);

test.beforeAll(() => {
  if (password.length < 12) {
    throw new Error('Set CAREBRIDGE_DEMO_PASSWORD to the password the API seeded the demo accounts with.');
  }
});

async function signedIn(browser: Browser, handle: string) {
  const page = await (await browser.newContext()).newPage();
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

/** A new case in Maya's unit with Dr. Okafor reviewing, a note uploaded and read by the mock model. */
async function caseWithProposals(maya: Page): Promise<{ caseUrl: string; documentUrl: string; patient: string }> {
  const letters = 'abcdefghijklmnopqrstuvwxyz';
  const tag = Array.from({ length: 6 }, () => letters[Math.floor(Math.random() * letters.length)]).join('');
  const patient = `Review ${tag.charAt(0).toUpperCase()}${tag.slice(1)}`;
  await maya.goto('/staff/cases/new');
  await maya.getByLabel('Patient name (invented)').fill(patient);
  await maya.getByLabel('Age band').selectOption('70-79');
  await maya.getByLabel('Discharge date').fill(isoDate(1));
  await maya.getByLabel('Follow-up due').fill(isoDate(8));
  const reviewer = maya.getByLabel('Clinical reviewer (optional)');
  await expect(reviewer).toBeEnabled();
  await reviewer.selectOption({ label: 'Dr. Chidi Okafor (DEMO)' });
  await maya.getByRole('button', { name: 'Open case' }).click();
  await expect(maya).toHaveURL(/\/staff\/cases\/[0-9a-f-]{36}$/);
  const caseUrl = maya.url();

  await maya.getByRole('region', { name: 'Source documents' }).getByRole('button', { name: 'Upload a note' }).click();
  await maya.getByLabel('Note file').setInputFiles({
    name: 'discharge-summary-v1.md',
    mimeType: 'text/markdown',
    buffer: readFileSync(new URL('discharge-summary-v1.md', samples)),
  });
  await maya.getByLabel('Kind').selectOption({ label: 'Discharge summary' });
  await maya.getByLabel('Title').fill('Discharge summary (DEMO)');
  await maya.getByRole('button', { name: 'Upload', exact: true }).click();
  await expect(maya).toHaveURL(/\/documents\/[0-9a-f-]{36}/);
  const documentUrl = maya.url().split('?')[0]!;

  const panel = maya.getByRole('complementary', { name: 'Proposed tasks' });
  await panel.getByRole('button', { name: 'Find tasks in this note' }).click();
  await expect(panel.getByRole('status').first()).toContainText('2 tasks proposed for review.');
  return { caseUrl, documentUrl, patient };
}

test('the reviewer decides from the queue with the keyboard; only accepted tasks reach the plan', async ({
  browser,
}) => {
  const maya = await signedIn(browser, 'maya.coordinator');
  const { caseUrl, documentUrl, patient } = await caseWithProposals(maya);

  // Proposals are listed for the coordinator, but nothing lets them decide.
  const mayaPanel = maya.getByRole('complementary', { name: 'Proposed tasks' });
  await mayaPanel.getByRole('button', { name: /ibuprofen/ }).click();
  await expect(mayaPanel.getByRole('button', { name: 'Accept' })).toHaveCount(0);
  await maya.keyboard.press('a');
  await expect(mayaPanel.locator('form')).toHaveCount(0);

  const okafor = await signedIn(browser, 'okafor.reviewer');
  await okafor.getByRole('link', { name: 'Review queue' }).click();
  const entry = okafor.getByRole('listitem').filter({ hasText: patient });
  await expect(entry).toContainText('2 proposals from version 1 waiting for a decision.');
  await entry.getByRole('link', { name: 'Discharge summary (DEMO)' }).click();
  await expect(okafor).toHaveURL(new RegExp(`${documentUrl.replace(/[/.]/g, '\\$&')}\\?v=1`));

  const panel = okafor.getByRole('complementary', { name: 'Proposed tasks' });
  const medicine = panel.getByRole('button', { name: /ibuprofen/ });
  const visit = panel.getByRole('button', { name: /Clinic visit/ });

  // J selects the first proposal and highlights its source span in the note.
  await medicine.focus();
  await okafor.keyboard.press('j');
  await expect(medicine).toHaveAttribute('aria-pressed', 'true');
  await expect(okafor.getByText(/Proposal source: characters \d+–\d+ on line \d+/)).toBeVisible();
  await okafor.keyboard.press('j');
  await expect(visit).toHaveAttribute('aria-pressed', 'true');
  await expect(visit).toBeFocused();
  await okafor.keyboard.press('k');
  await expect(medicine).toHaveAttribute('aria-pressed', 'true');

  // R opens the reason field; Escape closes it again without deciding.
  await okafor.keyboard.press('r');
  await expect(panel.getByLabel('Why is this proposal rejected?')).toBeFocused();
  await okafor.keyboard.type('j k a');
  await expect(panel.getByLabel('Why is this proposal rejected?')).toHaveValue('j k a');
  await okafor.keyboard.press('Escape');
  await expect(medicine).toBeFocused();

  // The note gave no timing, so A asks for a due date instead of sending a refused accept.
  await okafor.keyboard.press('a');
  const due = panel.getByLabel('Due date');
  await expect(panel.getByText('The note gave no timing for this task. Choose a due date.')).toBeVisible();
  await expect(panel.getByLabel('Title')).toBeFocused();
  await due.fill(isoDate(4));
  await expect(panel.getByText('Changed: due date.')).toBeVisible();
  await panel.getByRole('button', { name: 'Accept with changes' }).click();
  await expect(panel.getByRole('status').filter({ hasText: 'with 1 change' })).toBeVisible();

  // The next proposal is selected and focused, ready for the next key.
  await expect(visit).toHaveAttribute('aria-pressed', 'true');
  await expect(visit).toBeFocused();
  await okafor.keyboard.press('r');
  await panel.getByRole('button', { name: 'Reject proposal' }).click();
  await expect(panel.getByText('Say why the proposal is rejected.')).toBeVisible();
  await panel.getByLabel('Why is this proposal rejected?').fill('Visit already booked by the ward (DEMO)');
  await panel.getByRole('button', { name: 'Reject proposal' }).click();
  await expect(panel.getByRole('status').filter({ hasText: 'nothing was added to the plan.' })).toBeVisible();
  await expect(panel.getByRole('button', { name: /Clinic visit|ibuprofen/ })).toHaveCount(0);

  await okafor.getByRole('link', { name: 'Review queue' }).click();
  await expect(okafor.getByRole('listitem').filter({ hasText: patient })).toHaveCount(0);

  // One draft task from the accepted proposal; the rejected one never became a task.
  await maya.goto(caseUrl);
  const plan = maya.getByRole('region', { name: /Care plan/ });
  await expect(plan.getByText(/ibuprofen/)).toBeVisible();
  await expect(plan.getByText(/Clinic visit/)).toHaveCount(0);
});

test('a plain accept adds the task as proposed, and a decided proposal cannot be decided twice', async ({
  browser,
}) => {
  const maya = await signedIn(browser, 'maya.coordinator');
  const { documentUrl } = await caseWithProposals(maya);

  // Two sessions of the same reviewer, both showing the proposal before either decides.
  const first = await signedIn(browser, 'okafor.reviewer');
  const second = await signedIn(browser, 'okafor.reviewer');
  for (const page of [first, second]) {
    await page.goto(`${documentUrl}?v=1`);
    const visit = page.getByRole('complementary', { name: 'Proposed tasks' }).getByRole('button', { name: /Clinic visit/ });
    await visit.click();
    await expect(page.getByRole('button', { name: 'Accept', exact: true })).toBeEnabled();
  }

  await first.keyboard.press('a');
  await expect(first.getByRole('status').filter({ hasText: /Accepted “Clinic visit in 7 days\.”; added to the plan/ })).toBeVisible();

  await second.getByRole('button', { name: 'Accept', exact: true }).click();
  await expect(second.getByRole('alert').filter({ hasText: 'Someone decided on this proposal first.' })).toBeVisible();
  const secondPanel = second.getByRole('complementary', { name: 'Proposed tasks' });
  await expect(secondPanel.getByRole('button', { name: /Clinic visit/ })).toHaveCount(0);
  await expect(secondPanel.getByRole('button', { name: /ibuprofen/ })).toBeVisible();
});
