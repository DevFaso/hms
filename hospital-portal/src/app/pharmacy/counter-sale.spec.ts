import { ComponentFixture, TestBed, fakeAsync, tick } from '@angular/core/testing';
import { HttpErrorResponse } from '@angular/common/http';
import { of, throwError } from 'rxjs';
import { CounterSaleComponent } from './counter-sale';
import { PharmacyService } from '../services/pharmacy.service';
import { PharmacySaleService } from '../services/pharmacy-sale.service';
import { AuthService } from '../auth/auth.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { RoleContextService } from '../core/role-context.service';
import { ToastService } from '../core/toast.service';
import { expectEmptySubmitRefusal, expectFieldsMarked } from '../testing/form-refusal-behaviour';
import { closeScreens, openScreen } from '../testing/screen-frame';
import { displayTimeZone } from '../shared/hospital-clock';
import { HospitalDayService } from '../shared/hospital-day.service';
import { TranslateService } from '@ngx-translate/core';
import fr from '../../assets/i18n/fr.json';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * QA D2309: the pharmacy had no counter-sale screen although POST /pharmacy-sales
 * existed. The screen sells only active, uncontrolled items in stock, sends
 * no price (the server prices the sale), a quantity in packs as packs, one
 * request key per open sale, and shows the server's refusal.
 */
describe('CounterSaleComponent', () => {
  let fixture: ComponentFixture<CounterSaleComponent>;
  let component: CounterSaleComponent;
  let pharmacy: jasmine.SpyObj<PharmacyService>;
  let sales: jasmine.SpyObj<PharmacySaleService>;
  let toast: jasmine.SpyObj<ToastService>;

  const items = [
    {
      id: 'inv-par',
      medicationCatalogItemId: 'cat-par',
      medicationName: 'Paracétamol 500 mg',
      quantityOnHand: 120,
      unit: 'comprimé',
      unitPrice: 25,
      unitsPerPack: 10,
      packUnit: 'plaquette',
      fullPacksOnHand: 12,
      looseUnitsOnHand: 0,
      active: true,
    },
    {
      id: 'inv-mor',
      medicationCatalogItemId: 'cat-mor',
      medicationName: 'Morphine',
      quantityOnHand: 40,
      unitPrice: 500,
      controlled: true,
      active: true,
    },
    {
      id: 'inv-amo',
      medicationCatalogItemId: 'cat-amo',
      medicationName: 'Amoxicilline',
      quantityOnHand: 0,
      unitPrice: 100,
      active: true,
    },
    {
      id: 'inv-old',
      medicationCatalogItemId: 'cat-old',
      medicationName: 'Ancien sirop',
      quantityOnHand: 5,
      unitPrice: 100,
      active: false,
    },
  ];
  const lots = [
    {
      id: 'lot-late',
      inventoryItemId: 'inv-par',
      lotNumber: 'L-2029',
      expiryDate: '2029-06-30',
      remainingQuantity: 60,
    },
    {
      id: 'lot-early',
      inventoryItemId: 'inv-par',
      lotNumber: 'L-2028',
      expiryDate: '2028-01-31',
      remainingQuantity: 60,
    },
  ];

  const saleResponse = {
    id: 'sale-1',
    pharmacyId: 'ph-1',
    hospitalId: 'h-1',
    saleDate: '2026-11-22T10:00:00',
    paymentMethod: 'CASH',
    totalAmount: 500,
    currency: 'XOF',
    lines: [
      {
        id: 'sl-1',
        medicationCatalogItemId: 'cat-par',
        medicationName: 'Paracétamol 500 mg',
        quantity: 20,
        unitPrice: 25,
        lineTotal: 500,
      },
    ],
  };

  const refusal = (message: string, fieldErrors?: Record<string, string>) =>
    new HttpErrorResponse({
      status: 400,
      error: { message, ...(fieldErrors ? { fieldErrors } : {}) },
    });

  // Today is pinned, before the page is built (it reads the day as it starts):
  // the lots above expire on 31 January 2028 and 30 June 2029 and the tests
  // need both still sellable, and the prescription dates typed below are
  // December 2026. On the real calendar the first of these tests would have
  // failed from February 2028.
  const PINNED_TODAY = new Date(2026, 11, 20, 10, 0);
  beforeEach(() => {
    jasmine.clock().install();
    jasmine.clock().mockDate(PINNED_TODAY);
  });
  afterEach(() => jasmine.clock().uninstall());
  /** A `fakeAsync` test runs on its own clock, started at the real time: it is given the pinned day too. */
  const pinTodayInFakeAsync = (): void => {
    jasmine.clock().mockDate(PINNED_TODAY);
  };

  beforeEach(async () => {
    pharmacy = jasmine.createSpyObj('PharmacyService', [
      'listStores',
      'listInventoryByPharmacy',
      'listLotsByInventoryItem',
    ]);
    sales = jasmine.createSpyObj('PharmacySaleService', ['createSale', 'listByPharmacy']);
    toast = jasmine.createSpyObj('ToastService', ['success', 'error', 'warning']);
    pharmacy.listStores.and.returnValue(
      of({ content: [{ id: 'ph-1', hospitalId: 'h-1', name: 'Pharmacie centrale' }] } as any),
    );
    pharmacy.listInventoryByPharmacy.and.returnValue(of({ data: { content: items } } as any));
    pharmacy.listLotsByInventoryItem.and.returnValue(of({ data: { content: lots } } as any));
    sales.listByPharmacy.and.returnValue(of({ content: [] } as any));
    sales.createSale.and.returnValue(of(saleResponse as any));

    await TestBed.configureTestingModule({
      imports: [CounterSaleComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: PharmacyService, useValue: pharmacy },
        { provide: PharmacySaleService, useValue: sales },
        { provide: ToastService, useValue: toast },
        { provide: ActingCapabilitiesService, useValue: { canWrite: () => true } },
        {
          provide: AuthService,
          useValue: { getHospitalId: () => 'h-1', getUserId: () => 'u-1' },
        },
      ],
    }).compileComponents();

    TestBed.inject(RoleContextService).setRoles(['ROLE_PHARMACIST']);
    fixture = TestBed.createComponent(CounterSaleComponent);
    component = fixture.componentInstance;
    document.body.appendChild(fixture.nativeElement);
    fixture.detectChanges();
  });

  afterEach(() => fixture.nativeElement.remove());

  const el = (): HTMLElement => fixture.nativeElement;

  it('R1754-03: offers no sale to a pharmacy verifier, as before', () => {
    TestBed.inject(RoleContextService).setRoles(['ROLE_PHARMACY_VERIFIER']);
    fixture.changeDetectorRef.markForCheck();
    fixture.detectChanges();
    expect(el().querySelector('form.sale-layout')).toBeNull();
  });

  it('R1754-03: shows an administrator the sales of the day and no sale form', () => {
    expect(el().querySelector('form.sale-layout')).not.toBeNull();
    TestBed.inject(RoleContextService).setRoles(['ROLE_HOSPITAL_ADMIN']);
    fixture.changeDetectorRef.markForCheck();
    fixture.detectChanges();
    expect(el().querySelector('form.sale-layout')).toBeNull();
    expect(el().querySelector('.today-sales')).not.toBeNull();
    expect(el().querySelector('[data-testid="sale-subtitle"]')?.textContent).toContain(
      'PHARMACY_SALE.SUBTITLE_READ_ONLY',
    );
    component.submit();
    expect(sales.createSale).not.toHaveBeenCalled();
    expect(toast.error).not.toHaveBeenCalled();
  });

  const sentRequest = () => sales.createSale.calls.mostRecent().args[0];
  const addParacetamol = () => {
    component.addItem(component.sellableItems().find((i) => i.id === 'inv-par')!);
    fixture.detectChanges();
    return component.lines()[component.lines().length - 1];
  };

  it('hides controlled, out-of-stock and inactive items from the picker', () => {
    expect(component.sellableItems().map((i) => i.id)).toEqual(['inv-par']);
    const previous = component.inventoryItems();
    component.inventoryItems.set(previous.map((i) => ({ ...i, sellableQuantity: 0 })));
    expect(component.sellableItems()).toEqual([]);
    component.inventoryItems.set(previous);
    const list = el().querySelector('[data-testid="item-results"]')!;
    expect(list.textContent).toContain('Paracétamol 500 mg');
    expect(list.textContent).not.toContain('Morphine');
    expect(list.textContent).not.toContain('Amoxicilline');
    expect(list.textContent).not.toContain('Ancien sirop');
  });

  it('R102-01: the picker search finds an accented medicine from unaccented letters', () => {
    component.searchTerm.set('paracet');
    expect(component.matchingItems().map((i) => i.id)).toEqual(['inv-par']);
    component.searchTerm.set('PARACÉ');
    expect(component.matchingItems().map((i) => i.id)).toEqual(['inv-par']);
  });

  it('preselects the first-expired lot and sends no unit price', () => {
    const line = addParacetamol();
    expect(line.stockLotId).toBe('lot-early');
    line.quantity = 4;
    component.submit();
    const req = sentRequest();
    expect(req.pharmacyId).toBe('ph-1');
    expect(req.hospitalId).toBe('h-1');
    expect(req.paymentMethod).toBe('CASH');
    expect(req.lines).toEqual([
      { medicationCatalogItemId: 'cat-par', stockLotId: 'lot-early', quantity: 4 },
    ]);
    expect(req.lines.every((l) => !('unitPrice' in l))).toBeTrue();
    expect(req.mobileMoneyOperator).toBeUndefined();
  });

  it('sends a quantity in packs with inPacks and previews it in units', () => {
    const line = addParacetamol();
    line.quantity = 2;
    line.inPacks = true;
    expect(component.lineUnits(line)).toBe(20);
    expect(component.lineTotal(line)).toBe(500);
    component.submit();
    expect(sentRequest().lines[0]).toEqual(
      jasmine.objectContaining({ quantity: 2, inPacks: true }),
    );
  });

  it('asks a reason for a later lot and sends it', () => {
    const line = addParacetamol();
    line.stockLotId = 'lot-late';
    component.onLotChange(line);
    fixture.detectChanges();
    component.submit();
    fixture.detectChanges();
    expect(sales.createSale).not.toHaveBeenCalled();
    const reason = el().querySelector<HTMLInputElement>(`#${component.lineFefoId(line)}`)!;
    expect(reason.getAttribute('aria-invalid')).toBe('true');

    line.fefoOverrideReason = 'Lot ouvert au comptoir';
    component.submit();
    expect(sentRequest().lines[0]).toEqual(
      jasmine.objectContaining({
        stockLotId: 'lot-late',
        fefoOverrideReason: 'Lot ouvert au comptoir',
      }),
    );
  });

  it('refuses mobile money without an operator and a reference', () => {
    addParacetamol();
    component.paymentMethod = 'MOBILE_MONEY';
    fixture.detectChanges();
    component.submit();
    fixture.detectChanges();
    expect(sales.createSale).not.toHaveBeenCalled();
    expect(el().querySelector('#saleOperator')!.getAttribute('aria-invalid')).toBe('true');
    expect(el().querySelector('#saleRef')!.getAttribute('aria-invalid')).toBe('true');

    component.mobileMoneyOperator = 'ORANGE_MONEY';
    component.referenceNumber = ' OM2611.1234 ';
    component.submit();
    expect(sentRequest()).toEqual(
      jasmine.objectContaining({
        paymentMethod: 'MOBILE_MONEY',
        mobileMoneyOperator: 'ORANGE_MONEY',
        referenceNumber: 'OM2611.1234',
      }),
    );
  });

  it('refuses an empty basket without calling the server', () => {
    const marked = expectEmptySubmitRefusal(fixture, {
      button: '[data-testid="sale-submit"]',
      alsoMarked: ['saleItemSearch'],
      sent: sales.createSale,
    });
    expect(marked).toContain('saleItemSearch');
  });

  it('reuses the request key on a retry and renews it for a new sale', () => {
    const firstKey = component.clientRequestId;
    expect(firstKey).toBeTruthy();
    addParacetamol();
    sales.createSale.and.returnValue(throwError(() => refusal('Stock insuffisant')));
    component.submit();
    expect(sentRequest().clientRequestId).toBe(firstKey);

    sales.createSale.and.returnValue(of(saleResponse as any));
    component.submit();
    expect(sales.createSale).toHaveBeenCalledTimes(2);
    expect(sentRequest().clientRequestId).toBe(firstKey);
    fixture.detectChanges();
    expect(el().querySelector('[data-testid="sale-receipt"]')).not.toBeNull();
    expect(toast.success).toHaveBeenCalled();

    el().querySelector<HTMLButtonElement>('[data-testid="new-sale"]')!.click();
    fixture.detectChanges();
    expect(component.receipt()).toBeNull();
    expect(component.lines()).toEqual([]);
    expect(component.clientRequestId).toBeTruthy();
    expect(component.clientRequestId).not.toBe(firstKey);
  });

  it('review of #1285: a sale whose answer was lost is retried exactly, whatever the basket says since', fakeAsync(() => {
    pinTodayInFakeAsync();
    const line = addParacetamol();
    line.quantity = 2;
    sales.createSale.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 0, statusText: 'Unknown Error' })),
    );
    component.submit();
    tick(5000);
    const first = sentRequest();
    expect(component.unsettledRequest()).toEqual(first);

    // The basket is frozen: nothing is added or removed, and an edit is not sent.
    component.removeLine(line);
    expect(component.lines().length).toBe(1);
    line.quantity = 9;
    sales.createSale.and.returnValue(of(saleResponse as any));
    component.submit();
    tick(5000);
    expect(sentRequest()).toBe(first);
    expect(sentRequest().lines[0].quantity).toBe(2);
    expect(component.unsettledRequest()).toBeNull();
  }));

  it('review of #1285: the pharmacy cannot change while a sale waits for its answer', fakeAsync(() => {
    pinTodayInFakeAsync();
    addParacetamol();
    sales.createSale.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 0, statusText: 'Unknown Error' })),
    );
    component.submit();
    tick(5000);
    const pharmacyId = component.selectedPharmacyId;
    fixture.detectChanges();
    tick();
    expect(el().querySelector<HTMLSelectElement>('#salePharmacy')!.disabled).toBeTrue();

    component.selectedPharmacyId = 'another-pharmacy';
    component.onPharmacyChange();
    expect(component.selectedPharmacyId).toBe(pharmacyId);
    expect(component.lines().length).toBe(1);
  }));

  it("shows the server's refusal and marks the field it names", () => {
    const line = addParacetamol();
    sales.createSale.and.returnValue(
      throwError(() =>
        refusal('Le lot L-2028 ne contient pas assez de stock.', {
          stockLotId: 'Le lot L-2028 ne contient pas assez de stock.',
        }),
      ),
    );
    component.submit();
    fixture.detectChanges();
    expect(component.saving()).toBeFalse();
    expect(el().querySelector('[data-testid="sale-error"]')!.textContent).toContain(
      'Le lot L-2028 ne contient pas assez de stock.',
    );
    expect(toast.error).toHaveBeenCalledWith('Le lot L-2028 ne contient pas assez de stock.');
    expectFieldsMarked(fixture, {
      [component.lineLotId(line)]: 'Le lot L-2028 ne contient pas assez de stock.',
    });
  });

  it("lists today's sales of the pharmacy, newest first, and says when there are more", () => {
    expect(sales.listByPharmacy).toHaveBeenCalledWith('ph-1', 0, 50, [
      'saleDate,desc',
      'createdAt,desc',
    ]);
    const now = new Date();
    const pad = (n: number) => String(n).padStart(2, '0');
    const todayUtc = `${now.getUTCFullYear()}-${pad(now.getUTCMonth() + 1)}-${pad(now.getUTCDate())}T${pad(now.getUTCHours())}:${pad(now.getUTCMinutes())}:00`;
    sales.listByPharmacy.and.returnValue(
      of({ content: [{ ...saleResponse, saleDate: todayUtc }], totalPages: 3 } as any),
    );
    component.loadTodaySales();
    fixture.detectChanges();
    expect(el().querySelector('[data-testid="today-sales"]')!.textContent).toContain(
      'Paracétamol 500 mg',
    );
    expect(el().querySelector('[data-testid="today-more"]')).not.toBeNull();
  });

  /* ── r71: D3550 (layout at 768 px) and D3551 (unit plurals) ───────── */

  describe('the article list at every width (QA D3550)', () => {
    /**
     * A window of that width (a media query follows the window, not a box),
     * less the shell: the sidebar and the content padding at 1366 and 1024, the
     * gutter alone at 768 and 390 where the sidebar is an overlay.
     */
    async function listOn(screenWidth: number): Promise<HTMLElement> {
      const screen = await openScreen(screenWidth);
      const host = screen.createElement('div');
      host.style.width = `${screenWidth >= 1024 ? screenWidth - 310 : screenWidth - 32}px`;
      screen.body.appendChild(host);
      host.appendChild(fixture.nativeElement);
      return host;
    }

    afterEach(closeScreens);

    for (const width of [390, 768, 1024, 1366]) {
      it(`keeps each article's name readable at ${width} px`, async () => {
        const host = await listOn(width);
        const info = host.querySelector<HTMLElement>('.item-info')!;
        const name = host.querySelector<HTMLElement>('.item-name')!;
        expect(info.getBoundingClientRect().width)
          .withContext('the text box beside the « Ajouter » button')
          .toBeGreaterThanOrEqual(150);
        const lineHeight = parseFloat(getComputedStyle(name).lineHeight) || 24;
        expect(name.getBoundingClientRect().height)
          .withContext('« Paracétamol 500 mg » on one or two lines, not one letter per line')
          .toBeLessThanOrEqual(lineHeight * 2 + 1);
        const row = host.querySelector<HTMLElement>('.item-result')!;
        expect(row.scrollWidth).toBeLessThanOrEqual(row.clientWidth + 1);
      });
    }
  });

  it('writes every count with its unit in the plural (QA D3551)', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr, true);
    translate.use('fr');
    fixture.detectChanges();
    const text = (selector: string) =>
      el().querySelector(selector)!.textContent!.replace(/\s+/g, ' ');
    const meta = text('[data-testid="item-inv-par"] .item-meta');
    expect(meta).toContain('En stock : 120 comprimés');
    expect(meta).toContain('12 plaquettes + 0 comprimé');
    expect(meta).not.toContain('{{');
    addParacetamol();
    const basket = text('[data-testid="line-inv-par"]');
    expect(basket).toContain('1 plaquette = 10 comprimés');
    expect(basket).toContain('60 comprimés');
    expect(basket).not.toContain('{{');
  });

  // ── QA r117: prescription-only medicines are sold against a recorded paper prescription ──

  describe('QA r117: prescription-only medicines', () => {
    const warfarin = {
      id: 'inv-war',
      medicationCatalogItemId: 'cat-war',
      medicationName: 'Warfarine 5 mg',
      quantityOnHand: 30,
      unitPrice: 50,
      active: true,
      dispensingClass: 'PRESCRIPTION_ONLY',
    };
    const syrup = {
      id: 'inv-otc',
      medicationCatalogItemId: 'cat-otc',
      medicationName: 'Sirop simple',
      quantityOnHand: 9,
      unitPrice: 900,
      active: true,
      dispensingClass: 'OVER_THE_COUNTER',
    };

    beforeEach(() => {
      pharmacy.listInventoryByPharmacy.and.returnValue(
        of({ data: { content: [...items, warfarin, syrup] } } as any),
      );
      component.loadItems();
      fixture.detectChanges();
    });

    const add = (id: string) => {
      component.addItem(component.sellableItems().find((i) => i.id === id)!);
      fixture.detectChanges();
    };
    const paperFields = () => el().querySelector('[data-testid="paper-prescription"]');

    it('marks a prescription-only medicine « sur ordonnance » in the picker and keeps it sellable', () => {
      const row = el().querySelector('[data-testid="item-inv-war"]')!;
      expect(row.querySelector('[data-testid="item-rx-only"]')).not.toBeNull();
      expect(row.querySelector('.btn-add')).not.toBeNull();
      expect(
        el().querySelector('[data-testid="item-inv-otc"] [data-testid="item-rx-only"]'),
      ).toBeNull();
      // Controlled medicines stay hidden exactly as before.
      expect(component.sellableItems().some((i) => i.id === 'inv-mor')).toBeFalse();
    });

    it('asks for the paper prescription and sends nothing until it is recorded', () => {
      add('inv-war');
      expect(paperFields()).not.toBeNull();
      expect(component.paperPrescriptionRequired()).toBeTrue();
      expect(el().querySelector<HTMLInputElement>('#salePaperPrescriber')!.required).toBeTrue();

      component.submit();

      expect(sales.createSale).not.toHaveBeenCalled();
      const message = toast.error.calls.mostRecent().args[0];
      expect(message).toContain('PHARMACY_SALE.PAPER_RX.PRESCRIBER_REQUIRED');
      expect(message).toContain('PHARMACY_SALE.PAPER_RX.DATE_REQUIRED');
      for (const id of ['salePaperPrescriber', 'salePaperDate']) {
        expect(el().querySelector(`#${id}`)!.getAttribute('aria-invalid')).toBe('true');
      }
    });

    for (const item of ['inv-war', 'inv-par']) {
      it(`flags a symbols-only paper reference for ${item}`, () => {
        add(item);
        if (component.paperPrescriptionRequired()) {
          component.paperPrescriberName = 'Dr Exemple';
          component.paperPrescriptionDate = '2026-12-20';
        }
        component.paperPrescriberReference = ' --- ';
        component.submit();
        expect(sales.createSale).not.toHaveBeenCalled();
        expect(el().querySelector('#salePaperReference')!.getAttribute('aria-invalid')).toBe(
          'true',
        );
      });
    }

    it('refuses a prescription dated in the future', () => {
      add('inv-war');
      component.paperPrescriberName = 'Dr Exemple';
      component.paperPrescriptionDate = '2999-01-01';

      component.submit();

      expect(sales.createSale).not.toHaveBeenCalled();
      expect(toast.error.calls.mostRecent().args[0]).toContain(
        'PHARMACY_SALE.PAPER_RX.DATE_FUTURE',
      );
    });

    it('sends the recorded paper prescription with the sale, trimmed', () => {
      add('inv-war');
      component.paperPrescriberName = '  Dr Exemple ';
      component.paperPrescriptionDate = '2026-12-20';
      component.paperPrescriberReference = ' CSPS Secteur 12 ';

      component.submit();

      const req = sentRequest();
      expect(req.paperPrescriberName).toBe('Dr Exemple');
      expect(req.paperPrescriptionDate).toBe('2026-12-20');
      expect(req.paperPrescriberReference).toBe('CSPS Secteur 12');
      expect(req.lines[0].medicationCatalogItemId).toBe('cat-war');
    });

    it('asks nothing for an over-the-counter medicine and sends no prescription', () => {
      add('inv-otc');
      expect(paperFields()).toBeNull();
      expect(el().querySelector('[data-testid="line-unclassified"]')).toBeNull();

      component.submit();

      const req = sentRequest();
      expect('paperPrescriberName' in req).toBeFalse();
      expect('paperPrescriptionDate' in req).toBeFalse();
    });

    it('marks an unclassified medicine in the basket, offers the fields, and sells it without them', () => {
      add('inv-par');
      expect(el().querySelector('[data-testid="line-unclassified"]')).not.toBeNull();
      expect(paperFields()).not.toBeNull();
      expect(component.paperPrescriptionRequired()).toBeFalse();
      expect(el().querySelector<HTMLInputElement>('#salePaperPrescriber')!.required).toBeFalse();

      component.submit();

      expect(sales.createSale).toHaveBeenCalledTimes(1);
      expect('paperPrescriberName' in sentRequest()).toBeFalse();
    });

    it('refuses an optional prescription that is half filled', () => {
      add('inv-par');
      component.paperPrescriberName = 'Dr Exemple';

      component.submit();

      expect(sales.createSale).not.toHaveBeenCalled();
      expect(toast.error.calls.mostRecent().args[0]).toContain(
        'PHARMACY_SALE.PAPER_RX.DATE_REQUIRED',
      );
    });

    it("marks the prescription field the server refuses, with the server's reason", () => {
      const reason = 'La date de l’ordonnance papier ne peut pas être dans le futur.';
      add('inv-war');
      component.paperPrescriberName = 'Dr Exemple';
      component.paperPrescriptionDate = '2026-12-20';
      sales.createSale.and.returnValue(
        throwError(() => refusal(reason, { paperPrescriptionDate: reason })),
      );

      component.submit();
      fixture.detectChanges();

      expect(el().querySelector('[data-testid="sale-error"]')?.textContent).toContain(reason);
      expectFieldsMarked(fixture, { salePaperDate: reason });
    });

    it('shows the paper prescription on the receipt and clears it for the next sale', () => {
      sales.createSale.and.returnValue(
        of({
          ...saleResponse,
          paperPrescriberName: 'Dr Exemple',
          paperPrescriptionDate: '2026-12-20',
          paperPrescriberReference: 'CSPS Secteur 12',
        } as any),
      );
      add('inv-war');
      component.paperPrescriberName = 'Dr Exemple';
      component.paperPrescriptionDate = '2026-12-20';

      component.submit();
      fixture.detectChanges();

      const shown = el().querySelector('[data-testid="receipt-paper-prescription"]')!.textContent!;
      expect(shown).toContain('Dr Exemple');
      expect(shown).toContain('CSPS Secteur 12');

      component.newSale();
      expect(component.paperPrescriberName).toBe('');
      expect(component.paperPrescriptionDate).toBe('');
      expect(component.paperPrescriberReference).toBe('');
    });

    // Review of #1812 (Rex): the date is judged on the hospital's day, as the server judges it.
    describe('the prescription date follows the hospital calendar, not the browser clock', () => {
      let zone: string;
      beforeEach(() => {
        zone = displayTimeZone();
        // The clock is already installed for the whole file; `at()` moves the day.
      });
      afterEach(() => {
        displayTimeZone.set(zone);
        jasmine.clock().uninstall();
        TestBed.inject(HospitalDayService).refresh();
      });

      const at = (instant: string, hospitalZone: string) => {
        jasmine.clock().mockDate(new Date(instant));
        displayTimeZone.set(hospitalZone);
        TestBed.inject(HospitalDayService).refresh();
        fixture.detectChanges();
      };

      it('accepts a prescription issued today at the hospital when the browser is still on the day before', () => {
        // 21 December at the hospital (UTC+14); the reader's clock still says 20 December.
        at('2026-12-20T11:30:00Z', 'Pacific/Kiritimati');
        expect(component.today).toBe('2026-12-21');
        add('inv-war');
        component.paperPrescriberName = 'Dr Exemple';
        component.paperPrescriptionDate = '2026-12-21';

        component.submit();

        expect(sentRequest().paperPrescriptionDate).toBe('2026-12-21');
      });

      it('refuses a date that is tomorrow at the hospital when the browser is already on the next day', () => {
        // Still 19 December at the hospital (UTC-11); the reader's clock already says 20 December.
        at('2026-12-20T10:30:00Z', 'Pacific/Pago_Pago');
        expect(component.today).toBe('2026-12-19');
        add('inv-war');
        component.paperPrescriberName = 'Dr Exemple';
        component.paperPrescriptionDate = '2026-12-20';

        component.submit();
        expect(sales.createSale).not.toHaveBeenCalled();

        component.paperPrescriptionDate = '2026-12-19';
        component.submit();
        expect(sentRequest().paperPrescriptionDate).toBe('2026-12-19');
      });
    });

    // Review of #1812: a prescription belongs to the basket it was shown for.
    const fillPaper = () => {
      component.paperPrescriberName = 'Dr Exemple';
      component.paperPrescriptionDate = '2026-12-20';
      component.paperPrescriberReference = 'CSPS Secteur 12';
    };
    const expectPaperForgotten = () => {
      expect(component.paperPrescriberName).toBe('');
      expect(component.paperPrescriptionDate).toBe('');
      expect(component.paperPrescriberReference).toBe('');
    };

    it('forgets the prescription when the basket is emptied: the next basket does not send it', () => {
      add('inv-war');
      fillPaper();
      component.removeLine(component.lines()[0]);
      fixture.detectChanges();
      expectPaperForgotten();

      add('inv-war');
      component.submit();
      expect(sales.createSale).not.toHaveBeenCalled();
    });

    it('forgets the prescription when the line that asked for it leaves the basket', () => {
      add('inv-war');
      add('inv-otc');
      fillPaper();
      component.removeLine(component.lines()[0]);
      fixture.detectChanges();
      expect(paperFields()).toBeNull();
      expectPaperForgotten();

      // An unclassified medicine added next shows empty fields, and the sale carries no prescription.
      add('inv-par');
      expect(el().querySelector<HTMLInputElement>('#salePaperPrescriber')!.value).toBe('');
      component.submit();
      expect('paperPrescriberName' in sentRequest()).toBeFalse();
      expect('paperPrescriptionDate' in sentRequest()).toBeFalse();
      expect('paperPrescriberReference' in sentRequest()).toBeFalse();
    });

    it('forgets the prescription when the pharmacy changes', () => {
      add('inv-war');
      fillPaper();
      component.onPharmacyChange();
      expectPaperForgotten();
    });

    it('forgets the prescription once the sale is recorded, before « Nouvelle vente »', () => {
      add('inv-war');
      fillPaper();
      component.submit();
      expect(sales.createSale).toHaveBeenCalled();
      expectPaperForgotten();
    });

    it('shows the fields and re-reads the classes when the server asks for a prescription the page did not', fakeAsync(() => {
      pinTodayInFakeAsync();
      const reason = 'Ce médicament est vendu sur ordonnance.';
      add('inv-otc');
      expect(paperFields()).toBeNull();
      sales.createSale.and.returnValue(
        throwError(() => refusal(reason, { paperPrescriberName: reason })),
      );
      // The class changed since the list was read.
      pharmacy.listInventoryByPharmacy.and.returnValue(
        of({
          data: {
            content: [...items, warfarin, { ...syrup, dispensingClass: 'PRESCRIPTION_ONLY' }],
          },
        } as any),
      );

      component.submit();
      fixture.detectChanges();
      tick();
      fixture.detectChanges();

      expect(paperFields()).not.toBeNull();
      expect(component.paperPrescriptionRequired()).toBeTrue();
      expect(component.prescriptionOnly(component.lines()[0].item)).toBeTrue();
      expectFieldsMarked(fixture, { salePaperPrescriber: reason });
    }));

    it('stops requiring the prescription once the line the server asked about leaves the basket', fakeAsync(() => {
      pinTodayInFakeAsync();
      const reason = 'Ce médicament est vendu sur ordonnance.';
      add('inv-otc');
      add('inv-otc');
      sales.createSale.and.returnValue(
        throwError(() => refusal(reason, { paperPrescriberName: reason })),
      );
      // The classes cannot be re-read: the page only knows what the server answered about that basket.
      pharmacy.listInventoryByPharmacy.and.returnValue(throwError(() => new Error('offline')));
      component.submit();
      fixture.detectChanges();
      tick();
      fixture.detectChanges();
      expect(component.paperPrescriptionRequired()).toBeTrue();
      component.paperPrescriberName = 'Dr Exemple';

      component.removeLine(component.lines()[0]);
      fixture.detectChanges();

      expect(component.paperPrescriptionRequired()).toBeFalse();
      expect(paperFields()).toBeNull();
      expect(component.paperPrescriberName).toBe('');
    }));

    it('reads a prescriber made only of invisible characters as missing, and keeps a real name that holds one', () => {
      add('inv-war');
      component.paperPrescriberName = '\u200B\u200C\u2060';
      component.paperPrescriptionDate = '2026-12-20';
      component.submit();
      expect(sales.createSale).not.toHaveBeenCalled();

      component.paperPrescriberName = 'Dr Exem\u200Bple';
      component.paperPrescriberReference = '\u200B';
      component.submit();
      expect(sentRequest().paperPrescriberName).toBe('Dr Exem\u200Bple');
      expect('paperPrescriberReference' in sentRequest()).toBeFalse();
    });

    it('reads a prescriber made only of blank characters Unicode calls letters as missing', () => {
      add('inv-war');
      component.paperPrescriptionDate = '2026-12-20';
      for (const blank of ['\u3164', '\uFFA0', '\u115F', '\u1160', '\u17B4\u17B5', '\u2800']) {
        component.paperPrescriberName = blank;
        component.submit();
        expect(sales.createSale)
          .withContext(blank.codePointAt(0)!.toString(16))
          .not.toHaveBeenCalled();
      }

      component.paperPrescriberName = '\uAE40 \uBBFC\uC900';
      component.paperPrescriberReference = '\u3164';
      component.submit();
      expect(sentRequest().paperPrescriberName).toBe('\uAE40 \uBBFC\uC900');
      expect('paperPrescriberReference' in sentRequest()).toBeFalse();
    });
  });
});
