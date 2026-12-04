import { expect, test, type Browser, type Locator, type Page } from '@playwright/test';

/**
 * Manual care plans against the real API, without any AI step: a coordinator plans the tasks of a
 * discharge case, the case's reviewer refuses an incomplete plan, publishes the corrected one,
 * activates the case, and publishes again after a change. A reviewer working from an outdated
 * page is asked to reload instead of publishing a revision they did not see.
 *
 * Set CAREBRIDGE_DOC_SCREENSHOTS to a directory to save the screenshots used in
 * docs/careplan/approval-and-labels.md; nothing is saved otherwise. Every task text is invented.
 */

const password = process.env.CAREBRIDGE_DEMO_PASSWORD ?? '';
const screenshotDir = process.env.CAREBRIDGE_DOC_SCREENSHOTS;

test.beforeAll(() => {
  if (password.length < 12) {
    throw new Error('Set CAREBRIDGE_DEMO_PASSWORD to the password the API seeded the demo accounts with.');
  }
});

const MAYA = 'Maya Lindqvist (DEMO)';
const OKAFOR = 'Dr. Chidi Okafor (DEMO)';

async function signedIn(browser: Browser, handle: string, viewport = { width: 1280, height: 900 }) {
  const context = await browser.newContext({ viewport });
  const page = await context.newPage();
  await page.goto('/sign-in');
  await page.getByLabel('Handle').fill(handle);
  await page.getByLabel('Password').fill(password);
  await page.getByRole('button', { name: 'Sign in' }).click();
  await expect(page.getByRole('button', { name: 'Sign out' })).toBeVisible();
  return page;
}

function inventedName(): string {
  const letters = 'abcdefghijklmnopqrstuvwxyz';
  const tag = Array.from({ length: 6 }, () => letters[Math.floor(Math.random() * letters.length)]).join('');
  return `Plan ${tag.charAt(0).toUpperCase()}${tag.slice(1)}`;
}

function isoDate(daysFromToday: number): string {
  const date = new Date();
  date.setUTCDate(date.getUTCDate() + daysFromToday);
  return date.toISOString().slice(0, 10);
}

async function shoot(target: Page | Locator, file: string) {
  if (screenshotDir) await target.screenshot({ path: `${screenshotDir}/${file}`, animations: 'disabled' });
}

function planOf(page: Page): Locator {
  return page.getByRole('region', { name: 'Care plan' });
}

function taskCard(page: Page, title: string): Locator {
  return planOf(page).getByRole('listitem', { name: title });
}

async function expectPlanState(page: Page, label: string) {
  await expect(planOf(page).locator('.publish-state')).toHaveText(label);
}

async function expectCaseStatus(page: Page, label: string) {
  await expect(page.locator('.facts .status')).toHaveText(label);
}

/** Opens a case for Maya's unit with Dr. Okafor as reviewer and starts planning. */
async function openPlanningCase(page: Page, name: string): Promise<string> {
  await page.goto('/staff/cases/new');
  await page.getByLabel('Patient name (invented)').fill(name);
  await page.getByLabel('Age band').selectOption('70-79');
  await page.getByLabel('Discharge date').fill(isoDate(1));
  await page.getByLabel('Follow-up due').fill(isoDate(10));
  const reviewer = page.getByLabel('Clinical reviewer (optional)');
  await expect(reviewer).toBeEnabled();
  await reviewer.selectOption({ label: OKAFOR });
  await page.getByRole('button', { name: 'Open case' }).click();
  await expect(page).toHaveURL(/\/staff\/cases\/[0-9a-f-]{36}$/);
  await page.getByRole('button', { name: 'Start planning' }).click();
  await expectCaseStatus(page, 'Planning');
  return page.url();
}

async function addTask(
  page: Page,
  task: { title: string; kind: string; audience: string; dueInDays: number; assignee?: string; instructions?: string },
) {
  const plan = planOf(page);
  await plan.getByRole('button', { name: 'Add a task' }).click();
  await plan.getByLabel('Title (synthetic text only)').fill(task.title);
  await plan.getByLabel('Kind').selectOption({ label: task.kind });
  await plan.getByLabel('Carried out by').selectOption({ label: task.audience });
  await plan.getByLabel('Due date').fill(isoDate(task.dueInDays));
  if (task.assignee) await plan.getByLabel('Assignee (optional)').selectOption({ label: task.assignee });
  if (task.instructions) await plan.getByLabel('Instructions (optional)').fill(task.instructions);
  await plan.getByRole('button', { name: 'Add task', exact: true }).click();
  await expect(plan.getByRole('status')).toHaveText('Task added.');
  await expect(taskCard(page, task.title)).toBeVisible();
}

const CALL = 'Phone check-in after discharge';
const MEDS = 'Review the invented medication list';
const SCALE = 'Weigh daily and note it in the diary';

test('a manual plan goes from discharge planning to a published patient plan', async ({ browser }) => {
  const name = inventedName();
  const maya = await signedIn(browser, 'maya.coordinator');
  const caseUrl = await openPlanningCase(maya, name);

  // An empty plan is a draft that nobody can publish yet.
  await expectPlanState(maya, 'Draft · never published');
  await expect(planOf(maya)).toContainText('Patients see nothing until a reviewer publishes this plan.');
  await expect(planOf(maya)).toContainText('No tasks yet.');

  await addTask(maya, {
    title: CALL,
    kind: 'Follow-up appointment',
    audience: 'Care team',
    dueInDays: 3,
    assignee: MAYA,
  });
  await addTask(maya, {
    title: MEDS,
    kind: 'Medication review',
    audience: 'Care team',
    dueInDays: 5,
    instructions: 'Compare the synthetic discharge list with the invented home list.',
  });
  await addTask(maya, { title: SCALE, kind: 'Home care', audience: 'Patient', dueInDays: 2, assignee: MAYA });

  // The board says which open task is not ready before anyone tries to publish.
  await expect(planOf(maya)).toContainText('1 open task has no assignee.');
  await expect(taskCard(maya, MEDS)).toContainText('Unassigned');
  const todo = planOf(maya).getByRole('region', { name: /^To do/ });
  await expect(todo.getByRole('heading', { level: 4 })).toHaveText([SCALE, CALL, MEDS]);
  // Controls stay inside their card on a desktop-width board too.
  const cardBox = await taskCard(maya, MEDS).boundingBox();
  const selectBox = await taskCard(maya, MEDS).getByLabel('Assignee').boundingBox();
  expect((selectBox?.x ?? 0) + (selectBox?.width ?? Infinity)).toBeLessThanOrEqual((cardBox?.x ?? 0) + (cardBox?.width ?? 0));
  await shoot(planOf(maya), '01-coordinator-board.png');

  // Coordinators never publish, and the plan is frozen while it is with the reviewer.
  await expect(planOf(maya).getByRole('button', { name: /^Publish/ })).toHaveCount(0);
  await maya.getByRole('button', { name: 'Send for review' }).click();
  await expectCaseStatus(maya, 'In review');
  await expect(planOf(maya).getByRole('button', { name: 'Add a task' })).toHaveCount(0);
  await expect(taskCard(maya, MEDS).getByLabel('Assignee')).toHaveCount(0);

  // The reviewer is told which task blocks the publication, by title.
  const okafor = await signedIn(browser, 'okafor.reviewer');
  await okafor.goto(caseUrl);
  await expectCaseStatus(okafor, 'In review');
  const firstRevision = await planOf(okafor).getByRole('button', { name: /^Publish revision \d+$/ }).textContent();
  await planOf(okafor).getByRole('button', { name: /^Publish revision/ }).click();
  const refusal = planOf(okafor).getByRole('alert');
  await expect(refusal).toContainText('Some tasks are not ready to publish.');
  await expect(refusal.getByRole('listitem')).toHaveText([`${MEDS}: Assign someone before publishing.`]);
  await expectPlanState(okafor, 'Draft · never published');
  await shoot(planOf(okafor), '02-publish-refused.png');

  await okafor.getByRole('button', { name: 'Request changes' }).click();
  await expectCaseStatus(okafor, 'Planning');

  // The coordinator fixes the plan and sends it back.
  await maya.reload();
  await expectCaseStatus(maya, 'Planning');
  await taskCard(maya, MEDS).getByLabel('Assignee').selectOption({ label: OKAFOR });
  await expect(taskCard(maya, MEDS)).toContainText(`Assigned to ${OKAFOR}`);
  await expect(planOf(maya)).not.toContainText('no assignee');
  await maya.getByRole('button', { name: 'Send for review' }).click();
  await expectCaseStatus(maya, 'In review');

  // Publishing records version 1 for the revision the reviewer saw, then the case is activated.
  await okafor.reload();
  const publish = planOf(okafor).getByRole('button', { name: /^Publish revision \d+$/ });
  await expect(publish).not.toHaveText(firstRevision ?? '');
  const revision = Number((await publish.textContent())?.replace(/\D+/g, ''));
  await publish.click();
  await expect(planOf(okafor).getByRole('status')).toHaveText(`Revision ${revision} published.`);
  await expectPlanState(okafor, 'Published');
  await expect(planOf(okafor)).toContainText(`Revision ${revision} is published as version 1. Patients see these tasks.`);
  await expect(planOf(okafor)).toContainText(`Version 1 (revision ${revision}, 3 tasks) published by ${OKAFOR}`);
  await expect(planOf(okafor).getByRole('button', { name: /^Publish/ })).toHaveCount(0);
  await shoot(planOf(okafor), '03-published.png');
  await okafor.getByRole('button', { name: 'Approve and activate' }).click();
  await expectCaseStatus(okafor, 'Active plan');

  // Work continues on the active plan; patients keep seeing version 1 until it is published again.
  await maya.reload();
  await expectCaseStatus(maya, 'Active plan');
  await expectPlanState(maya, 'Published');
  await taskCard(maya, SCALE).getByRole('button', { name: 'Start' }).click();
  await expect(planOf(maya).getByRole('region', { name: /^In progress/ })).toContainText(SCALE);
  await expectPlanState(maya, 'Changed since last publication');

  // A reviewer page opened now goes stale when the coordinator cancels a task.
  await okafor.reload();
  await expectPlanState(okafor, 'Changed since last publication');
  await expect(planOf(okafor)).toContainText(`Patients still see version 1 (revision ${revision}).`);
  const card = taskCard(maya, CALL);
  await card.getByRole('button', { name: 'Cancel task' }).click();
  await card.getByLabel('Why is this task cancelled?').fill('Invented: the patient asked for a clinic visit instead.');
  await card.getByRole('button', { name: 'Cancel task' }).click();
  await expect(planOf(maya).getByRole('region', { name: /^Cancelled/ })).toContainText(CALL);
  await shoot(planOf(maya), '04-changed-since-publication.png');

  await planOf(okafor).getByRole('button', { name: /^Publish revision/ }).click();
  const stale = planOf(okafor).getByRole('alert');
  await expect(stale).toContainText('The plan changed after you opened it.');
  await shoot(planOf(okafor), '05-stale-publish.png');
  await stale.getByRole('button', { name: 'Reload the plan' }).click();
  await expect(planOf(okafor).getByRole('region', { name: /^Cancelled/ })).toContainText(CALL);
  await planOf(okafor).getByRole('button', { name: /^Publish revision/ }).click();
  await expectPlanState(okafor, 'Published');
  // The cancelled task is left out of the patient's copy.
  await expect(planOf(okafor)).toContainText('Version 2 (revision');
  await expect(planOf(okafor)).toContainText('2 tasks) published by');

  await maya.context().close();
  await okafor.context().close();
});

test('the care plan board fits a phone screen', async ({ browser }) => {
  const phone = { width: 390, height: 844 };
  const page = await signedIn(browser, 'maya.coordinator', phone);
  await openPlanningCase(page, inventedName());
  await addTask(page, { title: SCALE, kind: 'Home care', audience: 'Patient', dueInDays: 2, assignee: MAYA });
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
  expect(overflow).toBeLessThanOrEqual(0);
  const card = taskCard(page, SCALE);
  await card.scrollIntoViewIfNeeded();
  const box = await card.boundingBox();
  expect((box?.x ?? 0) + (box?.width ?? Infinity)).toBeLessThanOrEqual(phone.width);
  await shoot(page, '06-board-phone.png');
  await page.context().close();
});
