import { test, expect, type Locator, type Page, type TestInfo } from '@playwright/test';
import { signInAs, TEST_ID } from './helpers/role-session';

test.use({ storageState: { cookies: [], origins: [] }, locale: 'fr-FR' });

const prescription = {
  id: 'rx-synthetic',
  patientId: TEST_ID,
  patientFullName: 'Patient fictif',
  hospitalId: TEST_ID,
  medicationName: 'Médicament fictif',
  status: 'DRAFT',
  // A draft with no recorded prescriber remains editable while staff lookup is unavailable.
  staffId: null,
  createdAt: '2026-12-12T09:00:00',
};

async function setup(page: Page, baseURL: string) {
  // All unmatched API requests, including writes, are synthetic failures.
  await page.route('**/api/**', (route) => route.fulfill({ status: 503, json: {} }));
  await signInAs(page, 'ROLE_DOCTOR', baseURL);
  await page.route('**/api/prescriptions?*', (route) =>
    route.fulfill({
      json: { content: [prescription], totalElements: 1, totalPages: 1, number: 0 },
    }),
  );
}

async function inspect(page: Page, info: TestInfo, target: Locator, name: string) {
  for (const width of [390, 1024, 1440]) {
    await page.setViewportSize({ width, height: 900 });
    const inDialog = await target.evaluate((el) => !!el.closest('[role="dialog"]'));
    if (!inDialog) {
      const backdrop = page.locator('.sidebar-backdrop');
      if (await backdrop.isVisible()) {
        await backdrop.click({ position: { x: width - 10, y: 100 } });
      }
      if (width <= 768) await expect(page.locator('.sidebar')).toBeHidden();
    }
    await target.evaluate((el) => el.scrollIntoView({ block: 'center', inline: 'nearest' }));
    await expect(target).toBeVisible();
    await expect
      .poll(() =>
        target.evaluate((el) => {
          const rect = el.getBoundingClientRect();
          const x = rect.left + rect.width / 2;
          const y = rect.top + rect.height / 2;
          const top = document.elementFromPoint(x, y);
          return y > 0 && y < innerHeight && !!top && el.contains(top);
        }),
      )
      .toBe(true);
    const box = await target.boundingBox();
    expect(box).not.toBeNull();
    expect(box!.x).toBeGreaterThanOrEqual(-1);
    expect(box!.x + box!.width).toBeLessThanOrEqual(width + 1);
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1)).toBe(
      true,
    );
    const path = info.outputPath(`${name}-${width}.png`);
    await page.screenshot({ path, fullPage: true });
    await info.attach(`${name}-${width}`, { path, contentType: 'image/png' });
  }
}

test('withdrawal notice remains visible at supported widths', async ({ page, baseURL }, info) => {
  await setup(page, baseURL!);
  await page.goto('/prescriptions');
  await page.locator('.edit-link').first().click();
  await page.locator('#rx-status').selectOption('CANCELLED');
  const notice = page.getByRole('note').filter({ hasText: /autres modifications/i });
  await expect(notice).toBeVisible();
  // The inline note wraps across multiple line boxes; its bounding-box centre
  // can be blank space belonging to its parent. Test the containing field.
  await inspect(page, info, notice.locator('..'), 'withdrawal-notice');
});

test('recorded dose review remains readable at supported widths', async ({
  page,
  baseURL,
}, info) => {
  await setup(page, baseURL!);
  await page.route('**/api/prescriptions/rx-synthetic/sign', (route) =>
    route.fulfill({
      json: {
        ...prescription,
        status: 'SIGNED',
        pediatricDoseReviewedAt: '2026-12-12T09:00:00',
        pediatricDoseReviewedByName: 'Clinicien fictif',
        pediatricDoseReviewReason: 'Revue fictive',
        cdsAdvisories: [
          {
            summary: 'Avertissement de dose fictif',
            indicator: 'warning',
            reviewRequired: true,
            source: { label: 'Source fictive' },
          },
        ],
      },
    }),
  );
  await page.goto('/prescriptions');
  await page.getByTestId('rx-sign-rx-synthetic').click();
  const review = page.getByTestId('signed-dose-review');
  await expect(review).toContainText('Avertissement de dose fictif');
  await inspect(page, info, review, 'signed-dose-review');
});
