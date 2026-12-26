import { test, expect } from './fixtures/test-fixtures';
import { signInAs, TEST_ID } from './helpers/role-session';
import { installLocalIconFonts } from './helpers/local-icon-fonts';
import fr from '../src/assets/i18n/fr.json';

test.use({ storageState: { cookies: [], origins: [] }, locale: 'fr-FR' });

/**
 * Firefox and Safari accept any text in a number field, Chrome accepts "1e";
 * every engine then reports the field as empty. A reading typed that way was
 * dropped from the saved vital signs without a word. The field now says so as
 * soon as it is left, in every engine (shared/forms/number-entry.ts).
 */
test('a vital sign the browser cannot read as a number is marked when it is left, and Save sends nothing until it is corrected', async ({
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
  let sent: Record<string, unknown> | null = null;
  page.on('request', (request) => {
    if (request.method() === 'POST' && request.url().includes('/vitals')) writes++;
  });
  await page.route('**/patients/*/vitals', (r) => {
    if (r.request().method() !== 'POST') return r.fallback();
    sent = r.request().postDataJSON() as Record<string, unknown>;
    return r.fulfill({ json: {} });
  });
  await page.goto('/nurse-station');
  await page.locator('.action-record').first().click();
  const temperature = page.locator('#vf-temp');
  await expect(temperature).toBeVisible();
  // A slip of the keyboard: "e" is accepted by every engine (Firefox and
  // Safari accept any letter) and is not a number.
  await temperature.click();
  await page.keyboard.type('e');
  await expect(temperature).toHaveValue('');
  await page.keyboard.press('Tab');
  const message = page.locator('#vf-temp-invalid-msg');
  await expect(message).toHaveText(fr.COMMON.NUMBER_INVALID);
  await expect(message).toHaveAttribute('role', 'alert');
  await expect(temperature).toHaveAttribute('aria-invalid', 'true');
  await expect(temperature).toHaveAttribute('aria-describedby', /vf-temp-invalid-msg/);

  // A valid heart rate beside it: Save used to send the set without the
  // temperature, without a word. It is refused, the temperature still marked.
  await page.locator('#vf-hr').fill('80');
  const save = page.locator('[data-testid="vitals-save"]');
  await save.click();
  await expect(message).toHaveText(fr.COMMON.NUMBER_INVALID);
  await expect(temperature).toHaveAttribute('aria-invalid', 'true');
  await expect(temperature).toBeFocused();
  expect(writes).toBe(0);

  // Corrected with the keyboard, as a nurse does: the unreadable text is
  // erased key by key, then the reading typed, and the reading sent must be
  // exactly 37.5. In Playwright's WebKit, select-all then "37.5" (or "37,5")
  // left "5". The cause found (reproduced in Chromium with "37e", the Karma
  // spec beside the dialog): while the text is unreadable the field reads as
  // empty, the dialog's model followed, and its [value] binding wrote "" back
  // over the digits typed so far. WebKit reads "37," — and, by the HTML number
  // grammar, "37." — that way mid-typing. The dialog now fills the model from
  // the shared check's (numberInput), silent while the field is unreadable, so
  // nothing is written back over the text. The comma form « 37,5 »
  // the French message shows stays unreadable in WebKit's number field, so it
  // is not asserted here.
  await temperature.click();
  await page.keyboard.press('End');
  for (let i = 0; i < 4; i++) await page.keyboard.press('Backspace');
  await expect(temperature).toHaveValue('');
  await page.keyboard.type('37.5');
  await expect(temperature).toHaveValue('37.5');
  await expect(message).toHaveCount(0);
  await expect(temperature).not.toHaveAttribute('aria-invalid', 'true');
  expect(writes).toBe(0);

  // Only now does Save send, with both readings.
  await save.click();
  await expect.poll(() => writes).toBe(1);
  expect(sent).toMatchObject({ heartRateBpm: 80 });
  // Exactly the reading typed: never a part of it ("5") left by the correction.
  expect((sent as Record<string, unknown> | null)?.['temperatureCelsius']).toBe(37.5);
});

/**
 * PR #1728 review: a count typed as "1e" and redrawn empty by a tab switch keeps the line refused (its
 * count was never read). Deleting in the empty field changes no value, so no edit was seen and the Save
 * stayed refused with nothing left to correct; the Backspace shortcut that cleared it needed a hardware
 * key a soft keyboard or an assistive input may not send. The line's own "Ne pas compter" button leaves
 * it uncounted; leaving the field alone does not.
 */
test('a stock count redrawn empty after "1e" is left uncounted by its button, not by leaving the field', async ({
  page,
  baseURL,
}) => {
  await signInAs(page, 'ROLE_PHARMACIST', baseURL!);
  await installLocalIconFonts(page);
  const page1 = <T>(content: T[]) => ({
    content,
    totalElements: content.length,
    totalPages: 1,
    number: 0,
    size: 200,
    last: true,
  });
  await page.route('**/api/pharmacy/stock-counts/stores', (r) =>
    r.fulfill({ json: [{ pharmacyId: TEST_ID, pharmacyName: 'Pharmacie démo' }] }),
  );
  await page.route('**/api/pharmacy/stock-counts/balance-drift**', (r) => r.fulfill({ json: [] }));
  await page.route(`**/api/pharmacy/inventory/items/pharmacy/${TEST_ID}**`, (r) =>
    r.fulfill({
      json: {
        data: page1([
          {
            id: 'i-1',
            pharmacyId: TEST_ID,
            medicationName: 'Métronidazole 250 mg',
            unit: 'comprimé',
            quantityOnHand: 80,
            stockRevision: 7,
            active: true,
          },
          {
            id: 'i-2',
            pharmacyId: TEST_ID,
            medicationName: 'Compresses',
            unit: 'paquet',
            quantityOnHand: 12,
            stockRevision: 2,
            active: true,
          },
        ]),
      },
    }),
  );
  await page.route(`**/api/pharmacy/inventory/lots/pharmacy/${TEST_ID}**`, (r) =>
    r.fulfill({
      json: {
        data: page1([
          {
            id: 'l-1',
            inventoryItemId: 'i-1',
            lotNumber: 'R81-A-1',
            expiryDate: '2027-06-30',
            remainingQuantity: 80,
            stockRevision: 3,
            productName: 'Métronidazole 250 mg',
          },
        ]),
      },
    }),
  );
  const recorded: Record<string, unknown>[] = [];
  await page.route('**/api/pharmacy/stock-counts?**', (r) => r.fulfill({ json: page1([]) }));
  await page.route(/\/api\/pharmacy\/stock-counts$/, (r) => {
    if (r.request().method() !== 'POST') return r.fallback();
    const body = r.request().postDataJSON() as Record<string, unknown>;
    recorded.push(body);
    return r.fulfill({
      json: {
        id: `c-${recorded.length}`,
        inventoryItemId: body['inventoryItemId'],
        stockLotId: body['stockLotId'] ?? null,
        medicationName: 'Compresses',
        lotNumber: null,
        unit: 'paquet',
        bookQuantity: 12,
        countedQuantity: body['countedQuantity'],
        variance: 0,
        reason: 'Inventaire mensuel',
        recordedByName: 'cdx Pharmacien',
        recordedAt: '2026-12-01T08:00:00',
        status: 'PENDING',
        ownCount: true,
        controlled: false,
      },
    });
  });

  await page.goto('/pharmacy/stock-count');
  await page.locator('[data-testid="tab-sheet"]').click();
  await page.locator('#countReason').fill('Inventaire mensuel');
  await page.locator('[data-testid="count-start-submit"]').click();
  const lotField = page.locator('#counted-lot-l-1');
  await expect(lotField).toBeVisible();
  await lotField.click();
  await page.keyboard.type('1e');
  await page.keyboard.press('Tab');
  await page.locator('#counted-item-i-2').fill('12');

  // To the recorded counts and back: the sheet is drawn again, the lot's field empty.
  await page.locator('[data-testid="tab-counts"]').click();
  await page.locator('[data-testid="tab-sheet"]').click();
  await expect(lotField).toHaveValue('');
  const save = page.locator('[data-testid="sheet-save"]');
  await save.click();
  await expect(lotField).toHaveAttribute('aria-invalid', 'true');
  await expect(page.locator('#counted-lot-l-1-invalid-msg')).toHaveText(fr.COMMON.NUMBER_INVALID);
  expect(recorded).toHaveLength(0);

  // Leaving the field alone does not clear it: Save is still refused.
  await page.keyboard.press('Tab');
  await save.click();
  await expect(lotField).toHaveAttribute('aria-invalid', 'true');
  expect(recorded).toHaveLength(0);

  // "Ne pas compter", no key typed in the field: the lot is left uncounted on purpose, and the other
  // count is recorded.
  const leave = page.locator('[data-testid="leave-uncounted-counted-lot-l-1"]');
  await expect(leave).toHaveText(fr.STOCK_COUNT.SHEET.LEAVE_UNCOUNTED);
  await leave.click();
  await expect(leave).toHaveCount(0);
  await expect(lotField).not.toHaveAttribute('aria-invalid', 'true');
  await expect(page.locator('#counted-lot-l-1-invalid-msg')).toHaveCount(0);
  await save.click();
  await expect.poll(() => recorded.length).toBe(1);
  expect(recorded[0]).toMatchObject({ inventoryItemId: 'i-2', countedQuantity: 12 });
});

/**
 * PR #1728 review: "37x" is not refused in every engine, because not every engine keeps it. Chromium drops
 * any letter but "e" as it is typed: the field holds 37, a number, and that is what Save sends. Firefox
 * keeps "37x" as text it cannot read: the field is refused and nothing is sent. (WebKit keeps it too; its
 * case is the "37e" and "37," of the tests above.)
 */
test('a temperature typed "37x" at 1440px: Chromium reads 37, Firefox keeps text it cannot read as a number and refuses it', async ({
  page,
  baseURL,
  browserName,
}) => {
  test.skip(browserName === 'webkit', 'WebKit is covered by the "37e" / "37," cases above');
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
  let sent: Record<string, unknown> | null = null;
  let writes = 0;
  await page.route('**/patients/*/vitals', (r) => {
    if (r.request().method() !== 'POST') return r.fallback();
    writes++;
    sent = r.request().postDataJSON() as Record<string, unknown>;
    return r.fulfill({ json: {} });
  });
  await page.goto('/nurse-station');
  await page.locator('.action-record').first().click();
  const temperature = page.locator('#vf-temp');
  await temperature.click();
  await page.keyboard.type('37x', { delay: 30 });
  const save = page.locator('[data-testid="vitals-save"]');
  if (browserName === 'chromium') {
    await expect(temperature).toHaveValue('37');
    expect(await temperature.evaluate((el: HTMLInputElement) => el.validity.badInput)).toBe(false);
    await save.click();
    await expect.poll(() => writes).toBe(1);
    expect((sent as Record<string, unknown> | null)?.['temperatureCelsius']).toBe(37);
    return;
  }
  expect(await temperature.evaluate((el: HTMLInputElement) => el.validity.badInput)).toBe(true);
  await save.click();
  await expect(page.locator('#vf-temp-invalid-msg')).toHaveText(fr.COMMON.NUMBER_INVALID);
  expect(await temperature.evaluate((el: HTMLInputElement) => el.validity.badInput)).toBe(true);
  expect(writes).toBe(0);
});
