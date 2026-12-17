import process from 'node:process';
import type { Page } from '@playwright/test';

import { test, expect } from './fixtures/test-fixtures';
import { installLocalIconFonts } from './helpers/local-icon-fonts';
import { signInAs, TEST_ID } from './helpers/role-session';
import { auditLayout } from './helpers/layout-audit';

/**
 * QA r105 (R105-01..06): filter bars, the on-call rota, the lab duplicate warning, the partograph's
 * alerts and the consumption report, each seeded and measured at a phone and a desktop width.
 */
const LONG = 'Insuffisance respiratoire aiguë sur pneumopathie bilatérale hypoxémiante';

async function openSeeded(
  page: Page,
  baseURL: string,
  role: string,
  path: string,
  width: number,
  seed?: (page: Page) => Promise<void>,
) {
  await page.setViewportSize({ width, height: 1000 });
  await signInAs(page, role, baseURL);
  await installLocalIconFonts(page);
  await seed?.(page);
  await page.goto(path, { waitUntil: 'domcontentloaded' });
  await expect(page.locator('h1:visible').first()).toBeVisible();
  await page.evaluate(() => document.fonts.ready.then(() => undefined));
}

async function shot(page: Page, info: { outputPath: (name: string) => string }, name: string) {
  if (process.env['R105_SHOTS']) {
    await page.screenshot({ path: info.outputPath(`${name}.png`), fullPage: true });
  }
}

async function seedOnCall(page: Page) {
  const rows = [1, 2, 3].map((n) => ({
    id: `00000000-0000-0000-0000-0000000c1${String(n).padStart(3, '0')}`,
    staffId: TEST_ID,
    staffName: `Dr Démo Garde Numéro ${n}`,
    departmentId: TEST_ID,
    departmentName: 'Service de gynécologie-obstétrique et néonatologie',
    startTime: '2026-12-16T18:00:00',
    endTime: '2026-12-17T08:00:00',
    notes: 'Garde de nuit, astreinte joignable par le standard central',
    currentlyOnCall: n === 1,
  }));
  await page.route(/\/api\/on-call(?:\?.*)?$/, (r) => r.fulfill({ json: rows }));
}

async function seedMortality(page: Page) {
  await page.route('**/api/mortality/register**', (r) =>
    r.fulfill({
      json: {
        from: '2026-11-16',
        to: '2026-12-16',
        totalDeaths: 1,
        deathsAfterLiveBirth: 1,
        maternalDeaths: 0,
        lateMaternalDeaths: 0,
        perinatalDeaths: 0,
        perinatalEligibilityUnknown: 0,
        perinatalBelowGestation: 0,
        stillbirths: 0,
        earlyNeonatalDeaths: 0,
        lateNeonatalDeaths: 0,
        deaths: [
          {
            id: '00000000-0000-0000-0000-0000000d1001',
            patientId: TEST_ID,
            patientName: 'Patient Démo 1',
            patientMrn: 'MRN-2026-0001',
            patientDateOfBirth: '1960-01-01',
            diedAt: '2026-12-10T08:30:00',
            placeOfDeath: 'INPATIENT',
            mannerOfDeath: 'NATURAL',
            immediateCause: LONG,
            immediateCauseCode: 'J96.0',
            underlyingCause: LONG,
            underlyingCauseCode: 'J18.9',
            contributingCauses: null,
            maternalDeath: false,
            maternalDeathTiming: null,
            whoMaternalDeath: false,
            perinatalDeath: false,
            perinatalType: null,
            autopsyRequested: false,
            certifiedByName: 'Dr Démo Certificateur',
            recordedByName: 'Dr Démo Certificateur',
            recordedAt: '2026-12-10T09:00:00',
            status: 'ACTIVE',
          },
        ],
        enteredInError: [],
        disputedDeaths: 0,
      },
    }),
  );
  await page.route('**/api/mortality/disputes**', (r) => r.fulfill({ json: [] }));
}

test.describe('QA r105: filter bars (R105-01, R105-02)', () => {
  test.use({ storageState: { cookies: [], origins: [] } });
  const pages = [
    { name: 'mortality', path: '/mortality', role: 'ROLE_DOCTOR', seed: seedMortality },
    { name: 'on-call', path: '/on-call', role: 'ROLE_DOCTOR', seed: seedOnCall },
  ];
  for (const p of pages) {
    for (const width of [390, 1440]) {
      test(`${p.name} at ${width}`, async ({ page }, info) => {
        await openSeeded(page, info.project.use.baseURL as string, p.role, p.path, width, p.seed);
        await expect(page.locator('table').first()).toBeVisible();
        await shot(page, info, `${p.name}-${width}`);
        const found = await auditLayout(page);
        expect(found, JSON.stringify(found, null, 2)).toEqual([]);
      });
    }
  }
});

const DEF = (id: string, name: string, code: string) => ({
  id,
  testName: name,
  testCode: code,
  isActive: true,
  approvalStatus: 'ACTIVE',
});

async function seedLabDuplicate(page: Page) {
  await page.route('**/api/lab-test-definitions**', (r) =>
    r.fulfill({
      json: {
        data: [
          DEF('test-one', 'Numération formule sanguine complète', 'NFS'),
          DEF('test-two', 'Ionogramme sanguin', 'IONO'),
        ],
      },
    }),
  );
  await page.route(`**/api/patients/${TEST_ID}**`, (r) =>
    r.fulfill({
      json: {
        id: TEST_ID,
        firstName: 'Patient',
        lastName: 'Démo',
        mrn: 'MRN-2026-0001',
        dateOfBirth: '1960-01-01',
        gender: 'FEMALE',
        hospitalId: TEST_ID,
        hospitalName: 'Centre Hospitalier Universitaire de Démonstration',
      },
    }),
  );
  await page.route('**/api/lab-orders/duplicates**', (r) =>
    r.fulfill({
      json: {
        data: [
          {
            orderId: '00000000-0000-0000-0000-0000000a5001',
            labOrderCode: 'LAB-2026-000123',
            labTestName: 'Numération formule sanguine complète',
            status: 'ORDERED',
            orderDatetime: '2026-12-16T09:00:00',
          },
        ],
      },
    }),
  );
}

test.describe('QA r105: the lab duplicate warning (R105-03, R105-04)', () => {
  test.use({ storageState: { cookies: [], origins: [] } });
  for (const width of [390, 1440]) {
    test(`is brought into view, focused, and its buttons fit at ${width}`, async ({
      page,
    }, info) => {
      await openSeeded(
        page,
        info.project.use.baseURL as string,
        'ROLE_DOCTOR',
        `/lab?new=1&patientId=${TEST_ID}`,
        width,
        seedLabDuplicate,
      );
      const backdrop = page.locator('.sidebar-backdrop');
      if (await backdrop.isVisible()) await backdrop.click({ position: { x: width - 10, y: 100 } });
      await page.locator('#lab-testDef').selectOption('test-one');
      await page.getByTestId('lab-additional-tests').getByRole('checkbox').check();
      const hospital = page.locator('#lab-hospitalId');
      if (await hospital.isVisible()) {
        const value = await hospital.locator('option').nth(1).getAttribute('value');
        if (value) await hospital.selectOption(value);
      }
      await page.locator('#lab-clinicalIndication').fill('Bilan préopératoire');
      await page.locator('#lab-medNecessity').fill('Chirurgie programmée');
      await page.locator('#lab-diagnosisCode').fill('Z01.8');
      await page.locator('.checkbox-label input[type="checkbox"][required]').check();
      await page.locator('.modal-actions .btn-primary').last().click();

      const warning = page.getByTestId('lab-duplicate-warning');
      await expect(warning).toBeVisible();
      await expect(warning).toBeFocused();
      await expect(warning).toBeInViewport({ ratio: 0.5 });
      // Every choice it offers can be pressed where it is: on screen, under no sticky footer.
      await expect
        .poll(() =>
          warning.locator('button').evaluateAll((buttons) =>
            buttons
              .filter((b) => {
                const r = b.getBoundingClientRect();
                const top = document.elementFromPoint(r.left + r.width / 2, r.top + r.height / 2);
                return !top || !b.contains(top);
              })
              .map((b) => b.textContent?.trim()),
          ),
        )
        .toEqual([]);
      await shot(page, info, `lab-duplicate-${width}`);
      const clipped = await warning.locator('button').evaluateAll((buttons) =>
        buttons
          .filter((b) => {
            const r = b.getBoundingClientRect();
            const box = b.closest('.duplicate-warning')!.getBoundingClientRect();
            return (
              r.right > box.right + 1 || r.left < box.left - 1 || b.scrollWidth > b.clientWidth + 1
            );
          })
          .map((b) => b.textContent?.trim()),
      );
      expect(clipped, 'buttons past the warning or cut inside').toEqual([]);
      const found = await auditLayout(page);
      expect(found, JSON.stringify(found, null, 2)).toEqual([]);
    });
  }
});

async function seedPartograph(page: Page) {
  await page.route('**/api/hospitals/*/clinical-rules', (route) =>
    route.fulfill({ status: 403, json: { message: 'Not available to this test role' } }),
  );
  const patient = {
    id: TEST_ID,
    firstName: 'Patiente',
    lastName: 'Démo',
    dateOfBirth: '1996-01-01',
    mrn: 'MRN-2026-0002',
    hospitalId: TEST_ID,
  };
  await page.route('**/api/patients/search**', (r) => r.fulfill({ json: [patient] }));
  await page.route('**/api/patients/*/labor/episodes?*', (r) =>
    r.fulfill({
      json: [
        {
          id: 'episode',
          patientId: TEST_ID,
          hospitalId: TEST_ID,
          status: 'ACTIVE',
          deliveryRecorded: false,
          admittedAt: '2026-12-16T06:00:00',
          activePhaseStartAt: '2026-12-16T06:00:00',
        },
      ],
    }),
  );
  const alert = (severity: string, code: string, message: string) => ({
    type: 'LABOR_PROGRESS',
    severity,
    code,
    message,
    triggeredBy: 'cervicalDilationCm',
    createdAt: '2026-12-16T12:01:00',
  });
  await page.route('**/api/patients/*/labor/episodes/*/entries', (r) =>
    r.fulfill({
      json: [
        {
          id: 'entry',
          observationTime: '2026-12-16T12:00:00',
          fetalHeartRateBpm: 140,
          cervicalDilationCm: 5,
          alerts: [
            alert(
              'CAUTION',
              'labor-alert-line',
              'Dilatation 5 cm : la ligne d’alerte est franchie depuis 2 h.',
            ),
            alert(
              'URGENT',
              'labor-action-line',
              'Dilatation 5 cm : la ligne d’action est franchie, une décision est attendue.',
            ),
          ],
        },
      ],
    }),
  );
  await page.route('**/api/admissions/patient/*/current', (r) =>
    r.fulfill({ json: { id: 'stay', roomBed: null } }),
  );
}

test.describe('QA r105: partograph alerts read as text (R105-05)', () => {
  test.use({ storageState: { cookies: [], origins: [] } });
  for (const width of [390, 1440]) {
    test(`one chip, each alert's sentence on screen, at ${width}`, async ({ page }, info) => {
      await openSeeded(
        page,
        info.project.use.baseURL as string,
        'ROLE_MIDWIFE',
        '/maternity',
        width,
        seedPartograph,
      );
      const backdrop = page.locator('.sidebar-backdrop');
      if (await backdrop.isVisible()) await backdrop.click({ position: { x: width - 10, y: 100 } });
      await page.getByRole('button', { name: 'Travail et accouchement', exact: true }).click();
      await page.locator('#labor-patient').fill('Patiente');
      await page.getByRole('option').filter({ hasText: 'Patiente' }).first().click();
      const cell = page.getByTestId('partograph-entry-alerts').first();
      await cell.scrollIntoViewIfNeeded();
      await expect(cell.getByTestId('partograph-alert-chip')).toHaveCount(1);
      const sentences = cell.getByTestId('partograph-alert-sentence');
      await expect(sentences).toHaveCount(2);
      for (const sentence of await sentences.all()) {
        await sentence.scrollIntoViewIfNeeded();
        await expect(sentence).toBeVisible();
        expect(await sentence.evaluate((el) => el.scrollWidth <= el.clientWidth + 1)).toBe(true);
      }
      await shot(page, info, `partograph-${width}`);
      expect(
        await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1),
      ).toBe(true);
    });
  }
});

test.describe('QA r105: bounded report periods (R105-06)', () => {
  test.use({ storageState: { cookies: [], origins: [] } });
  const pages = [
    { name: 'consumption', path: '/pharmacy/consumption', role: 'ROLE_PHARMACIST' },
    { name: 'controlled-register', path: '/pharmacy/controlled-register', role: 'ROLE_PHARMACIST' },
    { name: 'cost-panel', path: '/super-admin/cost', role: 'ROLE_SUPER_ADMIN' },
  ];
  for (const p of pages) {
    for (const width of [390, 1440]) {
      test(`${p.name} at ${width}`, async ({ page }, info) => {
        await openSeeded(page, info.project.use.baseURL as string, p.role, p.path, width);
        await shot(page, info, `${p.name}-${width}`);
        const found = await auditLayout(page);
        expect(found, JSON.stringify(found, null, 2)).toEqual([]);
      });
    }
  }
});
