import type { Page } from '@playwright/test';

import { test, expect } from './fixtures/test-fixtures';
import { installLocalIconFonts } from './helpers/local-icon-fonts';
import { signInAs } from './helpers/role-session';

/**
 * QA R109-05: the in-basket task « Nouveau-nés à enregistrer » opens the reception desk on its
 * newborns tab (`/reception?tab=newborns`). At 390 px that tab is the last of a strip that scrolls
 * sideways, below the summary cards: it was selected but out of sight. It is now scrolled into view
 * and focused, at a phone width and at a desktop one.
 */
const BIRTHS = [
  {
    deliveryRecordId: '00000000-0000-0000-0000-00000000d109',
    motherPatientId: '00000000-0000-0000-0000-00000000a109',
    motherName: 'Awa Fictive',
    birthDateTime: '2026-12-16T03:40:00',
    babiesToRegister: 2,
  },
];

async function openDesk(page: Page, baseURL: string, width: number) {
  await page.setViewportSize({ width, height: 800 });
  await signInAs(page, 'ROLE_RECEPTIONIST', baseURL);
  await installLocalIconFonts(page);
  await page.route('**/api/reception/newborn-registrations', (r) => r.fulfill({ json: BIRTHS }));
  await page.goto('/reception?tab=newborns', { waitUntil: 'domcontentloaded' });
}

for (const width of [390, 1280]) {
  test(`QA R109-05: the in-basket link shows and focuses the newborns tab at ${width} px`, async ({
    page,
    baseURL,
  }) => {
    await openDesk(page, baseURL!, width);
    const tab = page.getByTestId('tab-newborns');
    await expect(tab).toHaveAttribute('aria-pressed', 'true');
    await expect(tab).toBeFocused();
    await expect(tab).toBeInViewport({ ratio: 1 });
    await expect(page.getByTestId('newborns-panel')).toContainText('Awa Fictive');
  });
}
