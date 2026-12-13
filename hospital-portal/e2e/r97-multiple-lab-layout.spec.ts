import { expect, test } from './fixtures/test-fixtures';
import { signInAs } from './helpers/role-session';

test.use({ storageState: { cookies: [], origins: [] } });

test('multiple lab test selection remains usable at supported widths', async ({
  page,
  baseURL,
}, info) => {
  await signInAs(page, 'ROLE_DOCTOR', baseURL!);
  await page.route('**/api/lab-test-definitions', (route) =>
    route.fulfill({
      json: {
        data: [
          {
            id: 'test-one',
            testName: 'Test one',
            testCode: 'ONE',
            isActive: true,
            approvalStatus: 'ACTIVE',
          },
          {
            id: 'test-two',
            testName: 'Test two',
            testCode: 'TWO',
            isActive: true,
            approvalStatus: 'ACTIVE',
          },
        ],
      },
    }),
  );
  await page.goto('/lab');
  await page
    .locator('button')
    .filter({ hasText: /Nouvelle demande/ })
    .first()
    .click();
  await page.locator('#lab-testDef').selectOption('test-one');
  const extra = page.getByTestId('lab-additional-tests');
  await expect(extra.getByText('Test two (TWO)')).toBeVisible();
  await extra.getByRole('checkbox').check();
  for (const width of [390, 1024, 1440]) {
    await page.setViewportSize({ width, height: 900 });
    await expect(extra.getByRole('checkbox')).toBeChecked();
    await expect(extra.getByText('Test two (TWO)')).toBeVisible();
    expect(await extra.evaluate((el) => el.scrollWidth <= el.clientWidth + 1)).toBe(true);
    await page.screenshot({ path: info.outputPath(`lab-multiple-${width}.png`) });
  }
});
