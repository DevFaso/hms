import { test, expect } from '@playwright/test';
import { signInAs } from './helpers/role-session';

test('stock workflow tiles stay inside their card', async ({ page, baseURL }, info) => {
  await page.route('**/api/**', (route) => route.fulfill({ status: 503, json: {} }));
  await signInAs(page, 'ROLE_STORE_MANAGER', baseURL!);
  await page.route('**/api/pharmacy/inventory/reorder-alerts', (route) =>
    route.fulfill({ json: { data: [] } }),
  );
  await page.goto('/dashboard');
  const card = page.getByTestId('dashboard-stock-tiles');
  await expect(card).toBeVisible();
  await expect(card.locator('a[href="/pharmacy/consumption"]')).toBeVisible();
  for (const width of [390, 1024, 1440]) {
    await page.setViewportSize({ width, height: 900 });
    await page.evaluate(() => {
      const b = document.querySelector<HTMLElement>('.sidebar-backdrop');
      if (b && getComputedStyle(b).display !== 'none') b.click();
    });
    await card.scrollIntoViewIfNeeded();
    const overflow = await card.evaluate((el) => {
      const outer = el.getBoundingClientRect();
      return Array.from(el.querySelectorAll<HTMLElement>('.workflow-tile')).some((tile) => {
        const r = tile.getBoundingClientRect();
        return (
          r.left < outer.left - 1 ||
          r.right > outer.right + 1 ||
          tile.scrollWidth > tile.clientWidth + 1
        );
      });
    });
    expect(overflow).toBe(false);
    await page.screenshot({ path: info.outputPath(`stock-dashboard-${width}.png`) });
  }
});

test('quality metric labels stay readable', async ({ page, baseURL }, info) => {
  await page.route('**/api/**', (route) => route.fulfill({ status: 503, json: {} }));
  await signInAs(page, 'ROLE_QUALITY_MANAGER', baseURL!);
  await page.route('**/api/dashboard/quality-manager/summary', (route) =>
    route.fulfill({
      json: {
        pendingQaReview: 1,
        totalValidationStudies: 1,
        qualityPassRate: 100,
        activeDefinitions: 1,
        validationStudiesLast30Days: 1,
      },
    }),
  );
  await page.goto('/dashboard');
  const strip = page.getByTestId('quality-stat-strip');
  await expect(strip.locator('.stat-label')).toHaveCount(5);
  for (const width of [390, 1024, 1440]) {
    await page.setViewportSize({ width, height: 900 });
    await page.evaluate(() => {
      const b = document.querySelector<HTMLElement>('.sidebar-backdrop');
      if (b && getComputedStyle(b).display !== 'none') b.click();
    });
    await strip.scrollIntoViewIfNeeded();
    const clipped = await strip.locator('.stat-label').evaluateAll((labels) =>
      labels.some((el) => {
        const label = el as HTMLElement;
        const style = getComputedStyle(label);
        return (
          label.scrollWidth > label.clientWidth + 1 ||
          label.scrollHeight > label.clientHeight + 1 ||
          style.textOverflow === 'ellipsis'
        );
      }),
    );
    expect(clipped).toBe(false);
    await page.screenshot({ path: info.outputPath(`quality-dashboard-${width}.png`) });
  }
});
