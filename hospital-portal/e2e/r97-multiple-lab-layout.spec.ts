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
  for (const width of [390, 1024, 1440]) {
    await page.setViewportSize({ width, height: 900 });
    await page.goto('/lab');
    const backdrop = page.locator('.sidebar-backdrop');
    if (await backdrop.isVisible()) await backdrop.click({ position: { x: width - 10, y: 100 } });
    if (width <= 768) await expect(page.locator('.sidebar')).toBeHidden();
    await page
      .locator('button')
      .filter({ hasText: /Nouvelle demande/ })
      .first()
      .click();
    await page.locator('#lab-testDef').selectOption('test-one');
    const extra = page.getByTestId('lab-additional-tests');
    const checkbox = extra.getByRole('checkbox');
    await checkbox.evaluate((el) => el.scrollIntoView({ block: 'center', inline: 'nearest' }));
    await expect
      .poll(() =>
        checkbox.evaluate((el) => {
          const rect = el.getBoundingClientRect();
          const top = document.elementFromPoint(
            rect.left + rect.width / 2,
            rect.top + rect.height / 2,
          );
          return !!top && el.contains(top);
        }),
      )
      .toBe(true);
    await checkbox.check();
    await expect(checkbox).toBeChecked();
    await expect(extra.getByText('Test two (TWO)')).toBeVisible();
    expect(await extra.evaluate((el) => el.scrollWidth <= el.clientWidth + 1)).toBe(true);
    await page.screenshot({ path: info.outputPath(`lab-multiple-${width}.png`) });
  }
});
