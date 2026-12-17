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
test('a vital sign the browser cannot read as a number is marked when it is left', async ({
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

  await temperature.click();
  await page.keyboard.press('ControlOrMeta+a');
  await page.keyboard.type('37,5');
  await expect(temperature).toHaveValue('37.5');
  await expect(message).toHaveCount(0);
  await expect(temperature).not.toHaveAttribute('aria-invalid', 'true');
  expect(writes).toBe(0);
});
