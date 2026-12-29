import AxeBuilder from '@axe-core/playwright';
import { test, expect } from './fixtures/test-fixtures';
import { blockingAxeViolations } from './helpers/axe-blocking';
import { installLocalIconFonts } from './helpers/local-icon-fonts';
import { signInAs, TEST_ID } from './helpers/role-session';

test.use({ storageState: { cookies: [], origins: [] }, locale: 'fr-FR' });

/** A server wall time (no zone), this many minutes ago. */
function ago(minutes: number): string {
  return new Date(Date.now() - minutes * 60_000).toISOString().slice(0, 19);
}

function board() {
  return {
    generatedAt: ago(0),
    rows: [
      {
        episodeId: 'e-urgent',
        patientId: TEST_ID,
        patientName: 'cdx Patiente Au Nom Particulièrement Long Pour La Mise En Page',
        hospitalId: TEST_ID,
        minorSafeguardingUnderYears: 13,
        admittedAt: ago(385),
        gestationalAgeWeeks: 39,
        gravida: 2,
        para: 1,
        entryCount: 6,
        latestObservationAt: ago(12),
        fetalHeartRateBpm: 96,
        fetalHeartRateAt: ago(12),
        cervicalDilationCm: 6,
        cervicalDilationAt: ago(70),
        contractionsPerTenMinutes: 4,
        contractionsAt: ago(12),
        systolicBpMmHg: 128,
        diastolicBpMmHg: 82,
        bloodPressureAt: ago(70),
        pulseBpm: 92,
        pulseAt: ago(70),
        temperatureCelsius: 38.4,
        temperatureAt: ago(70),
        highestSeverity: 'URGENT',
        alerts: [
          {
            type: 'FETAL_HEART_RATE',
            severity: 'URGENT',
            code: 'labor-fetal-bradycardia',
            message:
              'Rythme cardiaque fœtal à 96 bpm, sous le seuil de 110 bpm : évaluation immédiate.',
            observedAt: ago(12),
          },
          {
            type: 'MATERNAL_VITALS',
            severity: 'CAUTION',
            code: 'labor-maternal-fever',
            message: 'Température maternelle à 38,4 °C : à évaluer.',
            observedAt: ago(70),
          },
        ],
        chartRestricted: false,
      },
      {
        episodeId: 'e-quiet',
        patientId: TEST_ID,
        patientName: 'cdx Patiente Deux',
        hospitalId: TEST_ID,
        admittedAt: ago(300),
        entryCount: 0,
        latestObservationAt: null,
        highestSeverity: null,
        alerts: [],
        chartRestricted: false,
      },
      {
        episodeId: 'e-restricted',
        patientId: TEST_ID,
        patientName: 'cdx Patiente Trois',
        hospitalId: TEST_ID,
        admittedAt: ago(45),
        alerts: [],
        chartRestricted: true,
      },
    ],
  };
}

test('the labour board reads without sideways scrolling, in words, at the supported widths', async ({
  page,
  baseURL,
}, info) => {
  await page.route('**/api/**', (route) => route.fulfill({ json: {} }));
  await signInAs(page, 'ROLE_MIDWIFE', baseURL!);
  await installLocalIconFonts(page);
  let fail = false;
  await page.route('**/api/labor/board', (route) =>
    fail ? route.fulfill({ status: 503, json: {} }) : route.fulfill({ json: board() }),
  );
  await page.goto('/labour-board');

  const rows = page.getByTestId('labour-board-row');
  await expect(rows).toHaveCount(3);
  // The level is said in words on each card, not by a colour alone.
  await expect(rows.nth(0).getByTestId('labour-board-level')).toHaveText(/Alerte urgente/);
  await expect(rows.nth(0).getByTestId('labour-board-alerts')).toContainText('96 bpm');
  await expect(rows.nth(1).getByTestId('labour-board-level')).toHaveText(/Aucune alerte en cours/);
  await expect(rows.nth(1).getByTestId('labour-board-overdue')).toBeVisible();
  await expect(rows.nth(1).getByTestId('labour-board-fhr')).toHaveText('—');
  await expect(rows.nth(2).getByTestId('labour-board-restricted')).toBeVisible();
  await expect(page.getByTestId('labour-board-updated')).toContainText('Dernière mise à jour');
  await expect(rows.nth(0).getByTestId('labour-board-open')).toHaveAttribute(
    'href',
    `/maternity?tab=labor&patientId=${TEST_ID}`,
  );

  for (const width of [1440, 1024, 390]) {
    await page.setViewportSize({ width, height: 1000 });
    await page.evaluate(() => {
      const backdrop = document.querySelector<HTMLElement>('.sidebar-backdrop');
      if (backdrop && getComputedStyle(backdrop).display !== 'none') backdrop.click();
    });
    await expect(rows.first()).toBeVisible();
    const overflow = await page.evaluate(() => {
      const root = document.documentElement;
      const cards = [...document.querySelectorAll<HTMLElement>('[data-testid="labour-board-row"]')];
      return {
        page: root.scrollWidth - root.clientWidth,
        cards: cards.filter((card) => card.scrollWidth > card.clientWidth + 1).length,
      };
    });
    expect(overflow, `width ${width}`).toEqual({ page: 0, cards: 0 });
    await page.screenshot({ path: info.outputPath(`labour-board-${width}.png`), fullPage: true });
  }

  const axe = await new AxeBuilder({ page }).include('[data-testid="labour-board"]').analyze();
  expect(blockingAxeViolations(axe.violations)).toEqual([]);

  // A refresh that fails keeps the rows and says they are out of date.
  fail = true;
  await page.getByTestId('labour-board-refresh').click();
  await expect(page.getByTestId('labour-board-stale')).toBeVisible();
  await expect(page.getByTestId('labour-board-stale')).toContainText('ne sont plus à jour');
  await expect(rows).toHaveCount(3);
  await page.screenshot({ path: info.outputPath('labour-board-stale-390.png'), fullPage: true });
});
