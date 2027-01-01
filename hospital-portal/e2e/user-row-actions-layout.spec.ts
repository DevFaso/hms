import fs from 'node:fs';
import path from 'node:path';
import { test, expect } from './fixtures/test-fixtures';
import type { Locator, Page } from '@playwright/test';
import { signInAs, TEST_ID } from './helpers/role-session';
import { installLocalIconFonts } from './helpers/local-icon-fonts';
import { suiteWidths } from './helpers/suite-widths';

/**
 * The row actions of « Gestion des utilisateurs »: every action sits on one line, at the same place in
 * every row, and a row's menu opens above the table. It was a `<details>` whose opened action the next
 * rows covered, with several open at once and nothing to close them. This fails when an open menu is
 * covered by another element, leaves the window, or when more than one is open.
 */
const HOSPITAL = 'Centre Hospitalier Wend-Panga';

function user(n: number, overrides: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    id: `00000000-0000-0000-0000-0000000001${n.toString().padStart(2, '0')}`,
    username: `agent.${n}`,
    email: `agent.${n}@example.invalid`,
    firstName: 'Agent',
    lastName: `Fictif ${n}`,
    active: true,
    accessActive: true,
    deleted: false,
    roleName: 'ROLE_NURSE',
    roleCount: 1,
    manageable: true,
    impersonationEligible: n % 2 === 0,
    ...overrides,
  };
}

/** Rows with every mix of actions: all of them, no impersonation, none, restore only, several accesses. */
const USERS = [
  user(1),
  user(2),
  user(3, { manageable: false }),
  user(4, { deleted: true }),
  user(5, {
    accessActive: false,
    reactivationOptions: [
      { assignmentId: `${TEST_ID.slice(0, -2)}a1`, hospitalName: HOSPITAL, roleCode: 'ROLE_NURSE' },
      {
        assignmentId: `${TEST_ID.slice(0, -2)}a2`,
        hospitalName: 'Clinique fictive de la Paix et de la Solidarité',
        roleCode: 'ROLE_LAB_SCIENTIST',
      },
    ],
  }),
  user(6, { id: TEST_ID }),
  ...[7, 8, 9, 10, 11, 12].map((n) => user(n)),
];

const TRIGGER = '[data-testid^="user-actions-"]';
const OPEN_MENU = '.cdk-overlay-container [role="menu"]';
const SHOTS = process.env['USER_ACTIONS_SHOTS'];

async function openUsers(page: Page, baseURL: string, width: number, lang: string): Promise<void> {
  await page.setViewportSize({ width, height: 800 });
  await page.addInitScript((value) => localStorage.setItem('lang', value), lang);
  await signInAs(page, 'ROLE_SUPER_ADMIN', baseURL);
  await installLocalIconFonts(page);
  await page.route('**/api/users**', (route) =>
    route.fulfill({
      json: {
        content: USERS,
        totalElements: USERS.length,
        totalPages: 1,
        number: 0,
        size: 20,
        first: true,
        last: true,
      },
    }),
  );
  await page.goto('/users');
  await expect(page.locator(TRIGGER)).toHaveCount(9);
  await page.evaluate(() => document.fonts.ready);
}

/**
 * The one open menu is whole: inside the window, and at the centre and the four corners of each of its
 * items the topmost element is that item — nothing drawn over it.
 */
async function expectMenuUncovered(page: Page, what: string): Promise<void> {
  const menu = page.locator(OPEN_MENU);
  await expect(menu, `${what}: exactly one menu is open`).toHaveCount(1);
  await expect(menu).toBeVisible();
  await expect(
    page.locator('[aria-haspopup="menu"][aria-expanded="true"]'),
    `${what}: one button says its menu is open`,
  ).toHaveCount(1);
  const problems = await menu.evaluate((element) => {
    const found: string[] = [];
    const box = element.getBoundingClientRect();
    if (box.left < 0 || box.top < 0 || box.right > innerWidth || box.bottom > innerHeight)
      found.push(
        `menu outside the window: ${Math.round(box.left)},${Math.round(box.top)} → ${Math.round(box.right)},${Math.round(box.bottom)} in ${innerWidth}×${innerHeight}`,
      );
    const items = [...element.querySelectorAll<HTMLElement>('[role="menuitem"]')];
    if (!items.length) found.push('menu without items');
    for (const item of items) {
      const r = item.getBoundingClientRect();
      if (item.scrollWidth > item.clientWidth + 1) found.push('label cut inside its item');
      const points = [
        [r.left + r.width / 2, r.top + r.height / 2],
        [r.left + 3, r.top + 3],
        [r.right - 3, r.top + 3],
        [r.left + 3, r.bottom - 3],
        [r.right - 3, r.bottom - 3],
      ];
      for (const [x, y] of points) {
        const top = document.elementFromPoint(x, y);
        if (!top || !item.contains(top))
          found.push(
            `item covered at ${Math.round(x)},${Math.round(y)} by ${top ? top.tagName.toLowerCase() + '.' + top.className : 'nothing'}`,
          );
      }
    }
    return found;
  });
  expect(problems, what).toEqual([]);
}

/** Each row's actions on one line, and the same action at the same place from row to row. */
async function expectAligned(page: Page): Promise<void> {
  const problems = await page.evaluate(() => {
    const found: string[] = [];
    const columns = new Map<string, number>();
    const kinds = ['edit', 'delete', 'more', 'reactivate', 'impersonate'];
    document.querySelectorAll('.action-group').forEach((group, row) => {
      const groupLeft = group.getBoundingClientRect().left;
      const controls = [...group.querySelectorAll<HTMLElement>(':scope > .action-link')];
      const centres = controls.map((c) => {
        const r = c.getBoundingClientRect();
        return r.top + r.height / 2;
      });
      if (centres.some((c) => Math.abs(c - centres[0]) > 1))
        found.push(
          `row ${row + 1}: actions not on one line (${centres.map(Math.round).join(', ')})`,
        );
      for (const control of controls) {
        const kind = kinds.find((k) => control.classList.contains(k));
        if (!kind) continue;
        const offset = Math.round(control.getBoundingClientRect().left - groupLeft);
        const known = columns.get(kind);
        if (known === undefined) columns.set(kind, offset);
        else if (Math.abs(known - offset) > 1)
          found.push(`row ${row + 1}: « ${kind} » at ${offset}px, at ${known}px in an earlier row`);
      }
    });
    if (document.querySelector('.action-group details')) found.push('a <details> row menu is back');
    return found;
  });
  expect(problems, 'row actions are aligned').toEqual([]);
}

async function capture(page: Page, name: string, attach: (file: string) => Promise<void>) {
  const file = test.info().outputPath(`${name}.png`);
  await page.screenshot({ path: file });
  await attach(file);
  if (SHOTS) {
    fs.mkdirSync(SHOTS, { recursive: true });
    fs.copyFileSync(file, path.join(SHOTS, `${name}.png`));
  }
}

async function openMenuOf(trigger: Locator): Promise<void> {
  await trigger.scrollIntoViewIfNeeded();
  await trigger.click();
  await expect(trigger).toHaveAttribute('aria-expanded', 'true');
}

const CASES = [
  ...suiteWidths([390, 1024, 1440]).map((width) => ({ width, lang: 'fr' })),
  { width: 390, lang: 'en' },
  { width: 390, lang: 'es' },
];

for (const { width, lang } of CASES) {
  test(`user row actions stay aligned and their menu opens above the table at ${width}px (${lang})`, async ({
    page,
    baseURL,
  }, info) => {
    await openUsers(page, baseURL!, width, lang);
    const attach = (file: string): Promise<void> =>
      info.attach(path.basename(file, '.png'), { path: file, contentType: 'image/png' });
    const triggers = page.locator(TRIGGER);
    const menus = page.locator(OPEN_MENU);

    await expectAligned(page);
    await expect(triggers.first()).toHaveAttribute('aria-haspopup', 'menu');
    await expect(triggers.first()).toHaveAttribute('aria-expanded', 'false');
    await capture(page, `after-closed-${width}-${lang}`, attach);

    // First, middle and last rows: the menu of the last row has no room under it. Each one is
    // opened while the previous is still open, which closes it: never two at once.
    for (const index of [0, 4, 8]) {
      await openMenuOf(triggers.nth(index));
      await expectMenuUncovered(page, `menu of trigger ${index + 1}`);
      if (index === 0) await capture(page, `after-open-first-${width}-${lang}`, attach);
      if (index === 8) await capture(page, `after-open-last-${width}-${lang}`, attach);
    }

    // The menu with several hospitals to choose from is the same kind of menu.
    const recovery = page.getByTestId('user-recovery-options');
    await openMenuOf(recovery);
    await expectMenuUncovered(page, 'reactivation menu');
    await expect(menus.locator('a[role="menuitem"]')).toHaveCount(2);
    await capture(page, `after-open-reactivation-${width}-${lang}`, attach);

    // Escape closes it and gives the focus back to its button.
    await page.keyboard.press('Escape');
    await expect(menus).toHaveCount(0);
    await expect(recovery).toBeFocused();
    await expect(recovery).toHaveAttribute('aria-expanded', 'false');

    // A click elsewhere closes it.
    await openMenuOf(triggers.nth(1));
    await page.locator('h1').first().click();
    await expect(menus).toHaveCount(0);
    await expect(triggers.nth(1)).toHaveAttribute('aria-expanded', 'false');

    // By keyboard: Enter opens it on its first item, the arrows stay inside, Escape comes back.
    await triggers.nth(1).focus();
    await page.keyboard.press('Enter');
    await expect(menus).toHaveCount(1);
    await expect(menus.locator('[role="menuitem"]').first()).toBeFocused();
    await page.keyboard.press('ArrowDown');
    await expect(menus.locator('[role="menuitem"]').first()).toBeFocused();
    await page.keyboard.press('Escape');
    await expect(menus).toHaveCount(0);
    await expect(triggers.nth(1)).toBeFocused();

    // Choosing the action closes the menu and opens its dialog.
    await page.keyboard.press('Enter');
    await expect(menus).toHaveCount(1);
    await page.keyboard.press('Enter');
    await expect(page.getByTestId('mfa-reset-dialog')).toBeVisible();
    await expect(menus).toHaveCount(0);
    // Closing the dialog gives the keyboard back to the row's button, not to the top of the page.
    await page.keyboard.press('Escape');
    await expect(page.getByTestId('mfa-reset-dialog')).toHaveCount(0);
    await expect(triggers.nth(1)).toBeFocused();

    expect(
      await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1),
      'the page does not scroll sideways',
    ).toBe(true);
  });
}
