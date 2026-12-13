import { expect, test } from '@playwright/test';
import { signInAs, TEST_ID } from './helpers/role-session';

test.use({ storageState: { cookies: [], origins: [] }, locale: 'fr-FR' });

test('admission date and scoped bed picker fit at phone, tablet and desktop widths', async ({
  page,
  baseURL,
}, info) => {
  const bedScopes: string[] = [];
  await page.route('**/api/**', (route) => route.fulfill({ json: [] }));
  await signInAs(page, 'ROLE_DOCTOR', baseURL!);
  await page.route('**/api/me/hospital', (route) =>
    route.fulfill({
      json: {
        id: TEST_ID,
        name: 'Fictional hospital',
        timeZone: 'Africa/Ouagadougou',
        capabilities: { clinicalWrite: true },
      },
    }),
  );
  await page.route('**/api/patients/term-search**', (route) =>
    route.fulfill({ json: [{ id: 'patient-test', firstName: 'Patient', lastName: 'Fictif' }] }),
  );
  await page.route('**/api/beds/available**', (route) => {
    bedScopes.push(route.request().headers()['x-hospital-id'] ?? '');
    return route.fulfill({ json: [{ id: 'bed-test', label: 'Salle fictive / lit 1' }] });
  });
  await page.goto('/admissions');
  await page
    .getByRole('button', { name: /nouvelle admission/i })
    .first()
    .click();
  const dialog = page.getByRole('dialog');
  const date = dialog.locator('#adm-dateTime');
  await expect(date).not.toHaveValue('');
  await dialog.locator('#adm-patientSearch').fill('Patient');
  await dialog
    .getByRole('option', { name: /Patient Fictif/i })
    .first()
    .click();
  const bed = dialog.locator('#adm-roomBed');
  await expect(bed.locator('option[value="bed-test"]')).toHaveCount(1);
  expect(bedScopes.at(-1)).toBe(TEST_ID);
  await bed.selectOption('bed-test');
  for (const width of [390, 1024, 1440]) {
    await page.setViewportSize({ width, height: 900 });
    for (const control of [date, bed]) {
      await control.scrollIntoViewIfNeeded();
      const bounds = await control.boundingBox();
      expect(bounds).not.toBeNull();
      expect(bounds!.x).toBeGreaterThanOrEqual(-1);
      expect(bounds!.x + bounds!.width).toBeLessThanOrEqual(width + 1);
      expect(bounds!.width).toBeGreaterThan(0);
    }
    await page.screenshot({ path: info.outputPath(`admission-picker-${width}.png`) });
  }
});
