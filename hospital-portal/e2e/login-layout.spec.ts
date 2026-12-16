import AxeBuilder from '@axe-core/playwright';
import type { Page } from '@playwright/test';

import { test, expect } from './fixtures/test-fixtures';
import { installLocalIconFonts } from './helpers/local-icon-fonts';

/**
 * The sign-in page on a phone (Lows on #1632 / #1640). Each check measures the
 * whole page, so a new field, link or button is held to the same rule:
 *
 *  - the brand panel, its store badges and the support line stay visible under
 *    the form at phone width (they used to be display: none at 860 px and less);
 *  - every placeholder fits its field at 360 px, in each language;
 *  - every control is a 44 px tap target (the login page's minimum, D3850);
 *  - the French legal footer stays on one line at 390 px;
 *  - no control's accessible name leaves out its visible text (WCAG 2.5.3).
 */

test.use({ storageState: { cookies: [], origins: [] } });

const LANGS = ['fr', 'en', 'es'] as const;

/**
 * `ready` is the field the test waits for: `#username` on the sign-in form, `#bs-firstName`
 * on the first-setup form, which replaces the sign-in form (no `#username`) as soon as
 * the bootstrap status answers.
 */
async function openLogin(
  page: Page,
  lang: string,
  width: number,
  ready = '#username',
): Promise<void> {
  await page.setViewportSize({ width, height: 900 });
  await page.addInitScript((l) => localStorage.setItem('lang', l), lang);
  await installLocalIconFonts(page);
  await page.goto('/login');
  await expect(page.locator(ready)).toBeVisible();
  await page.evaluate(() => document.fonts.ready.then(() => undefined));
}

/** Visible inputs whose placeholder is wider than the room the field leaves for text. */
function cutPlaceholders(page: Page): Promise<string[]> {
  return page.evaluate(() => {
    const canvas = document.createElement('canvas').getContext('2d')!;
    return Array.from(document.querySelectorAll<HTMLInputElement>('input[placeholder]'))
      .filter((input) => input.getClientRects().length > 0 && input.placeholder)
      .flatMap((input) => {
        const style = getComputedStyle(input);
        canvas.font = `${style.fontStyle} ${style.fontWeight} ${style.fontSize} ${style.fontFamily}`;
        const room =
          input.getBoundingClientRect().width -
          parseFloat(style.borderLeftWidth) -
          parseFloat(style.borderRightWidth) -
          parseFloat(style.paddingLeft) -
          parseFloat(style.paddingRight);
        const needed = canvas.measureText(input.placeholder).width;
        return needed > room
          ? [`#${input.id} « ${input.placeholder} » needs ${Math.ceil(needed)} px, has ${room}`]
          : [];
      });
  });
}

/**
 * Controls smaller than 44 × 44. Not counted: a link inside a sentence (the
 * support address: WCAG 2.5.8's inline exception) and a checkbox inside its
 * label (the label is the target, and it is measured).
 */
function smallTargets(page: Page): Promise<string[]> {
  return page.evaluate(() =>
    Array.from(
      document.querySelectorAll<HTMLElement>('a[href], button, input, select, label:has(input)'),
    )
      .filter((el) => el.getClientRects().length > 0)
      .filter((el) => !el.closest('[data-testid="brand-support"]'))
      .filter((el) => !(el instanceof HTMLInputElement && el.closest('label')))
      .flatMap((el) => {
        const r = el.getBoundingClientRect();
        const name = (el.textContent || el.getAttribute('aria-label') || el.id).trim();
        return r.width < 44 || r.height < 44
          ? [`${el.tagName.toLowerCase()} « ${name} » ${r.width.toFixed(1)}×${r.height.toFixed(1)}`]
          : [];
      }),
  );
}

test.describe('sign-in page on a phone (#1632 / #1640 Lows)', () => {
  for (const width of [360, 390, 768]) {
    test(`the brand panel, store badges and support line stay visible under the form at ${width}px`, async ({
      page,
    }) => {
      await openLogin(page, 'fr', width);
      const panel = page.locator('.brand-panel');
      await expect(panel).toBeVisible();
      await expect(page.locator('.store-badges')).toBeVisible();
      await expect(page.locator('.store-badges .store-link')).toHaveCount(2);
      await expect(page.getByTestId('brand-support')).toBeVisible();
      // The support address reads as a link without hovering it (WCAG 1.4.1).
      await expect(page.getByTestId('brand-support').locator('a')).toHaveCSS(
        'text-decoration-line',
        'underline',
      );
      const card = await page.locator('.login-card').boundingBox();
      const box = await panel.boundingBox();
      expect(box!.y, 'stacked under the form').toBeGreaterThanOrEqual(card!.y + card!.height);
      expect(
        await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1),
      ).toBe(true);
    });
  }

  for (const lang of LANGS) {
    test(`every placeholder fits its field at 360px in ${lang}`, async ({ page }) => {
      await openLogin(page, lang, 360);
      expect(await cutPlaceholders(page)).toEqual([]);
    });

    test(`every placeholder of the first-setup form fits at 360px in ${lang}`, async ({ page }) => {
      await page.route('**/api/auth/bootstrap-status', (route) =>
        route.fulfill({ json: { allowed: true } }),
      );
      await openLogin(page, lang, 360, '#bs-firstName');
      expect(await cutPlaceholders(page)).toEqual([]);
    });

    test(`every control is a 44px tap target at 390px in ${lang}, « forgot password » included`, async ({
      page,
    }) => {
      await openLogin(page, lang, 390);
      const forgot = await page.locator('.form-options .forgot-link').boundingBox();
      expect(forgot!.height).toBeGreaterThanOrEqual(44);
      expect(forgot!.width).toBeGreaterThanOrEqual(44);
      await page.getByTestId('login-help-toggle').click();
      await expect(page.getByTestId('login-help-actions')).toBeVisible();
      expect(await smallTargets(page)).toEqual([]);
      // The dialog it opens: close button, field, send and back.
      await page.locator('.form-options .forgot-link').click();
      await expect(page.locator('dialog.fp-card')).toBeVisible();
      expect(await smallTargets(page)).toEqual([]);
    });
  }

  test('the French legal footer stays on one line at 390px', async ({ page }) => {
    await openLogin(page, 'fr', 390);
    const tops = await page
      .getByTestId('legal-links')
      .locator('a, span')
      .evaluateAll((elements) =>
        elements.map((el) => {
          const r = el.getBoundingClientRect();
          return Math.round(r.top + r.height / 2);
        }),
      );
    expect(tops.length).toBe(5);
    expect(new Set(tops).size, `link centres at ${tops.join(', ')}`).toBe(1);
  });

  for (const width of [390, 1280]) {
    test(`no accessible name leaves out the visible text at ${width}px (WCAG 2.5.3)`, async ({
      page,
    }) => {
      await openLogin(page, 'fr', width);
      await page.getByTestId('login-help-toggle').click();
      const results = await new AxeBuilder({ page })
        .withRules(['label-content-name-mismatch'])
        .analyze();
      expect(results.violations.flatMap((v) => v.nodes.map((n) => n.target.join(' ')))).toEqual([]);
    });
  }
});
