import { expect } from '@playwright/test';
import { test } from './fixtures/test-fixtures';
import { signInAs, TEST_ID } from './helpers/role-session';

test('a scoped directory opens the record and its tabs in the same hospital', async ({
  page,
  baseURL,
}) => {
  await signInAs(page, 'ROLE_SUPER_ADMIN', baseURL!);
  const patient = {
    id: TEST_ID,
    firstName: 'Example',
    lastName: 'Patient',
    dateOfBirth: '1990-01-01',
    gender: 'FEMALE',
    hospitalId: TEST_ID,
    active: true,
  };
  await page.route(/\/api\/patients(?:\?.*)?$/, (route) => route.fulfill({ json: [patient] }));
  await page.route(new RegExp(`/api/patients/${TEST_ID}(?:\\?.*)?$`), (route) =>
    route.fulfill({ json: patient }),
  );
  const documentScopes: (string | undefined)[] = [];
  await page.route(new RegExp(`/api/patients/${TEST_ID}/documents(?:\\?.*)?$`), (route) => {
    documentScopes.push(route.request().headers()['x-hospital-id']);
    return route.fulfill({
      json: { content: [], totalElements: 0, totalPages: 0, number: 0, size: 25 },
    });
  });

  await page.goto(`/patients?hospitalId=${TEST_ID}`);
  await page.locator(`a[href^="/patients/${TEST_ID}"]`).click();
  await expect(page).toHaveURL(new RegExp(`/patients/${TEST_ID}\\?hospitalId=${TEST_ID}`));
  await page.getByTestId('documents-section-button').click();
  await expect.poll(() => documentScopes.length).toBeGreaterThan(0);
  expect(documentScopes.every((id) => id === TEST_ID)).toBe(true);
  await page.getByTestId('clinical-section-button').click();
  await page.getByTestId('vitals-tab-button').click();
  await expect(page.getByTestId('vitals-no-hospital')).toHaveCount(0);
  await page.getByTestId('nursing-notes-tab-button').click();
  await expect(page.locator('app-nursing-notes-panel')).toBeVisible();
  await page.getByTestId('care-section-button').click();
  await expect(page.getByTestId('care-section-button')).toHaveAttribute('aria-current', 'page');
});
