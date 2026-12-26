import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { provideRouter } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { NEVER, of } from 'rxjs';

import fr from '../../assets/i18n/fr.json';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { PermissionService } from '../core/permission.service';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import { BillingInvoiceResponse, BillingService } from '../services/billing.service';
import {
  cellContainmentProblems,
  Font,
  FONTS,
  leastWidth,
  listLayoutProblems,
  partedUnits,
  showInScreen,
  splitWords,
  brokenPieces,
  useFont,
} from '../testing/list-layout';
import { closeScreens } from '../testing/screen-frame';
import { BillingComponent } from './billing';
import { TranslateTestingModule } from '../testing/translate-testing.module';

const invoice = (over: Partial<BillingInvoiceResponse>): BillingInvoiceResponse =>
  ({
    patientFullName: 'Fanta FICTIF-R117',
    hospitalName: 'Centre Médical Test Nongr-Massom — FICTIF',
    invoiceDate: '2026-12-24',
    dueDate: '2027-01-23',
    totalAmount: 7500,
    amountPaid: 0,
    balanceDue: 7500,
    status: 'SENT',
    ...over,
  }) as BillingInvoiceResponse;

/** The cashier's list of the report: an issued invoice with every action, an insured draft, a paid one. */
const INVOICES: BillingInvoiceResponse[] = [
  invoice({ id: 'i1', invoiceNumber: 'TNM-2026-000154' }),
  invoice({
    id: 'i2',
    invoiceNumber: 'TNM-2026-000153',
    patientFullName: 'Boureima FICTIF-R117',
    status: 'DRAFT',
    totalAmount: 7000,
    balanceDue: 7000,
    estimatedInsuranceCoverageAmount: 6300,
  }),
  invoice({
    id: 'i3',
    invoiceNumber: 'TNM-2026-000151',
    status: 'PARTIALLY_PAID',
    totalAmount: 125000,
    amountPaid: 100000,
    balanceDue: 25000,
  }),
  // Review of #1824: a long name with amounts in millions.
  invoice({
    id: 'i4',
    invoiceNumber: 'TNM-2026-000149',
    patientFullName: 'Nabonswendé Ouédraogo-Compaoré',
    status: 'PARTIALLY_PAID',
    totalAmount: 1250000,
    amountPaid: 250000,
    balanceDue: 1000000,
  }),
];

/**
 * Since QA r117 a word is never cut to make a list fit (« Paracétamo / l 500 mg »), so the room a
 * list needs follows the width of its words. Where that is more than the screen leaves, the list
 * scrolls sideways under its pinned last column, its words whole. These are the widths, by font,
 * where that is known and accepted; everywhere else the list must fit.
 * (`one`: the list of one hospital; `several`: with the « Établissement » column.)
 */
const SCROLLS: Readonly<Record<'one' | 'several', Record<Font, readonly number[]>>> = {
  one: { 'the page font': [], 'a wider font': [1024, 1280] },
  several: { 'the page font': [1024], 'a wider font': [1024, 1280] },
};

/**
 * The most actions a row can offer: view, PDF, record a payment, send and edit, on an issued
 * invoice with a balance (a draft has four: view, PDF, edit, delete).
 */
const MAX_ROW_ACTIONS = 5;

/**
 * QA r117 RT-H Low 5: at 1280 px the invoice list's « Statut » was under the pinned « Actions »
 * column and « Solde » was cut (« 7 500 F CF »): the compact layout that keeps every column on
 * screen stopped at 1279 px. Measured in a screen of each width (testing/screen-frame.ts).
 */
describe('invoice list: every column is on screen at a laptop width (QA r117 RT-H Low 5)', () => {
  let fixture: ComponentFixture<BillingComponent>;
  let host: HTMLElement;
  let invoices: BillingInvoiceResponse[];

  beforeEach(async () => {
    const methods = [
      'searchInvoices',
      'countDraftInvoices',
      'countCancelledInvoices',
      'getOverdue',
      'getInvoice',
      'getInvoiceItems',
      'listPayments',
      'getSummary',
      'listAdjustments',
      'listRefunds',
      'listPayerShares',
      'getRefundQueue',
      'getCancelledOrderRemovals',
      'getCancelledOrderLinesToCredit',
      'emailRecipients',
    ];
    invoices = INVOICES;
    const billing = jasmine.createSpyObj('BillingService', methods);
    for (const method of methods) billing[method].and.returnValue(of([]));
    billing.getInvoice.and.returnValue(NEVER);
    billing.getSummary.and.returnValue(
      of({ total: 0, paid: 0, outstanding: 0, overdue: 0, totalRevenue: 0, balance: 0 }),
    );
    billing.searchInvoices.and.callFake(() =>
      of({ content: invoices, number: 0, totalPages: 1, totalElements: 3, size: 20 }),
    );
    billing.countDraftInvoices.and.returnValue(of(1));
    billing.countCancelledInvoices.and.returnValue(of(0));
    await TestBed.configureTestingModule({
      imports: [BillingComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: BillingService, useValue: billing },
        { provide: ToastService, useValue: jasmine.createSpyObj('ToastService', ['error']) },
        { provide: PermissionService, useValue: { hasAnyPermission: () => true } },
        { provide: RoleContextService, useValue: { hasAnyActiveRole: () => true } },
      ],
    }).compileComponents();
    const translate = TestBed.inject(TranslateService);
    // The real French: the widths measured are those of the labels a reader gets.
    translate.setTranslation('fr', fr);
    translate.use('fr');
    fixture = TestBed.createComponent(BillingComponent);
    host = fixture.nativeElement as HTMLElement;
  });

  afterEach(() => closeScreens());

  for (const screen of [1024, 1280, 1366, 1440, 1536, 1920]) {
    for (const font of FONTS) {
      it(`${screen} px, ${font}: the status, the balance and the dates are clear of the actions`, async () => {
        fixture.detectChanges();
        useFont(await showInScreen(host, screen), font);
        const scroller = host.querySelector<HTMLElement>('.data-table')!;
        const row = scroller.querySelector<HTMLTableRowElement>('tbody tr.data-row')!;
        // The issued invoice offers its actions and names its status and its balance.
        expect(row.querySelectorAll('.action-group button').length).toBe(MAX_ROW_ACTIONS);
        expect(row.querySelector('.status-badge')?.textContent?.trim()).not.toBe('');
        expect(row.querySelector('.balance-amount')?.textContent).toContain('7');

        // QA r117: no word is cut over two lines and no number has left its unit, in any font.
        expect(splitWords(scroller.querySelector('tbody')!)).toEqual([]);
        expect(partedUnits(scroller)).toEqual([]);
        // Review of #1824: a list that scrolls sideways is excused its width, nothing else.
        expect(cellContainmentProblems(scroller)).toEqual([]);
        if (!SCROLLS.one[font].includes(screen)) {
          expect(listLayoutProblems(scroller)).toEqual([]);
          expect(leastWidth(scroller))
            .withContext('least width of the list')
            .toBeLessThanOrEqual(scroller.clientWidth);
        }
        // An amount may put its unit under its figure where there is no room; neither the
        // figure nor the unit is ever cut (asked of the text itself, not as a number of lines:
        // how many lines a text takes depends on the reader's font).
        const rows = scroller.querySelectorAll<HTMLTableRowElement>('tbody tr.data-row');
        const balance = rows[2].querySelector<HTMLElement>('.balance-amount')!;
        expect(balance.textContent?.trim()).toBe('25\u00a0000\u00a0F\u00a0CFA');
        for (const amount of Array.from(scroller.querySelectorAll('tbody td.amount'))) {
          expect(brokenPieces(amount))
            .withContext(`« ${amount.textContent?.trim().slice(0, 20)} »`)
            .toEqual([]);
        }
      });
    }
  }
  // Five named actions made a row up to 261 px tall (1280 px) for 59 px of data: a cashier saw three invoices a screen.
  for (const screen of [1024, 1280, 1366, 1440, 1536, 1920]) {
    it(`${screen} px: a row's named actions stay short, and say their full name`, async () => {
      fixture.detectChanges();
      await showInScreen(host, screen);
      const row = host.querySelector<HTMLElement>('.data-table tbody tr.data-row')!;
      const buttons = Array.from(row.querySelectorAll<HTMLElement>('.action-group button'));
      expect(buttons.length).toBe(MAX_ROW_ACTIONS);
      for (const button of buttons) {
        const shown = button.innerText.trim();
        expect(shown)
          .withContext('a name anybody can read')
          .toMatch(/\p{L}{3}/u);
        // Said aloud, the button still answers to the name shown (WCAG 2.5.3).
        const full = button.getAttribute('aria-label')!;
        expect(full.toLowerCase()).toContain(shown.toLowerCase());
        expect(button.title).toBe(full);
        expect(button.getBoundingClientRect().height).toBeGreaterThanOrEqual(24);
      }
      const actions = row.querySelector<HTMLElement>('.action-group')!.getBoundingClientRect();
      expect(actions.height).withContext('height of the five actions').toBeLessThanOrEqual(120);
    });
  }
  // A cross-hospital list has a tenth column (« Établissement »): the tightest case there is.
  // QA r117 (RT-K): it fitted at 1024 px and not at 1440, where the compact rules had stopped
  // and the named actions took their full width: « Statut » was under « Actions ». Every width.
  for (const screen of [1024, 1280, 1366, 1440, 1536, 1920]) {
    for (const font of FONTS) {
      it(`${screen} px, ${font}: the list of several hospitals still fits`, async () => {
        invoices = INVOICES.map((inv, i) => ({
          ...inv,
          hospitalName: i === 0 ? 'Centre de Santé Test Koulga — FICTIF' : inv.hospitalName,
        }));
        fixture.detectChanges();
        useFont(await showInScreen(host, screen), font);
        const scroller = host.querySelector<HTMLElement>('.data-table')!;
        expect(scroller.querySelectorAll('thead th').length).toBe(10);
        // QA r117: no word is cut over two lines and no number has left its unit, in any font.
        expect(splitWords(scroller.querySelector('tbody')!)).toEqual([]);
        expect(partedUnits(scroller)).toEqual([]);
        // Review of #1824: a list that scrolls sideways is excused its width, nothing else.
        expect(cellContainmentProblems(scroller)).toEqual([]);
        if (SCROLLS.several[font].includes(screen)) return;
        expect(listLayoutProblems(scroller)).toEqual([]);
        expect(leastWidth(scroller))
          .withContext('least width of the list')
          .toBeLessThanOrEqual(scroller.clientWidth);
      });
    }
  }
});
