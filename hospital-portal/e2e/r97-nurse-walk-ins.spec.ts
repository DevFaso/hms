import { test, expect } from '@playwright/test';
import { signInAs, TEST_ID } from './helpers/role-session';

test('nurse sees the walk-in queue at supported widths', async ({ page, baseURL }, info) => {
  await page.route('**/api/**', (route) => route.fulfill({ status: 503, json: {} }));
  await signInAs(page, 'ROLE_NURSE', baseURL!);
  await page.route('**/api/appointments?**', (route) => route.fulfill({ json: [] }));
  await page.route('**/api/encounters?**', (route) => {
    const url = new URL(route.request().url());
    const rows =
      url.searchParams.get('status') === 'ARRIVED'
        ? [
            {
              id: 'walk-in',
              hospitalId: TEST_ID,
              patientName: 'cdx Patient',
              chiefComplaint: 'cdx',
              status: 'ARRIVED',
              encounterType: 'CONSULTATION',
              appointmentId: null,
            },
          ]
        : [];
    return route.fulfill({ json: { content: rows, totalPages: 1, number: 0 } });
  });
  await page.route('**/api/me/clinical-dashboard', (route) =>
    route.fulfill({ json: { data: { kpis: [], alerts: [], roomedPatients: [] } } }),
  );
  await page.goto('/dashboard');
  const queue = page.getByTestId('nurse-walk-ins');
  await expect(queue).toContainText('cdx Patient');
  for (const width of [390, 1024, 1440]) {
    await page.setViewportSize({ width, height: 900 });
    await page.evaluate(() => {
      const b = document.querySelector<HTMLElement>('.sidebar-backdrop');
      if (b && getComputedStyle(b).display !== 'none') b.click();
    });
    await queue.scrollIntoViewIfNeeded();
    await expect(queue).toBeVisible();
    expect(await queue.evaluate((el) => el.scrollWidth <= el.clientWidth + 1)).toBe(true);
    await page.screenshot({ path: info.outputPath(`nurse-walk-in-${width}.png`) });
  }
});
