import { expect, test } from '@playwright/test';
import { signInAs, TEST_ID } from './helpers/role-session';

test.use({ storageState: { cookies: [], origins: [] }, locale: 'fr-FR' });

for (const width of [390, 1024, 1440]) {
  test(`colliding medicine options stay visible and individually selectable at ${width}px`, async ({
    page,
    baseURL,
  }, info) => {
    await page.setViewportSize({ width, height: 900 });
    // All API calls are synthetic, including any accidental write.
    await page.route('**/api/**', (route) => route.fulfill({ json: [] }));
    await signInAs(page, 'ROLE_DOCTOR', baseURL!);
    await page.route(/\/api\/patients(?:\?.*)?$/, (route) =>
      route.fulfill({
        json: [{ id: TEST_ID, firstName: 'Patient', lastName: 'Fictif', active: true }],
      }),
    );
    await page.route(`**/api/patients/${TEST_ID}/storyboard**`, (route) =>
      route.fulfill({
        json: {
          patient: { id: TEST_ID, fullName: 'Patient Fictif', bloodType: null },
          allergies: [],
          problems: [],
          hasHighSeverityAllergy: false,
          hasChronicProblem: false,
        },
      }),
    );
    await page.route('**/api/medication-catalog/search**', (route) =>
      route.fulfill({
        json: {
          content: [
            {
              id: 'ordinary',
              nameFr: 'Medicament fictif',
              genericName: 'Synthetic',
              dosage: '10 mg',
              form: 'TABLET',
              controlled: false,
            },
            {
              id: 'controlled',
              nameFr: 'Medicament fictif',
              genericName: 'Synthetic',
              dosage: '10 mg',
              form: 'TABLET',
              controlled: true,
            },
          ],
          totalElements: 2,
          totalPages: 1,
          number: 0,
          size: 15,
        },
      }),
    );
    await page.goto(`/prescriptions?new=1&patientId=${TEST_ID}`, { waitUntil: 'domcontentloaded' });
    const input = page.locator('#rx-medName');
    await expect(input).toBeVisible();
    await input.fill('Medicament');
    const first = page.getByTestId('rx-catalog-choice-ordinary');
    const second = page.getByTestId('rx-catalog-choice-controlled');
    await expect(first).toBeVisible();
    await expect(second).toBeVisible();
    for (const option of [first, second]) {
      await option.scrollIntoViewIfNeeded();
      const box = await option.boundingBox();
      expect(box).not.toBeNull();
      expect(box!.x).toBeGreaterThanOrEqual(-1);
      expect(box!.x + box!.width).toBeLessThanOrEqual(width + 1);
      const unobstructed = await option.evaluate((el) => {
        const rect = el.getBoundingClientRect();
        const hit = document.elementFromPoint(
          rect.left + rect.width / 2,
          rect.top + rect.height / 2,
        );
        return hit === el || (hit !== null && el.contains(hit));
      });
      expect(unobstructed).toBe(true);
    }
    await page.screenshot({ path: info.outputPath(`prescription-collisions-${width}.png`) });
    await second.click();
    await expect(page.getByTestId('rx-controlled-hint')).toBeVisible();
    await expect(page.locator('#rx-catalog-choices')).toHaveCount(0);
  });
}
