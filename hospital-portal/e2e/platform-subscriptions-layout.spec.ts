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
    'me/hospital-modules': ['lab', 'billing'],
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
