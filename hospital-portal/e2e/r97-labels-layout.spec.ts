import { test, expect } from './fixtures/test-fixtures';
import { signInAs, TEST_ID } from './helpers/role-session';
import { installLocalIconFonts } from './helpers/local-icon-fonts';

test.use({ storageState: { cookies: [], origins: [] }, locale: 'fr-FR' });

const pageOf = (content: object[]) => ({
  content,
  totalElements: content.length,
  totalPages: 1,
  number: 0,
});

test('clinician title and name stay readable at the supported widths', async ({
  page,
  baseURL,
}, info) => {
  await page.route('**/api/**', (route) => route.fulfill({ json: {} }));
  await signInAs(page, 'ROLE_DOCTOR', baseURL!);
  await page.route('**/api/auth/session/bootstrap', (route) =>
    route.fulfill({
      json: {
        id: TEST_ID,
        userId: TEST_ID,
        username: 'layout-guard',
        firstName: '  cdx  ',
        lastName: ' Test  Clinicien ',
        roles: ['ROLE_DOCTOR'],
        active: true,
        authSource: 'internal',
        primaryHospitalId: TEST_ID,
        permittedHospitalIds: [TEST_ID],
        staffId: TEST_ID,
      },
    }),
  );
  await installLocalIconFonts(page);
  await page.goto('/dashboard');
  const heading = page.locator('.hero-name');
  await expect(heading).toHaveText('Dr cdx Test Clinicien');
  for (const width of [390, 1024, 1440]) {
    await page.setViewportSize({ width, height: 900 });
    await page.evaluate(() => {
      const backdrop = document.querySelector<HTMLElement>('.sidebar-backdrop');
      if (backdrop && getComputedStyle(backdrop).display !== 'none') backdrop.click();
    });
    await expect(heading).toBeVisible();
    expect(await heading.evaluate((el) => el.scrollWidth <= el.clientWidth + 1)).toBe(true);
    await page.screenshot({ path: info.outputPath(`dashboard-title-${width}.png`) });
  }
});

test('lab release status and reference remain separated at the supported widths', async ({
  page,
  baseURL,
}, info) => {
  await signInAs(page, 'ROLE_LAB_DIRECTOR', baseURL!);
  await installLocalIconFonts(page);
  await page.route('**/api/lab-results/pending-release?*', (route) =>
    route.fulfill({
      json: {
        data: pageOf([
          {
            id: 'result-cdx',
            labOrderCode: 'LAB-000001',
            patientName: 'cdx Patient',
            labTestName: 'cdx Analyse',
            resultValue: '3',
            resultUnit: 'mmol/L',
            orderPriority: 'STAT',
            severityFlag: 'NORMAL',
            resultDate: '2026-12-01T08:00:00',
            createdAt: '2026-12-01T08:00:00',
            performingHospitalId: TEST_ID,
          },
        ]),
      },
    }),
  );
  await page.goto('/lab-release-worklist');
  const row = page.getByTestId('release-row-result-cdx');
  await expect(row).toBeVisible();
  for (const width of [390, 1024, 1440]) {
    await page.setViewportSize({ width, height: 900 });
    await page.evaluate(() => {
      const backdrop = document.querySelector<HTMLElement>('.sidebar-backdrop');
      if (backdrop && getComputedStyle(backdrop).display !== 'none') backdrop.click();
    });
    const code = row.locator('.order-code');
    await code.scrollIntoViewIfNeeded();
    const text = await code.locator('..').textContent();
    expect(text).toMatch(/\sLAB-000001/);
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1)).toBe(
      true,
    );
    await page.screenshot({ path: info.outputPath(`lab-release-${width}.png`) });
  }
});

test('prepared pharmacy status stays readable at the supported widths', async ({
  page,
  baseURL,
}, info) => {
  await signInAs(page, 'ROLE_PHARMACIST', baseURL!);
  await installLocalIconFonts(page);
  await page.route('**/api/pharmacy-registry?*', (route) =>
    route.fulfill({ json: pageOf([{ id: TEST_ID, name: 'cdx Pharmacy' }]) }),
  );
  await page.route('**/api/pharmacy/dispense/settings', (route) =>
    route.fulfill({ json: { data: { readyForCollectionEnabled: true } } }),
  );
  await page.route('**/api/pharmacy/dispense/work-queue?*', (route) =>
    route.fulfill({
      json: {
        data: pageOf([
          {
            id: 'rx-cdx',
            medicationName: 'cdx Medicine',
            quantity: 30,
            status: 'SIGNED',
            patient: { id: TEST_ID, firstName: 'cdx', lastName: 'Patient' },
            readyForCollection: {
              dispenseId: 'dispense-cdx',
              readyAt: '2026-12-01T09:00:00',
              preparedByName: 'cdx Clinician',
              quantity: 30,
              unit: 'tablets',
            },
          },
        ]),
      },
    }),
  );
  await page.goto('/pharmacy/dispensing');
  const badge = page.getByTestId('rx-ready-rx-cdx');
  await expect(badge).toBeVisible();
  for (const width of [390, 1024, 1440]) {
    await page.setViewportSize({ width, height: 900 });
    await page.evaluate(() => {
      const backdrop = document.querySelector<HTMLElement>('.sidebar-backdrop');
      if (backdrop && getComputedStyle(backdrop).display !== 'none') backdrop.click();
    });
    await badge.scrollIntoViewIfNeeded();
    const separated = await badge.evaluate((element) => {
      const note = element.parentElement?.querySelector('.refill-note');
      if (!note) return false;
      const range = document.createRange();
      range.setStartAfter(element);
      range.setEndBefore(note);
      return /\s/.test(range.toString());
    });
    expect(separated).toBe(true);
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1)).toBe(
      true,
    );
    await page.screenshot({ path: info.outputPath(`pharmacy-ready-${width}.png`) });
  }
});
