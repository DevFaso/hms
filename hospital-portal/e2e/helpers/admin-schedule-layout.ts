import { test, expect } from '../fixtures/test-fixtures';
import { installLocalIconFonts } from './local-icon-fonts';
import { signInAs, TEST_ID } from './role-session';

const STAFF = '00000000-0000-0000-0000-000000011101';
const DEPT = '00000000-0000-0000-0000-000000011102';

/** A date of the week the scheduling page opens on (today), as yyyy-MM-dd in local time. */
function todayIso(): string {
  const d = new Date();
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
}

/**
 * QA r111 P3-08 / P3-09: at 1024 px the scheduling week stacked a shift's hours one character a line
 * (« 0 / 8 / : / 0 / 0 … ») and cut its status badge to « PLANIFI… »; the session templates table ran past
 * its frame (department cut, visit type, validity and state out of sight) and hyphenated « Ac-tions ».
 * Every response here is synthetic; signInAs blocks traffic outside the dev server.
 */
export function registerAdminScheduleLayoutChecks(): void {
  test.describe('QA r111 P3-08/09: shift hours and template columns stay readable', () => {
    test.use({ storageState: { cookies: [], origins: [] } });

    for (const width of [1440, 1024, 390]) {
      test(`scheduling week and session templates at ${width}`, async ({ page }, testInfo) => {
        await page.setViewportSize({ width, height: 900 });
        await signInAs(page, 'ROLE_HOSPITAL_ADMIN', testInfo.project.use.baseURL as string);
        await installLocalIconFonts(page);
        await page.addInitScript(() => localStorage.setItem('lang', 'fr'));
        const day = todayIso();
        await page.route(/\/api\/staff\/scheduling\/capabilities/, (route) =>
          route.fulfill({ json: { canManageSchedules: true } }),
        );
        await page.route(/\/api\/staff\/scheduling\/shifts/, (route) =>
          route.fulfill({
            json: [
              {
                id: 'shift-1',
                staffId: STAFF,
                staffName: 'Essai Personnel FICTIF R111P3',
                staffRole: 'ROLE_DOCTOR',
                hospitalId: TEST_ID,
                hospitalName: 'Clinique FICTIF',
                shiftDate: day,
                shiftEndDate: day,
                startTime: '08:00:00',
                endTime: '12:00:00',
                crossMidnight: false,
                shiftType: 'MORNING',
                status: 'SCHEDULED',
                published: true,
                scheduledByUserId: TEST_ID,
                scheduledByName: 'Admin FICTIF',
              },
            ],
          }),
        );
        await page.route(/\/api\/staff\/scheduling\/leaves/, (route) => route.fulfill({ json: [] }));

        await page.goto('/scheduling');
        const time = page.locator('.shift-card .shift-time').first();
        await expect(time).toBeVisible();
        // Readable: never one character a line. Two lines at most (« 08:00 – » / « 12:00 »).
        const box = await time.boundingBox();
        const lineHeight = await time.evaluate((el) => parseFloat(getComputedStyle(el).lineHeight) || 15);
        expect(box!.height, 'the shift hours fit on one or two lines').toBeLessThanOrEqual(
          lineHeight * 2 + 1,
        );
        expect(box!.width, 'the shift hours are not squeezed to one character').toBeGreaterThan(30);
        const badge = page.locator('.shift-card .shift-status-badge').first();
        const clipped = await badge.evaluate((el) => el.scrollWidth > el.clientWidth + 1);
        expect(clipped, 'the shift status is not cut off').toBe(false);
        await testInfo.attach(`scheduling-week-${width}`, {
          body: await page.screenshot({ animations: 'disabled' }),
          contentType: 'image/png',
        });

        await page.route(/\/api\/session-templates(?:\?.*)?$/, (route) =>
          route.fulfill({
            json: [7, 1, 7].map((dayOfWeek, i) => ({
              id: `tpl-${i}`,
              hospitalId: TEST_ID,
              departmentId: DEPT,
              departmentName: 'Consultation Essai FICTIF R111P3',
              staffId: STAFF,
              staffName: 'Essai Personnel FICTIF R111P3',
              visitTypeName: 'Consultation de suivi FICTIF',
              dayOfWeek,
              startTime: i === 2 ? '09:00:00' : '08:00:00',
              endTime: i === 2 ? '10:00:00' : '11:00:00',
              slotMinutes: 30,
              effectiveFrom: '2026-12-20',
              effectiveTo: '2026-12-31',
              active: true,
              expired: false,
            })),
          }),
        );
        await page.goto('/slot-admin');
        await page.getByTestId('slot-admin-tab-templates').click();
        const table = page.getByTestId('templates-table');
        await expect(table).toBeVisible();
        if (width >= 1024) {
          // Every column is in view: the table fits its frame, nothing waits behind a hidden scroll.
          const fits = await table.evaluate((el) => {
            const frame = el.parentElement as HTMLElement;
            return frame.scrollWidth <= frame.clientWidth + 1;
          });
          expect(fits, 'the templates table fits its frame').toBe(true);
          // A header may wrap between its words, never inside one (« Ac-tions »): never more lines than words.
          const brokenHeaders = await table.locator('thead th').evaluateAll((cells) =>
            cells
              .filter((c) => {
                const style = getComputedStyle(c);
                const line = parseFloat(style.lineHeight) || 18;
                const range = document.createRange();
                range.selectNodeContents(c);
                const lines = Math.round(range.getBoundingClientRect().height / line);
                const words = (c.textContent ?? '').trim().split(/\s+/).length;
                return style.hyphens === 'auto' || lines > words;
              })
              .map((c) => c.textContent?.trim()),
          );
          expect(brokenHeaders, 'no header is hyphenated or broken inside a word').toEqual([]);
        }
        await testInfo.attach(`session-templates-${width}`, {
          body: await page.screenshot({ animations: 'disabled', fullPage: true }),
          contentType: 'image/png',
        });
      });
    }
  });
}
