import process from 'node:process';
import type { Page } from '@playwright/test';

import { test, expect } from './fixtures/test-fixtures';
import { installLocalIconFonts } from './helpers/local-icon-fonts';
import { signInAs, TEST_ID } from './helpers/role-session';
import { auditLayout, auditLeftEdges } from './helpers/layout-audit';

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

/** `yyyy-MM-dd` moved by `days` calendar days. */
function plusDays(iso: string, days: number): string {
  const [y, m, d] = iso.split('-').map(Number);
  const moved = new Date(y, m - 1, d + days);
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${moved.getFullYear()}-${pad(moved.getMonth() + 1)}-${pad(moved.getDate())}`;
}
const typed = (iso: string) => iso.split('-').reverse().join('/');
const isoOf = (text: string) => text.split('/').reverse().join('-');

const STORE = '00000000-0000-0000-0000-0000000f0001';

interface BoundedReport {
  name: string;
  path: string;
  role: string;
  /** The longest period the server reads, both ends counted. */
  maxDays: number;
  from: string;
  to: string;
  /** Run after « Au » changes, for a page that reads on a button. */
  submit?: string;
  /** The report read, not its export. */
  read: RegExp;
  seed: (page: Page) => Promise<void>;
}

const REPORTS: BoundedReport[] = [
  {
    name: 'consumption',
    path: '/pharmacy/consumption',
    role: 'ROLE_PHARMACIST',
    maxDays: 366,
    from: '#consumptionFrom',
    to: '#consumptionTo',
    read: /\/api\/pharmacy\/stock-counts\/consumption\?/,
    seed: async (page) => {
      await page.route('**/api/pharmacy/stock-counts/stores', (r) =>
        r.fulfill({ json: [{ pharmacyId: STORE, pharmacyName: 'Pharmacie démo' }] }),
      );
      await page.route('**/api/pharmacy/stock-counts/consumption?**', (r) => {
        const q = new URL(r.request().url()).searchParams;
        return r.fulfill({ json: { from: q.get('from'), to: q.get('to'), items: [] } });
      });
    },
  },
  {
    name: 'controlled-register',
    path: '/pharmacy/controlled-register',
    role: 'ROLE_PHARMACIST',
    maxDays: 366,
    from: '#register-from',
    to: '#register-to',
    submit: '[data-testid="register-load"]',
    read: /\/api\/pharmacy\/controlled-register\?/,
    seed: async (page) => {
      await page.route('**/api/pharmacy-registry?**', (r) =>
        r.fulfill({
          json: {
            content: [{ id: STORE, name: 'Pharmacie démo' }],
            number: 0,
            last: true,
            totalPages: 1,
            totalElements: 1,
          },
        }),
      );
      await page.route(`**/api/pharmacy/inventory/items/pharmacy/${STORE}**`, (r) =>
        r.fulfill({ json: { data: { content: [], number: 0, last: true, totalPages: 1 } } }),
      );
      await page.route('**/api/pharmacy/controlled-register?**', (r) => {
        const q = new URL(r.request().url()).searchParams;
        return r.fulfill({
          json: {
            data: {
              pharmacyId: STORE,
              from: q.get('from'),
              to: q.get('to'),
              truncated: false,
              drugs: [],
            },
          },
        });
      });
    },
  },
  {
    name: 'cost-panel',
    path: '/super-admin/cost',
    role: 'ROLE_SUPER_ADMIN',
    maxDays: 92,
    from: '[data-testid="cost-from"]',
    to: '[data-testid="cost-to"]',
    submit: '[data-testid="cost-reload"]',
    read: /\/api\/super-admin\/cost\/report/,
    seed: async (page) => {
      await page.route('**/api/super-admin/cost/report**', (r) => {
        const q = new URL(r.request().url()).searchParams;
        return r.fulfill({
          json: {
            from: q.get('from') ?? '2026-10-28',
            to: q.get('to') ?? '2026-11-27',
            currency: 'XOF',
            ratePerAuditEvent: 1,
            rows: [],
            totalAuditEvents: 0,
            totalAmount: 0,
          },
        });
      });
    },
  },
];

test.describe('QA r105: bounded report periods (R105-06)', () => {
  test.use({ storageState: { cookies: [], origins: [] } });
  for (const p of REPORTS) {
    for (const width of [390, 1440]) {
      test(`${p.name} at ${width}: a day past the cap is refused, the cap itself is read`, async ({
        page,
      }, info) => {
        const reads: string[] = [];
        page.on('request', (req) => {
          if (p.read.test(req.url())) reads.push(req.url());
        });
        await openSeeded(page, info.project.use.baseURL as string, p.role, p.path, width, p.seed);
        // The page's own first read, of its default period.
        await expect.poll(() => reads.length).toBeGreaterThan(0);
        const from = page.locator(p.from);
        const to = page.locator(p.to);
        await expect(from).not.toHaveValue('');
        const start = isoOf(await from.inputValue());

        const setEnd = async (iso: string) => {
          await to.fill(typed(iso));
          await to.press('Tab');
          if (p.submit) await page.locator(p.submit).click();
        };

        // One day past the cap: refused on « Au », nothing read.
        const before = reads.length;
        await setEnd(plusDays(start, p.maxDays));
        await expect(to).toHaveAttribute('aria-invalid', 'true');
        await page.waitForTimeout(400);
        expect(reads.length).toBe(before);
        await shot(page, info, `${p.name}-refused-${width}`);
        const found = await auditLayout(page);
        expect(found, JSON.stringify(found, null, 2)).toEqual([]);

        // The cap itself: read, for exactly that period.
        const last = plusDays(start, p.maxDays - 1);
        await setEnd(last);
        await expect.poll(() => reads.length).toBeGreaterThan(before);
        await page.waitForTimeout(400);
        // #1710 review: every read since the refusal, not only the last one, is the accepted
        // period: a late read of the refused one would show here.
        const periods = reads.slice(before).map((url) => {
          const q = new URL(url).searchParams;
          return [q.get('from'), q.get('to')];
        });
        // #1713 review: the bound is on the period, not on the number of reads.
        for (const period of periods) expect(period).toEqual([start, last]);
        await expect(to).not.toHaveAttribute('aria-invalid', 'true');
      });
    }
  }
});

/**
 * #1709 review: the left-edge audit itself, on fixed pages. A full-width wrapper holding a short
 * or indented control is an offender; a field inside a bordered bar, flush with its content edge,
 * is not; a field running into the bar's right padding is.
 */
test.describe('QA r105: the left-edge audit (R105-01)', () => {
  const bar = (inner: string, style = '') =>
    `<div class="filter-bar" style="display:flex;flex-wrap:wrap;width:300px;padding:8px;${style}">${inner}</div>`;
  const cases: { name: string; html: string; offends: boolean; count?: number }[] = [
    {
      name: 'a full-width label with a short select',
      html: bar(
        '<label style="display:block;width:100%">Statut <select style="width:120px"><option>Tous</option></select></label>',
      ),
      offends: true,
    },
    {
      name: 'a full-width label with its select on a full line',
      html: bar(
        '<label style="display:block;width:100%">Statut<select style="display:block;width:100%;box-sizing:border-box"><option>Tous</option></select></label>',
      ),
      offends: false,
    },
    {
      name: 'a flush field in a bar with a 3 px left border',
      html: bar(
        '<input style="width:100%;box-sizing:border-box">',
        'border-left:3px solid #0f766e;box-sizing:content-box',
      ),
      offends: false,
    },
    {
      name: 'a date and time pair sharing a line',
      html: bar(
        '<div style="width:100%"><div style="display:flex;gap:8px"><input style="flex:1 1 auto;min-width:0"><input style="width:80px"></div></div>',
      ),
      offends: false,
    },
    {
      name: 'a control flush inside a padded filter card',
      html: bar(
        '<div style="width:100%;box-sizing:border-box;padding:16px;background:#f8fafc"><div><input style="display:block;width:100%;box-sizing:border-box"></div></div>',
      ),
      offends: false,
    },
    {
      name: 'a short select in a bar on a page whose class names a search',
      html: `<main class="search-page">${bar('<label style="display:block;width:100%">Statut <select style="width:120px"><option>Tous</option></select></label>')}</main>`,
      offends: true,
    },
    {
      name: 'a full-width select in a narrow wrapper',
      html: bar(
        '<div style="width:100%"><div style="width:120px"><select style="display:block;width:100%"><option>Tous</option></select></div></div>',
      ),
      offends: true,
    },
    {
      name: 'an input beside a wrapped calendar button',
      html: bar(
        '<div style="width:100%;display:flex;gap:4px"><input style="flex:1 1 auto;min-width:0"><span><button type="button">Calendrier</button></span></div>',
      ),
      offends: false,
    },
    {
      name: 'a short input beside a two-row wrapper whose button is on the second row',
      html: bar(
        '<div style="width:100%;display:grid;grid-template-columns:120px 1fr;grid-template-rows:auto auto"><input style="grid-row:1;width:120px;box-sizing:border-box"><span style="grid-column:2;grid-row:1 / span 2;display:flex;flex-direction:column"><span style="height:28px"></span><button type="button">Calendrier</button></span></div>',
      ),
      offends: true,
    },
    {
      name: 'an input beside a button in a display-contents wrapper',
      html: bar(
        '<div style="width:100%;display:grid;grid-template-columns:130px 1fr"><input style="width:100%;box-sizing:border-box"><span style="display:contents"><button type="button">Go</button></span></div>',
      ),
      offends: false,
    },
    {
      name: 'a narrow two-row wrapper whose input is beside nothing',
      html: bar(
        '<div style="width:100%;display:grid;grid-template-columns:120px 1fr;grid-template-rows:40px 40px"><div style="grid-column:1;grid-row:1 / span 2"><input style="display:block;width:100%;box-sizing:border-box"></div><button type="button" style="grid-column:2;grid-row:2">Go</button></div>',
      ),
      offends: true,
    },
    {
      name: 'a full-width select in a full-width block inside a display-contents wrapper',
      html: bar(
        '<div style="width:100%"><span style="display:contents"><div style="width:100%"><select style="display:block;width:100%;box-sizing:border-box"><option>Tous</option></select></div></span></div>',
      ),
      offends: false,
    },
    {
      name: 'a short select in a short wrapper',
      html: bar(
        '<div style="width:100%"><div style="width:120px"><select style="display:block;width:60px"><option>Tous</option></select></div></div>',
      ),
      offends: true,
      count: 2,
    },
    {
      name: 'a field running into the right padding',
      html: bar('<input style="width:calc(100% + 6px);box-sizing:border-box;margin-right:-6px">'),
      offends: true,
    },
  ];
  for (const c of cases) {
    test(`${c.name} ${c.offends ? 'is' : 'is not'} an offender`, async ({ page }) => {
      await page.setViewportSize({ width: 390, height: 844 });
      await page.setContent(`<!doctype html><body style="margin:0;padding:16px">${c.html}</body>`);
      const found = await auditLeftEdges(page);
      expect(found.length > 0, JSON.stringify(found, null, 2)).toBe(c.offends);
      if (c.count !== undefined)
        expect(found, JSON.stringify(found, null, 2)).toHaveLength(c.count);
    });
  }
});
