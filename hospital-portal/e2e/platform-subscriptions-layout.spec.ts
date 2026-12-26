import { test, expect } from './fixtures/test-fixtures';
import { signInAs } from './helpers/role-session';

test('platform dialogs and lists fit desktop, tablet and mobile widths', async ({ page }, info) => {
  test.setTimeout(150000);
  page.setDefaultTimeout(45000);
  await signInAs(page, 'ROLE_SUPER_ADMIN', info.project.use.baseURL as string);
  const rows: Record<string, unknown> = {
    roles: [
      {
        id: 'test',
        code: 'ROLE_DOCTOR',
        authority: 'ROLE_DOCTOR',
        name: 'ROLE_DOCTOR',
        permissions: [],
      },
    ],
    permissions: [],
    hospitals: [{ id: 'h1', name: 'Clinique de démonstration' }],
    'admin/mllp/allowed-senders': [
      { id: 'a1', sendingApplication: 'TEST', sendingFacility: 'SITE', active: true },
    ],
    'super-admin/organizations/regions': ['BF', 'SN'],
    'super-admin/organizations/region-snapshot': [
      {
        organizationId: 'o1',
        organizationName: 'Clinique de démonstration',
        organizationCode: 'TEST',
        region: 'BF',
      },
    ],
    'super-admin/subscriptions/plans': [],
  };
  for (const [path, json] of Object.entries(rows)) {
    await page.route('**/api/' + path + '**', (route) => route.fulfill({ json }));
  }
  for (const [path, open, focus] of [
    ['/roles', '.role-actions button', '[data-testid="role-access"]'],
    ['/super-admin/subscriptions', '.toolbar .btn-primary', '[data-test="edit-card"]'],
    ['/super-admin/data-residency', '.row-actions button', '[data-test="edit-card"]'],
    ['/super-admin/integration-messages', '.sender-panel summary', '.sender-fields select'],
    ['/super-admin/cost', '', '.cost-panel__subtitle'],
  ]) {
    await page.goto(path);
    if (open) await page.locator(open).first().click();
    await expect(page.locator(focus).first()).toBeVisible();
    if (path.endsWith('integration-messages')) {
      await page.locator(focus).selectOption('h1');
      await expect(page.locator('.sender-row')).toBeVisible();
    }
    for (const width of [1440, 1024, 390]) {
      await page.setViewportSize({ width, height: 900 });
      await page.evaluate(() => document.fonts.ready.then(() => true));
      const excess = await page.evaluate(() => document.documentElement.scrollWidth - innerWidth);
      expect.soft(excess, path + ' at ' + width).toBeLessThanOrEqual(1);
      const bounds = await page.locator(focus).first().boundingBox();
      expect
        .soft(bounds && bounds.x + bounds.width, path + ' at ' + width)
        .toBeLessThanOrEqual(width + 1);
    }
  }
});

test('overages warn administrators without changing the navigation', async ({ page }, info) => {
  await signInAs(page, 'ROLE_HOSPITAL_ADMIN', info.project.use.baseURL as string);
  const plan = { name: 'Test', modules: [], retained: [], used: 1, allowed: 1, endsAt: null };
  await page.route('**/api/me/hospital-plan', (route) => route.fulfill({ json: plan }));
  await page.goto('/dashboard');
  const banner = page.locator('details.hospital-plan');
  await expect(banner).toBeVisible();
  await expect(banner).not.toHaveAttribute('open', '');
  const links = page.locator('a.nav-item');
  const routes = () => links.evaluateAll((items) => items.map((item) => item.getAttribute('href')));
  const before = await routes();
  expect(before.length).toBeGreaterThan(1);
  Object.assign(plan, { used: 2, retained: ['emergency', 'lab', 'pharmacy'] });
  await page.reload();
  await expect(banner).toHaveAttribute('open', '');
  await expect(banner).toContainText('2 / 1');
  expect(await routes()).toEqual(before);
});

test('a doctor keeps laboratory access without any plan lookup', async ({ page }, info) => {
  await signInAs(page, 'ROLE_DOCTOR', info.project.use.baseURL as string);
  const requests: string[] = [];
  await page.route('**/api/me/hospital-{plan,modules}', (route) => {
    requests.push(route.request().url());
    return route.fulfill({ json: [] });
  });
  await page.goto('/dashboard');
  await expect(page.locator('a.nav-item[href="/lab-results"]')).toHaveCount(1);
  await expect(page.locator('details.hospital-plan')).toHaveCount(0);
  expect(requests).toEqual([]);
});
