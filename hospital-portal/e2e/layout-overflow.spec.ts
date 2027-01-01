import AxeBuilder from '@axe-core/playwright';
import process from 'node:process';
import path from 'node:path';
import type { Page } from '@playwright/test';

import { test, expect } from './fixtures/test-fixtures';
import { routedPages } from './helpers/routed-page-inventory';
import { installLocalIconFonts } from './helpers/local-icon-fonts';
import { signInAs, TEST_ID } from './helpers/role-session';
import { testWidths } from './helpers/suite-widths';
import { registerStaffStateLayoutChecks } from './helpers/staff-state-layout';
import { registerAdminScheduleLayoutChecks } from './helpers/admin-schedule-layout';
import {
  auditAtWidths,
  auditLayout,
  auditLeftEdges,
  auditNestedBorders,
  formatOffenders,
  heightFor,
  LAYOUT_WIDTHS,
  type LayoutOffender,
  TABLE_WIDTHS,
} from './helpers/layout-audit';

/**
 * QA D2230 / D2231 (owner screenshots 39–41, 2026-11-18): the invoice drawer
 * cut off its payment actions and line totals, and the Billing page's toolbar,
 * KPI amounts and invoice table spilled at an ordinary laptop width. No QA
 * round reported it because nothing measured the layout.
 *
 * This guard measures it. Every routed page (from the same route inventory the
 * a11y scan uses), then the main drawers and modals opened over seeded data,
 * each at 1366, 1024, 768 and 390 px. It fails on a sideways-scrolling page, a
 * button/link/field cut off inside a drawer, modal, panel or card, or text that
 * spills out of its box — see helpers/layout-audit.ts for the exact rules.
 * Offenders are reported as `[kind] route @width: selector — detail`.
 *
 * Runs in the a11y-smoke CI job (`npm run e2e:layout`), against the mocked
 * backend in fixtures/test-fixtures.ts; no live server.
 */

registerStaffStateLayoutChecks();
registerAdminScheduleLayoutChecks();

const PUBLIC = new Set([
  '/login',
  '/mfa-challenge',
  '/mfa-enroll',
  '/reset-password',
  '/verify',
  '/privacy-policy',
  '/mentions-legales',
  '/cgu',
  '/onboarding/role-welcome',
]);

function pickRole(roles: string[]): string {
  return roles.includes('ROLE_HOSPITAL_ADMIN')
    ? 'ROLE_HOSPITAL_ADMIN'
    : (roles[0] ?? 'ROLE_HOSPITAL_ADMIN');
}

/** A role the route admits (the same pick the routed-page sweep makes). */
function roleFor(route: string): string {
  const screen = routedPages().find((p) => p.path === route);
  return pickRole(screen?.roles ?? []);
}

async function open(page: Page, baseURL: string, role: string | null, path: string) {
  // Sign in first: its off-origin block must be registered BEFORE the icon-font
  // route, which then wins (last registered first) and serves real glyphs. With
  // the order reversed the icons render as their ligature names
  // (« receipt_long ») and every width is measured wrong.
  if (role) await signInAs(page, role, baseURL);
  await installLocalIconFonts(page);
  await page.goto(path, { waitUntil: 'domcontentloaded' });
  // The first heading in the document is a menu group's, inside the navigation
  // drawer. On a phone the closed drawer is hidden (P5: it left the Tab order),
  // so wait for the first heading a reader can see: the page's own.
  await expect(
    page.locator('h1:visible, h2:visible, [role="heading"]:visible').first(),
  ).toBeVisible();
  await page.evaluate(() => document.fonts.ready.then(() => undefined));
}

test.describe('layout overflow: routed pages', () => {
  test.use({ storageState: { cookies: [], origins: [] } });

  for (const screen of routedPages()) {
    test(`no overflow: ${screen.path}`, async ({ page }, testInfo) => {
      const pathname = screen.path.replace(/:[^/]+/g, TEST_ID);
      const role = PUBLIC.has(screen.path) ? null : pickRole(screen.roles);
      await open(page, testInfo.project.use.baseURL as string, role, pathname);
      const found = await auditAtWidths(page, pathname);
      // r104: one border and one focus ring per search box (focus moves, so measured last).
      for (const offender of await auditNestedBorders(page)) {
        found.push({ where: pathname, width: page.viewportSize()?.width ?? 0, offender });
      }
      // R105-01/-02: at the phone width (the last one measured) headers and filter bars stack
      // from one left edge.
      for (const offender of await auditLeftEdges(page)) {
        found.push({ where: pathname, width: page.viewportSize()?.width ?? 0, offender });
      }
      expect(found, formatOffenders(found)).toEqual([]);
    });
  }
});

/* ── Seeded data for the drawers ─────────────────────────────────────────── */

const INVOICE_ID = '00000000-0000-0000-0000-0000000a1001';
const LONG_NAME = 'Évelyne Démo-Ouédraogo';
const HOSPITAL = 'Centre Hospitalier Wend-Panga';

function invoice(n: number, extra: Record<string, unknown> = {}) {
  return {
    id: n === 1 ? INVOICE_ID : `00000000-0000-0000-0000-0000000a10${10 + n}`,
    patientId: TEST_ID,
    patientFullName: n % 2 ? LONG_NAME : 'Kadidia Demo-Caisse',
    patientName: LONG_NAME,
    patientEmail: 'evelyne.demo.ouedraogo@example.invalid',
    patientPhone: '+22670000000',
    hospitalName: HOSPITAL,
    hospitalCode: 'CHWP',
    hospitalAddress: 'Ouagadougou',
    encounterCode: 'ENC-20261114-E8AC4F',
    encounterType: 'CONSULTATION',
    encounterStatus: 'COMPLETED',
    encounterDate: '2026-11-14',
    encounterTime: '09:00',
    createdByName: 'Caisse Demo',
    invoiceNumber: `CHWF2396-2026-00000${n}`,
    invoiceDate: '2026-11-14',
    dueDate: '2026-12-07',
    totalAmount: 1_500,
    amountPaid: 2_000,
    balanceDue: 0,
    refundDue: 500,
    insuranceCoverageAmount: 0,
    patientResponsibilityAmount: 1_500,
    status: 'PAID',
    notes: '',
    createdAt: '2026-11-14T09:00:00Z',
    updatedAt: '2026-11-14T09:00:00Z',
    ...extra,
  };
}

async function seedBilling(page: Page) {
  const rows = [1, 2, 3, 4, 5, 6].map((n) => invoice(n));
  await page.route('**/api/billing-invoices/search**', (r) => {
    const statuses = r.request().postDataJSON()?.statuses as string[] | undefined;
    const count = statuses?.includes('DRAFT') ? 2 : statuses?.includes('CANCELLED') ? 34 : 46;
    return r.fulfill({
      json: { content: rows, totalElements: count, totalPages: 8, number: 0, size: 20 },
    });
  });
  await page.route('**/api/billing-invoices/summary**', (r) =>
    r.fulfill({
      json: {
        total: 46,
        paid: 6,
        outstanding: 4,
        overdue: 0,
        totalRevenue: 13_550,
        balance: 9_900,
      },
    }),
  );
  await page.route(`**/api/billing-invoices/${INVOICE_ID}`, (r) => r.fulfill({ json: rows[0] }));
  await page.route(`**/api/invoice-items/invoice/${INVOICE_ID}**`, (r) =>
    r.fulfill({
      json: [
        {
          id: 'it-1',
          billingInvoiceId: INVOICE_ID,
          itemDescription: 'Consultation générale (médecin généraliste)',
          itemCategory: 'CONSULTATION',
          quantity: 1,
          unitPrice: 300,
          totalPrice: 300,
          priceSource: 'OVERRIDE',
          tariffUnitPrice: 1_800,
          overrideReason: 'Tarif essai demo-r61',
        },
      ],
    }),
  );
  await page.route(`**/api/billing-invoices/${INVOICE_ID}/payments**`, (r) =>
    r.fulfill({
      json: [
        {
          id: 'pay-1',
          amount: 1_500,
          paymentDate: '2026-11-14',
          paymentMethod: 'MOBILE_MONEY',
          referenceNumber: 'OM-R53RF-782086',
          status: 'CONFIRMED',
        },
        {
          id: 'pay-2',
          amount: 300,
          paymentDate: '2026-11-18',
          paymentMethod: 'CASH',
          status: 'PENDING',
        },
      ],
    }),
  );
  await page.route(`**/api/billing-invoices/${INVOICE_ID}/adjustments**`, (r) =>
    r.fulfill({ json: [] }),
  );
  await page.route(`**/api/billing-invoices/${INVOICE_ID}/refunds**`, (r) =>
    r.fulfill({ json: [] }),
  );
}

/**
 * LAYOUT_SHOTS=<dir> [LAYOUT_SHOTS_TAG=before|after]: save the PR's evidence screenshots.
 * LAYOUT_SHOTS_FOCUS=<selector> (r65): scroll that element to the top first. The shell
 * scrolls inside `.content`, so a plain shot shows the first screen only; `table` shows
 * each list's table instead (its cards on a phone, its sticky last column on a tablet).
 */
async function shoot(
  page: Page,
  name: string,
  widths: readonly number[] = [1366, 390],
  focus: string | undefined = process.env['LAYOUT_SHOTS_FOCUS'],
) {
  const dir = process.env['LAYOUT_SHOTS'];
  if (!dir) return;
  const tag = process.env['LAYOUT_SHOTS_TAG'] ?? 'shot';
  for (const width of widths) {
    await page.setViewportSize({ width, height: heightFor(width) });
    await page.evaluate(() => {
      const backdrop = document.querySelector<HTMLElement>('.sidebar-backdrop');
      if (backdrop && getComputedStyle(backdrop).display !== 'none') backdrop.click();
    });
    if (focus && (await page.locator(focus).count()) > 0) {
      await page
        .locator(focus)
        .first()
        .evaluate((el) => el.scrollIntoView({ block: 'start' }));
    }
    await page.waitForTimeout(400);
    await page.screenshot({ path: path.join(dir, `${name}-${width}-${tag}.png`) });
  }
}

test.describe('layout overflow: drawers and modals', () => {
  test.use({ storageState: { cookies: [], origins: [] } });

  test('billing page and invoice detail drawer (D2230 / D2231)', async ({ page }, testInfo) => {
    await seedBilling(page);
    await open(page, testInfo.project.use.baseURL as string, 'ROLE_HOSPITAL_ADMIN', '/billing');
    await expect(page.locator('.data-row').first()).toBeVisible();
    const found = await auditAtWidths(page, '/billing');
    await page.setViewportSize({ width: 1440, height: heightFor(1440) });
    for (const offender of await auditLayout(page)) {
      found.push({ where: '/billing', width: 1440, offender });
    }
    // D2231: at a laptop width the invoice list fits without its own sideways scrollbar.
    await page.setViewportSize({ width: 1366, height: 900 });
    const table = page.locator('.data-table');
    const fits = await table.evaluate((el) => el.scrollWidth <= el.clientWidth + 1);
    expect.soft(fits, 'the invoice table scrolls sideways at 1366px').toBe(true);
    await shoot(page, 'billing', [1440, 768, 390]);

    await page.setViewportSize({ width: 1366, height: 900 });
    await page.locator('.view-link').first().click();
    const drawer = page.locator('.detail-panel');
    await expect(drawer.getByText('OM-R53RF-782086')).toBeVisible();
    await expect(drawer.getByText('Tarif essai demo-r61', { exact: false })).toBeVisible();
    found.push(...(await auditAtWidths(page, '/billing invoice drawer')));
    await page.setViewportSize({ width: 1440, height: heightFor(1440) });
    for (const offender of await auditLayout(page)) {
      found.push({ where: '/billing invoice drawer', width: 1440, offender });
    }
    await drawer.locator('.payments-section').scrollIntoViewIfNeeded();
    await shoot(page, 'invoice-drawer', [1440, 768, 390]);
    expect(found, formatOffenders(found)).toEqual([]);
  });
});

/* ── Clinical drawers: one long, realistic record each ────────────────────── */

const RECORD_ID = '00000000-0000-0000-0000-0000000b2001';
const NOW = '2026-11-14T09:30:00Z';
const LONG_NOTE =
  'Douleur thoracique atypique depuis trois jours, irradiant vers le bras gauche, sans dyspnée';

/** Fields shared by the order / result / prescription rows of the clinical pages. */
const COMMON = {
  id: RECORD_ID,
  patientId: TEST_ID,
  patientFullName: LONG_NAME,
  patientDisplayName: LONG_NAME,
  patientName: LONG_NAME,
  patientEmail: 'evelyne.demo.ouedraogo@example.invalid',
  patientMrn: 'MRN-CHWP-2026-000123',
  hospitalId: TEST_ID,
  hospitalName: HOSPITAL,
  createdAt: NOW,
  updatedAt: NOW,
  notes: LONG_NOTE,
};

const IMAGING_ORDER = {
  ...COMMON,
  modality: 'CT',
  studyType: 'Scanner thoracique avec injection de produit de contraste',
  bodyRegion: 'Thorax',
  laterality: '',
  priority: 'URGENT',
  status: 'ORDERED',
  clinicalQuestion: LONG_NOTE,
  orderingProviderId: TEST_ID,
  orderingProviderName: 'Dr Aminata Sawadogo-Kaboré',
  orderedAt: NOW,
  scheduledDate: '2026-11-15',
  scheduledTime: '10:00',
  completedAt: null,
};

const LAB_ORDER = {
  ...COMMON,
  labOrderCode: 'LAB-20261114-8F3A21C9',
  labTestName: 'Numération formule sanguine complète (NFS) avec plaquettes',
  labTestCode: 'NFS-PLQ-2026',
  orderingStaffName: 'Dr Aminata Sawadogo-Kaboré',
  orderDatetime: NOW,
  status: 'COMPLETED',
  clinicalIndication: LONG_NOTE,
  medicalNecessityNote: LONG_NOTE,
  primaryDiagnosisCode: 'R07.4',
  additionalDiagnosisCodes: [],
  priority: 'ROUTINE',
  orderChannel: 'ELECTRONIC',
};

const LAB_RESULT = {
  ...COMMON,
  labOrderId: RECORD_ID,
  labOrderCode: LAB_ORDER.labOrderCode,
  labTestName: LAB_ORDER.labTestName,
  labTestCode: LAB_ORDER.labTestCode,
  resultValue: '13.4',
  resultUnit: 'g/dL',
  resultDate: NOW,
  referenceRanges: [],
  trendHistory: [],
  severityFlag: 'NORMAL',
  acknowledged: false,
  released: true,
};

const PRESCRIPTION = {
  ...COMMON,
  staffId: TEST_ID,
  staffFullName: 'Dr Aminata Sawadogo-Kaboré',
  encounterId: RECORD_ID,
  medicationName: 'Amoxicilline + acide clavulanique 1 g/125 mg comprimé pelliculé',
  medicationDisplayName: 'Amoxicilline + acide clavulanique 1 g/125 mg comprimé pelliculé',
  dosage: '1 comprimé',
  frequency: 'Toutes les 8 heures',
  route: 'ORAL',
  duration: '7 jours',
  quantity: 21,
  quantityUnit: 'comprimés',
  status: 'SIGNED',
};

const page1 = (rows: unknown[]) => ({
  content: rows,
  totalElements: rows.length,
  totalPages: 1,
  number: 0,
  size: 20,
  first: true,
  last: true,
});

interface DrawerCase {
  route: string;
  seed: (page: Page) => Promise<void>;
  /** The first row's "view details" control. */
  open: string;
  drawer: string;
}

const DRAWERS: DrawerCase[] = [
  {
    route: '/imaging',
    seed: async (page) => {
      await page.route('**/api/imaging/orders**', (r) =>
        r.request().url().includes(RECORD_ID)
          ? r.fulfill({ json: IMAGING_ORDER })
          : r.fulfill({ json: [IMAGING_ORDER] }),
      );
      await page.route('**/api/imaging/results/**', (r) => r.fulfill({ json: [] }));
    },
    open: '.action-group .action-link >> nth=0',
    drawer: '.detail-panel',
  },
  {
    route: '/lab',
    seed: async (page) => {
      await page.route('**/api/lab-orders**', (r) =>
        r.request().url().includes(RECORD_ID)
          ? r.fulfill({ json: { success: true, data: LAB_ORDER } })
          : r.fulfill({ json: { success: true, data: page1([LAB_ORDER]) } }),
      );
      await page.route(`**/api/lab-orders/${RECORD_ID}/**`, (r) =>
        r.fulfill({ json: { success: true, data: [] } }),
      );
    },
    open: '.view-link >> nth=0',
    drawer: '.detail-panel',
  },
  {
    route: '/lab-results',
    seed: async (page) => {
      await page.route('**/api/lab-results**', (r) =>
        r.request().url().includes(RECORD_ID)
          ? r.fulfill({ json: { success: true, data: LAB_RESULT } })
          : r.fulfill({ json: { success: true, data: page1([LAB_RESULT]) } }),
      );
      await page.route('**/api/lab-results/my-corrections', (r) => r.fulfill({ json: [] }));
    },
    open: '.view-link >> nth=0',
    drawer: '.detail-panel',
  },
  {
    route: '/prescriptions',
    seed: async (page) => {
      await page.route('**/api/prescriptions**', (r) =>
        r.request().url().includes(RECORD_ID)
          ? r.fulfill({ json: PRESCRIPTION })
          : r.fulfill({ json: page1([PRESCRIPTION]) }),
      );
    },
    open: '.view-link >> nth=0',
    drawer: '.detail-panel',
  },
];

test.describe('layout: prescription patient safety (D4111)', () => {
  test.use({ storageState: { cookies: [], origins: [] } });

  test('the patient name and blood group remain readable', async ({ page }, testInfo) => {
    const baseURL = testInfo.project.use.baseURL as string;
    await signInAs(page, 'ROLE_DOCTOR', baseURL);
    await installLocalIconFonts(page);
    const patient = {
      id: TEST_ID,
      firstName: 'Pengdwend\u00e9-LongueIdentit\u00e9',
      lastName: 'Yam\u00e9ogo',
      active: true,
    };
    await page.route(/\/api\/patients(?:\?.*)?$/, (r) => r.fulfill({ json: [patient] }));
    await page.route(`**/api/patients/${TEST_ID}/storyboard**`, (r) =>
      r.fulfill({
        json: {
          patient: {
            id: TEST_ID,
            fullName: 'Pengdwend\u00e9-LongueIdentit\u00e9 Yam\u00e9ogo',
            bloodType: null,
          },
          allergies: [],
          problems: [],
          hasHighSeverityAllergy: false,
          hasChronicProblem: false,
        },
      }),
    );
    await page.goto(`/prescriptions?new=1&patientId=${TEST_ID}`, { waitUntil: 'domcontentloaded' });
    const name = page.locator('.picker-chip .chip-name');
    await expect(name).toContainText('Pengdwend\u00e9-LongueIdentit\u00e9', { timeout: 60_000 });
    const blood = page.locator('[data-testid="patient-safety-blood-group"]');
    await expect(blood).toBeVisible();
    for (const width of [390, 768, 1440]) {
      await page.setViewportSize({ width, height: 900 });
      await expect
        .poll(() => name.evaluate((el) => el.scrollWidth <= el.clientWidth + 1))
        .toBe(true);
      await expect
        .poll(() => blood.evaluate((el) => el.getBoundingClientRect().width))
        .toBeGreaterThan(60);
      const screenshot = testInfo.outputPath(`prescription-${width}.png`);
      await page.screenshot({ path: screenshot });
      await testInfo.attach(`prescription-${width}`, {
        path: screenshot,
        contentType: 'image/png',
      });
    }
  });
});

/*
 * QA D2644 (r65): « Latéralité » shared its row with the full-width « Question
 * clinique » and was squeezed to an empty 60 px select (0 px at 390, its label
 * one letter per line). The select keeps a readable width at every width.
 */
test.describe('layout: the new imaging order form (D2644)', () => {
  test.use({ storageState: { cookies: [], origins: [] } });

  test('« Latéralité » stays readable at 1366, 1024, 768 and 390', async ({ page }, testInfo) => {
    await page.route('**/api/imaging/orders**', (r) => r.fulfill({ json: [IMAGING_ORDER] }));
    await page.route('**/api/imaging/results/**', (r) => r.fulfill({ json: [] }));
    await open(page, testInfo.project.use.baseURL as string, 'ROLE_DOCTOR', '/imaging');
    await page
      .locator('button.btn-primary')
      .filter({ hasText: /Nouvelle demande|New (imaging )?order/i })
      .first()
      .click();
    const select = page.locator('#img-laterality');
    await expect(select).toBeVisible();
    for (const width of LAYOUT_WIDTHS) {
      await page.setViewportSize({ width, height: heightFor(width) });
      const field = await select.boundingBox();
      const label = await page.locator('label[for="img-laterality"]').boundingBox();
      expect(field?.width ?? 0, `select width @${width}`).toBeGreaterThanOrEqual(150);
      expect(label?.height ?? 99, `label on one line @${width}`).toBeLessThan(32);
    }
    await shoot(page, 'imaging-new-order', LAYOUT_WIDTHS);
  });
});

test.describe('layout overflow: clinical drawers', () => {
  test.use({ storageState: { cookies: [], origins: [] } });

  for (const c of DRAWERS) {
    test(`drawer fits: ${c.route}`, async ({ page }, testInfo) => {
      await c.seed(page);
      await open(page, testInfo.project.use.baseURL as string, roleFor(c.route), c.route);
      await page.locator(c.open).click();
      await expect(page.locator(c.drawer)).toBeVisible();
      const found = await auditAtWidths(page, `${c.route} drawer`);
      await shoot(page, `drawer-${c.route.replace(/\W+/g, '')}`, [1366, 1024]);
      expect(found, formatOffenders(found)).toEqual([]);
    });
  }
});

const PATIENT = {
  id: TEST_ID,
  firstName: 'Évelyne',
  lastName: 'Démo-Ouédraogo Kaboré-Sawadogo',
  dateOfBirth: '1988-03-14',
  gender: 'FEMALE',
  mrn: 'MRN-CHWP-2026-000123',
  address: 'Secteur 15, rue 15.234, porte 112, Ouaga 2000',
  city: 'Ouagadougou',
  country: 'Burkina Faso',
  phoneNumberPrimary: '+226 70 00 00 00',
  email: 'evelyne.demo.ouedraogo@example.invalid',
  emergencyContactName: 'Boureima Démo-Ouédraogo',
  emergencyContactPhone: '+226 76 00 00 00',
  emergencyContactRelationship: 'Conjoint',
  bloodType: 'O+',
  allergies: 'Pénicilline (urticaire généralisée), arachide',
  hospitalId: TEST_ID,
  hospitalName: HOSPITAL,
  active: true,
};

test.describe('layout overflow: patient record panels', () => {
  test.use({ storageState: { cookies: [], origins: [] } });

  test('every record section and tab fits', async ({ page }, testInfo) => {
    test.setTimeout(120_000);
    await page.route(`**/api/patients/${TEST_ID}`, (r) => r.fulfill({ json: PATIENT }));
    await page.route(`**/api/patients/${TEST_ID}?**`, (r) => r.fulfill({ json: PATIENT }));
    const path = `/patients/${TEST_ID}`;
    await open(page, testInfo.project.use.baseURL as string, 'ROLE_DOCTOR', path);
    await expect(page.locator('.section-tab').first()).toBeVisible();
    const found: Awaited<ReturnType<typeof auditAtWidths>> = [];
    const sections = await page.locator('.section-tab').count();
    expect(sections, 'the record shows its sections').toBeGreaterThan(1);
    for (let s = 0; s < sections; s++) {
      await page.setViewportSize({ width: 1366, height: 900 });
      await page.locator('.section-tab').nth(s).click();
      const tabs = Math.max(1, await page.locator('.sub-tabs .tab').count());
      for (let t = 0; t < tabs; t++) {
        await page.setViewportSize({ width: 1366, height: 900 });
        const tab = page.locator('.sub-tabs .tab').nth(t);
        if (await tab.count()) await tab.click();
        const name = await page
          .locator('.sub-tabs .tab.active, .section-tab.active')
          .last()
          .innerText()
          .catch(() => `section ${s}`);
        found.push(...(await auditAtWidths(page, `${path} [${name.trim()}]`)));
      }
    }
    expect(found, formatOffenders(found)).toEqual([]);
  });
});

/* ── Admin tables with rows (QA D2321, r63) ──────────────────────────────────
   An empty list has no row actions to lose; these pages get three long rows so
   the row-action rule (helpers/layout-audit.ts) has something to measure. */

const ROW = {
  id: RECORD_ID,
  name: 'Centre Hospitalier Universitaire Wend-Panga de Ouagadougou',
  code: 'CHU-WP-OUAGA-2026',
  firstName: 'Aminata',
  lastName: 'Sawadogo-Kaboré',
  fullName: 'Aminata Sawadogo-Kaboré',
  username: 'aminata.sawadogo.kabore',
  email: 'aminata.sawadogo.kabore@wend-panga.example.invalid',
  phoneNumber: '+226 70 00 00 00',
  roles: ['ROLE_HOSPITAL_ADMIN', 'ROLE_BILLING_SPECIALIST'],
  roleName: 'ROLE_HOSPITAL_ADMIN',
  authority: 'ROLE_HOSPITAL_ADMIN',
  description: 'Administration de l’établissement, facturation et caisse',
  permissions: [],
  active: true,
  status: 'ACTIVE',
  type: 'HOSPITAL',
  city: 'Ouagadougou',
  address: 'Secteur 15, rue 15.234, Ouaga 2000',
  country: 'Burkina Faso',
  organizationName: 'Réseau de santé Wend-Panga',
  hospitalId: TEST_ID,
  hospitalName: HOSPITAL,
  departmentName: 'Médecine interne et maladies infectieuses',
  jobTitle: 'Médecin-chef de service',
  licenseNumber: 'CNOM-BF-2026-000123',
  eventType: 'DATA_CREATED',
  userName: 'aminata.sawadogo.kabore',
  resourceName: 'Facture CHWF2396-2026-000046',
  entityType: 'BILLING_INVOICE',
  ipAddress: '2001:db8:a9af:12::1',
  eventTimestamp: NOW,
  createdAt: NOW,
  updatedAt: NOW,
};
const ROWS = [1, 2, 3].map((n) => ({ ...ROW, id: `${RECORD_ID.slice(0, -1)}${n}` }));

const ADMIN_TABLES: { route: string; seed: (page: Page) => Promise<void> }[] = [
  {
    route: '/users',
    seed: (p) => p.route('**/api/users**', (r) => r.fulfill({ json: page1(ROWS) })),
  },
  {
    route: '/staff',
    seed: async (p) => {
      await p.route('**/api/staff**', (r) => r.fulfill({ json: ROWS }));
      await p.route('**/api/staff/hospital/**', (r) => r.fulfill({ json: page1(ROWS) }));
    },
  },
  {
    route: '/hospitals',
    seed: (p) => p.route('**/api/hospitals**', (r) => r.fulfill({ json: ROWS })),
  },
  {
    route: '/organizations',
    seed: (p) => p.route('**/api/organizations**', (r) => r.fulfill({ json: page1(ROWS) })),
  },
  {
    route: '/roles',
    seed: (p) => p.route('**/api/roles**', (r) => r.fulfill({ json: ROWS })),
  },
  {
    route: '/departments',
    seed: async (p) => {
      await p.route('**/api/hospitals**', (r) => r.fulfill({ json: [ROW] }));
      await p.route('**/api/departments**', (r) => r.fulfill({ json: page1(ROWS) }));
    },
  },
  {
    route: '/audit-logs',
    // r104 (Low): a full-length IPv6 address, which ran past its card on a phone.
    seed: (p) =>
      p.route('**/api/audit-logs?**', (r) =>
        r.fulfill({
          json: page1(
            ROWS.map((row) => ({ ...row, ipAddress: '2001:0db8:85a3:0000:0000:8a2e:0370:7334' })),
          ),
        }),
      ),
  },
];

test.describe('layout overflow: admin tables with rows (D2320 / D2321)', () => {
  test.use({ storageState: { cookies: [], origins: [] } });

  for (const c of ADMIN_TABLES) {
    test(`rows and actions fit: ${c.route}`, async ({ page }, testInfo) => {
      await c.seed(page);
      await open(page, testInfo.project.use.baseURL as string, roleFor(c.route), c.route);
      await expect(
        page
          .locator('tbody tr, [class*="card"]')
          .filter({ hasText: /sawadogo|wend-panga|CHU-WP/i })
          .first(),
      ).toBeVisible();
      const found = await auditAtWidths(page, c.route, TABLE_WIDTHS);
      await shoot(page, `table-${c.route.replace(/\W+/g, '')}`, [1024, 390]);
      expect(found, formatOffenders(found)).toEqual([]);
    });
  }
});

/* ── Organisations with the menu open (QA r128) ───────────────────────────────
   At 1024 px with the menu open (260 px) the list has 714 px, and every column was already at
   its least width: an organisation code written as one token made the table 11 to 23 px wider
   than its box, and the edge of « Actif » went under the pinned actions. The rows above did not
   show it (their codes break at a hyphen). No heading is cut inside a word to make the room
   (r127 A-20): the rule below reads every heading word by word. */

const ORGANISATION_ROWS = [
  {
    name: 'Centre Hospitalier Universitaire Wend-Panga de Ouagadougou',
    code: 'CHU-WP-OUAGA-2020',
    type: 'ACADEMIC_MEDICAL_CENTER',
  },
  { name: 'Org Démo Wend-Panga — FICTIF', code: 'ORGDEMO2026', type: 'HOSPITAL_CHAIN' },
  {
    name: 'Réseau-de-santé-Wend-Panga-et-centres-associés-du-Kadiogo',
    code: 'CHU-WP-OUAGA-2022',
    type: 'RESEARCH_INSTITUTION',
    lifecycleState: 'SUSPENDED',
  },
  { name: 'Clinique', code: 'TEST', type: 'HOSPITAL' },
].map((org, i) => ({
  lifecycleState: 'ACTIVE',
  ...org,
  id: `${RECORD_ID.slice(0, -1)}${i + 1}`,
  description: 'demo-r128 — organisation de démonstration fictive du réseau Wend-Panga',
  active: true,
  createdAt: NOW,
  updatedAt: NOW,
  primaryContactEmail: 'direction.generale@wend-panga.example.invalid',
  primaryContactPhone: '+226 70 00 00 00',
  defaultTimezone: 'Africa/Ouagadougou',
  onboardingNotes: '',
  hospitals: Array.from({ length: i === 0 ? 12 : i }, (_, n) => ({ id: `h${n}` })),
}));

test.describe('layout overflow: organisations with the menu open (r128)', () => {
  test.use({ storageState: { cookies: [], origins: [] } });

  test('the list fits its box, « Actif » clear of the pinned actions, no heading cut in a word', async ({
    page,
  }, testInfo) => {
    await page.route('**/api/organizations?**', (r) =>
      r.fulfill({ json: page1(ORGANISATION_ROWS) }),
    );
    await open(page, testInfo.project.use.baseURL as string, 'ROLE_SUPER_ADMIN', '/organizations');
    await expect(page.locator('tbody .org-name').first()).toBeVisible();
    expect(await page.evaluate(() => document.documentElement.lang)).toBe('fr');

    const found: string[] = [];
    for (const width of testWidths(TABLE_WIDTHS)) {
      await page.setViewportSize({ width, height: heightFor(width) });
      await page.evaluate(
        () => new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r))),
      );
      const seen = await page.evaluate(() => {
        const out: string[] = [];
        const wrapper = document.querySelector<HTMLElement>('.table-wrapper')!;
        const table = wrapper.querySelector<HTMLElement>('table')!;
        const sidebar = document.querySelector<HTMLElement>('.sidebar')!.getBoundingClientRect();
        const menuOpen = sidebar.left >= 0 && sidebar.width >= 240;
        // A heading word is on one line: a word cut in two has boxes on two lines.
        for (const th of table.querySelectorAll<HTMLElement>('thead th')) {
          if (th.getBoundingClientRect().width === 0) continue; // card mode: no heading row
          const walker = document.createTreeWalker(th, NodeFilter.SHOW_TEXT);
          for (let node = walker.nextNode(); node; node = walker.nextNode()) {
            for (const word of (node.textContent ?? '').matchAll(/\S+/g)) {
              const range = document.createRange();
              range.setStart(node, word.index);
              range.setEnd(node, word.index + word[0].length);
              const tops = new Set([...range.getClientRects()].map((box) => Math.round(box.top)));
              if (tops.size > 1) out.push(`heading « ${word[0]} » is cut inside the word`);
            }
          }
        }
        return {
          out,
          menuOpen,
          over: table.scrollWidth - wrapper.clientWidth,
          covered: [...table.querySelectorAll<HTMLElement>('tbody tr')].flatMap((row) => {
            const badge = row.querySelector<HTMLElement>('.status-badge')!.getBoundingClientRect();
            const actions = row
              .querySelector<HTMLElement>('td:last-child')!
              .getBoundingClientRect();
            const under = Math.round(badge.right - actions.left);
            return under > 0 ? [under] : [];
          }),
        };
      });
      found.push(...seen.out.map((line) => `@${width}: ${line}`));
      // Below the desktop width the list scrolls under its pinned column, then becomes cards.
      if (width < 1024) continue;
      if (!seen.menuOpen) found.push(`@${width}: the menu is not open`);
      if (seen.over > 0) found.push(`@${width}: the table is ${seen.over} px wider than its box`);
      if (seen.covered.length > 0)
        found.push(`@${width}: the status is ${seen.covered[0]} px under the pinned actions`);
    }
    await shoot(page, 'organisations-menu-open', [1024]);
    expect(found, found.join('\n')).toEqual([]);
  });
});

/* ── Front desk and ward lists with rows (QA D2241 / D2242 / D2246, r63) ──── */

const DESK = {
  ...ROW,
  id: RECORD_ID,
  patientId: TEST_ID,
  patientName: LONG_NAME,
  patientFullName: LONG_NAME,
  mrn: 'MRN-CHWP-2026-000123',
  dateOfBirth: '1988-03-14',
  gender: 'FEMALE',
  appointmentId: RECORD_ID,
  encounterId: RECORD_ID,
  appointmentDate: '2026-11-19',
  appointmentTime: '09:30',
  startTime: '09:30',
  endTime: '10:00',
  providerName: 'Dr Aminata Sawadogo-Kaboré',
  staffName: 'Dr Aminata Sawadogo-Kaboré',
  departmentName: 'Médecine interne et maladies infectieuses',
  appointmentReason: 'Première consultation de médecine générale',
  reason: 'Première consultation de médecine générale',
  status: 'SCHEDULED',
  priority: 'ROUTINE',
  waitMinutes: 42,
  hasInsuranceIssue: true,
  hasOutstandingBalance: true,
  registrationDate: NOW,
  requestedDateFrom: '2026-11-20',
  requestedDateTo: '2026-11-27',
  preferredProviderName: 'Dr Aminata Sawadogo-Kaboré',
  dueAt: NOW,
  roomBed: 'Médecine B — chambre 12, lit 2',
};
const DESK_ROWS = [1, 2, 3].map((n) => ({ ...DESK, id: `${RECORD_ID.slice(0, -1)}${n}` }));

const FRONT_DESK: {
  route: string;
  role: string;
  seed: (page: Page) => Promise<void>;
  then?: (page: Page) => Promise<void>;
  label?: string;
  /** false: a summary page with no seeded rows to wait for. */
  rows?: boolean;
}[] = [
  {
    route: '/patients',
    role: 'ROLE_RECEPTIONIST',
    seed: async (p) => {
      await p.route('**/api/patients', (r) => r.fulfill({ json: DESK_ROWS }));
      await p.route('**/api/patients?**', (r) => r.fulfill({ json: DESK_ROWS }));
    },
  },
  {
    route: '/appointments',
    role: 'ROLE_RECEPTIONIST',
    seed: (p) => p.route('**/api/appointments**', (r) => r.fulfill({ json: DESK_ROWS })),
  },
  {
    route: '/registrations',
    role: 'ROLE_RECEPTIONIST',
    seed: (p) => p.route('**/api/registrations**', (r) => r.fulfill({ json: DESK_ROWS })),
  },
  {
    route: '/nurse-station',
    role: 'ROLE_NURSE',
    seed: (p) => p.route('**/api/nurse/vitals/due**', (r) => r.fulfill({ json: DESK_ROWS })),
  },
  {
    route: '/reception',
    role: 'ROLE_RECEPTIONIST',
    seed: async (p) => {
      await p.route('**/api/reception/queue**', (r) => r.fulfill({ json: DESK_ROWS }));
      await p.route('**/api/reception/payments/pending**', (r) => r.fulfill({ json: DESK_ROWS }));
      await p.route('**/api/reception/waitlist**', (r) =>
        r.fulfill({ json: DESK_ROWS.map((w) => ({ ...w, status: 'WAITING' })) }),
      );
    },
  },
  {
    route: '/reception',
    label: '/reception [waitlist]',
    role: 'ROLE_RECEPTIONIST',
    seed: (p) =>
      p.route('**/api/reception/waitlist**', (r) =>
        r.fulfill({ json: DESK_ROWS.map((w) => ({ ...w, status: 'WAITING' })) }),
      ),
    then: async (p) => {
      await p
        .getByRole('button', { name: /Liste d’attente|Waitlist/i })
        .first()
        .click();
      await expect(p.getByText(/sawadogo/i).first()).toBeVisible();
    },
  },
  {
    route: '/dashboard',
    label: '/dashboard [receptionist]',
    role: 'ROLE_RECEPTIONIST',
    rows: false,
    seed: async (p) => {
      await p.route('**/api/reception/queue**', (r) => r.fulfill({ json: DESK_ROWS }));
      await p.route('**/api/reception/dashboard/summary**', (r) =>
        r.fulfill({
          json: {
            date: '2026-11-19',
            hospitalId: TEST_ID,
            scheduledToday: 1248,
            arrivedCount: 1036,
            waitingCount: 357,
            inProgressCount: 214,
            noShowCount: 128,
            completedCount: 1009,
            walkInCount: 486,
          },
        }),
      );
    },
  },
  /* Ward (QA D2280–D2288, r63): the tablet at 768 is the main ward device. */
  {
    route: '/nurse-station',
    label: '/nurse-station [workboard]',
    role: 'ROLE_NURSE',
    seed: (p) => p.route('**/api/nurse/workboard**', (r) => r.fulfill({ json: DESK_ROWS })),
    then: async (p) => {
      await p
        .locator('[data-testid="section-workboard"], button')
        .filter({ hasText: /Tableau de travail|Workboard/i })
        .first()
        .click();
    },
  },
  {
    route: '/admissions',
    role: 'ROLE_NURSE',
    seed: async (p) => {
      await p.route('**/api/admissions', (r) => r.fulfill({ json: DESK_ROWS }));
      await p.route('**/api/admissions?**', (r) => r.fulfill({ json: DESK_ROWS }));
    },
  },
  {
    route: '/bed-board',
    role: 'ROLE_NURSE',
    rows: false,
    seed: (p) =>
      p.route('**/api/transfers/pending**', (r) =>
        r.fulfill({
          json: DESK_ROWS.map((t) => ({
            ...t,
            admissionId: RECORD_ID,
            fromBedLabel: 'MED1/M1-04',
            fromWardName: 'Médecine interne B — aile nord',
            toBedLabel: 'URGA/U-01',
            toWardName: 'Unité des urgences adultes et soins continus',
            transferType: 'INTRA_HOSPITAL',
            status: 'PENDING',
            reason: 'Surveillance rapprochée après dégradation hémodynamique nocturne',
            requestedByName: 'Inf. Salimata Ouédraogo-Compaoré',
            requestedAt: NOW,
          })),
        }),
      ),
  },
  {
    route: '/emar',
    label: '/emar [dose panel]',
    role: 'ROLE_NURSE',
    seed: (p) =>
      p.route('**/api/nurse/medications/mar**', (r) =>
        r.fulfill({
          json: DESK_ROWS.map((t) => ({
            ...t,
            medication: 'Amoxicilline + acide clavulanique 1 g/125 mg comprimé pelliculé',
            dose: '1 comprimé',
            route: 'ORAL',
            routeCode: 'PO',
            dueTime: NOW,
            status: 'PENDING',
          })),
        }),
      ),
    then: async (p) => {
      await p
        .getByText(/Amoxicilline/)
        .first()
        .click();
    },
  },
  /* Clinical lists (QA D2262 / D2301, r63): actions on screen at every width. */
  {
    route: '/pharmacy/dispensing',
    role: 'ROLE_PHARMACIST',
    rows: false,
    seed: async (p) => {
      await p.route('**/api/pharmacy-registry**', (r) => r.fulfill({ json: page1([ROW]) }));
      // r104 (Low): the queue as a pharmacist sees it, so its columns are measured full: the patient
      // and prescriber objects the row reads (a flat `prescriberName` left both cells empty), a
      // prepared fill (« Remettre au patient », « Annuler la préparation »), a fill another
      // pharmacist holds, and a drug name joined by a slash. The pinned « Actions » column covered
      // « Prescripteur » at 1440 with these rows.
      await p.route('**/api/pharmacy/dispense/settings', (r) =>
        r.fulfill({ json: { data: { readyForCollectionEnabled: true, queueClaimEnabled: true } } }),
      );
      await p.route('**/api/pharmacy/dispense/work-queue**', (r) =>
        r.fulfill({
          json: {
            data: page1(
              DESK_ROWS.map((d, i) => ({
                ...d,
                prescriptionId: d.id,
                medicationName:
                  i === 2
                    ? 'Sulfaméthoxazole/Triméthoprime 800 mg/160 mg comprimé'
                    : 'Amoxicilline + acide clavulanique 1 g/125 mg comprimé pelliculé',
                dosage: '1 comprimé',
                // QA DV-06: a route under the dose (« Intraveineuse (IV) »), the longest word of that
                // column: with it the queue was 5 px wider than its frame at 1440.
                route: 'INTRAVENOUS',
                frequency: 'Toutes les 8 heures',
                quantity: 21,
                prescriberName: 'Dr Aminata Sawadogo-Kaboré',
                patient: {
                  id: TEST_ID,
                  firstName: 'Évelyne',
                  lastName: 'Démo-Ouédraogo',
                  mrn: 'MRN-CHWP-2026-000123',
                  dateOfBirth: '1988-03-14',
                },
                staff: { user: { firstName: 'Aminata', lastName: 'Sawadogo-Kaboré' } },
                status: i === 1 ? 'PARTIALLY_FILLED' : 'SIGNED',
                readyForCollection:
                  i === 0
                    ? {
                        dispenseId: d.id,
                        readyAt: '2026-11-19T09:00:00',
                        preparedByName: 'Préparateur Démo',
                        quantity: 21,
                        unit: 'comprimés',
                      }
                    : undefined,
                claim:
                  i === 1
                    ? {
                        mine: false,
                        claimedByName: 'Pharmacien Démo-Zongo',
                        claimedAt: '2026-11-19T09:00:00',
                      }
                    : undefined,
              })),
            ),
          },
        }),
      );
    },
  },
  {
    route: '/discharge',
    role: 'ROLE_DOCTOR',
    rows: false,
    seed: (p) => p.route('**/api/discharge-summaries/**', (r) => r.fulfill({ json: DESK_ROWS })),
  },
  /* Patient portal (QA D2345–D2347, r63): the phone is the patient's device. */
  {
    route: '/my-family-access',
    label: '/my-family-access [grant form + tables]',
    role: 'ROLE_PATIENT',
    seed: async (p) => {
      const proxies = DESK_ROWS.map((d) => ({
        ...d,
        grantorPatientId: TEST_ID,
        grantorName: LONG_NAME,
        proxyUserId: TEST_ID,
        proxyUsername: 'boureima.demo.ouedraogo',
        proxyDisplayName: 'boureima.demo.ouedraogo',
        relationship: 'SPOUSE',
        status: 'ACTIVE',
        permissions: 'APPOINTMENTS,LAB_RESULTS,MEDICATIONS',
        expiresAt: '2027-11-19T00:00:00Z',
      }));
      await p.route('**/api/me/patient/proxies**', (r) => r.fulfill({ json: { data: proxies } }));
      await p.route('**/api/me/patient/proxy-access**', (r) =>
        r.fulfill({ json: { data: proxies } }),
      );
    },
    then: async (p) => {
      await p
        .locator('.btn-primary')
        .filter({ hasText: /Accorder|Grant/i })
        .first()
        .click();
    },
  },
  /* QA D2342 (r63): the patient's imaging reports, read on a phone. */
  {
    route: '/my-imaging',
    label: '/my-imaging [reports + addendum + images]',
    role: 'ROLE_PATIENT',
    seed: (p) =>
      p.route('**/api/me/patient/imaging', (r) =>
        r.fulfill({
          json: {
            data: [1, 2].map((n) => ({
              imagingOrderId: `${RECORD_ID.slice(0, -1)}${n}`,
              modality: 'XRAY',
              studyType: 'Radiographie thoracique de face et de profil, contrôle post-opératoire',
              bodyRegion: 'Thorax — champs pulmonaires et médiastin supérieur',
              laterality: 'BILATERAL',
              orderedAt: NOW,
              hospitalName: 'Centre hospitalier universitaire Yalgado Ouédraogo de Ouagadougou',
              reports: [
                {
                  id: `${RECORD_ID.slice(0, -1)}${n}`,
                  reportStatus: 'FINAL',
                  reportVersion: 1,
                  findings:
                    'Silhouette cardiaque de taille normale. Absence d’épanchement pleural. Parenchyme pulmonaire sans foyer de condensation systématisé.',
                  impression: 'Radiographie thoracique sans anomalie décelable.',
                  signedByName: 'Dr Aminata Sawadogo-Kaboré',
                  signedAt: NOW,
                },
                {
                  id: `${RECORD_ID.slice(0, -2)}9${n}`,
                  reportStatus: 'ADDENDUM',
                  reportVersion: 2,
                  findings: 'Comparaison avec le cliché du 12/11/2026 : aspect superposable.',
                  signedByName: 'Dr Aminata Sawadogo-Kaboré',
                  signedAt: NOW,
                },
              ],
              images: [1, 2, 3, 4, 5].map((i) => ({
                id: `${RECORD_ID.slice(0, -2)}${n}${i}`,
                contentType: i === 5 ? 'application/pdf' : 'image/png',
                sizeBytes: 1024,
                caption: i === 1 ? 'Incidence de face, inspiration profonde' : null,
              })),
            })),
          },
        }),
      ),
  },
];

test.describe('layout overflow: front desk and ward lists (D2241 / D2242 / D2246)', () => {
  test.use({ storageState: { cookies: [], origins: [] } });

  for (const c of FRONT_DESK) {
    test(`rows and actions fit: ${c.label ?? c.route}`, async ({ page }, testInfo) => {
      await c.seed(page);
      await open(page, testInfo.project.use.baseURL as string, c.role, c.route);
      if (c.then) await c.then(page);
      // The seeded rows are on screen (an empty list has no actions to lose).
      if (c.rows !== false) {
        await expect(
          page.getByText(/Démo-Ouédraogo|MRN-CHWP|sawadogo|boureima\.demo/i).first(),
        ).toBeVisible();
      }
      const found = await auditAtWidths(page, c.label ?? c.route, TABLE_WIDTHS);
      await shoot(page, `list-${(c.label ?? c.route).replace(/\W+/g, '-')}`, [1024, 768, 390]);
      expect(found, formatOffenders(found)).toEqual([]);
    });
  }
});

/* ── r64 (QA D2461 / D2431–D2436 / D2400): dialogs and money screens ────────
   A dialog is never wider than the screen; the money screens' tables fit
   their card or scroll in place with a cue; the patient's insured invoice card
   keeps its text readable on a phone. Each case opens the screen QA failed. */

const PAYER_PLAN_ID = `${RECORD_ID.slice(0, -1)}7`;
const PAYER = {
  id: RECORD_ID,
  hospitalId: TEST_ID,
  code: 'MUT-TEST-A-R64',
  name: 'Mutuelle des agents de santé du Kadiogo, régime complémentaire',
  payerType: 'MUTUELLE',
  active: true,
  plans: [
    {
      id: PAYER_PLAN_ID,
      payerId: RECORD_ID,
      code: 'FORMULE-ESSENTIELLE-2026',
      name: 'Formule essentielle hospitalisation et consultations 2026',
      defaultCoveragePercent: 80,
      perInvoiceCeiling: 250_000,
      annualCeilingPerBeneficiary: 1_500_000,
      effectiveFrom: '2026-01-01',
      status: 'IN_FORCE',
      linkable: true,
      terms: [1, 2].map((n) => ({
        id: `terms-${n}`,
        defaultCoveragePercent: 70 + n * 5,
        perInvoiceCeiling: 250_000,
        annualCeilingPerBeneficiary: 1_500_000,
        effectiveFrom: `202${4 + n}-01-01`,
        effectiveTo: n === 1 ? '2025-12-31' : null,
        status: n === 1 ? 'ENDED' : 'IN_FORCE',
        changeReason: 'Avenant numéro 3 à la convention signé avec le conseil',
        createdByName: 'Aminata Sawadogo-Kaboré',
      })),
      rules: [1, 2].map((n) => ({
        id: `rule-${n}`,
        planId: PAYER_PLAN_ID,
        category: 'LABORATORY',
        priceListItemCode: `NFS-HEMOGRAMME-COMPLET-${n}`,
        priceListItemLabel: 'Numération formule sanguine et plaquettes (hémogramme complet)',
        coveragePercent: 60,
        excluded: false,
        perActCeiling: 2_000,
        effectiveFrom: '2026-01-01',
        status: 'IN_FORCE',
        endReason: n === 2 ? 'Remplacée par la règle de la convention 2027' : null,
      })),
    },
  ],
};

/** Billing plan PR 10: one cashier's till with long names and large amounts. */
const CASH_SESSION = {
  id: 'cs-1',
  till: 'BILLING',
  cashierId: 'u-1',
  cashierName: 'Aminata Sawadogo-Kaboré',
  businessDate: '2026-11-19',
  status: 'OPEN',
  closeRound: 0,
  mine: true,
  methods: [
    {
      method: 'CASH',
      operator: null,
      inCount: 12,
      inAmount: 1_245_500,
      outCount: 1,
      outAmount: 50,
      expected: 1_245_450,
    },
    {
      method: 'MOBILE_MONEY',
      operator: 'ORANGE_MONEY',
      inCount: 7,
      inAmount: 386_000,
      outCount: 0,
      outAmount: 0,
      expected: 386_000,
    },
  ],
  totalIn: 1_631_500,
  totalOut: 50,
  totalExpected: 1_631_450,
  cashToCount: 1_245_450,
  totalDifference: null,
  counts: [],
  movements: [1, 2, 3].map((n) => ({
    id: `m-${n}`,
    kind: 'PAYMENT',
    direction: 'IN',
    at: NOW,
    document: `CHWF2396-2026-00004${n}`,
    patientName: LONG_NAME,
    method: 'MOBILE_MONEY',
    operator: 'ORANGE_MONEY',
    reference: 'OM-R53RF-782086-2026',
    amount: 1_245_500,
    status: 'CONFIRMED',
  })),
};

const DIALOGS: {
  label: string;
  route: string;
  role: string;
  seed?: (page: Page) => Promise<unknown>;
  then: (page: Page) => Promise<void>;
  /** The part of the screen the PR's evidence shot scrolls to. */
  focus?: string;
}[] = [
  {
    label: '/referrals [Nouvelle orientation] (D2461)',
    route: '/referrals',
    role: 'ROLE_DOCTOR',
    then: async (p) => {
      await p
        .locator('.btn-primary')
        .filter({ hasText: /Nouvelle orientation|New referral/i })
        .first()
        .click();
      await expect(p.locator('[role="dialog"]').first()).toBeVisible();
    },
  },
  {
    // Billing plan PR 10 (D2325, D2714): the counted close replaced the read-only closing (D2432).
    label: '/billing [Clôture de caisse] (D2432)',
    route: '/billing',
    focus: '[data-testid="cash-session-methods-BILLING"]',
    role: 'ROLE_BILLING_SPECIALIST',
    seed: async (p) => {
      // QA D6207 (r94): no till left open from an earlier day.
      await p.route('**/api/cash-sessions/left-open**', (r) => r.fulfill({ json: [] }));
      await p.route('**/api/cash-sessions/mine**', (r) => r.fulfill({ json: [CASH_SESSION] }));
    },
    then: async (p) => {
      await p.locator('[data-testid="cash-closing-toggle"]').click();
      await expect(p.locator('[data-testid="cash-to-count"]')).toBeVisible();
    },
  },
  {
    label: '/billing/caisses [Caisses du jour] (D2326)',
    route: '/billing/caisses',
    focus: '[data-testid="cash-supervisor-table"]',
    role: 'ROLE_HOSPITAL_ADMIN',
    seed: async (p) => {
      await p.route('**/api/cash-sessions?**', (r) =>
        r.fulfill({
          json: [
            {
              ...CASH_SESSION,
              mine: false,
              status: 'CLOSED',
              closeRound: 1,
              // PR 10 review: a shortage and a surplus that net to zero are flagged under the cash difference.
              totalDifference: 0,
              cashDifference: -125_500,
              differenceLines: 2,
            },
          ],
        }),
      );
      // PR 10 review (QA D2703): the lines removed from invoices that day, long line, reason and name.
      await p.route('**/api/cash-sessions/removed-lines**', (r) =>
        r.fulfill({
          json: [
            {
              id: 'removed-1',
              invoiceNumber: 'TWP-2026-000040',
              line: 'Radiographie du thorax de face et de profil avec interprétation du radiologue',
              quantity: 1,
              unitPrice: 1_250_000,
              reason:
                'Acte non réalisé : le patient est reparti avant la radiographie, la ligne est retirée avant émission',
              removedByName: 'Aminata Sawadogo-Kaboré',
              removedAt: '2026-11-20T09:30:00',
            },
          ],
        }),
      );
    },
    then: async (p) => {
      await expect(p.locator('[data-testid="cash-supervisor-table"]')).toBeVisible();
      await expect(p.locator('[data-testid="cash-removed-lines"]')).toBeVisible();
    },
  },
  {
    // QA r117 M-02 / M-10: the unlinked prices, and a price opened under its own line.
    label: '/billing/tarifs [prix à lier, prix ouvert] (r117)',
    route: '/billing/tarifs',
    focus: '[data-testid="price-list-detail"]',
    role: 'ROLE_HOSPITAL_ADMIN',
    seed: async (p) => {
      const price = {
        id: RECORD_ID,
        hospitalId: TEST_ID,
        code: 'CS-SPECIALISTE-NUIT',
        label:
          'Consultation spécialisée de nuit et des jours fériés, avec avis du médecin de garde',
        category: 'CONSULTATION',
        linkType: null,
        linkKey: null,
        active: true,
        currentPrice: {
          id: 'v1',
          unitPrice: 1_250_000,
          effectiveFrom: '2026-12-01',
          status: 'IN_FORCE',
          changeReason: 'Alignement sur la convention signée avec les organismes payeurs',
          createdByName: LONG_NAME,
          createdAt: '2026-12-01T08:00:00',
        },
      };
      await p.route('**/api/billing/price-list**', (r) => {
        const url = r.request().url();
        if (url.includes('/link-gaps')) {
          return r.fulfill({
            json: [
              {
                linkType: 'SYSTEM',
                linkKey: 'BED_DAY_OBSERVATION',
                name: null,
                uses: 12,
                billedAs: 'BED_DAY',
              },
              {
                linkType: 'PROCEDURE_CODE',
                linkKey: null,
                name: 'Suture d’une plaie profonde de l’avant-bras avec exploration sous anesthésie locale',
                uses: 104,
                billedAs: null,
              },
            ],
          });
        }
        return r.fulfill({
          json: url.includes(RECORD_ID) ? { ...price, history: [price.currentPrice] } : [price],
        });
      });
    },
    then: async (p) => {
      await expect(p.locator('[data-testid="price-link-gap"]')).toHaveCount(2);
      await p.locator('[data-testid="price-list-row-CS-SPECIALISTE-NUIT"] button').first().click();
      await expect(p.locator('[data-testid="price-list-detail"]')).toBeVisible();
    },
  },
  {
    label: '/billing/organismes [payer detail] (D2436)',
    route: '/billing/organismes',
    focus: '[data-testid="payers-terms-FORMULE-ESSENTIELLE-2026"]',
    role: 'ROLE_HOSPITAL_ADMIN',
    seed: (p) =>
      p.route('**/api/billing/payers**', (r) =>
        r.fulfill({ json: r.request().url().includes(RECORD_ID) ? PAYER : [PAYER] }),
      ),
    then: async (p) => {
      await p.locator('[data-testid="payers-row-MUT-TEST-A-R64"] .link-button').click();
      await expect(
        p.locator('[data-testid="payers-terms-FORMULE-ESSENTIELLE-2026"]'),
      ).toBeVisible();
    },
  },
  {
    label: '/my-billing [insured invoice] (D2431)',
    route: '/my-billing',
    role: 'ROLE_PATIENT',
    seed: (p) =>
      p.route('**/api/me/patient/billing/invoices**', (r) =>
        r.fulfill({
          json: {
            data: page1(
              [1, 2].map((n) =>
                invoice(n, {
                  status: 'PARTIALLY_PAID',
                  totalAmount: 3_300,
                  amountPaid: 0,
                  balanceDue: 330,
                  refundDue: 0,
                  insuranceCoverageAmount: 2_970,
                  patientResponsibilityAmount: 330,
                  encounterDate: '2026-11-19',
                }),
              ),
            ),
          },
        }),
      ),
    then: async (p) => {
      await expect(p.locator('[data-testid^="payer-share-"]').first()).toBeVisible();
    },
  },
  {
    label: '/admissions [Attribuer un lit] (D2286)',
    route: '/admissions',
    role: 'ROLE_NURSE',
    seed: async (p) => {
      const active = DESK_ROWS.map((a) => ({ ...a, status: 'ACTIVE' }));
      await p.route('**/api/admissions', (r) => r.fulfill({ json: active }));
      await p.route('**/api/admissions?**', (r) => r.fulfill({ json: active }));
      await p.route('**/api/beds/available**', (r) =>
        r.fulfill({
          json: [1, 2].map((n) => ({
            id: `bed-${n}`,
            label: `MED1/M1-0${n}`,
            wardName: 'Médecine interne B et maladies infectieuses, aile nord',
            roomNumber: 'Chambre 12 (isolement respiratoire)',
          })),
        }),
      );
    },
    then: async (p) => {
      await p.locator('[data-testid="open-bed-assign"]').first().click();
      await expect(p.locator('#adm-bed-select')).toBeVisible();
    },
  },
  {
    label: '/patient-notifications [rows] (D2400)',
    route: '/patient-notifications',
    role: 'ROLE_HOSPITAL_ADMIN',
    seed: (p) =>
      p.route('**/api/patient-notification-deliveries**', (r) =>
        r.fulfill({
          json: {
            data: {
              content: DESK_ROWS.map((d) => ({
                id: d.id,
                patientId: TEST_ID,
                patientName: LONG_NAME,
                eventType: 'APPOINTMENT_REMINDER',
                channel: 'SMS',
                status: 'SKIPPED',
                attempts: 3,
                errorCode: 'RECIPIENT_NOT_ALLOWLISTED',
                retryable: true,
                manualRetries: 0,
                createdAt: NOW,
                lastAttemptAt: NOW,
              })),
              page: 0,
              size: 25,
              totalElements: 3,
              countsByStatus: { PENDING: 0, RETRYING: 0, SENT: 0, FAILED: 0, SKIPPED: 3 },
            },
          },
        }),
      ),
    then: async (p) => {
      await expect(p.getByText(LONG_NAME).first()).toBeVisible();
    },
  },
  /* ── r68 (D3050 / D3055 / D3057): three views #1246 / #1247 left past a phone's edge ── */
  {
    label: '/super-admin/subscriptions [Nouveau plan] (D3050)',
    route: '/super-admin/subscriptions',
    role: 'ROLE_SUPER_ADMIN',
    focus: '[data-test="edit-card"]',
    seed: (p) =>
      p.route('**/api/super-admin/subscriptions/plans**', (r) =>
        r.fulfill({
          json: [
            {
              id: RECORD_ID,
              code: 'ESSENTIEL-CLINIQUE-2026',
              name: 'Essentiel clinique de district',
              description:
                'Dossier patient, rendez-vous, facturation et pharmacie pour une clinique',
              monthlyPriceCents: 12_500_000,
              currency: 'XOF',
              active: true,
              features: [],
            },
          ],
        }),
      ),
    then: async (p) => {
      await p.locator('.toolbar .btn-primary').first().click();
      await expect(p.locator('[data-test="edit-card"]')).toBeVisible();
    },
  },
  {
    label: '/dashboard [hospital admin: schedule, quick navigation] (D3055)',
    route: '/dashboard',
    role: 'ROLE_HOSPITAL_ADMIN',
    focus: '.admin-workspace',
    seed: async (p) => {
      await p.route('**/api/appointments**', (r) => r.fulfill({ json: DESK_ROWS }));
    },
    then: async (p) => {
      await expect(p.locator('.admin-workspace .sched-row').first()).toBeVisible();
      await expect(p.locator('.admin-workspace .nav-tile').first()).toBeVisible();
    },
  },
  {
    label: '/admin-assignments [details: e-mail, checklist, footer] (D3051)',
    route: '/admin-assignments',
    role: 'ROLE_HOSPITAL_ADMIN',
    seed: (p) =>
      p.route('**/api/assignments?**', (r) =>
        r.fulfill({
          json: page1([
            {
              id: RECORD_ID,
              userId: TEST_ID,
              userName: 'Aminata Sawadogo-Kaboré',
              userEmail:
                'aminata.sawadogo.kabore.medecin-chef@centre-hospitalier-wend-panga.example.invalid',
              roleCode: 'ROLE_DOCTOR',
              roleName: 'ROLE_DOCTOR',
              hospitalId: TEST_ID,
              hospitalName: HOSPITAL,
              hospitalCode: 'CHU-WP-OUAGA-2026',
              active: true,
              assignmentCode: 'ASG-CHUWP-2026-000123',
              assignedAt: NOW,
              profileChecklist: [
                'Numéro d’ordre du médecin à renseigner',
                'Département de rattachement à choisir',
                'Spécialité à préciser',
                'Photo du profil à ajouter',
              ],
            },
          ]),
        }),
      ),
    then: async (p) => {
      await p.locator('tbody tr').first().locator('.icon-btn').first().click();
      await expect(p.locator('#admin-assignments-dialog-3-title')).toBeVisible();
    },
  },
  {
    label: '/organizations [cards: name and description] (D3057)',
    route: '/organizations',
    role: 'ROLE_SUPER_ADMIN',
    seed: (p) =>
      p.route('**/api/organizations?**', (r) =>
        r.fulfill({
          json: page1(
            [
              'Centre Hospitalier Universitaire Wend-Panga de Ouagadougou',
              'Org Démo Wend-Panga — FICTIF',
              'Réseau-de-santé-Wend-Panga-et-centres-associés-du-Kadiogo',
            ].map((name, i) => ({
              id: `${RECORD_ID.slice(0, -1)}${i + 1}`,
              name,
              code: `CHU-WP-OUAGA-202${i}`,
              description: 'demo-r68 — organisation de démonstration fictive du réseau Wend-Panga',
              type: 'HOSPITAL_CHAIN',
              active: true,
              createdAt: NOW,
              updatedAt: NOW,
              primaryContactEmail: 'direction.generale@wend-panga.example.invalid',
              primaryContactPhone: '+226 70 00 00 00',
              defaultTimezone: 'Africa/Ouagadougou',
              onboardingNotes: '',
              lifecycleState: i === 2 ? 'SUSPENDED' : 'ACTIVE',
              hospitals: [],
            })),
          ),
        }),
      ),
    then: async (p) => {
      await expect(p.locator('tbody .org-name').first()).toBeVisible();
    },
  },
];

test.describe('layout overflow: r64 dialogs and money screens', () => {
  test.use({ storageState: { cookies: [], origins: [] } });

  for (const c of DIALOGS) {
    test(`fits: ${c.label}`, async ({ page }, testInfo) => {
      if (c.seed) await c.seed(page);
      await open(page, testInfo.project.use.baseURL as string, c.role, c.route);
      await c.then(page);
      const found = await auditAtWidths(page, c.label);
      const name = c.label.replace(/[^a-z0-9]+/gi, '-').replace(/^-|-$/g, '');
      await shoot(page, name, LAYOUT_WIDTHS, c.focus);
      expect(found, formatOffenders(found)).toEqual([]);
    });
  }

  test('fits: patient record [Couverture, Lier une assurance] (D2433)', async ({
    page,
  }, testInfo) => {
    await page.route(`**/api/patients/${TEST_ID}`, (r) => r.fulfill({ json: PATIENT }));
    await page.route(`**/api/patients/${TEST_ID}?**`, (r) => r.fulfill({ json: PATIENT }));
    // D2433: the « Formule » select lists the hospital's long plan names
    // (shown when the signed-in role may set a plan).
    await page.route('**/api/billing/payers**', (r) => r.fulfill({ json: [PAYER] }));
    const path = `/patients/${TEST_ID}`;
    await open(page, testInfo.project.use.baseURL as string, 'ROLE_RECEPTIONIST', path);
    await page.setViewportSize({ width: 1366, height: 900 });
    await page
      .locator('.section-tab')
      .filter({ hasText: /administrati/i })
      .first()
      .click();
    await page
      .locator('.sub-tabs .tab')
      .filter({ hasText: /Couverture|Coverage/i })
      .first()
      .click();
    await page
      .getByRole('button', { name: /Lier une assurance|Link insurance/i })
      .first()
      .click();
    await expect(page.locator('[role="dialog"]').first()).toBeVisible();
    const found = await auditAtWidths(page, '/patients/:id [Lier une assurance]');
    await shoot(page, 'coverage-link-dialog', LAYOUT_WIDTHS);
    expect(found, formatOffenders(found)).toEqual([]);
  });
});

/* ── r66 (QA D2938): a dialog is never taller than the screen ───────────────
   The nurse-station vitals dialog had no height limit and nothing scrolled:
   with the maternal « préoccupations » list open, « Enregistrer » sat below a
   1366×768 laptop screen, and on a 390×844 phone it could never be reached.
   The `dialog-height` rule of helpers/layout-audit.ts now measures every dialog
   this file opens; this case opens the one QA failed, list unfolded, and
   clicks Save where a nurse would. */

test.describe('layout overflow: r66 dialog height (D2938)', () => {
  test.use({ storageState: { cookies: [], origins: [] } });

  test('the vitals dialog fits a laptop and a phone with the concerns list open, and Save is in reach', async ({
    page,
  }, testInfo) => {
    await page.route('**/api/nurse/vitals/due**', (r) => r.fulfill({ json: DESK_ROWS }));
    await open(page, testInfo.project.use.baseURL as string, 'ROLE_NURSE', '/nurse-station');
    await page.setViewportSize({ width: 1366, height: 768 });
    await page.locator('.action-record').first().click();
    const dialog = page.locator('.modal-vitals');
    await expect(dialog).toBeVisible();
    // The list is the last field but one: scrolled to the end of the dialog, it is clear of the
    // action row stuck to the bottom edge.
    await dialog.evaluate((el) => (el.scrollTop = el.scrollHeight));
    await dialog.locator('[data-testid="maternal-concerns"] summary').click();
    await expect(dialog.locator('[data-testid^="maternal-concern-"]').first()).toBeVisible();

    const found = await auditAtWidths(page, '/nurse-station [signes vitaux, préoccupations]');
    expect(found, formatOffenders(found)).toEqual([]);

    const save = dialog.locator('[data-testid="vitals-save"]');
    for (const width of [1366, 390]) {
      await page.setViewportSize({ width, height: heightFor(width) });
      // Wherever the fields are scrolled, the title bar of the dialog and Save are on screen.
      for (const top of [0, 100_000]) {
        await dialog.evaluate((el, y) => (el.scrollTop = y), top);
        await expect(save, `Save @${width}px, scrolled to ${top}`).toBeInViewport({ ratio: 1 });
        const box = (await dialog.boundingBox())!;
        expect(box.y, `dialog top @${width}px`).toBeGreaterThanOrEqual(0);
        expect(box.y + box.height, `dialog bottom @${width}px`).toBeLessThanOrEqual(
          heightFor(width),
        );
        // The action row reaches the dialog's bottom edge: no strip of fields scrolls under the buttons.
        const row = (await dialog.locator('.modal-actions').boundingBox())!;
        expect(
          Math.abs(row.y + row.height - (box.y + box.height)),
          `action row at the dialog's edge @${width}px, scrolled to ${top}`,
        ).toBeLessThanOrEqual(2);
      }
      // A real pointer reaches it (Playwright refuses a click outside the viewport).
      await save.click({ trial: true, timeout: 5_000 });
    }
    await shoot(page, 'nurse-vitals-dialog-concerns', [1366, 390]);
  });
});

/* ── Lab instrument outbox: the message dialog (owner, 2026-11-19) ───────── */

const OUTBOX_ID = '00000000-0000-0000-0000-0000000c3001';
const OUTBOX_ROW = {
  id: OUTBOX_ID,
  labOrderId: RECORD_ID,
  messageType: 'ORU^R01',
  resultStatus: 'P',
  status: 'ERROR',
  createdAt: '2026-11-19T10:30:00',
  attempts: 5,
  lastError:
    'java.net.ConnectException: Connection refused (Connection refused) to analyser 10.0.0.12:2576',
  lastAttemptAt: '2026-11-19T10:45:00',
};
const OUTBOX_PAYLOAD = [
  'MSH|^~\\&|HMS|HOSPITAL|LAB_ANALYZER|LAB|20261119103000+0000||ORU^R01^ORU_R01|HMS-4F2A9C1B7D3E|P|2.5.1',
  `PID|1||${TEST_ID}||Démo-Ouédraogo Kaboré-Sawadogo^Évelyne^Marie-Noëlle`,
  `OBR|1|${RECORD_ID}||NFS^Numération formule sanguine complète avec plaquettes|||20261119102000+0000`,
  'OBX|1|ST|NFS^Numération formule sanguine complète avec plaquettes||Leucocytes 12,4 ; hématies 4,1 ; plaquettes 250|10\\S\\9/L||H|||P|||20261119102000+0000',
].join('\r');

test.describe('layout overflow: lab outbox message dialog', () => {
  test.use({ storageState: { cookies: [], origins: [] } });

  test('the message dialog fits: summary, segment lines, copy button', async ({
    page,
  }, testInfo) => {
    await page.route('**/api/lab-instrument-outbox**', (r) => {
      const url = r.request().url();
      if (url.includes('/transport')) {
        return r.fulfill({
          json: {
            success: true,
            data: {
              enabled: true,
              host: '10.0.0.12',
              port: 2576,
              maxAttempts: 5,
              retryAfterSeconds: 60,
              batchSize: 50,
            },
          },
        });
      }
      if (url.includes('/orders/')) {
        return r.fulfill({
          json: {
            success: true,
            data: [OUTBOX_ROW, { ...OUTBOX_ROW, id: 'sib-1', resultStatus: 'F', status: 'ACK' }],
          },
        });
      }
      if (url.includes(OUTBOX_ID)) {
        return r.fulfill({
          json: { success: true, data: { ...OUTBOX_ROW, payload: OUTBOX_PAYLOAD } },
        });
      }
      return r.fulfill({
        json: {
          success: true,
          data: {
            content: [OUTBOX_ROW],
            page: 0,
            size: 25,
            totalElements: 1,
            pendingCount: 0,
            errorCount: 1,
            ackCount: 0,
          },
        },
      });
    });
    await open(page, testInfo.project.use.baseURL as string, roleFor('/lab-outbox'), '/lab-outbox');
    await page.setViewportSize({ width: 1366, height: 900 });
    await page.locator(`[data-testid="outbox-view-${OUTBOX_ID}"]`).click();
    await expect(page.locator('[data-testid="outbox-detail-summary"]')).toBeVisible();
    await expect(page.locator('[data-testid="outbox-detail-payload"] .segment')).toHaveCount(4);
    const found = await auditAtWidths(page, '/lab-outbox message dialog');
    await shoot(page, 'lab-outbox-dialog', LAYOUT_WIDTHS);
    expect(found, formatOffenders(found)).toEqual([]);
  });
});

/* ── #1247 follow-up (Rex): a sortable list sorts in card mode ───────────────
   Under 600 px the header row (and its sort buttons) is hidden; the shared
   « Trier par » control takes its place and drives the same sort. At 768 and
   1366 the header sorts and the control is not shown. */

const SORT_ROWS = ['MRN-B-0002', 'MRN-C-0003', 'MRN-A-0001'].map((mrn, n) => ({
  ...DESK,
  id: `${RECORD_ID.slice(0, -1)}${n + 1}`,
  mrn,
}));

test.describe('card mode: sortable lists keep their sort (#1247)', () => {
  test.use({ storageState: { cookies: [], origins: [] } });

  // The page opens at phone width: resizing down from a desktop leaves the
  // shell's phone drawer open, and the page behind it is inert (QA D1153).
  test('/patients sorts by « Trier par » on a phone', async ({ page }, testInfo) => {
    await page.route('**/api/patients', (r) => r.fulfill({ json: SORT_ROWS }));
    await page.route('**/api/patients?**', (r) => r.fulfill({ json: SORT_ROWS }));
    await page.setViewportSize({ width: 390, height: heightFor(390) });
    await open(page, testInfo.project.use.baseURL as string, 'ROLE_RECEPTIONIST', '/patients');
    const control = page.locator('app-card-sort');
    const firstRow = page.locator('table tbody tr').first();

    await expect(control).toBeVisible();
    await expect(page.locator('table thead')).toBeHidden();
    // axe on the control itself: labelled select, named toggle, contrast.
    const axe = await new AxeBuilder({ page }).include('app-card-sort').analyze();
    expect(axe.violations.map((v) => `${v.id}: ${v.help}`)).toEqual([]);
    const field = control.getByRole('combobox');
    await field.selectOption('mrn');
    await expect(firstRow).toContainText('MRN-A-0001');
    // Keyboard: Tab to the direction toggle and press Enter.
    await field.focus();
    await page.keyboard.press('Tab');
    await expect(control.getByRole('button')).toBeFocused();
    await page.keyboard.press('Enter');
    await expect(firstRow).toContainText('MRN-C-0003');

    // Wider, the header sorts, shows the same sort, and the control is gone.
    for (const width of [768, 1366]) {
      await page.setViewportSize({ width, height: heightFor(width) });
      await expect(control).toBeHidden();
      await expect(page.locator('table thead')).toBeVisible();
      await expect(page.locator('th[aria-sort="descending"]')).toHaveCount(1);
    }
    const found = await auditAtWidths(page, '/patients [card sort]');
    await shoot(page, 'card-sort-patients', [1366, 768, 390]);
    expect(found, formatOffenders(found)).toEqual([]);
  });

  test('/appointments shows the control on a phone only', async ({ page }, testInfo) => {
    await page.route('**/api/appointments**', (r) => r.fulfill({ json: SORT_ROWS }));
    await page.setViewportSize({ width: 390, height: heightFor(390) });
    await open(page, testInfo.project.use.baseURL as string, 'ROLE_RECEPTIONIST', '/appointments');
    const control = page.locator('app-card-sort');
    await expect(control).toBeVisible();
    await expect(control.getByRole('combobox')).toHaveValue('date');
    await control.getByRole('combobox').selectOption('status');
    for (const width of [768, 1366]) {
      await page.setViewportSize({ width, height: heightFor(width) });
      await expect(control).toBeHidden();
      await expect(
        page.locator('th[aria-sort="descending"], th[aria-sort="ascending"]'),
      ).toHaveCount(1);
    }
  });

  test('/appointments date filters are visible on desktop and phone', async ({
    page,
  }, testInfo) => {
    await page.route('**/api/appointments**', (r) => r.fulfill({ json: SORT_ROWS }));
    await open(page, testInfo.project.use.baseURL as string, 'ROLE_RECEPTIONIST', '/appointments');
    for (const width of [390, 1440]) {
      await page.setViewportSize({ width, height: heightFor(width) });
      for (const id of ['apptDateFrom', 'apptDateTo']) {
        const field = page.locator(`#${id}`);
        await expect(field).toBeVisible();
        const box = await field.boundingBox();
        expect(box).not.toBeNull();
        expect(box!.x).toBeGreaterThanOrEqual(0);
        expect(box!.x + box!.width).toBeLessThanOrEqual(width);
      }
    }
  });
});

test.describe('D3850: public login links have distinct phone-sized click targets', () => {
  test.use({ storageState: { cookies: [], origins: [] } });
  for (const language of ['en', 'fr', 'es']) {
    test(`login help targets at 390px in ${language}`, async ({ page }, testInfo) => {
      await page.setViewportSize({ width: 390, height: 1000 });
      await page.addInitScript((lang) => localStorage.setItem('lang', lang), language);
      await installLocalIconFonts(page);
      await page.goto('/login');
      await expect(page.getByTestId('login-help-toggle')).toBeVisible();
      // FR | EN | ES: every language the portal ships.
      await expect(page.locator('.lang-switch .lang-option')).toHaveCount(3);
      const controls = await page
        .locator('[data-testid="login-help-toggle"], .lang-switch .lang-option')
        .evaluateAll((elements) =>
          elements.map((element) => {
            const r = element.getBoundingClientRect();
            return { height: r.height, width: r.width };
          }),
        );
      expect(controls.length).toBeGreaterThanOrEqual(3);
      for (const box of controls) {
        expect(box.height).toBeGreaterThanOrEqual(44);
        expect(box.width).toBeGreaterThanOrEqual(44);
      }
      await page.getByTestId('login-help-toggle').click();
      const links = page.locator('.forgot-links .forgot-link');
      await expect(links).toHaveCount(3);
      await expect(links.first()).toBeVisible();
      const boxes = await links.evaluateAll((elements) =>
        elements.map((element) => {
          const r = element.getBoundingClientRect();
          return { top: r.top, bottom: r.bottom, height: r.height, width: r.width };
        }),
      );
      for (let index = 1; index < boxes.length; index++) {
        expect(boxes[index].top).toBeGreaterThanOrEqual(boxes[index - 1].bottom);
      }
      for (const box of boxes) {
        expect(box.height).toBeGreaterThanOrEqual(44);
        expect(box.width).toBeGreaterThanOrEqual(44);
      }
      await testInfo.attach(`login-help-${language}-390`, {
        body: await page.screenshot({ animations: 'disabled' }),
        contentType: 'image/png',
      });
    });
  }
});

// D3943: a paired return is an explicit stock action on the original transfer, never a patient refund.
test.describe('D3943 paired transfer return form', () => {
  const ITEM = '00000000-0000-0000-0000-000000001343';
  const LOT = '00000000-0000-0000-0000-000000002343';
  const TRANSFER = '00000000-0000-0000-0000-000000003343';
  const empty = { content: [], totalElements: 0, totalPages: 0, number: 0, size: 20, last: true };
  for (const width of [390, 1440]) {
    test(`original transfer and explicit save at ${width}px`, async ({ page }, testInfo) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_HOSPITAL_ADMIN', testInfo.project.use.baseURL as string);
      await installLocalIconFonts(page);
      await page.route(/\/api\/pharmacy-registry(?:\?.*)?$/, (route) =>
        route.fulfill({
          json: {
            ...empty,
            content: [
              {
                id: TEST_ID,
                hospitalId: TEST_ID,
                name: 'Pharmacie centrale de test',
                active: true,
              },
            ],
            totalElements: 1,
            totalPages: 1,
          },
        }),
      );
      await page.route(/\/api\/pharmacy\/inventory\/items\/pharmacy\//, (route) =>
        route.fulfill({
          json: {
            data: {
              ...empty,
              content: [
                {
                  id: ITEM,
                  pharmacyId: TEST_ID,
                  medicationCatalogItemId: ITEM,
                  medicationName: 'Amoxicilline de test',
                  unit: 'gélule',
                  quantityOnHand: 20,
                  active: true,
                  reorderThreshold: 5,
                  reorderQuantity: 20,
                  controlled: false,
                },
              ],
              totalElements: 1,
              totalPages: 1,
            },
          },
        }),
      );
      await page.route(/\/api\/pharmacy\/inventory\/lots\/item\//, (route) =>
        route.fulfill({
          json: {
            data: {
              ...empty,
              content: [
                {
                  id: LOT,
                  inventoryItemId: ITEM,
                  lotNumber: 'SYNTHETIC-TRANSFER-77',
                  expiryDate: '2030-01-01',
                  remainingQuantity: 20,
                  initialQuantity: 30,
                },
              ],
              totalElements: 1,
              totalPages: 1,
            },
          },
        }),
      );
      await page.route(
        /\/api\/pharmacy\/stock-transactions\/returnable-dispenses(?:\?.*)?$/,
        (route) => route.fulfill({ json: { data: [] } }),
      );
      await page.route(
        /\/api\/pharmacy\/stock-transactions\/returnable-transfers(?:\?.*)?$/,
        (route) =>
          route.fulfill({
            json: {
              data: [
                {
                  transferId: TRANSFER,
                  stockLotId: LOT,
                  destinationName: 'Dépôt de maternité de test',
                  transferredAt: '2026-11-25T08:00:00',
                  returnableQuantity: 6,
                },
              ],
            },
          }),
      );
      const recorded: Record<string, unknown>[] = [];
      await page.route(/\/api\/pharmacy\/stock-transactions$/, async (route) => {
        if (route.request().method() !== 'POST') return route.fallback();
        recorded.push(route.request().postDataJSON());
        return route.fulfill({
          json: { data: { id: LOT, transactionType: 'RETURN', quantity: 2 } },
        });
      });
      await page.goto('/pharmacy/stock-adjustment');
      await page.locator('.page-header .btn-primary').click();
      await page.locator('#txType').selectOption('RETURN');
      await page.locator('#txItem').selectOption(ITEM);
      await expect(page.locator('#retTransfer option[value="' + TRANSFER + '"]')).toBeAttached();
      await page.locator('#txQty').fill('2');
      const intactValue = await page
        .locator('#retCondition option')
        .evaluateAll((options) =>
          options
            .map((option) => (option as HTMLOptionElement).value)
            .find((value) => value.endsWith('INTACT')),
        );
      expect(intactValue).toBeTruthy();
      await page.locator('#retCondition').selectOption(intactValue!);
      const lotValue = await page
        .locator('#txLot option')
        .evaluateAll((options) =>
          options
            .map((option) => (option as HTMLOptionElement).value)
            .find((value) => value.endsWith('00000000-0000-0000-0000-000000002343')),
        );
      expect(lotValue).toBeTruthy();
      await page.locator('#txLot').selectOption(lotValue!);
      await page.locator('#retRef').fill('reference de test');
      const save = page
        .locator('form')
        .filter({ has: page.locator('#txType') })
        .locator('button[type="submit"]');
      await save.click();
      await expect(page.locator('#retTransfer')).toHaveAttribute('aria-invalid', 'true');
      await expect(page.locator('#retTransfer')).toBeFocused();
      expect(recorded).toHaveLength(0);
      await page.locator('#retTransfer').selectOption(TRANSFER);
      await expect(page.locator('[data-testid="return-transfer-available"]')).toBeVisible();
      await expect(page.locator('[data-testid="return-transfer-available"]')).toContainText('6');
      await expect(page.locator('.toast-close')).toHaveCount(0, { timeout: 10000 });
      await expect(page.locator('#txLot option:checked')).toContainText('SYNTHETIC-TRANSFER-77');
      await page.locator('#retRef').fill('');
      await page
        .locator('#returnTransferFefo')
        .fill('Retour du stock inutilisé au magasin central');
      expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(
        width + 1,
      );
      await page.locator('#txType').scrollIntoViewIfNeeded();
      await testInfo.attach(`paired-stock-return-top-${width}`, {
        body: await page.screenshot({ animations: 'disabled' }),
        contentType: 'image/png',
      });
      await page.locator('#returnTransferFefo').scrollIntoViewIfNeeded();
      await testInfo.attach(`paired-stock-return-${width}`, {
        body: await page.screenshot({ fullPage: true, animations: 'disabled' }),
        contentType: 'image/png',
      });
      expect(recorded).toHaveLength(0);
      await save.click();
      await expect.poll(() => recorded.length).toBe(1);
      expect(recorded[0]).toMatchObject({
        inventoryItemId: ITEM,
        stockLotId: LOT,
        referenceId: TRANSFER,
        transactionType: 'RETURN',
        quantity: 2,
        stockCondition: 'INTACT',
      });
      expect(recorded[0]).not.toHaveProperty('transferOriginId');
      await expect(page.locator('[data-testid="refund-prompt"]')).toHaveCount(0);
    });
  }
});

// D3908/D3909: populated diagnostics worklists, not just their empty states.
test.describe('r77 diagnostic worklist controls', () => {
  test.use({ storageState: { cookies: [], origins: [] } });

  for (const width of [390, 768, 1440]) {
    test(`D3904: culture catalogue setting is visible and governed at ${width}`, async ({
      page,
    }, testInfo) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_LAB_DIRECTOR', testInfo.project.use.baseURL as string);
      await installLocalIconFonts(page);
      await page.addInitScript(() => localStorage.setItem('lang', 'fr'));
      await page.route(/\/api\/lab-test-definitions\/search(?:\?.*)?$/, (route) =>
        route.fulfill({
          json: {
            data: {
              content: [
                {
                  id: TEST_ID,
                  testCode: 'ECBU',
                  testName: 'ECBU',
                  category: 'Microbiologie',
                  culture: true,
                  approvalStatus: 'ACTIVE',
                  isActive: true,
                  referenceRanges: [],
                },
              ],
              totalElements: 1,
              totalPages: 1,
              number: 0,
            },
          },
        }),
      );
      await page.goto('/lab-test-config');
      await page.getByTestId('edit-def').first().click();
      const culture = page.locator('#defCulture');
      await expect(culture).toBeChecked();
      await expect(culture).toBeDisabled();
      await expect(page.locator('label[for="defCulture"]')).toContainText('Culture');
      await expect(page.locator('#defCultureHint')).toBeVisible();
      await testInfo.attach(`culture-catalogue-${width}`, {
        body: await page.screenshot(),
        contentType: 'image/png',
      });
      await page.keyboard.press('Escape');
      await expect(culture).toHaveCount(0);
      await page.locator('.header-right .btn-primary').click();
      await expect(culture).not.toBeChecked();
      await expect(culture).toBeEnabled();
    });

    test(`D3908: blood-bank tabs and row actions are styled at ${width}`, async ({
      page,
    }, testInfo) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_LAB_DIRECTOR', testInfo.project.use.baseURL as string);
      await installLocalIconFonts(page);
      await page.route(/\/api\/transfusions\/requests(?:\?.*)?$/, (route) =>
        route.fulfill({
          json: [
            {
              id: TEST_ID,
              patientId: TEST_ID,
              hospitalId: TEST_ID,
              patientName: LONG_NAME,
              patientMrn: 'SYN-77',
              productType: 'PACKED_RED_CELLS',
              unitsRequested: 1,
              indication: 'Synthetic worklist',
              urgency: 'ROUTINE',
              status: 'REQUESTED',
              requestedAt: '2026-11-25T10:00:00',
              patientAboGroup: null,
              patientRhFactor: null,
            },
          ],
        }),
      );
      await page.goto('/transfusions');
      const selected = page.locator('.tab-btn.active');
      const rowAction = page.locator('tbody .action-link').first();
      await expect(rowAction).toBeVisible();
      for (const control of [selected, rowAction]) {
        const style = await control.evaluate((element) => {
          const computed = getComputedStyle(element);
          return {
            radius: parseFloat(computed.borderRadius),
            height: element.getBoundingClientRect().height,
          };
        });
        expect(style.radius).toBeGreaterThanOrEqual(8);
        expect(style.height).toBeGreaterThanOrEqual(40);
      }
      await selected.focus();
      await expect(selected).toBeFocused();
      await testInfo.attach(`blood-bank-${width}`, {
        body: await page.screenshot(),
        contentType: 'image/png',
      });
    });
  }

  test('D3909: the received-date header stays clear of Actions on a desktop', async ({
    page,
  }, testInfo) => {
    await page.setViewportSize({ width: 1440, height: 1000 });
    await signInAs(page, 'ROLE_LAB_DIRECTOR', testInfo.project.use.baseURL as string);
    await installLocalIconFonts(page);
    await page.route(/\/api\/lab-results\/pending-release(?:\?.*)?$/, (route) =>
      route.fulfill({
        json: {
          data: {
            content: [
              {
                id: TEST_ID,
                patientId: TEST_ID,
                hospitalId: TEST_ID,
                patientFullName: LONG_NAME,
                labTestName: 'Potassium - laboratoire de biochimie',
                labOrderCode: 'LAB-SYNTHETIC-77',
                resultValue: '4.2',
                resultUnit: 'mmol/L',
                severity: 'NORMAL',
                resultDate: '2026-11-25T10:00:00',
                createdAt: '2026-11-25T10:02:00',
                resultStatus: 'FINAL',
                validated: false,
              },
            ],
            totalElements: 1,
            totalPages: 1,
            number: 0,
            size: 20,
          },
        },
      }),
    );
    await page.goto('/lab-release-worklist');
    await expect(page.locator('[data-testid="release-row-' + TEST_ID + '"]')).toBeVisible();
    const headers = page.locator('.release-table thead th');
    const received = await headers.nth(6).boundingBox();
    const actions = await headers.nth(7).boundingBox();
    expect(received).not.toBeNull();
    expect(actions).not.toBeNull();
    expect(received!.x + received!.width).toBeLessThanOrEqual(actions!.x + 1);
    const receivedText = await headers.nth(6).evaluate((header) => {
      const range = document.createRange();
      range.selectNodeContents(header);
      return [...range.getClientRects()]
        .filter((rect) => rect.width > 0)
        .map((rect) => ({
          left: rect.left,
          right: rect.right,
        }));
    });
    expect(receivedText.length).toBeGreaterThan(0);
    for (const text of receivedText) {
      expect(text.left).toBeGreaterThanOrEqual(received!.x - 1);
      expect(text.right).toBeLessThanOrEqual(received!.x + received!.width + 1);
      expect(text.right).toBeLessThanOrEqual(actions!.x + 1);
    }

    await testInfo.attach('release-worklist-1440', {
      body: await page.screenshot(),
      contentType: 'image/png',
    });
  });
});

/* ── Insurer claims (QA D3983): bordereaux, insurer payments, receivables, with rows ─────────────── */

const CLAIM_BATCH_ID = '00000000-0000-0000-0000-0000000c1001';
const CLAIM_PAYER = { id: TEST_ID, name: 'Mutuelle des Agents de la Santé du Burkina', plans: [] };

function claimLine(n: number, extra: Record<string, unknown> = {}) {
  return {
    id: `00000000-0000-0000-0000-0000000c20${10 + n}`,
    batchId: CLAIM_BATCH_ID,
    batchNumber: 'BORD-2026-0001',
    submittedOn: '2026-11-02',
    shareId: `00000000-0000-0000-0000-0000000c30${10 + n}`,
    invoiceId: `00000000-0000-0000-0000-0000000c40${10 + n}`,
    invoiceItemId: `00000000-0000-0000-0000-0000000c50${10 + n}`,
    patientName: n % 2 ? LONG_NAME : 'Kadidia Demo-Caisse',
    patientMrn: 'MRN-CHWP-2026-000123',
    policyNumber: 'MASB-2026-000045871-A',
    subscriberName: 'Boukary Démo-Ouédraogo',
    subscriberRelationship: 'Conjoint',
    planName: 'Formule Famille Étendue',
    invoiceNumber: `CHWF2396-2026-00000${n}`,
    invoiceDate: '2026-10-14',
    serviceDate: '2026-10-14',
    dischargeDate: n === 2 ? '2026-10-19' : null,
    actCode: 'IMG-SCAN-THX',
    actLabel: 'Scanner thoracique avec injection de produit de contraste',
    category: 'IMAGING',
    quantity: 1,
    grossAmount: 147_500,
    patientAmount: 29_500,
    preAuthorisationNumber: n === 3 ? null : 'BON-MASB-2026-000117',
    attachedDocuments: 'Ordonnance, compte rendu, lettre de prise en charge',
    claimedAmount: 118_000,
    paidAmount: 90_000,
    rebilledAmount: 0,
    writtenOffAmount: 0,
    writeOffPendingAmount: 0,
    outstandingAmount: 28_000,
    availableAmount: 28_000,
    warnings: [],
    refusals:
      n === 1
        ? [
            {
              id: '00000000-0000-0000-0000-0000000c6001',
              claimLineId: `00000000-0000-0000-0000-0000000c2011`,
              amount: 12_000,
              reasonClass: 'PROVIDER_FAULT',
              reason: 'Lettre de prise en charge absente du dossier transmis à l’organisme',
              resolution: 'RESUBMIT',
              decidedOn: '2026-11-18',
              recordedByName: 'Comptable Demo',
              recordedAt: '2026-11-20T10:00:00',
            },
          ]
        : [],
    ...extra,
  };
}

function claimBatch(extra: Record<string, unknown> = {}) {
  return {
    id: CLAIM_BATCH_ID,
    number: 'BORD-2026-0001',
    payerId: TEST_ID,
    payerName: CLAIM_PAYER.name,
    payerType: 'MUTUELLE',
    status: 'PARTIALLY_SETTLED',
    periodFrom: '2026-10-01',
    periodTo: '2026-10-31',
    submittedOn: '2026-11-02',
    submittedByName: 'Facturier Demo',
    payerReference: 'MASB/REC/2026/000981',
    payerReceivedOn: '2026-11-05',
    submittedOnFirst: '2026-10-02',
    sendDateCorrectedByName: 'Comptable Demo',
    sendDateCorrectedAt: '2026-11-21T08:30:00',
    sendDateCorrectionReason:
      'Faute de frappe sur le mois lors de l’envoi du bordereau à l’organisme',
    lineCount: 3,
    fileCount: 3,
    grossTotal: 442_500,
    patientTotal: 88_500,
    claimedTotal: 354_000,
    paidTotal: 270_000,
    rebilledTotal: 0,
    writtenOffTotal: 0,
    writeOffPendingTotal: 0,
    outstandingTotal: 84_000,
    lines: [claimLine(1), claimLine(2), claimLine(3)],
    ...extra,
  };
}

const CLAIM_PAGE = (rows: unknown[]) => ({
  content: rows,
  page: 0,
  size: 25,
  totalElements: rows.length,
  totalPages: 1,
});

const AGEING_ROW = {
  payerId: TEST_ID,
  payerName: CLAIM_PAYER.name,
  notClaimed: 1_250_000,
  days0To30: 354_000,
  days31To60: 1_875_500,
  days61To90: 0,
  over90Days: 12_450_000,
  outstanding: 14_679_500,
  writeOffPending: 28_000,
  unallocated: 300_000,
};

const RECONCILIATION_ROW = {
  payerId: TEST_ID,
  payerName: CLAIM_PAYER.name,
  batchCount: 12,
  claimed: 24_679_500,
  paid: 9_000_000,
  rebilled: 500_000,
  writtenOff: 500_000,
  writeOffPending: 28_000,
  outstanding: 14_679_500,
  received: 9_300_000,
  unallocated: 300_000,
};

const CLAIM_WRITE_OFF = {
  id: '00000000-0000-0000-0000-0000000c7001',
  claimLineId: '00000000-0000-0000-0000-0000000c2011',
  batchId: CLAIM_BATCH_ID,
  batchNumber: 'BORD-2026-0001',
  payerName: CLAIM_PAYER.name,
  invoiceNumber: 'CHWF2396-2026-000001',
  patientName: LONG_NAME,
  amount: 28_000,
  reasonCode: 'IRRECOVERABLE_AFTER_RECOVERY',
  reason:
    'Organisme en liquidation : procès-verbal de carence reçu après mise en demeure restée sans effet',
  supportingDocument: 'PV de carence n° 2026/0457 du 12/11/2026',
  status: 'REQUESTED',
  requestedByName: 'Facturier Demo',
  requestedAt: '2026-11-21T09:00:00',
  requestedByMe: false,
};

const CLAIM_PAYMENT = {
  id: '00000000-0000-0000-0000-0000000c8001',
  payerId: TEST_ID,
  payerName: CLAIM_PAYER.name,
  amount: 300_000,
  receivedDate: '2026-11-20',
  method: 'BANK_TRANSFER',
  reference: 'VIR-BOA-2026-11-000457812',
  note: 'Virement groupé couvrant les bordereaux d’octobre',
  status: 'RECORDED',
  allocatedAmount: 270_000,
  unallocatedAmount: 30_000,
  recordedByName: 'Comptable Demo',
  recordedAt: '2026-11-20T11:00:00',
  recordedByMe: false,
};

async function seedInsurerClaims(page: Page): Promise<void> {
  const base = '**/api/billing-invoices/insurer-claims';
  await page.route('**/api/billing/payers**', (r) => r.fulfill({ json: [CLAIM_PAYER] }));
  await page.route(`${base}/batches**`, (r) =>
    r.fulfill({
      json: CLAIM_PAGE([
        claimBatch({ lines: undefined }),
        claimBatch({ id: TEST_ID, number: null, status: 'DRAFT', lines: undefined }),
      ]),
    }),
  );
  await page.route(`${base}/batches/${CLAIM_BATCH_ID}`, (r) => r.fulfill({ json: claimBatch() }));
  await page.route(`${base}/open-lines**`, (r) =>
    r.fulfill({ json: [claimLine(1), claimLine(2), claimLine(3)] }),
  );
  await page.route(`${base}/payments**`, (r) =>
    r.fulfill({
      json: CLAIM_PAGE([
        CLAIM_PAYMENT,
        {
          ...CLAIM_PAYMENT,
          id: TEST_ID,
          status: 'REVERSED',
          reversalReason: 'Saisi deux fois par erreur le même jour',
        },
      ]),
    }),
  );
  await page.route(`${base}/write-offs**`, (r) => r.fulfill({ json: [CLAIM_WRITE_OFF] }));
  await page.route(`${base}/reports/ageing**`, (r) =>
    r.fulfill({ json: { asOf: '2026-11-27', rows: [AGEING_ROW], total: AGEING_ROW } }),
  );
  await page.route(`${base}/reports/reconciliation**`, (r) =>
    r.fulfill({
      json: {
        fromDate: null,
        toDate: '2026-11-27',
        rows: [RECONCILIATION_ROW],
        total: RECONCILIATION_ROW,
      },
    }),
  );
}

/** The widths the insurer claims screens are checked at: a phone, a tablet and a desktop. */
const CLAIM_WIDTHS = [1440, 768, 390] as const;

const CLAIM_SCREENS: {
  label: string;
  route: string;
  ready: string;
  then?: (page: Page) => Promise<void>;
}[] = [
  {
    label: 'bordereaux',
    route: '/billing/bordereaux',
    ready: '[data-testid="claim-batches-list"]',
  },
  {
    label: 'bordereau envoyé',
    route: `/billing/bordereaux/${CLAIM_BATCH_ID}`,
    ready: '[data-testid="claim-batch-lines"]',
  },
  {
    label: 'bordereau, refus d’une ligne',
    route: `/billing/bordereaux/${CLAIM_BATCH_ID}`,
    ready: '[data-testid="claim-batch-lines"]',
    then: async (page) => {
      await page.locator('[data-testid="claim-batch-lines"] details summary').first().click();
      await page.locator('[data-testid^="claim-line-refuse-"]').first().click();
      await expect(page.locator('[data-testid="claim-action-form"]')).toBeVisible();
    },
  },
  {
    label: 'bordereau, correction de la date d’envoi (D4850)',
    route: `/billing/bordereaux/${CLAIM_BATCH_ID}`,
    ready: '[data-testid="claim-batch-lines"]',
    then: async (page) => {
      await page.locator('[data-testid="claim-send-date-correct"]').click();
      await expect(page.locator('[data-testid="claim-send-date-form"]')).toBeVisible();
    },
  },
  {
    label: 'règlements assureurs',
    route: '/billing/reglements-assureurs',
    ready: '[data-testid="insurer-payments-list"]',
  },
  {
    label: 'règlement, grille d’affectation',
    route: '/billing/reglements-assureurs',
    ready: '[data-testid="insurer-payments-list"]',
    then: async (page) => {
      await page.locator('[data-testid="insurer-payment-new"]').click();
      await page.locator('#insurer-payment-payer').selectOption(TEST_ID);
      await expect(page.locator('[data-testid="insurer-payment-grid"]')).toBeVisible();
    },
  },
  {
    label: 'créances assureurs',
    route: '/billing/creances-assureurs',
    ready: '[data-testid="ageing-table"]',
  },
];

test.describe('layout overflow: insurer claims screens (D3983)', () => {
  test.use({ storageState: { cookies: [], origins: [] } });

  for (const screen of CLAIM_SCREENS) {
    test(`fits at 390, 768 and 1440: ${screen.label}`, async ({ page }, testInfo) => {
      await seedInsurerClaims(page);
      await open(page, testInfo.project.use.baseURL as string, 'ROLE_ACCOUNTANT', screen.route);
      await expect(page.locator(screen.ready)).toBeVisible();
      if (screen.then) await screen.then(page);
      const found: Awaited<ReturnType<typeof auditAtWidths>> = [];
      for (const width of CLAIM_WIDTHS) {
        await page.setViewportSize({ width, height: heightFor(width) });
        await page.evaluate(() => {
          const backdrop = document.querySelector<HTMLElement>('.sidebar-backdrop');
          if (backdrop && getComputedStyle(backdrop).display !== 'none') backdrop.click();
        });
        await page.evaluate(
          () => new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r))),
        );
        for (const offender of await auditLayout(page)) {
          found.push({ where: screen.label, width, offender });
        }
        // The page itself never scrolls sideways.
        const sideways = await page.evaluate(
          () => document.documentElement.scrollWidth - document.documentElement.clientWidth,
        );
        expect
          .soft(sideways, `${screen.label} scrolls sideways at ${width}px`)
          .toBeLessThanOrEqual(1);
      }
      const name = 'claims-' + screen.label.replace(/[^a-z0-9]+/gi, '-').replace(/^-|-$/g, '');
      await shoot(page, name, CLAIM_WIDTHS);
      expect(found, formatOffenders(found)).toEqual([]);
    });
  }
});

// r94 X-LOWS: populated UI guards, using the existing transport-blocked role fixture.
test.describe('r94 low presentation classes', () => {
  test.use({ storageState: { cookies: [], origins: [] } });
  const name = 'Évelyne Démonstration Ouédraogo';
  const email = 'evelyne.demonstration.ouedraogo@example.invalid';
  const stamp = '2026-12-06T09:00:00Z';
  const pageOf = (content: object[]) => ({
    content,
    totalElements: content.length,
    totalPages: 1,
    number: 0,
    size: 20,
  });
  async function viewportFits(page: Page) {
    expect(
      await page.evaluate(() => document.documentElement.scrollWidth - innerWidth),
    ).toBeLessThanOrEqual(1);
  }
  async function fieldsReadable(page: Page, selector: string) {
    await expect(page.locator(selector).first()).toBeVisible();
    await page.evaluate(() => document.fonts.ready);
    const clipped = await page.locator(selector).evaluateAll((els) => {
      const canvas = document.createElement('canvas');
      const context = canvas.getContext('2d')!;
      return els.flatMap((el) => {
        const box = el.getBoundingClientRect();
        if (!box.height) return [];
        const style = getComputedStyle(el);
        const text =
          el instanceof HTMLInputElement
            ? el.placeholder
            : ((el as HTMLSelectElement).selectedOptions[0]?.text ?? '');
        context.font = `${style.fontWeight} ${style.fontSize} ${style.fontFamily}`;
        const needed =
          context.measureText(text).width +
          parseFloat(style.paddingLeft) +
          parseFloat(style.paddingRight) +
          (el instanceof HTMLSelectElement ? 24 : 0);
        return text && needed > box.width + 1 ? [{ text, needed, width: box.width }] : [];
      });
    });
    expect(clipped).toEqual([]);
  }
  async function setup(page: Page, baseURL: string, role: string, width: number) {
    await page.setViewportSize({ width, height: 1000 });
    await signInAs(page, role, baseURL);
    await installLocalIconFonts(page);
  }
  for (const width of [390, 768, 1440]) {
    test(`appointment cells and statuses remain aligned at ${width}`, async ({
      page,
    }, testInfo) => {
      await setup(page, testInfo.project.use.baseURL as string, 'ROLE_HOSPITAL_ADMIN', width);
      const rows = ['CHECKED_IN', 'PENDING'].map((status, n) => ({
        id: `appt-${n}`,
        patientId: TEST_ID,
        patientName: name,
        staffName: 'Praticien Test',
        hospitalName: HOSPITAL,
        hospitalId: TEST_ID,
        appointmentDate: '2026-12-06',
        startTime: '09:00',
        endTime: '09:30',
        status,
        reason: 'Test',
      }));
      await page.route('**/api/appointments**', (r) => r.fulfill({ json: rows }));
      await page.goto('/appointments');
      const row = page.locator('tbody tr').first();
      await expect(row).toBeVisible();
      expect(
        await row
          .locator('td')
          .first()
          .evaluate((el) => getComputedStyle(el).display),
      ).toBe(width < 640 ? 'table-row' : 'table-cell');
      expect(await row.locator('.name-cell').evaluate((el) => getComputedStyle(el).display)).toBe(
        'flex',
      );
      await expect(row.locator('.status-badge')).toBeVisible();
      expect(
        await row.locator('.date-primary').evaluate((el) => getComputedStyle(el).whiteSpace),
      ).toBe('nowrap');
      await page.locator('[data-testid=appointment-filter-pending]').click();
      await expect(page.locator('tbody tr')).toHaveCount(1);
      await page.locator('[data-testid=appointment-filter-arrived]').click();
      await expect(page.locator('tbody tr')).toHaveCount(1);
      await viewportFits(page);
    });
    test(`row actions keep a horizontal icon strip at ${width}`, async ({ page }, testInfo) => {
      await setup(page, testInfo.project.use.baseURL as string, 'ROLE_DOCTOR', width);
      await page.route('**/api/admissions**', (r) =>
        r.fulfill({
          json: [
            {
              id: TEST_ID,
              patientId: TEST_ID,
              patientName: name,
              patientMrn: 'SYN-94',
              hospitalId: TEST_ID,
              hospitalName: HOSPITAL,
              departmentId: TEST_ID,
              departmentName: 'Médecine générale',
              admittingProviderId: TEST_ID,
              admittingProviderName: 'Praticien Test',
              admissionType: 'ELECTIVE',
              acuityLevel: 'LEVEL_1_MINIMAL',
              status: 'ACTIVE',
              admissionDateTime: stamp,
              expectedDischargeDateTime: stamp,
              chiefComplaint: 'Test',
              bedId: TEST_ID,
              bedNumber: 'A1',
            },
          ],
        }),
      );
      await page.goto('/admissions');
      const buttons = page.locator('tbody .action-group .action-link');
      await expect(buttons.first()).toBeVisible();
      expect(await buttons.count()).toBeGreaterThanOrEqual(3);
      const tops = await buttons.evaluateAll((els) =>
        els.map((el) => el.getBoundingClientRect().top),
      );
      expect(Math.max(...tops) - Math.min(...tops)).toBeLessThan(2);
      await viewportFits(page);
    });
    test(`prescription row actions fit their cell at ${width}`, async ({ page }, testInfo) => {
      await setup(page, testInfo.project.use.baseURL as string, 'ROLE_DOCTOR', width);
      await page.route('**/api/prescriptions**', (r) =>
        r.fulfill({
          json: pageOf([
            {
              id: TEST_ID,
              patientId: TEST_ID,
              patientName: name,
              hospitalId: TEST_ID,
              hospitalName: HOSPITAL,
              staffId: TEST_ID,
              staffName: 'Praticien Test',
              medicationName: 'Médicament Test',
              dosage: 'Test',
              frequency: 'Test',
              route: 'ORAL',
              status: 'DRAFT',
              createdAt: stamp,
            },
          ]),
        }),
      );
      await page.goto('/prescriptions');
      const actions = page.locator('tbody .action-group').first();
      await expect(actions).toBeVisible();
      expect(await actions.evaluate((el) => getComputedStyle(el).flexWrap)).toBe('nowrap');
      const children = actions.locator('.action-link');
      expect(await children.count()).toBeGreaterThanOrEqual(2);
      const tops = await children.evaluateAll((els) =>
        els.map((el) => el.getBoundingClientRect().top),
      );
      expect(Math.max(...tops) - Math.min(...tops)).toBeLessThan(2);
      await viewportFits(page);
    });
    test(`empty and populated flow stages share the same header layout at ${width}`, async ({
      page,
    }, testInfo) => {
      await setup(page, testInfo.project.use.baseURL as string, 'ROLE_DOCTOR', width);
      await page.route('**/api/me/clinical-dashboard**', (r) =>
        r.fulfill({ json: { data: { kpis: [], alerts: [], roomedPatients: [] } } }),
      );
      await page.route('**/api/me/patient-flow**', (r) =>
        r.fulfill({
          json: {
            data: {
              ARRIVED: [
                {
                  patientId: TEST_ID,
                  patientName: name,
                  encounterId: TEST_ID,
                  elapsedMinutes: 1,
                  currentStatus: 'ARRIVED',
                  sourceType: 'ENCOUNTER',
                },
              ],
            },
          },
        }),
      );
      await page.goto('/dashboard');
      const headers = page.locator('.flow-col-header');
      await expect(headers.first()).toBeVisible();
      const metrics = await headers.evaluateAll((els) =>
        els.map((el) => ({
          height: el.getBoundingClientRect().height,
          countOrder: getComputedStyle(el.querySelector('.flow-col-count')!).order,
          labelOrder: getComputedStyle(el.querySelector('.flow-col-label')!).order,
        })),
      );
      expect(metrics.length).toBeGreaterThan(3);
      expect(new Set(metrics.map((x) => x.countOrder + '/' + x.labelOrder)).size).toBe(1);
      expect(
        Math.max(...metrics.map((x) => x.height)) - Math.min(...metrics.map((x) => x.height)),
      ).toBeLessThan(2);
      await viewportFits(page);
    });
    test(`tracker stages stay reachable with an explicit scroll cue at ${width}`, async ({
      page,
    }, testInfo) => {
      await setup(page, testInfo.project.use.baseURL as string, 'ROLE_DOCTOR', width);
      await page.goto('/patient-tracker');
      const board = page.locator('.tracker-board');
      await expect(board).toBeVisible();
      await expect(board).toHaveAttribute('tabindex', '0');
      if (width < 1280) await expect(page.locator('.board-scroll-hint')).toBeVisible();
      else
        expect(await board.evaluate((el) => el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(
          1,
        );
      await board.evaluate((el) => {
        el.scrollLeft = el.scrollWidth;
      });
      const last = page.locator('.tracker-column').last();
      const right = await last.evaluate((el) => el.getBoundingClientRect().right);
      expect(right).toBeLessThanOrEqual(width + 1);
      await viewportFits(page);
    });
    test(`audit filters and key-ring values remain readable at ${width}`, async ({
      page,
    }, testInfo) => {
      await setup(page, testInfo.project.use.baseURL as string, 'ROLE_SUPER_ADMIN', width);
      await page.route('**/api/audit-logs**', (r) =>
        r.fulfill({
          json: r.request().url().includes('event-types')
            ? []
            : pageOf([
                {
                  id: TEST_ID,
                  userName: 'Utilisateur Test',
                  hospitalName: HOSPITAL,
                  roleName: 'ROLE_DOCTOR',
                  eventType: 'READ',
                  eventDescription: 'Lecture synthétique',
                  details: '',
                  eventTimestamp: stamp,
                  ipAddress: '192.0.2.1',
                  status: 'SUCCESS',
                  resourceId: '',
                  resourceName: '',
                  entityType: '',
                },
              ]),
        }),
      );
      await page.goto('/audit-logs');
      await expect(page.locator('.filter-controls')).toBeVisible();
      expect(
        await page.locator('.filter-controls').evaluate((el) => el.scrollWidth - el.clientWidth),
      ).toBeLessThanOrEqual(1);
      const ip = page.locator('.ip-cell').first();
      await expect(ip).toHaveText('192.0.2.1');
      expect(
        await ip.evaluate((el) => {
          const range = document.createRange();
          range.selectNodeContents(el);
          return [...range.getClientRects()].filter((r) => r.width > 0).length;
        }),
      ).toBe(1);
      await viewportFits(page);
      await page.route('**/api/super-admin/encryption-keys/usage', (r) =>
        r.fulfill({
          json: {
            scannedAt: stamp,
            unsupportedMappings: [],
            families: {
              FIELD: {
                activeKeyId: 'version-december',
                configuredKeyIds: ['version-december', 'legacy-version'],
                referencedKeyIds: ['version-december'],
                missingKeyIds: [],
                staleKeyIds: [],
                columnsScanned: 2,
                columnsNotScanned: [],
              },
            },
          },
        }),
      );
      await page.goto('/super-admin/key-ring');
      await page.locator('#key-ring-scan').click();
      const value = page.locator('.active-id');
      await expect(value).toHaveText('version-december');
      expect(await value.evaluate((el) => el.getBoundingClientRect().width)).toBeGreaterThan(100);
      await viewportFits(page);
    });
    test(`staff contacts preserve the full e-mail without breaking mid-word at ${width}`, async ({
      page,
    }, testInfo) => {
      await setup(page, testInfo.project.use.baseURL as string, 'ROLE_HOSPITAL_ADMIN', width);
      await page.route('**/api/staff**', (r) =>
        r.fulfill({
          json: [
            {
              id: TEST_ID,
              firstName: 'Évelyne',
              lastName: 'Démonstration',
              name,
              fullName: name,
              email,
              jobTitle: 'DOCTOR',
              active: true,
              hospitalId: TEST_ID,
              hospitalName: HOSPITAL,
              departmentId: TEST_ID,
              departmentName: 'Médecine générale',
            },
          ],
        }),
      );
      await page.goto('/staff');
      const contact = page.locator('.staff-email').first();
      await expect(contact).toHaveText(email);
      await expect(page.locator('.staff-role-cell').first()).toHaveCSS('overflow-wrap', 'normal');
      if (width >= 600) {
        await expect(page.locator('.staff-status').first()).toHaveCSS('white-space', 'nowrap');
      }
      expect(await contact.locator('wbr').count()).toBeGreaterThan(1);
      expect(await contact.evaluate((el) => getComputedStyle(el).whiteSpace)).toBe('normal');
      const brokenParts = await contact.evaluate((el) => {
        const walker = document.createTreeWalker(el, NodeFilter.SHOW_TEXT);
        const broken: string[] = [];
        for (let node = walker.nextNode(); node; node = walker.nextNode()) {
          if (!node.textContent?.trim()) continue;
          const range = document.createRange();
          range.selectNodeContents(node);
          if ([...range.getClientRects()].filter((r) => r.width > 0).length > 1)
            broken.push(node.textContent);
        }
        return broken;
      });
      expect(brokenParts).toEqual([]);
      await viewportFits(page);
      const found = await auditLayout(page);
      expect(found, JSON.stringify(found, null, 2)).toEqual([]);
      await shoot(page, 'staff-directory', [width]);
    });
    test(`nursing help stays secondary to section headings at ${width}`, async ({
      page,
    }, testInfo) => {
      await setup(page, testInfo.project.use.baseURL as string, 'ROLE_NURSE', width);
      await page.goto('/nurse-station');
      const help = page.locator('.board-help').first();
      await expect(help).toBeVisible();
      expect(
        await help.evaluate((el) => parseFloat(getComputedStyle(el).fontSize)),
      ).toBeLessThanOrEqual(14);
      await viewportFits(page);
    });

    test(`patient contacts and registry details fit at ${width}`, async ({ page }, testInfo) => {
      await setup(page, testInfo.project.use.baseURL as string, 'ROLE_HOSPITAL_ADMIN', width);
      await page.route('**/api/patients**', (r) =>
        r.fulfill({
          json: [
            {
              id: TEST_ID,
              firstName: 'Évelyne',
              lastName: 'Démonstration',
              email,
              phoneNumberPrimary: '+22670000000',
              active: true,
              mrn: 'SYN-94',
              hospitalId: TEST_ID,
            },
          ],
        }),
      );
      await page.goto('/patients');
      const contact = page.locator('.contact-secondary').first();
      await expect(contact).toHaveText(email);
      expect(await contact.locator('wbr').count()).toBeGreaterThan(1);
      expect(await contact.evaluate((el) => getComputedStyle(el).whiteSpace)).toBe('normal');
      await expect(page.locator('.contact-primary').first()).toHaveText('+226 70 00 00 00');
      await viewportFits(page);
      await page.route('**/api/pharmacy-registry**', (r) =>
        r.fulfill({
          json: pageOf([
            {
              id: TEST_ID,
              name: 'Pharmacie Test',
              city: 'Ouagadougou',
              region: 'Centre',
              phoneNumber: '+22670000000',
              hospitalId: TEST_ID,
              type: 'INTERNAL',
              active: true,
            },
          ]),
        }),
      );
      await page.goto('/pharmacy-registry');
      await expect(page.locator('.pharmacy-card').first()).toBeVisible();
      const overflow = await page
        .locator('.pharmacy-detail')
        .evaluateAll((els) =>
          els.filter((el) => el.scrollWidth > el.clientWidth + 1).map((el) => el.textContent),
        );
      expect(overflow).toEqual([]);
      await viewportFits(page);
    });
    test(`mortality figures keep consistent rows at ${width}`, async ({ page }, testInfo) => {
      await setup(page, testInfo.project.use.baseURL as string, 'ROLE_DOCTOR', width);
      await page.route('**/api/mortality/register**', (r) =>
        r.fulfill({
          json: {
            from: '2026-12-01',
            to: '2026-12-06',
            totalDeaths: 0,
            deathsAfterLiveBirth: 0,
            maternalDeaths: 0,
            lateMaternalDeaths: 0,
            perinatalDeaths: 0,
            perinatalEligibilityUnknown: 0,
            perinatalBelowGestation: 0,
            stillbirths: 0,
            stillbirthsWho: 0,
            stillbirthsIcd: 0,
            earlyNeonatalDeaths: 0,
            lateNeonatalDeaths: 0,
            deaths: [],
            stillbirthRows: [],
          },
        }),
      );
      await page.goto('/mortality');
      const cards = page.locator('.summary-cards .summary-card');
      await expect(cards.first()).toBeVisible();
      const metrics = await cards.evaluateAll((els) =>
        els.map((el) => ({
          top: el.getBoundingClientRect().top,
          height: el.getBoundingClientRect().height,
          value: el.querySelector('.card-value')!.getBoundingClientRect().top,
        })),
      );
      for (const row of new Set(metrics.map((x) => Math.round(x.top)))) {
        const cells = metrics.filter((x) => Math.round(x.top) === row);
        expect(
          Math.max(...cells.map((x) => x.height)) - Math.min(...cells.map((x) => x.height)),
        ).toBeLessThan(2);
        expect(
          Math.max(...cells.map((x) => x.value)) - Math.min(...cells.map((x) => x.value)),
        ).toBeLessThan(2);
      }
      await viewportFits(page);
    });
    test(`two beds fill their room instead of reserving empty columns at ${width}`, async ({
      page,
    }, testInfo) => {
      await setup(page, testInfo.project.use.baseURL as string, 'ROLE_DOCTOR', width);
      await page.route('**/api/bed-board**', (r) =>
        r.fulfill({
          json: {
            hospitalId: TEST_ID,
            generatedAt: stamp,
            census: {
              totalBeds: 2,
              occupiedBeds: 0,
              availableBeds: 2,
              reservedBeds: 0,
              outOfServiceBeds: 0,
              occupancyRate: 0,
              inpatientCount: 0,
              orphanedOccupiedBeds: 0,
              expectedDischargesToday: 0,
              patientsOnIsolation: 0,
            },
            wards: [
              {
                wardId: TEST_ID,
                wardName: 'Chirurgie',
                wardCode: 'MED',
                wardType: 'SURGICAL',
                totalBeds: 2,
                occupiedBeds: 0,
                availableBeds: 2,
                occupancyRate: 0,
                isolationCapable: false,
                rooms: [
                  {
                    roomNumber: 'Salle A1',
                    beds: [1, 2].map((n) => ({
                      bedId: `bed-${n}`,
                      bedNumber: `A${n}`,
                      status: 'AVAILABLE',
                      occupant: null,
                    })),
                  },
                ],
              },
            ],
          },
        }),
      );
      await page.goto('/bed-board');
      const grid = page.locator('.bed-grid').first();
      await expect(grid).toBeVisible();
      await expect(page.locator('.room-title').first()).toHaveText('Salle A1');
      await expect(page.locator('.ward-type')).toHaveCount(0);
      const metrics = await grid.evaluate((el) => ({
        right: el.getBoundingClientRect().right,
        lastRight: el.lastElementChild!.getBoundingClientRect().right,
      }));
      expect(Math.abs(metrics.right - metrics.lastRight)).toBeLessThan(2);
      await viewportFits(page);
    });

    test(`full-page inbox and lab list use the available width at ${width}`, async ({
      page,
    }, testInfo) => {
      await setup(page, testInfo.project.use.baseURL as string, 'ROLE_LAB_SCIENTIST', width);
      await page.goto('/in-basket');
      const inbox = page.locator('.in-basket-page');
      await expect(inbox).toBeVisible();
      expect(await inbox.evaluate((el) => getComputedStyle(el).maxWidth)).toBe('none');
      if (width === 1440)
        expect(await inbox.evaluate((el) => el.getBoundingClientRect().width)).toBeGreaterThan(960);
      await viewportFits(page);
      await page.route('**/api/lab-orders**', (r) =>
        r.fulfill({
          json: {
            data: pageOf([
              {
                id: TEST_ID,
                patientId: TEST_ID,
                patientFullName: name,
                hospitalId: TEST_ID,
                hospitalName: HOSPITAL,
                labOrderCode: 'SYN-94',
                labTestName: 'Numération formule sanguine complète',
                orderingProviderName: 'Praticien Test',
                orderDatetime: stamp,
                status: 'ORDERED',
                clinicalIndication: 'Contrôle synthétique',
                priority: 'ROUTINE',
              },
            ]),
          },
        }),
      );
      await page.goto('/lab');
      const row = page.locator('tbody .data-row').first();
      await expect(row).toBeVisible();
      expect(
        await page
          .locator('.diagnostics-workspace')
          .evaluate((el) => getComputedStyle(el).maxWidth),
      ).toBe('none');
      if (width === 1440) {
        const widths = await row
          .locator('td:nth-child(2), td:nth-child(3)')
          .evaluateAll((els) => els.map((el) => el.getBoundingClientRect().width));
        expect(Math.min(...widths)).toBeGreaterThanOrEqual(80);
      }
      await viewportFits(page);
    });

    test(`clinical list search and selected filter text fit at ${width}`, async ({
      page,
    }, testInfo) => {
      await setup(page, testInfo.project.use.baseURL as string, 'ROLE_DOCTOR', width);
      for (const [path, selector] of [
        ['/admissions', '.search-box input, .filter-options select'],
        ['/prescriptions', '.search-box input'],
        ['/registries', '.care-search input'],
        ['/imaging', '.search-box input'],
      ]) {
        await page.goto(path);
        await fieldsReadable(page, selector);
        await viewportFits(page);
      }
    });
  }
});

// r94: populated narrow panels must remain readable even on a wide desktop.
test.describe('r94 populated layout regressions', () => {
  test.use({ storageState: { cookies: [], origins: [] } });

  async function readable(page: Page, selector: string) {
    const cells = page.locator(selector);
    await expect(cells.first()).toBeVisible();
    const narrow = await cells.evaluateAll((elements) =>
      elements
        .filter((element) => {
          const box = element.getBoundingClientRect();
          return box.height > 0 && box.width < 80;
        })
        .map((element) => ({
          text: element.textContent,
          width: element.getBoundingClientRect().width,
        })),
    );
    expect(narrow, selector).toEqual([]);
  }

  for (const width of [390, 768, 1440]) {
    test(`settings card text has room at ${width}`, async ({ page }, testInfo) => {
      await page.setViewportSize({ width, height: 1000 });
      await open(page, testInfo.project.use.baseURL as string, 'ROLE_DOCTOR', '/settings');
      await readable(page, '.settings-card-body');
      const found = await auditLayout(page);
      expect(found, formatOffenders(found)).toEqual([]);
    });

    test(`long result values preserve the patient and test column at ${width}`, async ({
      page,
    }, testInfo) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_DOCTOR', testInfo.project.use.baseURL as string);
      await installLocalIconFonts(page);
      await page.route('**/api/me/clinical-dashboard*', (r) =>
        r.fulfill({ json: { data: { kpis: [], alerts: [], roomedPatients: [] } } }),
      );
      await page.route('**/api/me/results/review-queue*', (r) =>
        r.fulfill({
          json: {
            data: [
              {
                id: TEST_ID,
                patientId: TEST_ID,
                patientName: LONG_NAME,
                testName: 'Numération formule sanguine complète',
                resultValue: 'HB 12,5 g/dL; GB 7,5 10^9/L; PLT 250 10^9/L',
                abnormalFlag: 'CRITICAL',
                resultedAt: NOW,
              },
            ],
          },
        }),
      );
      await page.goto('/dashboard');
      await readable(page, '.rp-row-info');
      await readable(page, '.rp-test-name');
      const found = await auditLayout(page);
      expect(found, JSON.stringify(found, null, 2)).toEqual([]);
    });

    test(`blood request opens a styled visible drawer at ${width}`, async ({ page }, testInfo) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_LAB_DIRECTOR', testInfo.project.use.baseURL as string);
      await installLocalIconFonts(page);
      const request = {
        id: TEST_ID,
        patientId: TEST_ID,
        hospitalId: TEST_ID,
        patientName: LONG_NAME,
        patientMrn: 'SYN-94',
        productType: 'PACKED_RED_CELLS',
        unitsRequested: 1,
        indication: 'Demande synthétique',
        units: [
          {
            id: 'unit-synthetic',
            unitNumber: 'SYN-94-0001',
            aboGroup: 'O',
            rhFactor: 'POSITIVE',
            status: 'RESERVED',
          },
        ],
        urgency: 'ROUTINE',
        status: 'REQUESTED',
        requestedAt: NOW,
        crossmatches: [],
        emergencyReleases: [],
      };
      await page.route(/\/api\/transfusions\/requests(?:\?.*)?$/, (r) =>
        r.fulfill({ json: [request] }),
      );
      await page.route(`**/api/transfusions/requests/${TEST_ID}`, (r) =>
        r.fulfill({ json: request }),
      );
      await page.goto('/transfusions');
      await page.locator('tbody .action-link').first().click();
      const panel = page.locator('.detail-panel');
      await expect(panel).toBeVisible();
      const overlay = await page.locator('.detail-overlay').evaluate((el) => ({
        position: getComputedStyle(el).position,
        top: el.getBoundingClientRect().top,
      }));
      expect(overlay).toEqual({ position: 'fixed', top: 0 });
      await readable(page, '.detail-field');
      const found = await auditLayout(page);
      expect(found, formatOffenders(found)).toEqual([]);
      await page.keyboard.press('Escape');
      await expect(panel).toHaveCount(0);
    });

    test(`invoice detail uses readable cards within its own width at ${width}`, async ({
      page,
    }, testInfo) => {
      await page.setViewportSize({ width, height: 1000 });
      await seedBilling(page);
      await page.route(`**/api/billing-invoices/${INVOICE_ID}/refunds**`, (r) =>
        r.fulfill({
          json: [
            {
              id: 'refund-synthetic',
              amount: 3000,
              method: 'CASH',
              status: 'PAID',
              reason: 'Trop-perçu de démonstration',
              requestedAt: NOW,
              requestedByName: LONG_NAME,
              decidedByName: 'Comptable de démonstration',
              paidAt: NOW,
              paidByName: LONG_NAME,
              receiptNumber: 'SYN-2026-000065-RB1',
            },
          ],
        }),
      );
      await open(page, testInfo.project.use.baseURL as string, 'ROLE_HOSPITAL_ADMIN', '/billing');
      await page.locator('.view-link').first().click();
      const refund = page.locator('.refunds-table');
      await refund.scrollIntoViewIfNeeded();
      await expect(refund.locator('tbody')).toContainText('SYN-2026-000065-RB1');
      await readable(page, '.detail-panel tbody td');
      expect(await refund.locator('thead').evaluate((el) => getComputedStyle(el).display)).toBe(
        'none',
      );
      const found = await auditLayout(page);
      expect(found, formatOffenders(found)).toEqual([]);
      await page.getByTestId('refund-request-open').click();
      const backdrop = page
        .locator('.modal-backdrop')
        .filter({ has: page.getByTestId('refund-request-dialog') });
      await expect(backdrop).toBeVisible();
      await expect.poll(() => backdrop.boundingBox()).toEqual({ x: 0, y: 0, width, height: 1000 });
    });

    test(`proxy appointments and medications have styled readable cells at ${width}`, async ({
      page,
    }, testInfo) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_PATIENT', testInfo.project.use.baseURL as string);
      await installLocalIconFonts(page);
      await page.route('**/api/me/patient/proxy-access', (r) =>
        r.fulfill({
          json: {
            data: [
              {
                id: 'grant-synthetic',
                grantorPatientId: TEST_ID,
                grantorName: LONG_NAME,
                permissions: 'ALL',
                relationship: 'PARENT',
                status: 'ACTIVE',
              },
            ],
          },
        }),
      );
      await page.route(`**/api/me/patient/proxy-access/${TEST_ID}/appointments`, (r) =>
        r.fulfill({
          json: {
            data: [
              {
                id: 'appointment-synthetic',
                appointmentDate: '2026-12-06',
                startTime: '09:00',
                staffName: LONG_NAME,
                departmentName: 'Médecine générale',
                status: 'COMPLETED',
              },
            ],
          },
        }),
      );
      await page.route(`**/api/me/patient/proxy-access/${TEST_ID}/medications/page*`, (r) =>
        r.fulfill({
          json: {
            data: {
              content: [
                {
                  id: 'medication-synthetic',
                  medicationName: 'Amoxicilline 500 mg',
                  dosage: '1 comprimé',
                  frequency: '2 fois par jour',
                  status: 'ACTIVE',
                },
              ],
              totalPages: 1,
              totalElements: 1,
              number: 0,
            },
          },
        }),
      );
      await page.goto(`/my-family-access/${TEST_ID}`);
      for (const tab of ['appointments', 'medications']) {
        await page.getByTestId(`proxy-tab-${tab}`).click();
        const table = page.locator('.portal-table');
        await expect(table.locator('tbody tr').first()).toBeVisible();
        await readable(page, '.portal-table tbody td');
        const padding = await table
          .locator('tbody td')
          .first()
          .evaluate((el) => parseFloat(getComputedStyle(el).paddingLeft));
        if (width >= 600) expect(padding).toBeGreaterThanOrEqual(6);
        const found = await auditLayout(page);
        expect(found, formatOffenders(found)).toEqual([]);
      }
    });

    test(`checkout step labels have a single number at ${width}`, async ({ page }, testInfo) => {
      await page.setViewportSize({ width, height: 1000 });
      await open(
        page,
        testInfo.project.use.baseURL as string,
        'ROLE_PHARMACIST',
        '/pharmacy/checkout',
      );
      const steps = page.locator('.workspace-steps');
      await expect(steps).toBeVisible();
      await expect(steps).not.toContainText(/1\. |2\. /);
      const found = await auditLayout(page);
      expect(found, formatOffenders(found)).toEqual([]);
    });
  }
});

test.describe('r94 patient reading and conversation panes', () => {
  test.use({ storageState: { cookies: [], origins: [] } });
  for (const width of [390, 768, 1440]) {
    test(`r94 patient documents remain reachable @${width}`, async ({ page }, testInfo) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_PATIENT', testInfo.project.use.baseURL as string);
      await installLocalIconFonts(page);
      const docs = Array.from({ length: 60 }, (_, i) => ({
        id: `doc-${i}`,
        displayName: `Document médical ${i + 1}`,
        documentType: 'OTHER',
        fileSizeBytes: 1024,
        createdAt: '2026-11-02T10:00:00',
        uploadedByDisplayName: 'Équipe soignante',
      }));
      await page.route('**/api/me/patient/documents?*', (route) =>
        route.fulfill({
          json: {
            data: { content: docs, totalElements: 60, totalPages: 1, number: 0, last: true },
          },
        }),
      );
      await page.goto('/my-documents');
      await expect(page.locator('.doc-card')).toHaveCount(20);
      await page.getByTestId('documents-show-more').click();
      await expect(page.locator('.doc-card')).toHaveCount(40);
      await page.getByTestId('documents-show-more').click();
      await expect(page.locator('.doc-card')).toHaveCount(60);
      await expect(page.getByText('Document médical 60', { exact: true })).toBeVisible();
      await expect(page.getByTestId('documents-show-more')).toHaveCount(0);
      const found = await auditLayout(page);
      expect(found, JSON.stringify(found, null, 2)).toEqual([]);
    });

    test(`r94 conversation list returns without losing a draft @${width}`, async ({
      page,
    }, testInfo) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_PATIENT', testInfo.project.use.baseURL as string);
      await installLocalIconFonts(page);
      await page.route('**/api/chat/conversations/**', (route) =>
        route.fulfill({
          json: [
            {
              conversationUserId: TEST_ID,
              conversationUserName: 'Praticien de démonstration',
              lastMessageContent: 'Message de démonstration',
              lastMessageTimestamp: '2026-11-02T10:00:00',
              lastMessageRead: true,
              unreadCount: 0,
            },
          ],
        }),
      );
      await page.route('**/api/chat/history/**', (route) => route.fulfill({ json: [] }));
      await page.route('**/api/chat/mark-read/**', (route) => route.fulfill({ status: 204 }));
      let sent = 0;
      await page.route('**/api/chat/send', (route) => {
        sent++;
        return route.abort();
      });
      await page.goto('/chat');
      await page.locator('.conv-item').click();
      const input = page.locator('.msg-input-area input[type="text"]');
      await input.fill('Brouillon local de démonstration');
      if (width <= 768) {
        await expect(page.locator('.conv-sidebar')).toBeHidden();
        await page.locator('.mobile-conv-back').click();
        await expect(page.locator('.conv-sidebar')).toBeVisible();
        await expect(page.locator('.msg-area')).toBeHidden();
        await page.locator('.conv-item').click();
        await expect(input).toHaveValue('Brouillon local de démonstration');
      } else {
        await expect(page.locator('.conv-sidebar')).toBeVisible();
        await expect(page.locator('.mobile-conv-back')).toBeHidden();
      }
      expect(sent).toBe(0);
      const found = await auditLayout(page);
      expect(found, JSON.stringify(found, null, 2)).toEqual([]);
    });
    test(`r94 vital readings reserve alert colours for flagged values @${width}`, async ({
      page,
    }, testInfo) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_PATIENT', testInfo.project.use.baseURL as string);
      await installLocalIconFonts(page);
      await page.route('**/api/me/patient/vitals/history?*', (route) =>
        route.fulfill({
          json: {
            data: {
              content: [
                {
                  id: TEST_ID,
                  source: 'NURSE_STATION',
                  recordedAt: '2026-11-02T10:00:00',
                  heartRateBpm: 72,
                  spo2Percent: 98,
                  temperatureCelsius: 39,
                },
              ],
              totalElements: 1,
              number: 0,
              size: 10,
            },
          },
        }),
      );
      await page.goto('/my-vitals');
      await expect(page.locator('.vital-card')).toHaveCount(3);
      await expect(page.locator('.out-of-range')).toHaveCount(1);
      const ordinary = page.locator('.vital-card:not(.out-of-range) .vc-icon').first();
      const alert = page.locator('.out-of-range .vc-icon');
      expect(await ordinary.evaluate((el) => getComputedStyle(el).backgroundColor)).not.toBe(
        await alert.evaluate((el) => getComputedStyle(el).backgroundColor),
      );
      await expect(page.locator('.ah-title')).toHaveText('Relevé de constantes');
      await expect(page.locator('.vc-type').filter({ hasText: 'SpO₂' })).toHaveCSS(
        'text-transform',
        'none',
      );
      const found = await auditLayout(page);
      expect(found, JSON.stringify(found, null, 2)).toEqual([]);
    });
  }
});

test.describe('r94 clinical status and recommendation presentation', () => {
  test.use({ storageState: { cookies: [], origins: [] } });
  for (const width of [390, 768, 1440]) {
    test(`r94 all consultation status tiles stay reachable @${width}`, async ({
      page,
    }, testInfo) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_DOCTOR', testInfo.project.use.baseURL as string);
      await installLocalIconFonts(page);
      const statuses = [
        'SCHEDULED',
        'ARRIVED',
        'TRIAGE',
        'WAITING_FOR_PHYSICIAN',
        'IN_PROGRESS',
        'AWAITING_RESULTS',
        'READY_FOR_DISCHARGE',
        'COMPLETED',
        'CANCELLED',
        'LEFT_WITHOUT_BEING_SEEN',
      ];
      await page.route('**/api/encounters?*', (route) =>
        route.fulfill({
          json: {
            content: statuses.map((status, i) => ({
              id: `r94-${i}`,
              status,
              patientId: TEST_ID,
              patientName: `Patient démo ${i}`,
              encounterDate: '2026-11-02T10:15:00Z',
              hospitalId: TEST_ID,
              hospitalName: HOSPITAL,
            })),
            totalElements: statuses.length,
            totalPages: 1,
            number: 0,
            last: true,
          },
        }),
      );
      await page.goto('/encounters');
      await expect(page.locator('.summary-card[data-status]')).toHaveCount(statuses.length);
      await expect(page.locator('.summary-card[data-status="CANCELLED"] .card-value')).toHaveText(
        '1',
      );
      await page.locator('.summary-card[data-status="CANCELLED"]').click();
      await expect(page.locator('tbody tr')).toHaveCount(1);
      await expect(page.locator('tbody')).toContainText('2026');
      const found = await auditLayout(page);
      expect(found, JSON.stringify(found, null, 2)).toEqual([]);
    });
    test(`r94 long clinical recommendations are readable @${width}`, async ({ page }, testInfo) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_DOCTOR', testInfo.project.use.baseURL as string);
      await installLocalIconFonts(page);
      const recommendation = 'Recommandation clinique de démonstration. '.repeat(15);
      await page.route('**/api/drug-interactions?*', (route) =>
        route.fulfill({
          json: [
            {
              id: TEST_ID,
              drug1Code: 'test-a',
              drug1Name: 'Médicament A',
              drug2Code: 'test-b',
              drug2Name: 'Médicament B',
              severity: 'MAJOR',
              recommendation,
              active: true,
            },
          ],
        }),
      );
      await page.goto('/pharmacy/drug-interactions');
      const cell = page.locator('.recommendation-cell');
      await expect(cell).toHaveText(recommendation.trim());
      await expect(cell).toHaveCSS('white-space', 'normal');
      expect(await cell.evaluate((el) => el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(1);
      expect(await cell.evaluate((el) => el.getBoundingClientRect().height)).toBeGreaterThan(40);
      const found = await auditLayout(page);
      expect(found, JSON.stringify(found, null, 2)).toEqual([]);
    });
  }
});

test.describe('r94 contextual language reload', () => {
  test.use({ storageState: { cookies: [], origins: [] } });
  for (const width of [390, 768, 1440]) {
    test(`r94 patient read-only language confirmation @${width}`, async ({ page }, testInfo) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_PATIENT', testInfo.project.use.baseURL as string);
      await installLocalIconFonts(page);
      await page.goto('/dashboard');
      await expect(page.locator('[data-language-reload-readonly]')).toBeVisible();
      const originalLanguage = await page.evaluate(() => localStorage.getItem('lang'));
      if (await page.getByTestId('lang-select').isVisible()) {
        await page.getByTestId('lang-select').selectOption('en');
      } else {
        await page.locator('.lang-switcher button').filter({ hasText: 'EN' }).click();
      }
      const dialog = page.getByTestId('confirm-dialog');
      await expect(dialog).toBeVisible();
      await expect(dialog.locator('h2')).toHaveText('Changer de langue et recharger cette page ?');
      await expect(page.getByTestId('confirm-dialog-confirm')).toHaveClass(/btn-primary/);
      await page.getByTestId('confirm-dialog-cancel').click();
      await expect(dialog).toBeHidden();
      expect(await page.evaluate(() => localStorage.getItem('lang'))).toBe(originalLanguage);
      await expect(page.locator('html')).toHaveAttribute('lang', 'fr');
    });
  }
});

test.describe('r94 service reading and default worklists', () => {
  test.use({ storageState: { cookies: [], origins: [] } });
  async function fit(page: Page) {
    const found = await auditLayout(page);
    expect(found, JSON.stringify(found, null, 2)).toEqual([]);
  }
  for (const width of [390, 768, 1440]) {
    test(`r94 microbiology opens for reading before editing @${width}`, async ({
      page,
    }, testInfo) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_LAB_SCIENTIST', testInfo.project.use.baseURL as string);
      await installLocalIconFonts(page);
      await page.route('**/api/micro-cultures?*', (route) =>
        route.fulfill({
          json: {
            content: [
              {
                id: TEST_ID,
                labOrderId: TEST_ID,
                labOrderCode: 'LAB-DEMO',
                labTestName: 'Culture démo',
                patientId: TEST_ID,
                patientName: 'Patient démo',
                hospitalId: TEST_ID,
                specimenSource: 'Prélèvement démo',
                status: 'PRELIMINARY',
                growthResult: 'CONTAMINATED',
                gramStain: 'Observation démo',
                notes: 'Note de lecture',
                isolates: [],
                createdAt: '2026-11-02T10:00:00Z',
              },
            ],
            totalElements: 1,
            totalPages: 1,
            number: 0,
            last: true,
          },
        }),
      );
      await page.goto('/microbiology');
      await expect(page.locator('.growth-pill.contaminated')).toBeVisible();
      await page.locator('tbody .btn-secondary').click();
      await expect(page.getByTestId('culture-reading')).toContainText('Observation démo');
      await expect(page.getByTestId('save-culture')).toHaveCount(0);
      await expect(page.getByTestId('finalize-culture')).toHaveCount(0);
      await page.getByTestId('edit-culture').click();
      await expect(page.getByTestId('save-culture')).toBeVisible();
      await fit(page);
    });
    test(`r94 maternity opens all records and keeps filters readable @${width}`, async ({
      page,
    }, testInfo) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_MIDWIFE', testInfo.project.use.baseURL as string);
      await installLocalIconFonts(page);
      await page.route('**/api/maternal-history/hospital/**', (route) => {
        const search = new URL(route.request().url()).pathname.endsWith('/search');
        return route.fulfill({
          json: {
            content: search
              ? [
                  {
                    id: TEST_ID,
                    patientId: TEST_ID,
                    hospitalId: TEST_ID,
                    recordedDate: '2026-11-02',
                    versionNumber: 1,
                    riskCategory: 'LOW',
                    dataComplete: true,
                    reviewedByProvider: false,
                  },
                ]
              : [],
            totalElements: search ? 1 : 0,
            totalPages: 1,
            number: 0,
            size: 20,
          },
        });
      });
      await page.goto('/maternity');
      await expect(page.locator('tbody tr').first()).toBeVisible();
      await expect(page.locator('.tab-btn.active').filter({ hasText: 'Tous' })).toBeVisible();
      const search = page.locator('.workspace-tools input[type="search"]');
      await expect(search).toBeVisible();
      expect(await search.evaluate((el) => el.getBoundingClientRect().width)).toBeGreaterThan(140);
      await fit(page);
    });
    test(`r94 pharmacy stock controls and cards share a readable layout @${width}`, async ({
      page,
    }, testInfo) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_PHARMACIST', testInfo.project.use.baseURL as string);
      await installLocalIconFonts(page);
      await page.route('**/api/pharmacy-registry?*', (route) =>
        route.fulfill({
          json: {
            content: [{ id: TEST_ID, name: 'Pharmacie démo', hospitalId: TEST_ID }],
            totalElements: 1,
            totalPages: 1,
            number: 0,
            last: true,
          },
        }),
      );
      await page.route('**/api/pharmacy/inventory/items/pharmacy/**', (route) =>
        route.fulfill({
          json: {
            data: {
              content: [
                {
                  id: TEST_ID,
                  medicationName: 'Médicament démo',
                  medicationCatalogId: TEST_ID,
                  unit: 'comprimé',
                  quantityOnHand: 100,
                  reorderLevel: 10,
                  reorderThreshold: 10,
                  unitPrice: 0,
                  controlled: false,
                  active: true,
                },
              ],
              totalElements: 1,
              totalPages: 1,
              number: 0,
            },
          },
        }),
      );
      await page.goto('/pharmacy/inventory');
      const pack = page.getByTestId(`pack-size-${TEST_ID}`);
      await expect(pack).toBeVisible();
      await expect(pack).toHaveClass(/btn-secondary/);
      await expect(page.locator('.stock-badge')).toHaveCSS('white-space', 'nowrap');
      const cards = page.locator('.workspace-stat');
      await expect(cards).toHaveCount(4);
      const columns = await cards.evaluateAll((els) =>
        els.map((el) => getComputedStyle(el).gridTemplateColumns.split(' ').length),
      );
      expect(columns).toEqual([2, 2, 2, 2]);
      await fit(page);
    });
  }
});

test.describe('r94 desk financial explanations and navigation', () => {
  test.use({ storageState: { cookies: [], origins: [] } });
  for (const width of [390, 768, 1440]) {
    test(`r94 price-list search and currency labels stay readable @${width}`, async ({
      page,
    }, testInfo) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_BILLING_SPECIALIST', testInfo.project.use.baseURL as string);
      await installLocalIconFonts(page);
      await page.route('**/api/billing/price-list?*', (route) =>
        route.fulfill({
          json: [
            {
              id: TEST_ID,
              hospitalId: TEST_ID,
              code: 'DEMO',
              label: 'Acte démo',
              category: 'PROCEDURE',
              active: true,
              currentPrice: {
                id: TEST_ID,
                unitPrice: 150000,
                effectiveFrom: '2026-11-01',
                status: 'IN_FORCE',
              },
            },
          ],
        }),
      );
      await page.goto('/billing/tarifs');
      await expect(page.locator('tbody tr')).toHaveCount(1);
      await expect(page.locator('thead')).not.toContainText('Prix unitaire (F CFA)');
      if (width === 390) {
        const input = page.locator('#pl-filter-search');
        const delta = await input.evaluate(
          (el) =>
            el.parentElement!.getBoundingClientRect().width - el.getBoundingClientRect().width,
        );
        expect(delta).toBeLessThanOrEqual(2);
      }
      const found = await auditLayout(page);
      expect(found, JSON.stringify(found, null, 2)).toEqual([]);
      await shoot(page, 'price-list', [width]);
    });
    test(`r94 reception legends, check-in metadata and waitlist spacing @${width}`, async ({
      page,
    }, testInfo) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_RECEPTIONIST', testInfo.project.use.baseURL as string);
      await installLocalIconFonts(page);
      const item = {
        ...DESK,
        id: TEST_ID,
        patientId: TEST_ID,
        appointmentId: TEST_ID,
        encounterId: null,
        status: 'SCHEDULED',
      };
      await page.route('**/api/reception/queue**', (route) => route.fulfill({ json: [item] }));
      await page.route('**/api/reception/flow-board**', (route) =>
        route.fulfill({
          json: {
            scheduled: [item],
            confirmed: [],
            arrived: [],
            inProgress: [],
            completed: [],
            noShow: [],
          },
        }),
      );
      await page.route('**/api/reception/waitlist**', (route) =>
        route.fulfill({ json: [{ ...item, status: 'WAITING', departmentId: TEST_ID }] }),
      );
      await page.goto('/reception');
      await page.locator('.btn-checkin').first().click();
      const rows = page.locator('.checkin-dialog__patient-info .info-row');
      await expect(rows.first()).toBeVisible();
      const lefts = await rows
        .locator('.value')
        .evaluateAll((els) => els.map((el) => el.getBoundingClientRect().left));
      expect(Math.max(...lefts) - Math.min(...lefts)).toBeLessThanOrEqual(1);
      await page.locator('.checkin-dialog .btn-close').click();
      await page.locator('.tab-bar button').filter({ hasText: 'Tableau de flux' }).click();
      await expect(page.locator('.flow-legend')).toContainText('assurance');
      await expect(page.locator('.card-no-drag .material-symbols-outlined')).toHaveText('lock');
      await page
        .locator('.tab-bar button')
        .filter({ hasText: /Liste d.attente/ })
        .click();
      const filters = page.locator('.waitlist-filters');
      await expect(filters).toBeVisible();
      const inset = await filters.evaluate(
        (el) =>
          el.getBoundingClientRect().left -
          el.closest('.waitlist-panel')!.getBoundingClientRect().left,
      );
      expect(inset).toBeGreaterThanOrEqual(12);
      const close = page
        .locator('.waitlist-panel .actions-cell button')
        .filter({ hasText: 'Fermer' });
      await expect(close).toHaveClass(/btn-secondary/);
      const found = await auditLayout(page);
      expect(found, JSON.stringify(found, null, 2)).toEqual([]);
    });
  }
});

test.describe('r94 complete appointment read filters', () => {
  test.use({ storageState: { cookies: [], origins: [] } });
  for (const width of [390, 768, 1440]) {
    test(`arrived and pending appointments can be selected at ${width}`, async ({ page }, info) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_RECEPTIONIST', info.project.use.baseURL as string);
      await installLocalIconFonts(page);
      await page.route('**/api/appointments*', (r) =>
        r.fulfill({
          json: [
            { ...DESK, id: 'arrived-demo', patientName: 'Awa Arrivée', status: 'CHECKED_IN' },
            { ...DESK, id: 'pending-demo', patientName: 'Aminata En attente', status: 'PENDING' },
          ],
        }),
      );
      await page.goto('/appointments');
      const toggle = page.locator('.filter-toggle-btn');
      await expect(toggle).toBeVisible();
      const status = page.locator('#apptStatus');
      if (!(await status.isVisible())) await toggle.click();
      await expect(status.locator('option')).toHaveCount(12);
      for (const [value, name] of [
        ['CHECKED_IN', 'Awa Arrivée'],
        ['PENDING', 'Aminata En attente'],
      ]) {
        await status.selectOption(value);
        await expect(page.locator('tbody tr')).toHaveCount(1);
        await expect(page.locator('tbody')).toContainText(name);
      }
      const found = await auditLayout(page);
      expect(found, JSON.stringify(found, null, 2)).toEqual([]);
    });
  }
});

test.describe('r94 administration display contracts', () => {
  test.use({ storageState: { cookies: [], origins: [] } });
  for (const width of [390, 768, 1440]) {
    test(`r94 tax attachment is a labelled setting with saved feedback @${width}`, async ({
      page,
    }, testInfo) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_HOSPITAL_ADMIN', testInfo.project.use.baseURL as string);
      await installLocalIconFonts(page);
      const policy = { canEdit: false, canEditTaxAttachment: true, taxAttachment: 'UNKNOWN' };
      await page.route('**/api/billing/policy', (route) =>
        route.fulfill({
          json: {
            data: {
              ...policy,
              ...(route.request().method() === 'GET' ? {} : route.request().postDataJSON()),
            },
          },
        }),
      );
      await page.goto('/billing/tax-attachment');
      const select = page.getByTestId('policy-tax-attachment');
      await expect(select).toHaveClass(/keneya-form-control/);
      await expect(page.locator('.tax-setting-card label')).toBeVisible();
      await select.selectOption('DGE');
      await expect(page.getByTestId('tax-attachment-saved')).toBeVisible();
      await expect(
        page.getByTestId('tax-attachment-page').locator('a[href="/billing"]'),
      ).toBeVisible();
      const found = await auditLayout(page);
      expect(found, JSON.stringify(found, null, 2)).toEqual([]);
    });
    test(`r94 audit event choices follow French label order @${width}`, async ({
      page,
    }, testInfo) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_HOSPITAL_ADMIN', testInfo.project.use.baseURL as string);
      await installLocalIconFonts(page);
      const codes = ['USER_CREATED', 'PATIENT_UPDATED', 'APPOINTMENT_BOOKED'];
      await page.route('**/api/audit-logs/event-types-summary', (route) =>
        route.fulfill({ json: codes.map((eventType) => ({ eventType, count: 1 })) }),
      );
      await page.goto('/audit-logs');
      const select = page
        .locator('select')
        .filter({ has: page.locator('option[value="USER_CREATED"]') });
      await expect(select).toBeVisible();
      const labels = await select
        .locator('option')
        .evaluateAll((els) =>
          els.filter((el) => (el as HTMLOptionElement).value).map((el) => el.textContent!.trim()),
        );
      expect(labels).toHaveLength(3);
      expect(labels).toEqual(
        [...labels].sort(new Intl.Collator('fr', { sensitivity: 'base', numeric: true }).compare),
      );
      expect(
        await select.locator('option').evaluateAll((els) =>
          els
            .map((el) => (el as HTMLOptionElement).value)
            .filter(Boolean)
            .sort(),
        ),
      ).toEqual([...codes].sort());
    });
    test(`r94 region display keeps its policy key and key-ring actions have distinct tones @${width}`, async ({
      page,
    }, testInfo) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_SUPER_ADMIN', testInfo.project.use.baseURL as string);
      await installLocalIconFonts(page);
      await page.route('**/api/super-admin/data-residency/policies', (route) =>
        route.fulfill({
          json: [
            {
              region: 'ML_OAPI',
              retentionDays: null,
              defaultExportFormat: null,
              targetDeploymentUrl: null,
              updatedAt: '2026-11-02T10:00:00',
              updatedBy: 'system',
            },
          ],
        }),
      );
      await page.goto('/super-admin/data-residency/policy');
      await expect(page.locator('.region-badge')).toHaveText('UEMOA / OAPI');
      await expect(page.locator('[data-test="edit-ML_OAPI"]')).toBeVisible();
      await page.goto('/super-admin/key-ring');
      const scan = page.locator('#key-ring-scan');
      const write = page.locator('#key-ring-reencrypt');
      await expect(write).toHaveClass('btn-danger');
      expect(await write.evaluate((el) => getComputedStyle(el).backgroundColor)).not.toBe(
        await scan.evaluate((el) => getComputedStyle(el).backgroundColor),
      );
    });
  }
});

test.describe('r94 collection chart reading', () => {
  test.use({ storageState: { cookies: [], origins: [] } });
  for (const width of [390, 768, 1440]) {
    test(`every collection point has a readable value at ${width}`, async ({ page }, info) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_HOSPITAL_ADMIN', info.project.use.baseURL as string);
      await installLocalIconFonts(page);
      await page.route('**/api/dashboard/hospital-admin/summary*', (r) =>
        r.fulfill({
          json: {
            paymentTrend: [
              { date: '2026-11-25', amount: 1250 },
              { date: '2026-11-26', amount: 0 },
              { date: '2026-11-28', amount: 300000 },
            ],
          },
        }),
      );
      await page.goto('/dashboard');
      const values = page.getByTestId('collection-values');
      await values.locator('summary').click();
      await expect(values.locator('dl > div')).toHaveCount(3);
      await expect(values.locator('dd').nth(0)).toHaveText(/1\s250\sF\sCFA/);
      await expect(values.locator('dd').nth(1)).toHaveText(/0\sF\sCFA/);
      await expect(values.locator('dd').nth(2)).toHaveText(/300\s000\sF\sCFA/);
      await expect(values.locator('dt').first()).toContainText('2026');
      const found = await auditLayout(page);
      expect(found, formatOffenders(found)).toEqual([]);
    });
  }
});

test.describe('r94 staff reading controls', () => {
  test.use({ storageState: { cookies: [], origins: [] } });
  for (const width of [390, 768, 1440]) {
    test(`r94 admission cancellation and filters @${width}`, async ({ page }, info) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_DOCTOR', info.project.use.baseURL as string);
      await installLocalIconFonts(page);
      await page.route('**/api/admissions**', (route) =>
        route.fulfill({
          json: [
            {
              id: TEST_ID,
              patientId: TEST_ID,
              patientName: LONG_NAME,
              hospitalId: TEST_ID,
              status: 'ACTIVE',
              admissionType: 'EMERGENCY',
              acuityLevel: 'LEVEL_3_URGENT',
              admissionDateTime: '2026-12-06T08:00:00Z',
            },
          ],
        }),
      );
      await page.goto('/admissions');
      for (const select of await page.locator('.filter-options select').all()) {
        const size = await select.boundingBox();
        expect(size!.width).toBeGreaterThanOrEqual(180);
        expect(size!.x + size!.width).toBeLessThanOrEqual(width + 1);
      }
      const action = page.getByRole('button', { name: 'Annuler l’admission', exact: true });
      await expect(action).toBeVisible();
      await action.click();
      await expect(page.getByRole('dialog')).toContainText('Annuler');
      await expect(page.locator('#admission-cancel-reason')).toBeVisible();
      await expect(
        page.getByRole('dialog').getByRole('button', { name: 'Annuler l’admission', exact: true }),
      ).toBeVisible();
      // Confirmation is inspected; the destructive operation is never sent.
    });
    test(`r94 compact mobile patient identity retains safety facts @${width}`, async ({
      page,
    }, info) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_DOCTOR', info.project.use.baseURL as string);
      await installLocalIconFonts(page);
      await page.route(`**/api/patients/${TEST_ID}*`, (route) =>
        route.fulfill({
          json: {
            id: TEST_ID,
            firstName: 'Patient',
            lastName: 'Démo',
            fullName: 'Patient Démo',
            mrn: 'TEST-123',
            gender: 'FEMALE',
            dateOfBirth: '1990-01-01',
            active: true,
            bloodType: 'O+',
          },
        }),
      );
      await page.goto(`/patients/${TEST_ID}`);
      const header = page.locator('.detail-header');
      await expect(header).toContainText('Patient');
      await expect(header).toContainText('TEST-123');
      await expect(header.getByTestId('header-blood-type')).toBeVisible();
      if (width === 390) expect((await header.boundingBox())!.height).toBeLessThan(550);
      expect(await header.evaluate((el) => el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(1);
    });
  }
});

test.describe('r94 mobile roomed statuses', () => {
  test.use({ storageState: { cookies: [], origins: [] } });
  for (const width of [390, 768, 1440]) {
    test(`roomed status remains readable at ${width}`, async ({ page }, info) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_NURSE', info.project.use.baseURL as string);
      await installLocalIconFonts(page);
      await page.route('**/api/me/clinical-dashboard', (r) =>
        r.fulfill({
          json: {
            data: {
              kpis: [],
              alerts: [],
              roomedPatients: ['Awa Démo', 'Aminata Démonstration-Sawadogo'].map(
                (patientName, i) => ({
                  id: 'roomed-' + i,
                  encounterId: 'visit-' + i,
                  patientName,
                  mrn: 'MRN-DEMO',
                  room: 'Salle A',
                  triageStatus: 'WAITING',
                  waitTimeMinutes: 12,
                  flags: [],
                  vitals: {},
                }),
              ),
            },
          },
        }),
      );
      await page.goto('/dashboard');
      const tops = page.locator('.roomed-top');
      await expect(tops).toHaveCount(2);
      if (width === 390) {
        for (const top of await tops.all()) {
          const name = await top.locator('strong').boundingBox();
          const status = await top.locator('span').boundingBox();
          expect(status!.y).toBeGreaterThanOrEqual(name!.y + name!.height);
        }
      }
      const found = await auditLayout(page);
      expect(found, formatOffenders(found)).toEqual([]);
    });
  }
});

test.describe('r94 public account recovery presentation', () => {
  test.use({ storageState: { cookies: [], origins: [] } });
  for (const width of [390, 768, 1440]) {
    test(`r94 activation branding and required fields @${width}`, async ({ page }) => {
      await page.setViewportSize({ width, height: 1000 });
      await installLocalIconFonts(page);
      await page.goto('/onboarding/role-welcome');
      const card = page.getByTestId('activate-by-phone');
      await expect(card.locator('app-brand-mark')).toBeVisible();
      await expect(card.locator('h1')).toHaveText('Activer votre compte');
      for (const id of ['rw-phone', 'rw-phone-code']) {
        await expect(page.locator(`label[for="${id}"]`)).toContainText('*');
        await expect(page.locator(`#${id}`)).toHaveAttribute('aria-required', 'true');
        await expect(page.locator(`label[for="${id}"]`)).toHaveCSS('text-transform', 'none');
      }
      expect(
        await page.evaluate(() => document.documentElement.scrollWidth - innerWidth),
      ).toBeLessThanOrEqual(1);
    });
    test(`r94 recovery links have separate readable rows @${width}`, async ({ page }) => {
      await page.setViewportSize({ width, height: 1000 });
      await installLocalIconFonts(page);
      await page.goto('/login');
      await page.getByTestId('login-help-toggle').click();
      const links = page.locator('.forgot-links a');
      await expect(links).toHaveCount(3);
      let bottom = 0;
      for (const link of await links.all()) {
        const box = await link.boundingBox();
        expect(box!.y).toBeGreaterThanOrEqual(bottom);
        expect(box!.height).toBeGreaterThanOrEqual(44);
        bottom = box!.y + box!.height;
      }
      await page.getByTestId('resend-activation-link').click();
      await expect(page.locator('#resend-activation-title')).toHaveText('Renvoyer l’activation');
      await expect(page.locator('#ra-email')).toHaveAttribute('type', 'text');
      await expect(page.locator('label[for="ra-email"]')).toContainText('téléphone');
    });
  }
});

test.describe('r94 patient record explanations', () => {
  test.use({ storageState: { cookies: [], origins: [] } });
  for (const width of [390, 768, 1440]) {
    test(`r94 notification choices explain verification and permit opt-out @${width}`, async ({
      page,
    }, info) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_PATIENT', info.project.use.baseURL as string);
      await installLocalIconFonts(page);
      await page.route('**/api/notifications/preferences', (r) =>
        r.fulfill({ json: [{ notificationType: 'LAB_RESULT', channel: 'SMS', enabled: true }] }),
      );
      await page.goto('/notification-settings');
      await expect(page.getByTestId('saved-notification-choices')).toContainText('vérification');
      const choice = page.locator('.pref-table input').first();
      await expect(choice).toBeEnabled();
      await page.locator('.pref-table .toggle').first().click();
      await expect(choice).not.toBeChecked();
      expect(
        await page.evaluate(() => document.documentElement.scrollWidth - innerWidth),
      ).toBeLessThanOrEqual(1);
    });
    test(`r94 English medication display translates only canonical phrases @${width}`, async ({
      page,
    }, info) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_PATIENT', info.project.use.baseURL as string);
      await page.addInitScript(() => localStorage.setItem('lang', 'en'));
      await installLocalIconFonts(page);
      await page.route('**/api/me/patient/prescriptions', (r) =>
        r.fulfill({
          json: {
            data: [
              {
                id: 'rx-1',
                medicationName: 'Médicament démo A',
                dosage: '250 mg',
                frequency: '3 fois par jour',
                status: 'SIGNED',
              },
              {
                id: 'rx-2',
                medicationName: 'Médicament démo B',
                dosage: '250 mg',
                frequency: 'toutes les 3 heures, pendant 3 jours',
                status: 'SIGNED',
              },
            ],
          },
        }),
      );
      await page.goto('/my-medications');
      await expect(page.locator('.portal-page')).toContainText('3 times a day');
      await expect(page.locator('.portal-page')).toContainText(
        'toutes les 3 heures, pendant 3 jours',
      );
      expect(
        await page.evaluate(() => document.documentElement.scrollWidth - innerWidth),
      ).toBeLessThanOrEqual(1);
    });
  }
});

test.describe('r94 imaging attachment visibility', () => {
  test.use({ storageState: { cookies: [], origins: [] } });
  for (const width of [390, 768, 1440]) {
    test(`r94 viewable images and administrative preauthorisation @${width}`, async ({
      page,
    }, info) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_RADIOLOGIST', info.project.use.baseURL as string);
      await installLocalIconFonts(page);
      await page.route('**/api/imaging/orders**', (route) =>
        route.fulfill({
          json: [
            {
              id: 'study-empty',
              patientId: TEST_ID,
              patientDisplayName: LONG_NAME,
              hospitalId: TEST_ID,
              modality: 'CT',
              studyType: 'Scanner démo',
              priority: 'ROUTINE',
              status: 'RESULTS_AVAILABLE',
              visibleImageCount: 0,
              authorizationPending: true,
            },
            {
              id: 'study-two',
              patientId: TEST_ID,
              patientDisplayName: LONG_NAME,
              hospitalId: TEST_ID,
              modality: 'CT',
              studyType: 'Scanner démo',
              priority: 'ROUTINE',
              status: 'RESULTS_AVAILABLE',
              visibleImageCount: 2,
            },
            {
              id: 'study-old',
              patientId: TEST_ID,
              patientDisplayName: LONG_NAME,
              hospitalId: TEST_ID,
              modality: 'CT',
              studyType: 'Scanner démo',
              priority: 'ROUTINE',
              status: 'RESULTS_AVAILABLE',
            },
          ],
        }),
      );
      await page.goto('/imaging');
      const counts = page.getByTestId('imaging-row-images');
      await expect(counts).toHaveCount(2);
      await expect(counts.nth(0)).toHaveText('Images consultables : 0');
      await expect(counts.nth(1)).toHaveText('Images consultables : 2');
      await expect(page.getByTestId('imaging-row-preauth-pending')).toHaveText(
        'Préautorisation administrative à compléter',
      );
      await expect(page.getByTestId('imaging-row-status')).toHaveCount(3);
      expect(
        await page.evaluate(() => document.documentElement.scrollWidth - innerWidth),
      ).toBeLessThanOrEqual(1);
    });
  }
});

test.describe('r94 service domain and circuit labels', () => {
  test.use({ storageState: { cookies: [], origins: [] } });
  for (const width of [390, 768, 1440]) {
    for (const route of ['/prescriptions', '/refills', '/in-basket']) {
      test(`r94 pharmacy domain label ${route} @${width}`, async ({ page }, info) => {
        await page.setViewportSize({ width, height: 1000 });
        await signInAs(page, 'ROLE_PHARMACIST', info.project.use.baseURL as string);
        await installLocalIconFonts(page);
        await page.goto(route);
        const label = page.locator('app-pharmacy-eyebrow .workspace-eyebrow');
        await expect(label).toContainText('Espace pharmacie');
        await expect(label).toHaveCSS('font-size', '11px');
        await expect(label.locator('.material-symbols-outlined')).toHaveAttribute(
          'aria-hidden',
          'true',
        );
        if (route === '/in-basket')
          await expect(page.getByTestId('inbox-count-scope')).toContainText(
            'notifications non lues',
          );
        const box = await label.boundingBox();
        expect(box!.x + box!.width).toBeLessThanOrEqual(width + 1);
      });
    }
    test(`r94 maternity ultrasound circuit stays distinct @${width}`, async ({ page }, info) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_MIDWIFE', info.project.use.baseURL as string);
      await installLocalIconFonts(page);
      await page.goto('/maternity');
      await page.getByRole('button', { name: /^Échographie/ }).click();
      const scope = page.getByTestId('maternity-ultrasound-scope');
      await expect(scope).toContainText('circuit maternité');
      await expect(scope.locator('a')).toHaveAttribute('href', '/imaging');
      expect(await scope.evaluate((el) => el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(1);
    });
  }
});

test.describe('r94 hospital reading overview', () => {
  test.use({ storageState: { cookies: [], origins: [] } });
  for (const width of [390, 768, 1440]) {
    test(`hospital administrator reads scoped contacts at ${width}`, async ({ page }, info) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_HOSPITAL_ADMIN', info.project.use.baseURL as string);
      await installLocalIconFonts(page);
      const hospital = {
        id: TEST_ID,
        name: 'Centre hospitalier de démonstration',
        code: 'CHD',
        currencyCode: 'XOF',
        effectiveTimeZone: 'Africa/Ouagadougou',
        email: 'coordination.hospitaliere.demonstration@example.invalid',
        phoneNumber: '+22670202020',
        city: 'Ouagadougou',
        country: 'BF',
        address: 'Avenue de démonstration',
        active: true,
      };
      await page.route(/\/api\/hospitals(?:\?.*)?$/, (r) => r.fulfill({ json: [hospital] }));
      await page.route(`**/api/hospitals/${TEST_ID}`, (r) => r.fulfill({ json: hospital }));
      await page.goto('/hospitals');
      await page.locator('a.hospital-name').click();
      await expect(page).toHaveURL(new RegExp(`/hospitals/${TEST_ID}/overview$`));
      const facts = page.locator('.hospital-facts');
      await expect(facts).toContainText('XOF');
      await expect(facts).toContainText('Africa/Ouagadougou');
      await expect(facts).toContainText(hospital.email);
      await expect(
        page.locator(
          'app-hospital-overview input, app-hospital-overview form, app-hospital-overview button',
        ),
      ).toHaveCount(0);
      const found = await auditLayout(page);
      expect(found, formatOffenders(found)).toEqual([]);
    });
  }
});

test.describe('r94 front-desk administrative visit history', () => {
  test.use({ storageState: { cookies: [], origins: [] } });
  for (const width of [390, 768, 1440]) {
    test(`walk-in history stays scoped and paged at ${width}`, async ({ page }, info) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_RECEPTIONIST', info.project.use.baseURL as string);
      await installLocalIconFonts(page);
      await page.route(`**/api/patients/${TEST_ID}*`, (r) =>
        r.fulfill({
          json: {
            id: TEST_ID,
            firstName: 'Awa',
            lastName: 'Démonstration',
            dateOfBirth: '1990-05-02',
            gender: 'FEMALE',
            active: true,
            hospitalId: TEST_ID,
            mrn: 'MRN-DEMO',
          },
        }),
      );
      await page.route('**/api/appointments*', (r) => r.fulfill({ json: [] }));
      let nextAttempt = 0;
      await page.route(`**/api/reception/patients/${TEST_ID}/visit-history*`, (r) => {
        const index = Number(new URL(r.request().url()).searchParams.get('page'));
        if (index === 1 && nextAttempt++ === 0)
          return r.fulfill({ status: 403, json: { message: 'Lecture indisponible' } });
        return r.fulfill({
          json: {
            items:
              index === 0
                ? [
                    {
                      id: 'visit-a',
                      occurredAt: '2026-12-05T10:00:00',
                      encounterType: 'OUTPATIENT',
                      status: 'COMPLETED',
                      departmentName: 'Consultation A',
                    },
                    {
                      id: 'visit-b',
                      occurredAt: '2026-12-04T10:00:00',
                      encounterType: 'EMERGENCY',
                      status: 'COMPLETED',
                      departmentName: 'Urgences B',
                    },
                  ]
                : [
                    {
                      id: 'visit-c',
                      occurredAt: '2026-11-26T11:00:00',
                      encounterType: 'CONSULTATION',
                      status: 'CANCELLED',
                      departmentName: 'Consultation C',
                    },
                  ],
            hasNext: index === 0,
          },
        });
      });
      await page.goto(`/patients/${TEST_ID}`);
      await page.getByTestId('care-section-button').click();
      const history = page.locator('app-front-desk-visit-history');
      await expect(history.locator('.visit-list li')).toHaveCount(2);
      await expect(history).toContainText('Consultation A');
      await expect(history).toContainText('Urgences B');
      await expect(history).toContainText('2026');
      await expect(history.locator('a, input, form')).toHaveCount(0);
      await history.getByRole('button', { name: 'Suivant', exact: true }).click();
      await expect(history.getByRole('alert')).toBeVisible();
      await expect(history).not.toContainText('Consultation A');
      await expect(page).toHaveURL(new RegExp(`/patients/${TEST_ID}$`));
      await history.getByRole('button').click();
      await expect(history.locator('.visit-list li')).toHaveCount(1);
      await expect(history).toContainText('Consultation C');
      const found = await auditLayout(page);
      expect(found, formatOffenders(found)).toEqual([]);
    });
  }
});

test.describe('r94 laboratory list display paging', () => {
  test.use({ storageState: { cookies: [], origins: [] } });
  for (const width of [390, 768, 1440]) {
    test(`every filtered request is reachable at ${width}`, async ({ page }, info) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_DOCTOR', info.project.use.baseURL as string);
      await installLocalIconFonts(page);
      const rows = Array.from({ length: 48 }, (_, i) => ({
        id: 'lab-page-' + i,
        labOrderCode: 'L-' + (i + 1),
        patientId: TEST_ID,
        patientFullName: 'Awa Démonstration',
        patientMrn: 'MRN-DEMO',
        hospitalId: TEST_ID,
        hospitalName: 'Centre A',
        labTestName: 'Analyse ' + (i + 1),
        status: 'REQUESTED',
        priority: 'ROUTINE',
        orderedAt: '2026-12-06T10:00:00',
        orderedByName: 'Praticien A',
      }));
      await page.route('**/api/lab-orders*', (r) =>
        r.fulfill({
          json: {
            data: {
              content: rows,
              totalElements: rows.length,
              totalPages: 1,
              number: 0,
              size: 200,
            },
          },
        }),
      );
      await page.goto('/lab');
      await expect(page.locator('app-lab tbody tr')).toHaveCount(20);
      await page.getByTestId('lab-order-pages-next').click();
      await expect(page.locator('app-lab tbody')).toContainText('Analyse 21');
      await page.getByTestId('lab-order-pages-next').click();
      await expect(page.locator('app-lab tbody tr')).toHaveCount(8);
      await expect(page.getByTestId('lab-order-pages')).toContainText('48');
      await page.locator('app-lab .search-box input').fill('Analyse 48');
      await expect(page.locator('app-lab tbody tr')).toHaveCount(1);
      await expect(page.locator('app-lab tbody')).toContainText('Analyse 48');
      await expect(page.getByTestId('lab-order-pages-next')).toHaveCount(0);
      const found = await auditLayout(page);
      expect(found, formatOffenders(found)).toEqual([]);
    });
  }
});

/* ── QA r104 (R104-02/-03/-04, inbox): the admin and clinical list pages, seeded ─────────── */

/**
 * QA R104-02/-03/-04: at 390 px the mortality register, the on-call rota and the audit search
 * spilled or clipped their filters and tables, and the inbox clipped its tabs. The routed sweep
 * above opens them empty; here each is seeded with rows long enough to need the room, and
 * measured at the phone and desktop widths.
 */
const R104_LONG = 'Insuffisance respiratoire aiguë sur pneumopathie bilatérale hypoxémiante';

function r104Death(n: number) {
  return {
    id: `00000000-0000-0000-0000-0000000d0${String(n).padStart(3, '0')}`,
    patientId: TEST_ID,
    patientName: `Patient Démo ${n}`,
    patientMrn: `MRN-2026-000${n}`,
    patientDateOfBirth: '1960-01-01',
    diedAt: '2026-12-10T08:30:00',
    placeOfDeath: 'INPATIENT',
    mannerOfDeath: 'NATURAL',
    immediateCause: R104_LONG,
    immediateCauseCode: 'J96.0',
    underlyingCause: R104_LONG,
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
  };
}

const R104_PAGES: {
  name: string;
  role: string;
  path: string;
  seed: (page: Page) => Promise<void>;
  ready: string;
  /** Text of a seeded row: the page is measured once its rows are on screen, not before. */
  seeded?: string;
}[] = [
  {
    name: 'mortality register (R104-02)',
    seeded: 'Patient Démo 1',
    role: 'ROLE_DOCTOR',
    path: '/mortality',
    ready: 'table',
    seed: async (page) => {
      const deaths = [1, 2, 3, 4, 5, 6].map(r104Death);
      await page.route('**/api/mortality/register**', (r) =>
        r.fulfill({
          json: {
            from: '2026-11-16',
            to: '2026-12-16',
            totalDeaths: deaths.length,
            deathsAfterLiveBirth: deaths.length,
            maternalDeaths: 0,
            lateMaternalDeaths: 0,
            perinatalDeaths: 0,
            perinatalEligibilityUnknown: 0,
            perinatalBelowGestation: 0,
            stillbirths: 0,
            earlyNeonatalDeaths: 0,
            lateNeonatalDeaths: 0,
            deaths,
            enteredInError: [],
            disputedDeaths: 0,
          },
        }),
      );
      await page.route('**/api/mortality/disputes**', (r) => r.fulfill({ json: [] }));
    },
  },
  {
    name: 'on-call rota (R104-03)',
    seeded: 'Dr Démo Garde Numéro 1',
    role: 'ROLE_DOCTOR',
    path: '/on-call',
    ready: 'table',
    seed: async (page) => {
      const rows = [1, 2, 3, 4, 5, 6].map((n) => ({
        id: `00000000-0000-0000-0000-0000000c0${String(n).padStart(3, '0')}`,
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
    },
  },
  {
    name: 'audit search (R104-04)',
    seeded: 'utilisateur.demonstration.1@example.invalid',
    role: 'ROLE_SUPER_ADMIN',
    path: '/super-admin/audit-search',
    ready: 'table',
    seed: async (page) => {
      const content = [1, 2, 3, 4, 5, 6].map((n) => ({
        id: `00000000-0000-0000-0000-0000000e0${String(n).padStart(3, '0')}`,
        userName: `utilisateur.demonstration.${n}@example.invalid`,
        hospitalName: 'Centre Hospitalier Universitaire de Démonstration',
        roleName: 'ROLE_HOSPITAL_ADMIN',
        eventType: 'DATA_UPDATE',
        eventDescription: `${R104_LONG} — mise à jour ${n}`,
        details: null,
        eventTimestamp: '2026-12-16T10:00:00',
        ipAddress: '192.0.2.10',
        status: 'SUCCESS',
        resourceId: TEST_ID,
        resourceName: 'Dossier de démonstration',
        entityType: 'PATIENT',
        actorType: 'USER',
        actorLabel: null,
        impersonatorUserId: null,
        impersonatorUsername: null,
      }));
      // The page's own lists (the catch-all answers an object where they expect an array).
      await page.route('**/api/hospitals/directory**', (r) => r.fulfill({ json: [] }));
      await page.route('**/api/**/regions**', (r) => r.fulfill({ json: [] }));
      await page.route(/\/api\/super-admin\/audit-search\/saved(?:\?.*)?$/, (r) =>
        r.fulfill({ json: [] }),
      );
      await page.route(/\/api\/super-admin\/audit-search(?:\?.*)?$/, (r) =>
        r.fulfill({
          json: { content, pageNumber: 0, pageSize: 25, totalElements: 6, totalPages: 1 },
        }),
      );
    },
  },
  {
    name: 'in-basket (inbox)',
    seeded: 'Résultat de numération formule sanguine disponible 1',
    role: 'ROLE_DOCTOR',
    path: '/in-basket',
    ready: 'h1',
    seed: async (page) => {
      const content = [1, 2, 3, 4].map((n) => ({
        id: `00000000-0000-0000-0000-0000000b0${String(n).padStart(3, '0')}`,
        itemType: 'RESULT',
        priority: 'NORMAL',
        status: 'UNREAD',
        title: `Résultat de numération formule sanguine disponible ${n}`,
        body: R104_LONG,
        referenceId: TEST_ID,
        referenceType: 'LAB_RESULT',
        encounterId: TEST_ID,
        patientId: TEST_ID,
        patientName: `Patient Démo ${n}`,
        orderingProviderName: 'Dr Démo Prescripteur',
        createdAt: '2026-12-16T09:00:00',
        readAt: null,
        acknowledgedAt: null,
      }));
      await page.route(/\/api\/in-basket(?:\?.*)?$/, (r) =>
        r.fulfill({ json: { content, totalElements: 4, totalPages: 1, number: 0, size: 20 } }),
      );
      await page.route('**/api/in-basket/summary**', (r) =>
        r.fulfill({
          json: {
            totalUnread: 4,
            resultUnread: 4,
            orderUnread: 0,
            messageUnread: 0,
            taskUnread: 0,
          },
        }),
      );
    },
  },
  // The sweep of the other admin lists (R104-02/-03/-04 class): seeded, as the routed pass sees them empty.
  {
    name: 'staff list (admin sweep)',
    seeded: 'Personnel Démo Numéro 1',
    role: 'ROLE_HOSPITAL_ADMIN',
    path: '/staff',
    ready: 'h1',
    seed: async (page) => {
      const rows = [1, 2, 3, 4, 5].map((n) => ({
        id: `00000000-0000-0000-0000-0000000f0${String(n).padStart(3, '0')}`,
        userId: TEST_ID,
        username: `personnel.demonstration.${n}`,
        name: `Personnel Démo Numéro ${n}`,
        email: `personnel.demonstration.${n}@example.invalid`,
        phoneNumber: '+22670000000',
        hospitalId: TEST_ID,
        hospitalName: 'Centre Hospitalier Universitaire de Démonstration',
        departmentId: TEST_ID,
        departmentName: 'Service de gynécologie-obstétrique et néonatologie',
        roleName: 'ROLE_NURSE',
        jobTitle: 'NURSE',
        active: true,
      }));
      await page.route(/\/api\/staff(?:\?.*)?$/, (r) => r.fulfill({ json: rows }));
    },
  },
  {
    name: 'user list (admin sweep)',
    seeded: 'utilisateur.demonstration.1',
    role: 'ROLE_HOSPITAL_ADMIN',
    path: '/users',
    ready: 'h1',
    seed: async (page) => {
      const content = [1, 2, 3, 4, 5].map((n) => ({
        id: `00000000-0000-0000-0000-0000000a2${String(n).padStart(3, '0')}`,
        username: `utilisateur.demonstration.${n}`,
        firstName: 'Utilisateur',
        lastName: `Démo Numéro ${n}`,
        email: `utilisateur.demonstration.${n}@example.invalid`,
        phoneNumber: '+22670000000',
        roles: ['ROLE_NURSE', 'ROLE_HOSPITAL_ADMIN'],
        roleName: 'ROLE_NURSE',
        hospitalName: 'Centre Hospitalier Universitaire de Démonstration',
        active: true,
        createdAt: '2026-12-01T09:00:00',
      }));
      await page.route(/\/api\/users(?:\?.*)?$/, (r) =>
        r.fulfill({ json: { content, totalElements: 5, totalPages: 1, number: 0, size: 20 } }),
      );
    },
  },
  {
    name: 'nurse station inbox tab',
    role: 'ROLE_NURSE',
    path: '/nurse-station',
    ready: 'h1',
    seed: async () => undefined,
  },
];

test.describe('QA r104: list pages at a phone width and on a desktop', () => {
  test.use({ storageState: { cookies: [], origins: [] } });
  for (const screen of R104_PAGES) {
    for (const width of [390, 1440]) {
      test(`${screen.name} at ${width}`, async ({ page }, info) => {
        await page.setViewportSize({ width, height: 1000 });
        await signInAs(page, screen.role, info.project.use.baseURL as string);
        await installLocalIconFonts(page);
        await screen.seed(page);
        await page.goto(screen.path, { waitUntil: 'domcontentloaded' });
        await expect(page.locator(`${screen.ready}:visible`).first()).toBeVisible();
        // Review of #1699: measured with its rows on screen; a heading alone renders before them.
        if (screen.seeded) {
          await expect(page.getByText(screen.seeded, { exact: false }).first()).toBeVisible();
        }
        // Review of #1699: the inbox is measured only while it is on screen (a phone picks it in the
        // section select; a desktop shows it as a tab), so a page that lost it cannot pass empty.
        if (screen.path === '/nurse-station') {
          const inboxOption = page.locator('.section-picker select option[value="inbox"]');
          await expect(inboxOption).toHaveCount(1);
          const inboxLabel = (await inboxOption.textContent())?.trim() ?? '';
          expect(inboxLabel).not.toBe('');
          if (width === 390) {
            await expect(page.locator('.section-picker select')).toBeVisible();
            await expect(page.locator('.section-tabs')).toBeHidden();
          } else {
            await expect(
              page.locator('.section-tabs .tab-btn').filter({ hasText: inboxLabel }),
            ).toBeVisible();
          }
        }
        await page.evaluate(() => document.fonts.ready.then(() => undefined));
        if (process.env['R104_SHOTS']) {
          await page.screenshot({ path: info.outputPath(`${width}.png`), fullPage: true });
        }
        const found = await auditLayout(page);
        expect(found, JSON.stringify(found, null, 2)).toEqual([]);
        // Review of #1699: on a phone each period bound's label sits above its own field, from the
        // same left edge (the staggered row, « Au » beside the first field, overflowed nothing).
        if (screen.path === '/mortality' && width === 390) {
          const groups = await page.locator('.period-picker .filter-group').evaluateAll((els) =>
            els.map((g) => {
              const label = g.querySelector('label')!.getBoundingClientRect();
              const field = g.querySelector('input')!.getBoundingClientRect();
              return { label: [label.left, label.bottom], field: [field.left, field.top] };
            }),
          );
          expect(groups.length).toBe(2);
          for (const g of groups) {
            expect(Math.abs(g.label[0] - g.field[0])).toBeLessThanOrEqual(2);
            expect(g.label[1]).toBeLessThanOrEqual(g.field[1] + 1);
          }
        }
        // QA r104: at a phone width every tab is in sight, none behind its strip's edge. A desktop
        // strip may still scroll with its fade cue (QA D4085), so the rule is the phone's alone.
        if (width !== 390) return;
        const cutTabs = await page.evaluate(() =>
          [...document.querySelectorAll<HTMLElement>('[role="tablist"]')]
            .filter((list) => list.offsetParent !== null)
            .flatMap((list) => {
              // The visible edge: the strip's own, its clipping ancestors' and the window's.
              let edge = Math.min(list.getBoundingClientRect().right, window.innerWidth);
              for (let el = list.parentElement; el; el = el.parentElement) {
                if (getComputedStyle(el).overflowX !== 'visible') {
                  edge = Math.min(edge, el.getBoundingClientRect().right);
                }
              }
              return [...list.querySelectorAll<HTMLElement>('[role="tab"]')]
                .filter(
                  (tab) =>
                    // Past the strip's visible edge (QA r104: a strip that scrolls with no cue
                    // read as a cut tab), or squeezed narrower than its own label.
                    tab.getBoundingClientRect().right > edge + 1 ||
                    tab.scrollWidth > tab.clientWidth + 1,
                )
                .map((tab) => tab.textContent?.trim() ?? '');
            }),
        );
        expect(cutTabs, 'tabs past the visible edge of their strip').toEqual([]);
      });
    }
  }
});

/* ── QA R108-04: a hint is read whole at a phone width ─────────────────────── */

test.describe('QA R108-04: hints and placeholders are not cut off', () => {
  test.use({ storageState: { cookies: [], origins: [] } });

  const ITEM = TEST_ID;

  async function seedInventory(page: Page) {
    await page.route('**/api/pharmacy-registry?*', (route) =>
      route.fulfill({
        json: {
          content: [{ id: TEST_ID, name: 'Pharmacie démo', hospitalId: TEST_ID }],
          totalElements: 1,
          totalPages: 1,
          number: 0,
          last: true,
        },
      }),
    );
    await page.route('**/api/pharmacy/inventory/items/pharmacy/**', (route) =>
      route.fulfill({
        json: {
          data: {
            content: [
              {
                id: ITEM,
                medicationName: 'Médicament démo',
                medicationCatalogId: TEST_ID,
                unit: 'comprimé',
                quantityOnHand: 100,
                reorderLevel: 10,
                reorderThreshold: 10,
                unitPrice: 250,
                controlled: false,
                active: true,
              },
            ],
            totalElements: 1,
            totalPages: 1,
            number: 0,
          },
        },
      }),
    );
  }

  const hintsOf = (found: LayoutOffender[]) =>
    found.filter((o) => o.kind === 'clipped-hint').map((o) => `${o.selector} — ${o.detail}`);

  for (const width of [390, 1440]) {
    test(`the pharmacy price-change reason reads whole @${width}`, async ({ page }, info) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_PHARMACIST', info.project.use.baseURL as string);
      await installLocalIconFonts(page);
      await seedInventory(page);
      await page.goto('/pharmacy/inventory');
      await page.getByTestId(`price-edit-${ITEM}`).click();
      const reason = page.getByTestId(`price-reason-${ITEM}`);
      await expect(reason).toBeVisible();
      await expect(reason).toHaveAttribute('placeholder', /\S/);
      await page.evaluate(() => document.fonts.ready.then(() => undefined));
      expect(hintsOf(await auditLayout(page))).toEqual([]);
    });

    test(`the nurse-station search hint reads whole @${width}`, async ({ page }, info) => {
      await page.setViewportSize({ width, height: 1000 });
      await signInAs(page, 'ROLE_NURSE', info.project.use.baseURL as string);
      await installLocalIconFonts(page);
      await page.goto('/nurse-station');
      await expect(page.locator('.task-search input')).toBeVisible();
      await page.evaluate(() => document.fonts.ready.then(() => undefined));
      expect(hintsOf(await auditLayout(page))).toEqual([]);
    });
  }

  test('the rule sees a cut placeholder and a truncated hint (falsification)', async ({
    page,
  }, info) => {
    await page.setViewportSize({ width: 390, height: 1000 });
    await signInAs(page, 'ROLE_NURSE', info.project.use.baseURL as string);
    await installLocalIconFonts(page);
    await page.goto('/nurse-station');
    await expect(page.locator('.task-search input')).toBeVisible();
    await page.evaluate(() => {
      const host = document.createElement('div');
      host.className = 'card';
      host.style.cssText = 'width: 220px; padding: 8px;';
      host.innerHTML =
        '<input id="r108-probe-field" type="search" style="width: 120px" ' +
        'placeholder="Rechercher un patient, un dossier ou un médicament">' +
        '<small id="r108-probe-ellipsis" class="field-hint" style="display:block; white-space:nowrap; ' +
        'overflow:hidden; text-overflow:ellipsis">Indiquez le motif : il est gardé dans l’historique</small>' +
        '<p id="r108-probe-clamp" class="form-help" style="display:-webkit-box; -webkit-line-clamp:1; ' +
        '-webkit-box-orient:vertical; overflow:hidden">Un texte d’aide assez long pour tenir sur ' +
        'plusieurs lignes à cette largeur, coupé par une limite de lignes</p>' +
        '<small id="r108-probe-ok" class="field-hint">Un texte d’aide qui passe à la ligne et se lit en entier</small>';
      document.querySelector('main')?.prepend(host);
    });
    const hints = hintsOf(await auditLayout(page));
    expect(hints.some((h) => h.includes('#r108-probe-field'))).toBe(true);
    expect(hints.some((h) => h.includes('#r108-probe-ellipsis'))).toBe(true);
    expect(hints.some((h) => h.includes('#r108-probe-clamp'))).toBe(true);
    expect(hints.some((h) => h.includes('#r108-probe-ok'))).toBe(false);
    // The audit types the placeholder in to measure it, and takes it out again.
    await expect(page.locator('#r108-probe-field')).toHaveValue('');
  });
});
