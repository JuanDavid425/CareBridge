import { expect, test, type Browser, type Page } from '@playwright/test';

/**
 * Case registry flows against the real API: a coordinator opens a case and it moves through its
 * whole lifecycle with the right person at each step, a stale tab is told to reload instead of
 * overwriting, and the list, form and detail pages fit a phone screen. Every test opens its own
 * synthetic case, so the seeded cases the permission tests rely on are left alone.
 */

const password = process.env.CAREBRIDGE_DEMO_PASSWORD ?? '';

test.beforeAll(() => {
  if (password.length < 12) {
    throw new Error('Set CAREBRIDGE_DEMO_PASSWORD to the password the API seeded the demo accounts with.');
  }
});

async function signIn(page: Page, handle: string) {
  await page.goto('/sign-in');
  await page.getByLabel('Handle').fill(handle);
  await page.getByLabel('Password').fill(password);
  await page.getByRole('button', { name: 'Sign in' }).click();
  await expect(page.getByRole('button', { name: 'Sign out' })).toBeVisible();
}

/** Opens a page in a fresh browser context, signed in as the given account. */
async function signedIn(browser: Browser, handle: string, viewport?: { width: number; height: number }) {
  const context = await browser.newContext(viewport ? { viewport } : {});
  const page = await context.newPage();
  await signIn(page, handle);
  return page;
}

/** A unique invented name: letters only, as the API refuses digits in patient names. */
function inventedName(): string {
  const letters = 'abcdefghijklmnopqrstuvwxyz';
  const tag = Array.from({ length: 6 }, () => letters[Math.floor(Math.random() * letters.length)]).join('');
  return `Flow ${tag.charAt(0).toUpperCase()}${tag.slice(1)}`;
}

function isoDate(daysFromToday: number): string {
  const date = new Date();
  date.setUTCDate(date.getUTCDate() + daysFromToday);
  return date.toISOString().slice(0, 10);
}

/** Fills in the new-case form as Maya and returns the detail page URL. */
async function openCase(page: Page, name: string, withReviewer: boolean): Promise<string> {
  await page.goto('/staff/cases');
  await page.getByRole('link', { name: 'New case' }).click();
  await expect(page.getByRole('heading', { name: 'New case' })).toBeVisible();
  await page.getByLabel('Patient name (invented)').fill(name);
  await page.getByLabel('Age band').selectOption('60-69');
  await page.getByLabel('Discharge date').fill(isoDate(1));
  await page.getByLabel('Follow-up due').fill(isoDate(8));
  if (withReviewer) {
    const reviewer = page.getByLabel('Clinical reviewer (optional)');
    await expect(reviewer).toBeEnabled();
    await reviewer.selectOption({ label: 'Dr. Chidi Okafor (DEMO)' });
  }
  await page.getByLabel('Summary (optional, synthetic text only)').fill('Invented follow-up call after discharge.');
  await page.getByRole('button', { name: 'Open case' }).click();
  await expect(page).toHaveURL(/\/staff\/cases\/[0-9a-f-]{36}$/);
  await expect(page.getByRole('heading', { level: 1 })).toContainText(`${name} (DEMO)`);
  return page.url();
}

/** Same-origin API call as the page's account, with its CSRF token. */
async function api(page: Page, method: 'GET' | 'POST', path: string, data?: unknown) {
  await page.request.get('/api/v1/auth/csrf');
  const token = (await page.context().cookies()).find((c) => c.name === 'XSRF-TOKEN')?.value ?? '';
  return page.request.fetch(path, { method, data, headers: { 'X-XSRF-TOKEN': token } });
}

function caseApiPath(caseUrl: string): string {
  return `/api/v1/cases/${caseUrl.split('/').pop()}`;
}

/** Maya adds one assigned, dated task while planning (plans in review are read-only). */
async function addOneTask(maya: Page, caseUrl: string) {
  const me = await (await api(maya, 'GET', '/api/v1/auth/me')).json();
  const added = await api(maya, 'POST', `${caseApiPath(caseUrl)}/plan/tasks`, {
    kind: 'follow_up_appointment',
    title: 'Invented follow-up call',
    instructions: 'Call the invented number.',
    audience: 'care_team',
    dueDate: isoDate(5),
    assigneeId: me.id ?? me.user?.id,
  });
  expect(added.status()).toBe(201);
}

/** Dr. Okafor publishes the plan he reviewed; activation needs a publication. */
async function publishPlan(okafor: Page, caseUrl: string) {
  const base = caseApiPath(caseUrl);
  const plan = await (await api(okafor, 'GET', `${base}/plan`)).json();
  expect((await api(okafor, 'POST', `${base}/plan/publish`, { planRevision: plan.revision })).status()).toBe(201);
}

async function expectStatus(page: Page, label: string) {
  await expect(page.locator('.facts .status')).toHaveText(label);
}

test('a case is opened, planned, reviewed, activated and closed by the right people', async ({ browser }) => {
  const name = inventedName();
  const maya = await signedIn(browser, 'maya.coordinator');
  const caseUrl = await openCase(maya, name, true);
  await expectStatus(maya, 'Open');

  // A shortcut is never offered: only the next step of the lifecycle.
  const steps = maya.getByRole('region', { name: 'Next step' }).getByRole('button');
  await expect(steps).toHaveText(['Start planning']);
  await maya.getByRole('button', { name: 'Start planning' }).click();
  await expectStatus(maya, 'Planning');
  await addOneTask(maya, caseUrl);
  await maya.reload();
  await maya.getByRole('button', { name: 'Send for review' }).click();
  await expectStatus(maya, 'In review');
  // Whoever planned the case does not approve it.
  await expect(maya.getByRole('region', { name: 'Next step' })).toHaveCount(0);

  const okafor = await signedIn(browser, 'okafor.reviewer');
  await okafor.goto(caseUrl);
  await expectStatus(okafor, 'In review');
  await expect(okafor.getByRole('region', { name: 'Next step' }).getByRole('button')).toHaveText([
    'Request changes',
    'Approve and activate',
  ]);
  await expect(okafor.getByRole('button', { name: 'Edit dates and summary' })).toHaveCount(0);
  // Nothing is published yet, so the case cannot go live.
  await okafor.getByRole('button', { name: 'Approve and activate' }).click();
  await expect(okafor.getByText('Publish the care plan before activating the case.')).toBeVisible();
  await expectStatus(okafor, 'In review');

  await publishPlan(okafor, caseUrl);
  await okafor.reload();
  await okafor.getByRole('button', { name: 'Approve and activate' }).click();
  await expectStatus(okafor, 'Active plan');

  await maya.reload();
  await expectStatus(maya, 'Active plan');
  await maya.getByRole('button', { name: 'Close case' }).click();
  await expectStatus(maya, 'Closed');
  await expect(maya.getByRole('region', { name: 'Next step' })).toHaveCount(0);
  await expect(maya.getByRole('button', { name: 'Edit dates and summary' })).toHaveCount(0);

  // One history entry per write, numbered by version, with who made it.
  const history = maya.locator('ol.history > li');
  await expect(history).toHaveCount(5);
  for (let version = 1; version <= 5; version += 1) {
    await expect(history.nth(version - 1)).toContainText(`version ${version}`);
  }
  await expect(history.nth(3)).toContainText('Dr. Chidi Okafor (DEMO)');

  // The closed case is listed with its new status.
  await maya.goto(`/staff/cases?search=${encodeURIComponent(name)}`);
  const row = maya.getByRole('row').filter({ hasText: `${name} (DEMO)` });
  await expect(row.locator('.status')).toHaveText('Closed');

  await maya.context().close();
  await okafor.context().close();
});

test('a status change from a stale tab is refused and the tab can reload', async ({ browser }) => {
  const name = inventedName();
  const first = await signedIn(browser, 'maya.coordinator');
  const caseUrl = await openCase(first, name, false);

  // Second tab in the same session, opened on the same version.
  const second = await first.context().newPage();
  await second.goto(caseUrl);
  await expectStatus(second, 'Open');

  await second.getByRole('button', { name: 'Edit dates and summary' }).click();
  await second.getByLabel('Summary (synthetic text only)').fill('Changed in the second tab.');
  await second.getByRole('button', { name: 'Save changes' }).click();
  await expect(second.locator('.facts')).toContainText('Changed in the second tab.');

  await first.getByRole('button', { name: 'Start planning' }).click();
  const alert = first.getByRole('alert');
  await expect(alert).toContainText('Someone else changed this case since you opened it.');
  await expectStatus(first, 'Open');

  await alert.getByRole('button', { name: 'Reload the case' }).click();
  await expect(first.locator('.facts')).toContainText('Changed in the second tab.');
  await first.getByRole('button', { name: 'Start planning' }).click();
  await expectStatus(first, 'Planning');
  // The edit from the other tab survived the move.
  await expect(first.locator('.facts')).toContainText('Changed in the second tab.');
  await expect(first.locator('ol.history > li')).toHaveCount(3);

  await first.context().close();
});

test('case list, form and detail fit a phone screen', async ({ browser }) => {
  const phone = { width: 390, height: 844 };
  const page = await signedIn(browser, 'maya.coordinator', phone);
  const noSideways = async () => {
    const overflow = await page.evaluate(
      () => document.documentElement.scrollWidth - document.documentElement.clientWidth,
    );
    expect(overflow, page.url()).toBeLessThanOrEqual(0);
  };

  const name = inventedName();
  await openCase(page, name, true);
  await noSideways();
  // The next step may sit below the fold, but scrolled to it fits the width and can be used.
  const next = page.getByRole('button', { name: 'Start planning' });
  await next.scrollIntoViewIfNeeded();
  await expect(next).toBeInViewport();
  const nextBox = await next.boundingBox();
  expect((nextBox?.x ?? 0) + (nextBox?.width ?? Infinity)).toBeLessThanOrEqual(phone.width);
  await next.click();
  await expectStatus(page, 'Planning');
  await noSideways();

  await page.goto('/staff/cases/new');
  await expect(page.getByRole('button', { name: 'Open case' })).toBeVisible();
  await noSideways();

  await page.goto(`/staff/cases?search=${encodeURIComponent(name)}`);
  const row = page.getByRole('row').filter({ hasText: `${name} (DEMO)` });
  await expect(row).toBeVisible();
  await noSideways();
  // Rows become cards: each cell sits inside the screen width.
  const box = await row.boundingBox();
  expect(box?.width ?? Infinity).toBeLessThanOrEqual(phone.width);

  await page.context().close();
});
