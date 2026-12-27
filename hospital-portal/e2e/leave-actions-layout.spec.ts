import { test, expect } from './fixtures/test-fixtures';
import type { Locator, Page } from '@playwright/test';
import { signInAs, TEST_ID } from './helpers/role-session';
import { installLocalIconFonts } from './helpers/local-icon-fonts';
import { suiteWidths } from './helpers/suite-widths';

/**
 * The leave requests of the planning page: each request's actions, the request form and the confirmation
 * of a decision stay inside their card or dialog, and the page never scrolls sideways, on a phone and on a
 * desktop. Long names, departments and notes are the ones that pushed a card's right column off screen.
 */
const LONG_NOTE =
  'Certificat médical reçu le jour même ; remplacement organisé avec le service de médecine interne pour toute la période.';

function leave(id: string, overrides: Record<string, unknown>): Record<string, unknown> {
  return {
    id,
    staffId: TEST_ID,
    staffName: 'Ouédraogo-Sawadogo Wendkouni Marie-Bernadette',
    staffRole: 'NURSE',
    hospitalId: TEST_ID,
    hospitalName: 'Centre Hospitalier Wend-Panga',
    departmentName: 'Gynécologie-obstétrique et néonatologie',
    leaveType: 'VACATION',
    status: 'PENDING',
    startDate: '2099-03-02',
    endDate: '2099-03-13',
    requiresCoverage: true,
    reason: 'Congé annuel planifié avec la surveillante du service depuis le mois de janvier.',
    requestedByUserId: TEST_ID,
    requestedByName: 'Layout Guard',
    createdAt: '2099-01-10T08:00:00',
    canDecide: false,
    canCancel: false,
    ...overrides,
  };
}

const LEAVES = [
  leave('00000000-0000-0000-0000-0000000000a1', { canDecide: true, canCancel: true }),
  leave('00000000-0000-0000-0000-0000000000a2', {
    status: 'APPROVED',
    leaveType: 'TRAINING',
    startTime: '08:00:00',
    endTime: '12:30:00',
    reviewedByName: 'Compaoré-Zongo Abdoul Rasmané',
    managerNote: LONG_NOTE,
    canCancel: true,
  }),
  leave('00000000-0000-0000-0000-0000000000a3', {
    status: 'REJECTED',
    leaveType: 'ABSENCE',
    reason: null,
    reviewedByName: 'Compaoré-Zongo Abdoul Rasmané',
  }),
];

async function openPlanning(page: Page, baseURL: string, width: number): Promise<void> {
  await page.setViewportSize({ width, height: 1000 });
  await signInAs(page, 'ROLE_HOSPITAL_ADMIN', baseURL);
  await installLocalIconFonts(page);
  await page.route('**/api/staff/scheduling/capabilities', (route) =>
    route.fulfill({ json: { canManageSchedules: true, canRequestLeave: true } }),
  );
  await page.route('**/api/staff/scheduling/shifts*', (route) => route.fulfill({ json: [] }));
  await page.route('**/api/staff/scheduling/leaves*', (route) => route.fulfill({ json: LEAVES }));
  await page.route('**/api/staff*', (route) =>
    route.request().url().includes('/staff/scheduling/')
      ? route.fallback()
      : route.fulfill({
          json: [
            {
              id: '00000000-0000-0000-0000-0000000000b1',
              name: 'Ouédraogo-Sawadogo Wendkouni Marie-Bernadette',
              hospitalId: TEST_ID,
              departmentName: 'Gynécologie-obstétrique et néonatologie',
              active: true,
            },
          ],
        }),
  );
  await page.goto('/scheduling');
  await page.locator('.tabs .tab').nth(1).click();
  await expect(page.locator('.leave-card')).toHaveCount(LEAVES.length);
}

/** Every `inner` element lies inside `outer`, to the pixel. */
async function expectInside(outer: Locator, inner: Locator, what: string): Promise<void> {
  const frame = await outer.boundingBox();
  expect(frame, `${what}: the container is rendered`).not.toBeNull();
  for (const el of await inner.all()) {
    if (!(await el.isVisible())) continue;
    const box = await el.boundingBox();
    expect(box, `${what}: the element is rendered`).not.toBeNull();
    expect(box!.x, `${what}: left edge`).toBeGreaterThanOrEqual(frame!.x - 0.5);
    expect(box!.x + box!.width, `${what}: right edge`).toBeLessThanOrEqual(
      frame!.x + frame!.width + 0.5,
    );
  }
}

async function expectNoSidewaysScroll(page: Page): Promise<void> {
  expect(
    await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1),
    'the page does not scroll sideways',
  ).toBe(true);
}

for (const width of suiteWidths([390, 1440])) {
  test(`leave requests keep their actions, form and confirmation in frame at ${width}px`, async ({
    page,
    baseURL,
  }, info) => {
    await openPlanning(page, baseURL!, width);
    const capture = async (name: string): Promise<void> => {
      const path = info.outputPath(`${name}-${width}.png`);
      await page.screenshot({ path, fullPage: true });
      await info.attach(`${name}-${width}`, { path, contentType: 'image/png' });
    };

    // The list: one row decides and cancels, one cancels, one offers nothing.
    await expect(page.getByTestId('leave-approve')).toHaveCount(1);
    await expect(page.getByTestId('leave-refuse')).toHaveCount(1);
    await expect(page.getByTestId('leave-cancel')).toHaveCount(2);
    for (const card of await page.locator('.leave-card').all()) {
      await expectInside(card, card.locator('button, .manager-note, .leave-dept'), 'leave card');
    }
    for (const action of await page.locator('.leave-action').all()) {
      const box = await action.boundingBox();
      // One line each (the house control height): a wrapped command would be taller.
      expect(box!.height).toBeLessThanOrEqual(44);
    }
    await expectInside(
      page.locator('.page-container'),
      page.getByTestId('leave-request-open'),
      'toolbar',
    );
    await expectNoSidewaysScroll(page);
    await capture('leave-list');

    // The confirmation of a decision.
    await page.getByTestId('leave-approve').click();
    const confirm = page.locator('dialog.modal-panel--confirm');
    await expect(confirm).toBeVisible();
    // The page behind is covered: no other request can be acted on meanwhile.
    await expect(page.locator('.modal-backdrop')).toHaveCount(1);
    await page.waitForTimeout(350);
    await expectInside(confirm, confirm.locator('button, input, p, h2'), 'confirmation');
    const confirmBox = await confirm.boundingBox();
    expect(confirmBox!.x).toBeGreaterThanOrEqual(0);
    expect(confirmBox!.x + confirmBox!.width).toBeLessThanOrEqual(width);
    await expectNoSidewaysScroll(page);
    await capture('leave-approve-confirm');
    await confirm.locator('.modal-footer .btn-ghost').click();
    await expect(confirm).toHaveCount(0);

    // Cancelling an approved leave says when its slots reopen.
    await page.getByTestId('leave-cancel').nth(1).click();
    await expect(confirm.locator('#leave-action-text')).toBeVisible();
    await page.waitForTimeout(350);
    // The commands of the confirmation are on screen, not under its lower edge.
    const commit = await page.getByTestId('leave-action-confirm').boundingBox();
    expect(commit!.y + commit!.height).toBeLessThanOrEqual(1000);
    await expectInside(confirm, confirm.locator('button, p, h2'), 'cancellation');
    await capture('leave-cancel-confirm');
    await confirm.locator('.modal-footer .btn-ghost').click();

    // The request form, with the hours of a part-day leave and the staff picker shown.
    await page.getByTestId('leave-request-open').click();
    const form = page.locator('dialog.modal-panel[aria-labelledby="leave-modal-title"]');
    await expect(form).toBeVisible();
    await form.locator('.leave-for input[type="radio"]').nth(1).check();
    // The switch answers the mouse on its track (the checkbox itself is visually hidden).
    await form.locator('.toggle-switch').first().click();
    await expect(form.locator('#leave-partDay')).toBeChecked();
    await expect(form.locator('#leave-endTime')).toBeVisible();
    await expectInside(
      form,
      form.locator('input:not([type="checkbox"]), select, button, label'),
      'request form',
    );
    for (const row of await form.locator('.leave-toggle-row').all()) {
      // What the switch does, then the switch, on one line.
      const text = await row.locator('.toggle-description').boundingBox();
      const toggle = await row.locator('.toggle-switch').boundingBox();
      expect(toggle!.x).toBeGreaterThanOrEqual(text!.x + text!.width - 1);
    }
    const clipped = await form.locator('select').evaluateAll((selects) =>
      selects.map((el) => {
        const style = getComputedStyle(el);
        const room =
          el.clientHeight - parseFloat(style.paddingTop) - parseFloat(style.paddingBottom);
        return { id: el.id, room, line: parseFloat(style.fontSize) * 1.2 };
      }),
    );
    for (const select of clipped) {
      expect(select.room, `#${select.id} shows its text whole`).toBeGreaterThanOrEqual(select.line);
    }
    await expectNoSidewaysScroll(page);
    await capture('leave-request-form');
  });
}
