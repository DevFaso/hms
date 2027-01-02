import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideRouter } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';

import { resetStoredLangForTests } from '../../shared/i18n/app-locale';
import fr from '../../../assets/i18n/fr.json';
import { PriceListComponent, imagingLinkLabel, imagingLinkModality } from './price-list.component';
import {
  PriceLinkGap,
  PriceListItem,
  PriceListLinkOptions,
} from '../../services/price-list.service';
import { RoleContextService } from '../../core/role-context.service';
import { ToastService } from '../../core/toast.service';
import { roleContextStub } from '../../testing/role-context.stub';
import {
  expectEmptySubmitRefusal,
  expectFieldsMarked,
  fieldErrorsResponse,
} from '../../testing/form-refusal-behaviour';
import { markServerFieldErrors } from '../../shared/forms/server-field-errors';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

const BASE = '/billing/price-list';

const CS_GEN: PriceListItem = {
  id: 'item-1',
  hospitalId: 'hosp-1',
  code: 'CS-GEN',
  label: 'Consultation générale (médecin généraliste)',
  category: 'CONSULTATION',
  linkType: 'SYSTEM',
  linkKey: 'CONSULTATION_DEFAULT',
  linkLabel: 'CONSULTATION_DEFAULT',
  active: true,
  currentPrice: {
    id: 'v1',
    unitPrice: 2000,
    effectiveFrom: '2026-12-01',
    status: 'IN_FORCE',
  },
  nextPrice: {
    id: 'v2',
    unitPrice: 2500,
    effectiveFrom: '2027-01-01',
    status: 'SCHEDULED',
  },
};

const CS_GEN_DETAIL: PriceListItem = {
  ...CS_GEN,
  history: [
    {
      id: 'v2',
      unitPrice: 2500,
      effectiveFrom: '2027-01-01',
      status: 'SCHEDULED',
      changeReason: 'Nouvelle convention',
      createdByName: 'Test Comptable 1',
      createdAt: '2026-12-02T09:00:00',
    },
    {
      id: 'v1',
      unitPrice: 2000,
      effectiveFrom: '2026-12-01',
      effectiveTo: '2026-12-31',
      status: 'IN_FORCE',
      changeReason: null,
      createdByName: 'Test Admin 1',
      createdAt: '2026-12-01T08:00:00',
    },
  ],
};

const OPTIONS: PriceListLinkOptions = {
  systemKeys: ['CONSULTATION_DEFAULT', 'BED_DAY', 'DELIVERY_VAGINAL', 'DELIVERY_CAESAREAN'],
  transfusionProducts: ['WHOLE_BLOOD', 'PACKED_RED_CELLS'],
  imagingModalities: ['XRAY', 'ULTRASOUND'],
  labTests: [{ id: 'lab-1', code: 'TWP-TDR-PALU', name: 'TDR paludisme' }],
  treatments: [],
};

describe('PriceListComponent (billing-money plan PR 2)', () => {
  let fixture: ComponentFixture<PriceListComponent>;
  let http: HttpTestingController;
  let previousLang: string | null;
  /** What the server says is used with no price of its own. */
  let gaps: PriceLinkGap[] = [];
  let answersGaps = true;

  beforeEach(() => {
    // The desk's day is pinned: the fixtures below (a price in force since
    // 1 Dec 2026, another planned for 1 Jan 2027) and every date a test types
    // are read against "today", and the dialog refuses a date before it. On
    // the real calendar these tests failed from 2 January 2027, the first day
    // the typed 2027-01-01 was in the past.
    jasmine.clock().install();
    jasmine.clock().mockDate(new Date(2026, 11, 15, 10, 0));
    gaps = [];
    answersGaps = true;
    previousLang = localStorage.getItem('lang');
    localStorage.setItem('lang', 'fr');
    resetStoredLangForTests();
  });

  function setup(
    roles: string[],
    superAdmin = false,
    rows: PriceListItem[] = [CS_GEN],
  ): HTMLElement {
    TestBed.configureTestingModule({
      imports: [PriceListComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([]),
        {
          provide: RoleContextService,
          useValue: roleContextStub({ superAdmin, hospitalId: 'hosp-1', roles }),
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error', 'info', 'warning']),
        },
      ],
    });
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr);
    translate.use('fr');
    http = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(PriceListComponent);
    document.body.appendChild(fixture.nativeElement);
    fixture.detectChanges();
    http.expectOne((r) => r.method === 'GET' && r.url === BASE).flush(rows);
    answerGaps();
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  /** The list and what it leaves unpriced are read together, by whoever may change the list. */
  function answerGaps(): void {
    if (!answersGaps) return;
    http.match(`${BASE}/link-gaps`).forEach((request) => request.flush(gaps));
  }

  afterEach(() => {
    jasmine.clock().uninstall();
    if (previousLang === null) localStorage.removeItem('lang');
    else localStorage.setItem('lang', previousLang);
    resetStoredLangForTests();
    if (http) answerGaps();
    http?.verify();
    (fixture?.nativeElement as HTMLElement | undefined)?.remove();
  });

  function el(): HTMLElement {
    return fixture.nativeElement as HTMLElement;
  }

  function openDetail(): void {
    el().querySelector<HTMLButtonElement>('[data-testid="price-list-row-CS-GEN"] button')!.click();
    http.expectOne(`${BASE}/item-1`).flush(CS_GEN_DETAIL);
    fixture.detectChanges();
  }

  function type(id: string, value: string): void {
    const input = el().querySelector<HTMLInputElement | HTMLTextAreaElement>(`#${id}`)!;
    input.value = value;
    input.dispatchEvent(new Event('input'));
    fixture.detectChanges();
  }

  function choose(id: string, index: number): void {
    const select = el().querySelector<HTMLSelectElement>(`#${id}`)!;
    select.selectedIndex = index;
    select.dispatchEvent(new Event('change'));
    fixture.detectChanges();
  }

  it('renders imaging modality in French and hides the raw prefix without changing the stored key', () => {
    const imaging = {
      ...CS_GEN,
      code: 'IMG',
      linkType: 'IMAGING_STUDY' as const,
      linkKey: 'XRAY:radiographie bassin',
      linkLabel: 'XRAY:radiographie bassin',
    };
    const host = setup(['ROLE_BILLING_SPECIALIST'], false, [imaging]);
    (host.querySelector('[data-testid="price-list-row-IMG"] button') as HTMLButtonElement).click();
    http.expectOne(`${BASE}/${imaging.id}`).flush(imaging);
    fixture.detectChanges();
    expect(host.textContent).toContain(fr.PORTAL.ENUM.IMAGING_MODALITY.XRAY);
    expect(host.textContent).toContain('radiographie bassin');
    expect(host.textContent).not.toContain('XRAY:');
    expect(imaging.linkKey).toBe('XRAY:radiographie bassin');
  });

  it('keeps the retired-link warning visible on the list without a link column', () => {
    const host = setup(['ROLE_BILLING_SPECIALIST'], false, [{ ...CS_GEN, linkRetired: true }]);
    expect(host.querySelector('[data-testid="price-link-retired"]')).not.toBeNull();
  });

  it('r96: a price linked to a test awaiting validation says so, and does not ask to relink', () => {
    const host = setup(['ROLE_BILLING_SPECIALIST'], false, [
      { ...CS_GEN, linkAwaitingValidation: true },
    ]);
    const note = host.querySelector('[data-testid="price-link-awaiting"]');
    expect(note?.textContent).toContain(fr.BILLING.PRICE_LIST.LINK_AWAITING_VALIDATION);
    expect(host.querySelector('[data-testid="price-link-retired"]')).toBeNull();
    expect(host.textContent).not.toContain(fr.BILLING.PRICE_LIST.LINK_RETIRED);
  });

  it('shows the list in French with the price in force, the planned one and the label as typed', () => {
    const host = setup(['ROLE_BILLING_SPECIALIST']);
    expect(host.textContent).toContain('Grille tarifaire');
    expect(host.querySelector('thead')?.textContent).toContain('Prix unitaire');
    expect(host.querySelector('thead')?.textContent).not.toContain('Prix unitaire (F CFA)');
    expect(host.querySelector('thead')?.textContent).not.toContain(fr.BILLING.PRICE_LIST.LINK);
    expect(host.querySelector<HTMLInputElement>('#pl-filter-search')?.placeholder).toBe(
      fr.BILLING.PRICE_LIST.SEARCH,
    );
    expect(host.textContent).toContain('En vigueur depuis');
    const row = host.querySelector('[data-testid="price-list-row-CS-GEN"]')!;
    expect(row.textContent).toContain('Consultation générale (médecin généraliste)');
    expect(row.textContent).toMatch(/2\s000/);
    expect(row.textContent).toMatch(/2\s500/);
    expect(row.textContent).toContain('Consultation par défaut');
  });

  // QA D2071: the super-admin's global view listed CS-GEN twice with no way to
  // tell whose price was whose.
  it('names the hospital of each row in the global view', () => {
    const host = setup(['ROLE_SUPER_ADMIN'], true, [
      { ...CS_GEN, hospitalName: 'Clinique A' },
      { ...CS_GEN, id: 'item-2', hospitalId: 'hosp-2', hospitalName: 'Clinique B' },
    ]);
    expect(host.querySelector('thead')!.textContent).toContain('Établissement');
    const cells = [...host.querySelectorAll('[data-testid="price-list-hospital"]')].map((c) =>
      c.textContent?.trim(),
    );
    expect(cells).toEqual(['Clinique A', 'Clinique B']);
  });

  it('adds no hospital column when the list belongs to one hospital', () => {
    const host = setup(['ROLE_BILLING_SPECIALIST']);
    expect(host.querySelector('thead')!.textContent).not.toContain('Établissement');
    expect(host.querySelector('[data-testid="price-list-hospital"]')).toBeNull();
  });

  it('QA r117 M-02: names what is used without a price of its own, and what it is billed at', () => {
    gaps = [
      {
        linkType: 'SYSTEM',
        linkKey: 'BED_DAY_OBSERVATION',
        name: null,
        uses: 3,
        billedAs: 'BED_DAY',
      },
      { linkType: 'PROCEDURE_CODE', linkKey: null, name: 'Suture simple', uses: 2, billedAs: null },
    ];
    const host = setup(['ROLE_ACCOUNTANT']);
    const lines = [...host.querySelectorAll('[data-testid="price-link-gap"]')].map((line) =>
      (line.textContent ?? '').replace(/\s+/g, ' ').trim(),
    );
    expect(lines.length).toBe(2);
    expect(lines[0]).toContain(fr.PORTAL.ENUM.PRICE_LIST_SYSTEM_KEY.BED_DAY_OBSERVATION);
    expect(lines[0]).toContain(fr.PORTAL.ENUM.PRICE_LIST_SYSTEM_KEY.BED_DAY);
    expect(lines[0]).not.toContain('BED_DAY');
    expect(lines[1]).toContain('Suture simple');
    expect(lines[1]).toContain(fr.BILLING.PRICE_LIST.GAPS.AT_ZERO);
  });

  it('QA r117 M-02: shows no warning when everything used has its price', () => {
    const host = setup(['ROLE_HOSPITAL_ADMIN']);
    expect(host.querySelector('[data-testid="price-link-gaps"]')).toBeNull();
  });

  it('QA r117 M-02: whoever cannot link a price does not ask for them', () => {
    answersGaps = false;
    setup(['ROLE_BILLING_SPECIALIST']);
    http.expectNone(`${BASE}/link-gaps`);
  });

  it('QA r117 M-10: a clicked price opens right under its own line, and takes the focus', async () => {
    const host = setup(['ROLE_ACCOUNTANT'], false, [
      CS_GEN,
      { ...CS_GEN, id: 'item-2', code: 'CS-SPE', label: 'Consultation spécialiste' },
    ]);
    openDetail();
    const row = host.querySelector('[data-testid="price-list-row-CS-GEN"]')!;
    expect(
      row.nextElementSibling?.querySelector('[data-testid="price-list-detail"]'),
    ).not.toBeNull();
    expect(host.querySelectorAll('[data-testid="price-list-detail"]').length).toBe(1);
    await fixture.whenStable();
    // The clock is pinned (see beforeEach): the focus timer is moved forward by hand.
    jasmine.clock().tick(50);
    expect(document.activeElement?.id).toBe('pl-detail-title');
  });

  it('opens the item with its price history: who, when, why and the status', () => {
    setup(['ROLE_RECEPTIONIST']);
    openDetail();
    const history = el().querySelector('[data-testid="price-list-history"]')!;
    expect(el().textContent).toContain('Historique des prix');
    const rows = history.querySelectorAll(':scope tbody tr');
    expect(rows.length).toBe(2);
    expect(rows[0].textContent).toContain('Prévu');
    expect(rows[0].textContent).toContain('Nouvelle convention');
    expect(rows[0].textContent).toContain('Test Comptable 1');
    expect(rows[1].textContent).toContain('En vigueur');
    expect(rows[1].textContent).toContain('Test Admin 1');
  });

  for (const role of ['ROLE_HOSPITAL_ADMIN', 'ROLE_ACCOUNTANT']) {
    it(`${role} is offered every write`, () => {
      setup([role]);
      expect(el().querySelector('[data-testid="price-list-new"]')).not.toBeNull();
      // PR 4: the CSV import opens its dialog; the export is there too.
      expect(el().querySelector('[data-testid="price-list-export"]')).not.toBeNull();
      el().querySelector<HTMLButtonElement>('[data-testid="price-list-import"]')!.click();
      fixture.detectChanges();
      expect(el().querySelector('[data-testid="price-list-import-dialog"]')).not.toBeNull();
      openDetail();
      expect(el().querySelector('[data-testid="price-list-add-price"]')).not.toBeNull();
      expect(el().querySelector('[data-testid="price-list-edit"]')).not.toBeNull();
      expect(el().querySelector('[data-testid="price-list-deactivate"]')).not.toBeNull();
    });
  }

  for (const role of [
    'ROLE_BILLING_SPECIALIST',
    'ROLE_RECEPTIONIST',
    'ROLE_CLAIMS_REVIEWER',
    'ROLE_SUPER_ADMIN',
  ]) {
    it(`${role} reads the list but is offered no write (owner decision D-1)`, () => {
      setup([role], role === 'ROLE_SUPER_ADMIN');
      expect(el().querySelector('[data-testid="price-list-table"]')).not.toBeNull();
      expect(el().querySelector('[data-testid="price-list-new"]')).toBeNull();
      // PR 4: whoever reads the list may export it; only the maintainers import.
      expect(el().querySelector('[data-testid="price-list-import"]')).toBeNull();
      expect(el().querySelector('[data-testid="price-list-export"]')).not.toBeNull();
      openDetail();
      expect(el().querySelector('[data-testid="price-list-add-price"]')).toBeNull();
      expect(el().querySelector('[data-testid="price-list-edit"]')).toBeNull();
      expect(el().querySelector('[data-testid="price-list-deactivate"]')).toBeNull();
    });
  }

  it('an empty new item is refused on every required field, and nothing is sent', async () => {
    setup(['ROLE_ACCOUNTANT']);
    el().querySelector<HTMLButtonElement>('[data-testid="price-list-new"]')!.click();
    fixture.detectChanges();
    http.expectOne(`${BASE}/link-options`).flush(OPTIONS);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    const marked = expectEmptySubmitRefusal(fixture, {
      button: '[data-testid="price-list-item-save"]',
      notMarked: ['pl-effective-from'],
    });
    expect(marked).toEqual(
      jasmine.arrayContaining(['pl-code', 'pl-label', 'pl-category', 'pl-unit-price']),
    );
    http.expectNone((r) => r.method === 'POST');
  });

  it('the server refusal marks the fields it names with its own reason', async () => {
    setup(['ROLE_HOSPITAL_ADMIN']);
    el().querySelector<HTMLButtonElement>('[data-testid="price-list-new"]')!.click();
    fixture.detectChanges();
    http.expectOne(`${BASE}/link-options`).flush(OPTIONS);
    fixture.detectChanges();
    await fixture.whenStable();
    type('pl-code', 'CS-GEN');
    type('pl-label', 'Consultation générale');
    choose('pl-category', 1);
    type('pl-unit-price', '2000.5');
    el().querySelector<HTMLButtonElement>('[data-testid="price-list-item-save"]')!.click();
    fixture.detectChanges();
    const post = http.expectOne((r) => r.method === 'POST' && r.url === BASE);
    expect(post.request.body.code).toBe('CS-GEN');
    expect(post.request.body.category).toBe('CONSULTATION');
    // Untouched, the date is left to the server's business day (Africa/Ouagadougou).
    expect(post.request.body.effectiveFrom).toBeNull();
    post.flush(
      fieldErrorsResponse({
        code: 'Le code CS-GEN existe déjà dans la grille tarifaire de l’établissement.',
        unitPrice: 'Saisissez le prix unitaire en francs CFA entiers, sans décimales.',
      }).error,
      { status: 400, statusText: 'Bad Request' },
    );
    fixture.detectChanges();
    expectFieldsMarked(fixture, {
      'pl-code': 'Le code CS-GEN existe déjà',
      'pl-unit-price': 'francs CFA entiers',
    });
  });

  it('links an imaging item by modality and folded study type', async () => {
    setup(['ROLE_HOSPITAL_ADMIN']);
    el().querySelector<HTMLButtonElement>('[data-testid="price-list-new"]')!.click();
    fixture.detectChanges();
    http.expectOne(`${BASE}/link-options`).flush(OPTIONS);
    fixture.detectChanges();
    await fixture.whenStable();
    type('pl-code', 'IMG-RX-THX');
    type('pl-label', 'Radiographie du thorax (face)');
    choose('pl-category', 3);
    choose('pl-link-type', 3); // IMAGING_STUDY
    await fixture.whenStable();
    fixture.detectChanges();
    choose('pl-link-modality', 1); // XRAY
    type('pl-link-key', 'radiographie thorax face');
    type('pl-unit-price', '7500');
    el().querySelector<HTMLButtonElement>('[data-testid="price-list-item-save"]')!.click();
    const post = http.expectOne((r) => r.method === 'POST' && r.url === BASE);
    expect(post.request.body.linkType).toBe('IMAGING_STUDY');
    expect(post.request.body.linkKey).toBe('XRAY:radiographie thorax face');
    expect(post.request.body.unitPrice).toBe(7500);
    post.flush({ ...CS_GEN, id: 'item-2', code: 'IMG-RX-THX' });
    http.expectOne((r) => r.method === 'GET' && r.url === BASE).flush([CS_GEN]);
  });

  it('an empty new price is refused on the price and the reason', async () => {
    setup(['ROLE_ACCOUNTANT']);
    openDetail();
    el().querySelector<HTMLButtonElement>('[data-testid="price-list-add-price"]')!.click();
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    const marked = expectEmptySubmitRefusal(fixture, {
      button: '[data-testid="price-list-price-save"]',
      notMarked: ['pp-effective-from'],
    });
    expect(marked).toEqual(jasmine.arrayContaining(['pp-unit-price', 'pp-change-reason']));
    http.expectNone((r) => r.method === 'POST');
  });

  it('asks before replacing a planned price, then sends the confirmation', async () => {
    setup(['ROLE_ACCOUNTANT']);
    openDetail();
    el().querySelector<HTMLButtonElement>('[data-testid="price-list-add-price"]')!.click();
    fixture.detectChanges();
    await fixture.whenStable();
    type('pp-unit-price', '3000');
    type('pp-change-reason', 'Correction de la convention');
    el().querySelector<HTMLButtonElement>('[data-testid="price-list-price-save"]')!.click();
    const first = http.expectOne(`${BASE}/item-1/prices`);
    expect(first.request.body.replaceScheduled).toBeFalse();
    const question =
      'Un prix de 2 500 F CFA est déjà prévu à partir du 1 janv. 2027. Confirmez son remplacement pour enregistrer celui-ci.';
    first.flush(fieldErrorsResponse({ replaceScheduled: question }).error, {
      status: 400,
      statusText: 'Bad Request',
    });
    fixture.detectChanges();
    expect(
      el().querySelector('[data-testid="price-list-replace-question"]')?.textContent,
    ).toContain(question);
    expect(el().textContent).toContain('Remplacer le prix prévu');
    await fixture.whenStable();
    const box = el().querySelector<HTMLInputElement>('#pp-replace-scheduled')!;
    box.click();
    fixture.detectChanges();
    el().querySelector<HTMLButtonElement>('[data-testid="price-list-price-save"]')!.click();
    const second = http.expectOne(`${BASE}/item-1/prices`);
    expect(second.request.body.replaceScheduled).toBeTrue();
    expect(second.request.body.unitPrice).toBe(3000);
    second.flush(CS_GEN_DETAIL);
    http.expectOne((r) => r.method === 'GET' && r.url === BASE).flush([CS_GEN]);
    fixture.detectChanges();
    expect(el().querySelector('#pp-unit-price')).toBeNull();
  });

  it('QA r129 B-04: the replacement question is printed once and the tick box keeps its size', async () => {
    setup(['ROLE_ACCOUNTANT']);
    openDetail();
    el().querySelector<HTMLButtonElement>('[data-testid="price-list-add-price"]')!.click();
    fixture.detectChanges();
    await fixture.whenStable();
    type('pp-unit-price', '3000');
    type('pp-change-reason', 'Correction de la convention');
    el().querySelector<HTMLButtonElement>('[data-testid="price-list-price-save"]')!.click();
    const refusal = fieldErrorsResponse({ replaceScheduled: 'Un prix est déjà prévu.' });
    http
      .expectOne(`${BASE}/item-1/prices`)
      .flush(refusal.error, { status: 400, statusText: 'Bad Request' });
    fixture.detectChanges();
    await fixture.whenStable();
    const box = el().querySelector<HTMLInputElement>('#pp-replace-scheduled')!;
    // What the app-wide interceptor does with the same refusal, once the question is on screen.
    expect(markServerFieldErrors(box.closest('form'), refusal)).toEqual([]);
    expect(el().querySelectorAll('.invalid-field-msg').length).toBe(0);
    expect(box.getAttribute('aria-invalid')).toBeNull();
    expect(el().textContent!.split('Un prix est déjà prévu.').length - 1).toBe(1);
    expect(getComputedStyle(box).flexShrink).toBe('0');
  });

  it('R100 review: an effective date typed before the minimum is refused, never sent', async () => {
    setup(['ROLE_ACCOUNTANT']);
    openDetail();
    el().querySelector<HTMLButtonElement>('[data-testid="price-list-add-price"]')!.click();
    fixture.detectChanges();
    await fixture.whenStable();
    type('pp-unit-price', '3000');
    type('pp-change-reason', 'Correction de la convention');
    type('pp-effective-from', '01/01/2020');
    el().querySelector<HTMLButtonElement>('[data-testid="price-list-price-save"]')!.click();
    http.expectNone(`${BASE}/item-1/prices`);
    expect(el().querySelector('#pp-effective-from')!.getAttribute('aria-invalid')).toBe('true');
    type('pp-effective-from', '2027-01-01');
    el().querySelector<HTMLButtonElement>('[data-testid="price-list-price-save"]')!.click();
    const req = http.expectOne(`${BASE}/item-1/prices`);
    expect(req.request.body.effectiveFrom).toBe('2027-01-01');
    req.flush(CS_GEN_DETAIL);
    http.expectOne((r) => r.method === 'GET' && r.url === BASE).flush([CS_GEN]);
  });

  it('a date the user picks is sent, and picking another resets the replacement question', async () => {
    setup(['ROLE_ACCOUNTANT']);
    openDetail();
    el().querySelector<HTMLButtonElement>('[data-testid="price-list-add-price"]')!.click();
    fixture.detectChanges();
    await fixture.whenStable();
    type('pp-unit-price', '3000');
    type('pp-change-reason', 'Correction de la convention');
    type('pp-effective-from', '2027-01-01');
    el().querySelector<HTMLButtonElement>('[data-testid="price-list-price-save"]')!.click();
    const first = http.expectOne(`${BASE}/item-1/prices`);
    expect(first.request.body.effectiveFrom).toBe('2027-01-01');
    first.flush(fieldErrorsResponse({ replaceScheduled: 'Un prix est déjà prévu.' }).error, {
      status: 400,
      statusText: 'Bad Request',
    });
    fixture.detectChanges();
    await fixture.whenStable();
    el().querySelector<HTMLInputElement>('#pp-replace-scheduled')!.click();
    fixture.detectChanges();
    type('pp-effective-from', '2027-02-01');
    fixture.detectChanges();
    expect(el().querySelector('[data-testid="price-list-replace-question"]')).toBeNull();
    el().querySelector<HTMLButtonElement>('[data-testid="price-list-price-save"]')!.click();
    const second = http.expectOne(`${BASE}/item-1/prices`);
    expect(second.request.body.effectiveFrom).toBe('2027-02-01');
    expect(second.request.body.replaceScheduled).toBeFalse();
    second.flush(CS_GEN_DETAIL);
    http.expectOne((r) => r.method === 'GET' && r.url === BASE).flush([CS_GEN]);
  });

  it('asks why before deactivating, sends nothing when cancelled, then sends the reason', () => {
    setup(['ROLE_HOSPITAL_ADMIN']);
    openDetail();
    el().querySelector<HTMLButtonElement>('[data-testid="price-list-deactivate"]')!.click();
    fixture.detectChanges();
    expect(el().querySelector('[data-testid="reason-dialog"]')).not.toBeNull();
    el().querySelector<HTMLButtonElement>('[data-testid="reason-dialog-cancel"]')!.click();
    fixture.detectChanges();
    expect(el().querySelector('[data-testid="reason-dialog"]')).toBeNull();
    http.expectNone(`${BASE}/item-1/deactivate`);

    el().querySelector<HTMLButtonElement>('[data-testid="price-list-deactivate"]')!.click();
    fixture.detectChanges();
    const reason = el().querySelector<HTMLTextAreaElement>('[data-testid="reason-dialog-reason"]')!;
    reason.value = 'Acte retiré de la grille';
    reason.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    el().querySelector<HTMLButtonElement>('[data-testid="reason-dialog-confirm"]')!.click();
    const post = http.expectOne(`${BASE}/item-1/deactivate`);
    expect(post.request.body).toEqual({ reason: 'Acte retiré de la grille' });
    post.flush({ ...CS_GEN_DETAIL, active: false });
    http.expectOne((r) => r.method === 'GET' && r.url === BASE).flush([]);
    fixture.detectChanges();
    expect(el().querySelector('[data-testid="reason-dialog"]')).toBeNull();
  });
});

describe('r94 price-list link display', () => {
  it('projects every supported modality through a separate label, including future vocabulary additions', () => {
    for (const modality of Object.keys(fr.PORTAL.ENUM.IMAGING_MODALITY)) {
      const item = {
        linkType: 'IMAGING_STUDY' as const,
        linkKey: `${modality}:Examen test`,
        linkLabel: null,
      };
      expect(imagingLinkModality(item)).toBe(modality);
      expect(imagingLinkLabel(item)).toBe('Examen test');
    }
  });

  it('shows the imaging label while retaining the exact link key for writes', () => {
    const item = {
      linkType: 'IMAGING_STUDY' as const,
      linkKey: 'XRAY:radiographie bassin',
      linkLabel: null,
    };
    expect(imagingLinkLabel(item)).toBe('radiographie bassin');
    expect(imagingLinkModality(item)).toBe('XRAY');
    expect(item.linkKey).toBe('XRAY:radiographie bassin');
    expect(imagingLinkLabel({ ...item, linkLabel: 'Radiographie du bassin' })).toBe(
      'Radiographie du bassin',
    );
    expect(imagingLinkLabel({ ...item, linkType: 'PROCEDURE_CODE' })).toBe(item.linkKey);
  });
});
