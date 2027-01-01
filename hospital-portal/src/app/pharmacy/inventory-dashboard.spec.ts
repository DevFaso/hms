import { Router, provideRouter } from '@angular/router';
import en from '../../assets/i18n/en.json';
import fr from '../../assets/i18n/fr.json';
import es from '../../assets/i18n/es.json';
import { TestBed, fakeAsync, tick } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { of, Subject, throwError } from 'rxjs';
import { InventoryDashboardComponent } from './inventory-dashboard';
import { InventoryItemResponse, PharmacyService } from '../services/pharmacy.service';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

describe('InventoryDashboardComponent savePrice (QA D264)', () => {
  it('does not send the stale quantityOnHand, so a stock movement cannot block the price', () => {
    const svc = jasmine.createSpyObj<PharmacyService>('PharmacyService', ['updateInventoryItem']);
    svc.updateInventoryItem.and.returnValue(of({ data: { unitPrice: 250 } } as any));
    const toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error']);
    TestBed.configureTestingModule({
      imports: [InventoryDashboardComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideRouter([]),
        { provide: PharmacyService, useValue: svc },
        { provide: ToastService, useValue: toast },
        { provide: RoleContextService, useValue: { hasAnyActiveRoleExactly: () => true } },
      ],
    });
    const c = TestBed.createComponent(InventoryDashboardComponent).componentInstance;
    const item = {
      id: 'inv-1',
      pharmacyId: 'ph-1',
      medicationCatalogItemId: 'med-1',
      quantityOnHand: 9,
      reorderThreshold: 5,
      reorderQuantity: 20,
      unit: 'tablet',
      unitPrice: null,
      active: true,
    } as unknown as InventoryItemResponse;

    // Review of #1239: a changed price with no reason is refused here, and nothing is sent.
    c.savePrice(item, '250');
    expect(svc.updateInventoryItem).not.toHaveBeenCalled();
    expect(toast.error).toHaveBeenCalledWith('PHARMACY_MONEY.PRICE.REASON_REQUIRED');

    c.savePrice(item, '250', '  Nouveau tarif fournisseur ');

    const req = svc.updateInventoryItem.calls.mostRecent().args[1];
    expect('quantityOnHand' in req).toBeFalse();
    expect(req.unitPrice).toBe(250);
    expect(req.priceChangeReason).toBe('Nouveau tarif fournisseur');
    expect(toast.success).toHaveBeenCalled();

    // Review of #1380 (F1): 0 is never a selling price; nothing is sent.
    svc.updateInventoryItem.calls.reset();
    c.savePrice(item, '0', 'gratuité');
    expect(svc.updateInventoryItem).not.toHaveBeenCalled();
    expect(toast.error).toHaveBeenCalledWith('PHARMACY.PRICE_INVALID');

    // The same price again is no price change: it needs no reason and sends none.
    svc.updateInventoryItem.calls.reset();
    c.savePrice({ ...item, unitPrice: 250 } as InventoryItemResponse, '250');
    expect('priceChangeReason' in svc.updateInventoryItem.calls.mostRecent().args[1]).toBeFalse();
  });
});

describe('InventoryDashboardComponent price column (QA D835)', () => {
  function render(
    unitPrice: number | null,
    priceSetter: (roles: string[]) => boolean = () => true,
  ) {
    const svc = jasmine.createSpyObj<PharmacyService>('PharmacyService', [
      'listStores',
      'listInventoryByPharmacy',
      'getReorderAlertsByPharmacy',
      'updateInventoryItem',
      'listMedications',
      'createInventoryItem',
    ]);
    svc.listStores.and.returnValue(
      of({ content: [{ id: 'ph-1', name: 'Pharmacie centrale' }] }) as never,
    );
    svc.getReorderAlertsByPharmacy.and.returnValue(of({ data: [] }) as never);
    svc.listInventoryByPharmacy.and.returnValue(
      of({
        data: {
          content: [
            {
              id: 'inv-1',
              pharmacyId: 'ph-1',
              medicationCatalogItemId: 'med-1',
              medicationName: 'Paracétamol',
              quantityOnHand: 500,
              reorderThreshold: 100,
              reorderQuantity: 500,
              unit: 'comprimé',
              unitPrice,
              active: true,
            },
          ],
          totalPages: 1,
        },
      }) as never,
    );
    svc.updateInventoryItem.and.returnValue(of({ data: { unitPrice: 30 } }) as never);
    TestBed.configureTestingModule({
      imports: [InventoryDashboardComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideRouter([]),
        { provide: PharmacyService, useValue: svc },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error']),
        },
        { provide: RoleContextService, useValue: { hasAnyActiveRoleExactly: priceSetter } },
      ],
    });
    const fixture = TestBed.createComponent(InventoryDashboardComponent);
    fixture.detectChanges();
    return { fixture, svc };
  }

  it('keeps the selected hospital on inventory links', async () => {
    const { fixture } = render(25);
    const router = TestBed.inject(Router);
    router.resetConfig([{ path: '**', component: InventoryDashboardComponent }]);
    const hospitalId = '11111111-1111-4111-8111-111111111111';
    await router.navigateByUrl(`/pharmacy/inventory?hospitalId=${hospitalId}`);
    fixture.detectChanges();
    for (const id of ['link-stock-count', 'link-consumption']) {
      const link = fixture.nativeElement.querySelector(
        `[data-testid="${id}"]`,
      ) as HTMLAnchorElement;
      expect(link.getAttribute('href')).toContain(`hospitalId=${hospitalId}`);
    }
  });

  it('R107-08: the pharmacist may set sale prices but cannot declare free supply', () => {
    const { fixture } = render(25, (roles: string[]) => roles.includes('ROLE_PHARMACIST'));
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('[data-testid="price-inv-1"]')?.textContent).toContain('25');
    expect(host.querySelector('[data-testid="price-edit-inv-1"]')).not.toBeNull();
    expect(host.querySelector('[data-testid="free-toggle-inv-1"]')).toBeNull();
    expect(fixture.componentInstance.canSetPrice()).toBeTrue();
    expect(fixture.componentInstance.canSetFreeOfCharge()).toBeFalse();
  });

  it('finds the only unpriced item even when a previous row is deactivated between pages', () => {
    const { fixture, svc } = render(25);
    const c = fixture.componentInstance;
    const sample = c.inventoryItems()[0];
    const active = Array.from({ length: 201 }, (_, index) => ({
      ...sample,
      id: String(index + 1).padStart(3, '0'),
      unitPrice: index === 200 ? null : 25,
    }));
    svc.listInventoryByPharmacy.and.callFake((_, page = 0, size = 200, afterId) => {
      const remaining = active.filter((item) => !afterId || item.id > afterId);
      const content = remaining.slice(page * size, (page + 1) * size);
      if (!afterId) active.shift();
      return of({
        data: { content, number: page, totalPages: Math.ceil(remaining.length / size) },
      }) as never;
    });

    c.loadStockLevels();
    expect(svc.listInventoryByPharmacy).toHaveBeenCalledWith('ph-1', 0, 200, '200');
    expect(c.unpricedCount()).toBe(1);
    c.toggleUnpriced();
    expect(c.visibleStock().map((row) => row.id)).toEqual(['201']);
  });

  it('shows a load failure instead of a partial inventory if the server ignores the cursor', () => {
    const { fixture, svc } = render(25);
    const c = fixture.componentInstance;
    svc.listInventoryByPharmacy.and.returnValue(
      of({ data: { content: c.inventoryItems(), number: 0, totalPages: 2 } }) as never,
    );
    c.loadStockLevels();
    expect(c.stockFailed()).toBeTrue();
    expect(c.stockLoading()).toBeFalse();
  });

  it('counts all unpriced rows across pages and excludes documented free supply', () => {
    const { fixture, svc } = render(25);
    const c = fixture.componentInstance;
    const row = c.inventoryItems()[0];
    svc.listInventoryByPharmacy.and.returnValues(
      of({
        data: {
          content: [row, { ...row, id: 'free', unitPrice: null, freeOfCharge: true }],
          totalPages: 2,
        },
      }) as never,
      of({
        data: {
          content: [
            { ...row, id: 'zero', unitPrice: 0 },
            { ...row, id: 'unset', unitPrice: null },
          ],
          totalPages: 1,
        },
      }) as never,
    );
    c.loadStockLevels();
    fixture.detectChanges();
    const button = fixture.nativeElement.querySelector(
      '[data-testid="unpriced-filter"]',
    ) as HTMLButtonElement;
    expect(button.textContent).toContain('(2)');
    button.click();
    expect(c.visibleStock().map((r) => r.id)).toEqual(['zero', 'unset']);
    c.savePrice(c.visibleStock()[0], '30', 'Tarif');
    expect(c.unpricedCount()).toBe(1);
    expect(c.visibleStock().map((r) => r.id)).toEqual(['unset']);
  });

  it('re-asks for the write capabilities when the stock list is retried', () => {
    const { fixture } = render(25);
    const refresh = spyOn(TestBed.inject(ActingCapabilitiesService), 'refresh');
    fixture.componentInstance.loadStockLevels();
    expect(refresh).toHaveBeenCalledTimes(1);
  });

  it('hides stock-changing controls when the selected hospital denies stock writes', () => {
    const { fixture } = render(25);
    spyOn(TestBed.inject(ActingCapabilitiesService), 'canWrite').and.returnValue(false);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('[data-testid="pack-size-inv-1"]')).toBeNull();
    expect(host.querySelector('[data-testid="price-edit-inv-1"]')).toBeNull();
    expect(fixture.componentInstance.canTriggerAlerts()).toBeFalse();
    fixture.componentInstance.openCreateItem();
    expect(fixture.componentInstance.showCreateModal()).toBeFalse();
  });

  it('QA R117-D-04: a new item starts with no unit, and a blank one is not sent', () => {
    const { fixture, svc } = render(25);
    const c = fixture.componentInstance;
    svc.listMedications.and.returnValue(of({ content: [], totalPages: 1 }) as never);
    svc.createInventoryItem.and.returnValue(of({ data: {} }) as never);
    c.openCreateItem();
    expect(c.createForm.unit).toBe('');
    fixture.detectChanges();
    Object.assign(c.createForm, { pharmacyId: 'ph-1', medicationCatalogItemId: 'med-1' });
    c.submitCreateForm();
    expect(svc.createInventoryItem).toHaveBeenCalledTimes(1);
    expect(svc.createInventoryItem.calls.mostRecent().args[0].unit).toBeUndefined();
  });

  it('shows the selling price as text in the row, not only inside an input', () => {
    const { fixture } = render(25);
    const cell = fixture.nativeElement.querySelector('[data-testid="price-inv-1"]') as HTMLElement;
    expect(cell).not.toBeNull();
    expect(cell.textContent).toContain('25');
    expect(cell.textContent).toMatch(/F\sCFA/); // a non-breaking space joins the unit
    // The row's own text carries the price: what a reader (or a screen reader) gets.
    const row = cell.closest('tr') as HTMLElement;
    expect(row.textContent).toContain('25');
  });

  it('shows a dash for an unpriced item', () => {
    const { fixture } = render(null);
    const cell = fixture.nativeElement.querySelector('[data-testid="price-inv-1"]') as HTMLElement;
    expect(cell.textContent!.trim()).toBe('—');
  });

  it('opens the price box on the pencil and closes it once saved', () => {
    const { fixture, svc } = render(25);
    (
      fixture.nativeElement.querySelector('[data-testid="price-edit-inv-1"]') as HTMLElement
    ).click();
    fixture.detectChanges();
    const input = fixture.nativeElement.querySelector(
      '[data-testid="price-input-inv-1"]',
    ) as HTMLInputElement;
    expect(input.value).toBe('25');
    input.value = '30';
    // QA D1191: saved on Enter (or the Save button), never on change/blur.
    input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }));
    fixture.detectChanges();
    // Review of #1239: a changed price with no reason is refused under the reason box.
    expect(svc.updateInventoryItem).not.toHaveBeenCalled();
    const reason = fixture.nativeElement.querySelector(
      '[data-testid="price-reason-inv-1"]',
    ) as HTMLInputElement;
    expect(reason.getAttribute('aria-invalid')).toBe('true');
    reason.value = 'Nouveau tarif fournisseur';
    input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }));
    fixture.detectChanges();
    expect(svc.updateInventoryItem).toHaveBeenCalled();
    expect(svc.updateInventoryItem.calls.mostRecent().args[1].priceChangeReason).toBe(
      'Nouveau tarif fournisseur',
    );
    expect(fixture.nativeElement.querySelector('[data-testid="price-input-inv-1"]')).toBeNull();
    expect(
      (fixture.nativeElement.querySelector('[data-testid="price-inv-1"]') as HTMLElement)
        .textContent,
    ).toContain('30');
  });

  it('QA D1175: the pencil gives the keyboard to the price box, and Escape gives it back', fakeAsync(() => {
    const { fixture } = render(25);
    const host = fixture.nativeElement as HTMLElement;
    document.body.appendChild(host);
    try {
      const pencil = host.querySelector<HTMLButtonElement>('[data-testid="price-edit-inv-1"]')!;
      pencil.focus();
      pencil.click();
      fixture.detectChanges();
      tick();
      const input = host.querySelector<HTMLInputElement>('[data-testid="price-input-inv-1"]')!;
      expect(document.activeElement).toBe(input);

      input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
      fixture.detectChanges();
      tick();
      expect(host.querySelector('[data-testid="price-input-inv-1"]')).toBeNull();
      expect(document.activeElement).toBe(
        host.querySelector<HTMLElement>('[data-testid="price-edit-inv-1"]'),
      );
    } finally {
      host.remove();
    }
  }));
  it('QA D1191: Escape over a typed price asks first and never saves; a change event alone saves nothing', fakeAsync(() => {
    const { fixture, svc } = render(25);
    const host = fixture.nativeElement as HTMLElement;
    document.body.appendChild(host);
    try {
      host.querySelector<HTMLButtonElement>('[data-testid="price-edit-inv-1"]')!.click();
      fixture.detectChanges();
      tick();
      const input = host.querySelector<HTMLInputElement>('[data-testid="price-input-inv-1"]')!;
      input.focus();
      input.value = '30';
      input.dispatchEvent(new Event('input', { bubbles: true }));
      input.dispatchEvent(new Event('change'));
      input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
      fixture.detectChanges();
      tick();
      expect(svc.updateInventoryItem).not.toHaveBeenCalled();
      expect(host.querySelector('[data-testid="inline-discard-ask"]')).not.toBeNull();
      host.querySelector<HTMLButtonElement>('[data-testid="inline-discard"]')!.click();
      fixture.detectChanges();
      tick();
      expect(host.querySelector('[data-testid="price-input-inv-1"]')).toBeNull();
      expect(svc.updateInventoryItem)
        .withContext('Escape never saves the price')
        .not.toHaveBeenCalled();
      expect(host.querySelector('[data-testid="price-inv-1"]')!.textContent).toContain('25');
      expect(document.activeElement).toBe(host.querySelector('[data-testid="price-edit-inv-1"]'));
    } finally {
      host.remove();
    }
  }));
});

describe('InventoryDashboardComponent reorder trigger (QA D965)', () => {
  function create(role: string) {
    const svc = jasmine.createSpyObj<PharmacyService>('PharmacyService', [
      'listStores',
      'getReorderAlertsByPharmacy',
    ]);
    svc.listStores.and.returnValue(of({ content: [] }) as never);
    svc.getReorderAlertsByPharmacy.and.returnValue(of({ data: [] }) as never);
    TestBed.configureTestingModule({
      imports: [InventoryDashboardComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideRouter([]),
        { provide: PharmacyService, useValue: svc },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error']),
        },
        {
          provide: RoleContextService,
          useValue: { hasAnyActiveRoleExactly: (roles: string[]) => roles.includes(role) },
        },
      ],
    });
    const fixture = TestBed.createComponent(InventoryDashboardComponent);
    fixture.componentInstance.activeTab.set('alerts');
    fixture.detectChanges();
    return fixture;
  }

  it('hides "Trigger alerts" from the pharmacist, whom the endpoint refuses', () => {
    const fixture = create('ROLE_PHARMACIST');
    expect(
      fixture.nativeElement.querySelector('[data-testid="trigger-reorder-alerts"]'),
    ).toBeNull();
  });

  it('offers it to the store manager', () => {
    const fixture = create('ROLE_STORE_MANAGER');
    expect(
      fixture.nativeElement.querySelector('[data-testid="trigger-reorder-alerts"]'),
    ).not.toBeNull();
  });
});

describe('Inventory workspace scoped reads', () => {
  function setup() {
    const svc = jasmine.createSpyObj<PharmacyService>('PharmacyService', [
      'listInventoryByPharmacy',
      'getReorderAlertsByPharmacy',
      'getExpiringSoon',
    ]);
    TestBed.configureTestingModule({
      imports: [InventoryDashboardComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideRouter([]),
        { provide: PharmacyService, useValue: svc },
        { provide: RoleContextService, useValue: { hasAnyActiveRoleExactly: () => true } },
        { provide: ToastService, useValue: { error: jasmine.createSpy('error') } },
      ],
    });
    return { svc, c: TestBed.createComponent(InventoryDashboardComponent).componentInstance };
  }
  it('ignores a late stock page from the previous pharmacy', () => {
    const { svc, c } = setup();
    const old = new Subject<any>();
    svc.listInventoryByPharmacy.and.returnValues(
      old,
      of({ data: { content: [{ id: 'new' }], totalPages: 1 } }) as any,
    );
    c.selectedPharmacyId = 'old';
    c.loadStockLevels();
    c.selectedPharmacyId = 'new';
    c.onPharmacyChange();
    old.next({ data: { content: [{ id: 'old' }], totalPages: 8 } });
    expect(c.inventoryItems().map((i) => i.id)).toEqual(['new']);
    expect(c.totalPages).toBe(1);
  });
  it('keeps page counts independent of local search and never changes stock', () => {
    const { c } = setup();
    const rows = [
      { id: 'a', medicationName: 'Cdx A', quantityOnHand: 0, reorderThreshold: 5 },
      { id: 'b', medicationName: 'Cdx B', quantityOnHand: 4, reorderThreshold: 5 },
    ] as InventoryItemResponse[];
    c.inventoryItems.set(rows);
    c.searchTerm = 'cdx b';
    expect(c.visibleStock().map((i) => i.id)).toEqual(['b']);
    expect(c.stockCount('stock-out')).toBe(1);
    expect(c.inventoryItems()).toBe(rows);
  });
  it('R102-01: the medicine filter ignores accents and case', () => {
    const { c } = setup();
    c.inventoryItems.set([
      { id: 'p', medicationName: 'Paracétamol 500 mg', quantityOnHand: 9, reorderThreshold: 5 },
      { id: 'a', medicationName: 'Artéméther', quantityOnHand: 9, reorderThreshold: 5 },
    ] as InventoryItemResponse[]);
    for (const [term, id] of [
      ['paracet', 'p'],
      ['PARACÉ', 'p'],
      ['artem', 'a'],
    ]) {
      c.searchTerm = term;
      expect(c.visibleStock().map((i) => i.id)).toEqual([id]);
    }
  });
  it('shows failure until a stock retry succeeds', () => {
    const { svc, c } = setup();
    svc.listInventoryByPharmacy.and.returnValues(
      throwError(() => new Error('offline')),
      of({ data: { content: [] } }) as any,
    );
    c.loadStockLevels();
    expect(c.stockFailed()).toBeTrue();
    c.loadStockLevels();
    expect(c.stockFailed()).toBeFalse();
  });
  it('keeps failed stock, alert and expiry reads in their inline alerts without error toasts', () => {
    const { svc, c } = setup();
    svc.listInventoryByPharmacy.and.returnValue(throwError(() => new Error('offline')));
    svc.getReorderAlertsByPharmacy.and.returnValue(throwError(() => new Error('offline')));
    svc.getExpiringSoon.and.returnValue(throwError(() => new Error('offline')));
    c.loadStockLevels();
    c.loadReorderAlerts();
    c.loadExpiringLots();
    expect(c.stockFailed()).toBeTrue();
    expect(c.alertsFailed()).toBeTrue();
    expect(c.expiryFailed()).toBeTrue();
    expect(TestBed.inject(ToastService).error).not.toHaveBeenCalled();
  });
});

describe('InventoryDashboard expiry day wording', () => {
  for (const [language, messages, singular, plural] of [
    ['en', en, '1 day', '2 days'],
    ['fr', fr, '1 jour', '2 jours'],
    ['es', es, '1 d\u00eda', '2 d\u00edas'],
  ] as const) {
    it(`uses singular for one day in ${language}`, () => {
      TestBed.configureTestingModule({
        imports: [InventoryDashboardComponent, TranslateTestingModule.forRoot()],
        providers: [
          {
            provide: ActingCapabilitiesService,
            useValue: { canWrite: () => true, refresh: () => undefined },
          },
          provideRouter([]),
          { provide: PharmacyService, useValue: {} },
          { provide: ToastService, useValue: {} },
          { provide: RoleContextService, useValue: { hasAnyActiveRoleExactly: () => true } },
        ],
      });
      const component = TestBed.createComponent(InventoryDashboardComponent).componentInstance;
      const translate = TestBed.inject(TranslateService);
      translate.setTranslation(language, messages);
      translate.use(language);
      expect(translate.instant(component.expiryDaysLabelKey(1), { days: 1 })).toBe(singular);
      expect(translate.instant(component.expiryDaysLabelKey(2), { days: 2 })).toBe(plural);
    });
  }
});

describe('InventoryDashboardComponent expiry report (QA D4184)', () => {
  it('names the medicine of each lot beside its number: lot numbers repeat across medicines', () => {
    const svc = jasmine.createSpyObj<PharmacyService>('PharmacyService', [
      'listStores',
      'listInventoryByPharmacy',
      'getExpiringSoon',
    ]);
    svc.listStores.and.returnValue(of({ content: [{ id: 'p-1', name: 'Pharmacie' }] }) as never);
    svc.listInventoryByPharmacy.and.returnValue(of({ data: { content: [] } }) as never);
    const lot = {
      lotNumber: 'R81-A-1',
      expiryDate: '2099-01-31',
      remainingQuantity: 20,
      unit: 'comprimé',
    };
    svc.getExpiringSoon.and.returnValue(
      of({
        data: [
          { ...lot, id: 'l-1', productName: 'Métronidazole 250 mg', form: 'TABLET' },
          { ...lot, id: 'l-2', productName: 'Métronidazole 500 mg', form: 'CAPSULE' },
        ],
      }) as never,
    );
    TestBed.configureTestingModule({
      imports: [InventoryDashboardComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideRouter([]),
        { provide: PharmacyService, useValue: svc },
        { provide: ToastService, useValue: jasmine.createSpyObj('ToastService', ['error']) },
        { provide: RoleContextService, useValue: { hasAnyActiveRoleExactly: () => true } },
      ],
    });
    const fixture = TestBed.createComponent(InventoryDashboardComponent);
    fixture.detectChanges();
    fixture.componentInstance.setTab('expiry');
    fixture.detectChanges();
    const products = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('[data-testid="expiry-product"]'),
    ).map((cell) => cell.textContent!.replace(/\s+/g, ' ').trim());
    expect(products).toEqual([
      'Métronidazole 250 mgPHARMACY.FORM_OPTION.TABLET',
      'Métronidazole 500 mgPHARMACY.FORM_OPTION.CAPSULE',
    ]);
    expect((fixture.nativeElement as HTMLElement).textContent).toContain('20 comprimés');
  });
});
