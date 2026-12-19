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
  // grammar, "37." — that way mid-typing. The dialog now leaves the model alone
  // while the field is unreadable (numberInputValue). The comma form « 37,5 »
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
