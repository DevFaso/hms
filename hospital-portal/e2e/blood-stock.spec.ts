import { mkdirSync } from 'node:fs';
import process from 'node:process';
import path from 'node:path';
import { test, expect } from './fixtures/test-fixtures';
import { installLocalIconFonts } from './helpers/local-icon-fonts';
import { signInAs, TEST_ID } from './helpers/role-session';

/**
 * The blood stock alert of the in-basket opens the blood bank on its stock: each product and group with its
 * usable units and the low-stock and expiry state of the alert, readable from a phone to a desktop.
 * Synthetic data only; every API answer is mocked.
 */
const LEVELS = [
  ['PACKED_RED_CELLS', 'O', 'NEGATIVE', 1, 0],
  ['PACKED_RED_CELLS', 'O', 'POSITIVE', 2, 1],
  ['PACKED_RED_CELLS', 'A', 'POSITIVE', 6, 1],
  ['FRESH_FROZEN_PLASMA', 'AB', 'NEGATIVE', 4, 0],
  ['PLATELETS', 'B', 'POSITIVE', 0, 0],
].map(([product, abo, rh, available, expiring]) => ({
  product,
  abo,
  rh,
  available,
  expiring,
  lowStock: (available as number) <= 2,
  nearExpiry: (expiring as number) > 0,
  minimumUnits: 2,
  expiryWarningDays: 7,
}));

const ALERT = {
  id: TEST_ID,
  itemType: 'TASK',
  priority: 'URGENT',
  status: 'UNREAD',
  title: 'Low blood stock: red cells O−',
  body: '1 usable unit, minimum 2.',
  referenceId: '00000000-0000-0000-0000-00000000b100',
  referenceType: 'BLOOD_STOCK_ALERT',
  encounterId: null,
  patientId: null,
  patientName: null,
  orderingProviderName: null,
  createdAt: '2026-12-16T09:00:00',
  readAt: null,
  acknowledgedAt: null,
};

async function mockBloodBank(page: import('@playwright/test').Page): Promise<void> {
  await page.route(/\/api\/in-basket(?:\?.*)?$/, (r) =>
    r.fulfill({ json: { content: [ALERT], totalElements: 1, totalPages: 1, number: 0, size: 20 } }),
  );
  await page.route('**/api/in-basket/summary**', (r) =>
    r.fulfill({
      json: { totalUnread: 1, resultUnread: 0, orderUnread: 0, messageUnread: 0, taskUnread: 1 },
    }),
  );
  await page.route('**/api/transfusions/stock-levels', (r) => r.fulfill({ json: LEVELS }));
  await page.route(/\/api\/transfusions\/units(?:\?.*)?$/, (r) => r.fulfill({ json: [] }));
  await page.route(/\/api\/transfusions\/requests(?:\?.*)?$/, (r) => r.fulfill({ json: [] }));
}

test.describe('blood stock', () => {
  test('the stock alert opens the blood bank on the stock and its low-stock state', async ({
    page,
    baseURL,
  }) => {
    await signInAs(page, 'ROLE_LAB_TECHNICIAN', baseURL!);
    await mockBloodBank(page);
    await page.goto('/in-basket');
    const open = page.getByTestId('in-basket-open-work').first();
    await expect(open).toBeVisible();
    await open.click();
    await expect(page).toHaveURL(/\/transfusions\?tab=units$/);
    const stock = page.getByTestId('blood-stock');
    await expect(stock).toBeVisible();
    const depleted = page.getByTestId('blood-stock-PACKED_RED_CELLS-O-NEGATIVE');
    await expect(depleted.getByTestId('stock-low')).toBeVisible();
    await expect(depleted.locator('.stock-available')).toHaveText('1');
    await expect(
      page.getByTestId('blood-stock-FRESH_FROZEN_PLASMA-AB-NEGATIVE').getByTestId('stock-ok'),
    ).toBeVisible();
  });

  for (const width of [390, 1440]) {
    test(`the stock reads within the page at ${width}px`, async ({ page, baseURL }, testInfo) => {
      await page.setViewportSize({ width, height: 900 });
      await signInAs(page, 'ROLE_LAB_TECHNICIAN', baseURL!);
      await installLocalIconFonts(page);
      await mockBloodBank(page);
      await page.goto('/transfusions?tab=units');
      const stock = page.getByTestId('blood-stock');
      await expect(stock).toBeVisible();
      await expect(stock.locator('tbody tr')).toHaveCount(LEVELS.length);
      const overflow = await page.evaluate(
        () => document.documentElement.scrollWidth - document.documentElement.clientWidth,
      );
      expect(overflow, 'no horizontal page scroll').toBeLessThanOrEqual(0);
      // Every state badge stays on its own line inside its cell, never clipped by the table.
      for (const badge of await stock.locator('.stock-badge').all()) {
        const clipped = await badge.evaluate((element) => {
          const cell = element.closest('.data-table') as HTMLElement;
          const box = element.getBoundingClientRect();
          const frame = cell.getBoundingClientRect();
          return (
            box.width < 1 || (cell.scrollWidth <= cell.clientWidth && box.right > frame.right + 1)
          );
        });
        expect(clipped).toBe(false);
      }
      const shot = await stock.screenshot();
      await testInfo.attach(`blood-stock-${width}`, { body: shot, contentType: 'image/png' });
      const dir = process.env['BLOOD_STOCK_SHOTS'];
      if (dir) {
        mkdirSync(dir, { recursive: true });
        await page.screenshot({ path: path.join(dir, `blood-stock-${width}.png`), fullPage: true });
      }
    });
  }
});
