import { expect, test, type Page, type TestInfo } from '@playwright/test';
import { signInAs, TEST_ID } from './helpers/role-session';

const pageOf = (content: object[]) => ({
  content,
  totalPages: 1,
  totalElements: content.length,
  number: 0,
  last: true,
});

async function guardApi(page: Page): Promise<string[]> {
  const writes: string[] = [];
  // Registered last, so every API call is inspected before any fixture handles it.
  await page.route('**/api/**', (route) => {
    const request = route.request();
    if (request.method() === 'POST' && new URL(request.url()).pathname === '/api/auth/ws-ticket') {
      return route.fulfill({ status: 503, json: {} });
    }
    const mockSessionRestore =
      request.method() === 'POST' &&
      new URL(request.url()).pathname === '/api/auth/token/refresh' &&
      request.headers()['x-session-restore'] === '1';
    if (request.method() !== 'GET' && !mockSessionRestore) {
      writes.push(`${route.request().method()} ${new URL(route.request().url()).pathname}`);
      return route.abort('blockedbyclient');
    }
    return route.fallback();
  });
  return writes;
}

async function captureWidths(
  page: Page,
  info: TestInfo,
  name: string,
  selector: string,
): Promise<void> {
  for (const width of [390, 1024, 1440]) {
    await page.setViewportSize({ width, height: 900 });
    const backdrop = page.locator('.sidebar-backdrop');
    if (await backdrop.isVisible()) await backdrop.click({ position: { x: width - 10, y: 100 } });
    if (width <= 768) await expect(page.locator('.sidebar')).toBeHidden();
    const item = page.locator(selector);
    await item.evaluate((el) => el.scrollIntoView({ block: 'center', inline: 'nearest' }));
    await expect(item).toBeVisible();
    await expect
      .poll(() =>
        item.evaluate((el) => {
          const rect = el.getBoundingClientRect();
          const x = rect.left + rect.width / 2;
          const y = rect.top + rect.height / 2;
          const top = document.elementFromPoint(x, y);
          return (
            rect.left >= 0 &&
            rect.right <= innerWidth &&
            y > 0 &&
            y < innerHeight &&
            !!top &&
            el.contains(top)
          );
        }),
      )
      .toBe(true);
    expect(await item.evaluate((el) => el.scrollWidth <= el.clientWidth + 1)).toBe(true);
    await page.screenshot({ path: info.outputPath(`${name}-${width}.png`) });
  }
}

test('deferred fill quantity and amount stay distinct at supported widths', async ({
  page,
  baseURL,
}, info) => {
  await page.route('**/api/**', (route) => route.abort('blockedbyclient'));
  await signInAs(page, 'ROLE_ACCOUNTANT', baseURL!);
  await page.route('**/api/pharmacy/reconciliation/pharmacies', (route) =>
    route.fulfill({
      json: { data: [{ pharmacyId: TEST_ID, pharmacyName: 'Synthetic pharmacy' }] },
    }),
  );
  await page.route('**/api/pharmacy/refunds?**', (route) => route.fulfill({ json: { data: [] } }));
  await page.route('**/api/pharmacy/reconciliation?**', (route) =>
    route.fulfill({
      json: {
        data: {
          pharmacyId: TEST_ID,
          date: '2026-12-12',
          generatedAt: '2026-12-12T09:00:00',
          money: {
            salesCount: 0,
            salesTotal: 0,
            salesByMethod: {},
            dispensePaymentsCount: 0,
            dispensePaymentsTotal: 0,
            dispensePaymentsByMethod: {},
            refundsCount: 0,
            refundsPaid: 0,
            netCollected: 0,
            dispenseCharges: 337,
            deferredTotal: 337,
            unpaidTotal: 337,
          },
          stock: [],
          differences: [],
          controlled: [],
          deferred: [
            {
              dispenseId: 'synthetic-fill',
              medicationName: 'Synthetic medicine',
              quantity: 18,
              due: 337,
              kind: 'URGENCY_OVERRIDE',
              reviewed: false,
            },
          ],
        },
      },
    }),
  );
  const writes = await guardApi(page);
  await page.goto('/pharmacy/reconciliation');
  const row = page.locator('[data-testid="recon-deferred"] li');
  await expect(row).toHaveCount(1);
  await expect(row.locator('[data-testid="recon-deferred-quantity"]')).toContainText('18');
  await expect(row.locator('.recon-amount')).toContainText('337');
  const separator = await row.evaluate((el) => {
    const quantity = el.querySelector('[data-testid="recon-deferred-quantity"]');
    const amount = el.querySelector('.recon-amount');
    if (!quantity || !amount) return '';
    const range = document.createRange();
    range.setStartAfter(quantity);
    range.setEndBefore(amount);
    return range.toString();
  });
  expect(separator).toContain('\u00b7');
  await captureWidths(page, info, 'reconciliation', '[data-testid="recon-deferred"] li');
  expect(writes).toEqual([]);
});

test('a reopened receipt displays a deduplicated medication label at supported widths', async ({
  page,
  baseURL,
}, info) => {
  await page.route('**/api/**', (route) => route.abort('blockedbyclient'));
  await signInAs(page, 'ROLE_PHARMACIST', baseURL!);
  const payment = {
    id: 'synthetic-payment',
    receiptNumber: 'SYN-001',
    dispenseId: 'synthetic-fill',
    patientId: TEST_ID,
    hospitalId: TEST_ID,
    paymentMethod: 'CASH',
    amount: 337,
    currency: 'XOF',
    status: 'POSTED',
    createdAt: '2026-12-12T09:00:00',
    receipt: {
      medicationName: 'Synthetic medicine 500 mg tablet 500 mg Tablet',
      patientName: 'Synthetic patient',
      quantity: 18,
      unit: 'tablet',
      lineTotal: 337,
      duplicate: true,
    },
  };
  await page.route('**/api/pharmacy-registry?**', (route) =>
    route.fulfill({ json: pageOf([{ id: TEST_ID, name: 'Synthetic pharmacy' }]) }),
  );
  await page.route('**/api/pharmacy/dispense/pharmacy/**', (route) =>
    route.fulfill({ json: { data: pageOf([]) } }),
  );
  await page.route('**/api/pharmacy/payments/pharmacy/**', (route) =>
    route.fulfill({ json: { data: pageOf([payment]) } }),
  );
  await page.route('**/api/pharmacy/payments/synthetic-payment', (route) =>
    route.fulfill({ json: { data: payment } }),
  );
  const writes = await guardApi(page);
  await page.goto('/pharmacy/checkout');
  await page.getByTestId('receipt-history-open').click();
  const medication = page.locator('.receipt-body dl dd').first();
  await expect(medication).toHaveText('Synthetic medicine 500 mg tablet');
  await captureWidths(page, info, 'receipt', '.receipt-body dl dd:first-of-type');
  expect(writes).toEqual([]);
});
