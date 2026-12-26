import type { Page } from '@playwright/test';

import { test, expect } from './fixtures/test-fixtures';
import { signInAs, TEST_ID } from './helpers/role-session';
import { installLocalIconFonts } from './helpers/local-icon-fonts';
import { auditLayout, heightFor } from './helpers/layout-audit';
import fr from '../src/assets/i18n/fr.json';

test.use({ storageState: { cookies: [], origins: [] }, locale: 'fr-FR' });

const STORE = { id: TEST_ID, name: 'Pharmacie centrale', active: true };
const page1 = <T>(content: T[]) => ({
  content,
  totalElements: content.length,
  totalPages: 1,
  number: 0,
  size: 20,
  last: true,
});

/** The pharmacy's stores, its fills and its receipts, so both search boxes of the checkout are shown. */
async function seedCheckout(page: Page, chargeAmount: number | null = 3600): Promise<void> {
  await page.route('**/api/pharmacy-registry**', (r) => r.fulfill({ json: page1([STORE]) }));
  const fill = {
    id: TEST_ID,
    status: 'COMPLETED',
    medicationName: 'Paracétamol 500 mg comprimé',
    patientId: TEST_ID,
    patientName: 'cdx Patient',
    quantityDispensed: 9,
    chargeAmount,
    paid: false,
  };
  await page.route('**/api/pharmacy/dispense/pharmacy/**', (r) =>
    r.fulfill({ json: { data: page1([fill]) } }),
  );
  await page.route(`**/api/pharmacy/dispense/${TEST_ID}`, (r) =>
    r.fulfill({ json: { data: fill } }),
  );
  await page.route('**/api/pharmacy/payments/pharmacy/**', (r) =>
    r.fulfill({
      json: {
        data: page1([
          {
            id: TEST_ID,
            dispenseId: TEST_ID,
            amount: 3600,
            currency: 'XOF',
            paymentMethod: 'CASH',
            receiptNumber: 'CDX-PH-2026-000001',
            paidAt: '2026-12-01T09:00:00',
          },
        ]),
      },
    }),
  );
}

async function seedDispensing(page: Page): Promise<void> {
  await page.route('**/api/pharmacy-registry**', (r) => r.fulfill({ json: page1([STORE]) }));
  await page.route('**/api/pharmacy/dispense/settings', (r) =>
    r.fulfill({ json: { data: { readyForCollectionEnabled: false, queueClaimEnabled: false } } }),
  );
  await page.route('**/api/pharmacy/dispense/work-queue**', (r) =>
    r.fulfill({
      json: {
        data: page1([
          {
            id: TEST_ID,
            prescriptionId: TEST_ID,
            medicationName: 'Amoxicilline 500 mg gélule',
            dosage: '1 gélule',
            frequency: 'Toutes les 8 heures',
            quantity: 21,
            quantityUnit: 'gélule',
            status: 'SIGNED',
            patient: { id: TEST_ID, firstName: 'cdx', lastName: 'Patient', mrn: 'MRN-CDX-1' },
          },
        ]),
      },
    }),
  );
}

async function open(page: Page, baseURL: string, path: string): Promise<void> {
  await signInAs(page, 'ROLE_PHARMACIST', baseURL);
  await installLocalIconFonts(page);
  await page.goto(path, { waitUntil: 'domcontentloaded' });
  await expect(page.locator('h1:visible, h2:visible').first()).toBeVisible();
  await page.evaluate(() => document.fonts.ready.then(() => undefined));
}

/** The clipped placeholders and hints of the page, as the layout audit measures them. */
async function clippedHints(page: Page): Promise<string[]> {
  const found = await auditLayout(page);
  return found.filter((f) => f.kind === 'clipped-hint').map((f) => `${f.selector} — ${f.detail}`);
}

/**
 * QA R110-03: the search boxes of dispensing and checkout showed their placeholder cut at 390 px. Each is read
 * whole at 390, 768 and 1280 px, in French, English and Spanish (the audit measures the text 6 % wider, for a
 * phone's fallback font).
 */
for (const lang of ['fr', 'en', 'es']) {
  for (const width of [390, 768, 1280]) {
    test(`R110-03: the dispensing queue search reads whole at ${width} px (${lang})`, async ({
      page,
      baseURL,
    }) => {
      await page.setViewportSize({ width, height: heightFor(width) });
      await page.addInitScript((l) => localStorage.setItem('lang', l), lang);
      await seedDispensing(page);
      await open(page, baseURL!, '/pharmacy/dispensing');
      await expect(page.locator('#queueSearch')).toBeVisible();
      expect(await clippedHints(page)).toEqual([]);
    });

    test(`R110-03: the checkout searches read whole at ${width} px (${lang})`, async ({
      page,
      baseURL,
    }) => {
      await page.setViewportSize({ width, height: heightFor(width) });
      await page.addInitScript((l) => localStorage.setItem('lang', l), lang);
      await seedCheckout(page);
      await open(page, baseURL!, '/pharmacy/checkout');
      await expect(page.locator('#dispenseSearch')).toBeVisible();
      await expect(page.locator('#historySearch')).toBeVisible();
      expect(await clippedHints(page)).toEqual([]);
    });
  }
}

test('R110-02: a priced fill is paid at its amount, shown as text: no box takes "1e" and ignores it', async ({
  page,
  baseURL,
}) => {
  await seedCheckout(page, 3600);
  await open(page, baseURL!, '/pharmacy/checkout');
  await page.locator('#dispenseId').selectOption(TEST_ID);
  const amount = page.locator('#amount');
  await expect(amount).toBeVisible();
  await expect(amount).toHaveJSProperty('tagName', 'OUTPUT');
  await expect(amount).toContainText('3');
  await expect(page.locator('input[type="number"]#amount')).toHaveCount(0);
});

test('R110-01: "37" then "e" typed key by key stays in Température, and nothing is saved without it', async ({
  page,
  baseURL,
}) => {
  await signInAs(page, 'ROLE_NURSE', baseURL!);
  await installLocalIconFonts(page);
  await page.route('**/api/nurse/vitals/due?**', (r) =>
    r.fulfill({
      json: [
        {
          id: TEST_ID,
          patientId: TEST_ID,
          patientName: 'cdx Patient',
          type: 'VITAL_SIGNS',
          dueTime: '2026-11-24T08:00:00',
          overdue: false,
        },
      ],
    }),
  );
  let writes = 0;
  page.on('request', (request) => {
    if (request.method() === 'POST' && request.url().includes('/vitals')) writes++;
  });
  await page.goto('/nurse-station');
  await page.locator('.action-record').first().click();
  const temperature = page.locator('#vf-temp');
  await page.locator('#vf-hr').fill('80');
  await temperature.click();
  await page.keyboard.type('37e', { delay: 30 });
  // The text is still in the field (the browser reports it as not a number); it was wiped before.
  expect(await temperature.evaluate((el: HTMLInputElement) => el.validity.badInput)).toBe(true);
  await page.locator('[data-testid="vitals-save"]').click();
  await expect(page.locator('#vf-temp-invalid-msg')).toHaveText(fr.COMMON.NUMBER_INVALID);
  expect(await temperature.evaluate((el: HTMLInputElement) => el.validity.badInput)).toBe(true);
  expect(writes).toBe(0);
});
