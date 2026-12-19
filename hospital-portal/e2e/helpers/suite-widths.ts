import { test } from '@playwright/test';

/** The sidebar becomes a drawer at and below this width (shell MOBILE_SIDEBAR_QUERY). */
export const DRAWER_MAX_WIDTH = 768;

/**
 * The widths a width-looping test is written for. A cross-browser run
 * (playwright.cross-browser.config.ts) replaces them with its own list through
 * E2E_WIDTHS, so every suite is measured at the same phone, tablet and desktop
 * widths in every engine; a normal run keeps the defaults the test names.
 */
export function suiteWidths(defaults: readonly number[]): readonly number[] {
  const raw = process.env['E2E_WIDTHS']?.trim();
  if (!raw) return defaults;
  const widths = raw.split(',').map((part) => Number(part.trim()));
  if (widths.some((width) => !Number.isInteger(width) || width < 320 || width > 3840))
    throw new Error(`E2E_WIDTHS must list whole pixel widths between 320 and 3840: ${raw}`);
  return widths;
}

/**
 * The widths to visit inside one running test. A cross-browser project pins a
 * single width (project metadata), so a test that resizes in a loop measures
 * that width only and the project's other widths run in their own projects.
 */
export function testWidths(defaults: readonly number[]): readonly number[] {
  const pinned = test.info().project.metadata?.['width'];
  return typeof pinned === 'number' ? [pinned] : suiteWidths(defaults);
}
