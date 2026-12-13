import { test, expect, type Locator, type Page, type TestInfo } from '@playwright/test';
import { signInAs, TEST_ID } from './helpers/role-session';

test.use({ storageState: { cookies: [], origins: [] }, locale: 'fr-FR' });

const pageOf = (content: object[]) => ({
  content,
  totalElements: content.length,
  totalPages: 1,
  number: 0,
});

async function inspectWidths(page: Page, info: TestInfo, element: Locator, name: string) {
  for (const width of [390, 1024, 1440]) {
    await page.setViewportSize({ width, height: 900 });
    await element.scrollIntoViewIfNeeded();
    await expect(element).toBeVisible();
    const bounds = await element.boundingBox();
    expect(bounds).not.toBeNull();
    expect(bounds!.x).toBeGreaterThanOrEqual(-1);
    expect(bounds!.x + bounds!.width).toBeLessThanOrEqual(width + 1);
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1)).toBe(
      true,
    );
    const path = info.outputPath(`${name}-${width}.png`);
    await page.screenshot({ path, fullPage: true });
    await info.attach(`${name}-${width}`, { path, contentType: 'image/png' });
  }
}

test('release confirmation shows the expected result at supported widths', async ({
  page,
  baseURL,
}, info) => {
  await page.route('**/api/**', (route) => route.fulfill({ status: 503, json: {} }));
  await signInAs(page, 'ROLE_LAB_DIRECTOR', baseURL!);
  await page.route('**/api/lab-results/pending-release?*', (route) =>
    route.fulfill({
      json: {
        data: pageOf([
          {
            id: 'result-cdx',
            labOrderCode: 'LAB-000001',
            patientFullName: 'Patient fictif',
            labTestName: 'Test fictif',
            resultValue: 'Négatif',
            expectedResult: 'Négatif',
            orderPriority: 'ROUTINE',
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
  await page.getByTestId('release-action-result-cdx').click();
  const expected = page.getByTestId('release-expected-result');
  await expect(expected).toContainText('Négatif');
  await inspectWidths(page, info, expected, 'release-expected');
});

test('configured qualitative choices are selectable at supported widths', async ({
  page,
  baseURL,
}, info) => {
  await page.route('**/api/**', (route) => route.fulfill({ status: 503, json: {} }));
  await signInAs(page, 'ROLE_LAB_SCIENTIST', baseURL!);
  await page.route('**/api/lab-orders?*', (route) =>
    route.fulfill({
      json: {
        data: pageOf([
          {
            id: 'order-cdx',
            patientId: TEST_ID,
            patientFullName: 'Patient fictif',
            labOrderCode: 'LAB-000001',
            labTestName: 'Test fictif',
            status: 'SPECIMEN_RECEIVED',
            labTestQualitativeChoices: 'Positif\nNégatif',
            hospitalId: TEST_ID,
          },
        ]),
      },
    }),
  );
  await page.goto('/lab-results');
  await page.getByRole('button', { name: /Nouveau résultat/i }).click();
  await page.locator('#lr-orderId').selectOption('order-cdx');
  const choices = page.getByTestId('qualitative-result-choices');
  await choices.selectOption('Négatif');
  await expect(choices).toHaveValue('Négatif');
  await inspectWidths(page, info, choices, 'qualitative-choices');
});
