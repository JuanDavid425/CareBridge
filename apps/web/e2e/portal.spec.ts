import { expect, test, type APIRequestContext, type Browser, type Page } from '@playwright/test';

/**
 * The patient portal against the real API: a patient and their caregiver see only the tasks a
 * reviewer published for Case 008 (demo seed), behind a clear demo warning, on a phone-sized
 * screen. A task added after publication stays out of their view. Every text is invented.
 */

const password = process.env.CAREBRIDGE_DEMO_PASSWORD ?? '';
const phone = { width: 390, height: 844 };
const PUBLISHED = 'Weigh yourself each morning';

test.beforeAll(() => {
  if (password.length < 12) {
    throw new Error('Set CAREBRIDGE_DEMO_PASSWORD to the password the API seeded the demo accounts with.');
  }
});

async function signedIn(browser: Browser, handle: string, viewport = phone): Promise<Page> {
  const context = await browser.newContext({ viewport });
  const page = await context.newPage();
  await page.goto('/sign-in');
  await page.getByLabel('Handle').fill(handle);
  await page.getByLabel('Password').fill(password);
  await page.getByRole('button', { name: 'Sign in' }).click();
  await expect(page.getByRole('button', { name: 'Sign out' })).toBeVisible();
  return page;
}

/** Same-origin API call with the session's CSRF token. */
async function api(request: APIRequestContext, page: Page, method: 'GET' | 'POST', path: string, data?: unknown, headers: Record<string, string> = {}) {
  await request.get('/api/v1/auth/csrf');
  const token = (await page.context().cookies()).find((c) => c.name === 'XSRF-TOKEN')?.value ?? '';
  return request.fetch(path, { method, data, headers: { ...headers, 'X-XSRF-TOKEN': token } });
}

function addDays(isoDate: string, days: number): string {
  const date = new Date(`${isoDate}T00:00:00Z`);
  date.setUTCDate(date.getUTCDate() + days);
  return date.toISOString().slice(0, 10);
}

/**
 * Publishes a one-task plan for Case 008 unless a plan is already published (the spec may run
 * more than once on the same database), then adds an unpublished draft task with a unique title.
 */
async function prepareCase008(browser: Browser): Promise<string> {
  const maya = await signedIn(browser, 'maya.coordinator', { width: 1280, height: 900 });
  const okafor = await signedIn(browser, 'okafor.reviewer', { width: 1280, height: 900 });
  const found = await (await api(maya.request, maya, 'GET', '/api/v1/cases?search=DEMO-CASE-008')).json();
  const linked = found.items[0];
  const base = `/api/v1/cases/${linked.id}`;
  const me = await (await api(maya.request, maya, 'GET', '/api/v1/auth/me')).json();
  const mayaId: string = me.id ?? me.user?.id;
  const task = (title: string, dueInDays: number) => ({
    kind: 'home_care',
    title,
    instructions: 'Write the invented number in the diary.',
    audience: 'patient',
    dueDate: addDays(linked.dischargeDate, dueInDays),
    assigneeId: mayaId,
  });

  const plan = await (await api(maya.request, maya, 'GET', `${base}/plan`)).json();
  if (plan.publishStatus === 'never_published') {
    expect((await api(maya.request, maya, 'POST', `${base}/plan/tasks`, task(PUBLISHED, 3))).status()).toBe(201);
    for (const status of ['planning', 'review']) {
      const current = await api(maya.request, maya, 'GET', base);
      const move = await api(maya.request, maya, 'POST', `${base}/status`, { status }, { 'If-Match': current.headers()['etag'] ?? '' });
      expect(move.status(), status).toBe(200);
    }
    const reviewed = await (await api(okafor.request, okafor, 'GET', `${base}/plan`)).json();
    const publish = await api(okafor.request, okafor, 'POST', `${base}/plan/publish`, { planRevision: reviewed.revision });
    expect(publish.status()).toBe(201);
    const current = await api(okafor.request, okafor, 'GET', base);
    const activate = await api(okafor.request, okafor, 'POST', `${base}/status`, { status: 'active' }, { 'If-Match': current.headers()['etag'] ?? '' });
    expect(activate.status()).toBe(200);
  }

  const draft = `Unpublished draft ${Date.now()}`;
  expect((await api(maya.request, maya, 'POST', `${base}/plan/tasks`, task(draft, 1))).status()).toBe(201);
  await maya.context().close();
  await okafor.context().close();
  return draft;
}

test('patient and caregiver see only the published steps, behind a demo warning, on a phone', async ({ browser }) => {
  const draft = await prepareCase008(browser);

  for (const [handle, who] of [
    ['alvarez.patient', 'For you'],
    ['alvarez.caregiver', 'For the patient'],
  ] as const) {
    const page = await signedIn(browser, handle);
    await expect(page).toHaveURL(/\/patient\/tasks$/);
    const warning = page.getByRole('note', { name: 'Demo only — not a real care plan' });
    await expect(warning).toBeVisible();
    await expect(warning).toContainText('synthetic data, not medical advice');

    const stay = page.getByRole('article');
    await expect(stay).toHaveCount(1);
    await expect(stay).toContainText('DEMO-CASE-008');
    await expect(stay).toContainText('Approved by your care team on');
    const step = stay.getByRole('listitem', { name: PUBLISHED });
    await expect(step).toBeVisible();
    await expect(step).toContainText(who);
    await expect(step).toContainText('Care at home');

    // Drafts, proposals and staff words never reach the portal.
    await expect(page.getByText(draft)).toHaveCount(0);
    await expect(page.locator('main')).not.toContainText(/proposal|revision|reviewer queue/i);
    await expect(page.locator('main')).not.toContainText(/\bAI\b/);
    await expect(page.getByRole('link', { name: 'Cases' })).toHaveCount(0);

    // The warning comes before the first step, and nothing is wider than the phone.
    const warningBox = await warning.boundingBox();
    const stepBox = await step.boundingBox();
    expect((warningBox?.y ?? Infinity) < (stepBox?.y ?? 0)).toBe(true);
    const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
    expect(overflow).toBeLessThanOrEqual(0);
    await page.context().close();
  }
});

test('a patient sees only their own stay', async ({ browser }) => {
  const page = await signedIn(browser, 'case003.patient');
  await expect(page.getByRole('note', { name: 'Demo only — not a real care plan' })).toBeVisible();
  await expect(page.getByRole('article')).toHaveCount(1);
  await expect(page.getByRole('article')).toContainText('DEMO-CASE-003');
  await expect(page.locator('main')).not.toContainText('DEMO-CASE-008');
  await page.context().close();
});
