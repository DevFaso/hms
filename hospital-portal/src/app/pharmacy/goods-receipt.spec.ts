import { ComponentFixture, TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { of, Subject, throwError } from 'rxjs';
import { GoodsReceiptComponent } from './goods-receipt';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { PharmacyService } from '../services/pharmacy.service';
import { ToastService } from '../core/toast.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * QA D655: POST /pharmacy/inventory/lots for morphine (10 units) was taken
 * with no witness. The receipt form now asks for one on a controlled item
 * and sends it; an ordinary item is received as before.
 */
describe('GoodsReceiptComponent', () => {
  let fixture: ComponentFixture<GoodsReceiptComponent>;
  let component: GoodsReceiptComponent;
  let svc: jasmine.SpyObj<PharmacyService>;
  let toast: jasmine.SpyObj<ToastService>;

  const items = [
    {
      id: 'inv-mor',
      medicationCatalogItemId: 'cat-mor',
      medicationName: 'Morphine',
      controlled: true,
    },
    { id: 'inv-par', medicationCatalogItemId: 'cat-par', medicationName: 'Paracetamol' },
    {
      id: 'inv-pack',
      medicationCatalogItemId: 'cat-pack',
      medicationName: 'Paracétamol 500 mg',
      unit: 'comprimé',
      unitsPerPack: 10,
      packUnit: 'plaquette',
    },
  ];

  it('QA r117: witnesses that could not be read are not « nobody can witness »', () => {
    svc.listWitnessCandidates.and.returnValue(throwError(() => ({ status: 504 })) as never);
    component.loadWitnessCandidates();
    expect(component.witnessLoadFailed()).toBeTrue();
    expect(component.witnessCandidates()).toEqual([]);

    svc.listWitnessCandidates.and.returnValue(of({ data: [] }) as never);
    component.loadWitnessCandidates();
    expect(component.witnessLoadFailed()).toBeFalse();
  });

  it('warns on short dated deliveries across a year boundary', () => {
    expect(component.shortDated('2027-01-01', new Date(2026, 11, 31))).toBeTrue();
    expect(component.shortDated('2027-02-01', new Date(2026, 11, 31))).toBeFalse();
  });
  it('keeps lot medication search local to loaded rows', () => {
    component.inventoryItems.set(items as any);
    component.recentLots.set([
      { id: 'lot-a', inventoryItemId: 'inv-mor', lotNumber: 'CDX-A' },
    ] as any);
    component.searchTerm = 'morphine';
    expect(component.visibleLots().length).toBe(1);
    component.searchTerm = 'missing';
    expect(component.visibleLots().length).toBe(0);
    expect(component.recentLots().length).toBe(1);
  });

  it('R102-01: the lot filter finds an accented medicine from unaccented letters', () => {
    component.inventoryItems.set(items as any);
    component.recentLots.set([
      { id: 'lot-p', inventoryItemId: 'inv-pack', lotNumber: 'CDX-P' },
    ] as any);
    component.searchTerm = 'paracet';
    expect(component.visibleLots().length).toBe(1);
  });

  it('reports an inventory page failure and retries medication identification from the alert', () => {
    svc.listInventoryByPharmacy.and.callFake((_id, page) =>
      page === 0
        ? of({ data: { content: items, number: 0, totalPages: 2 } } as any)
        : throwError(() => new Error('offline')),
    );
    component.onPharmacyChange();
    component.recentLots.set([{ id: 'lot-a', inventoryItemId: 'inv-mor' }] as any);
    fixture.detectChanges();
    expect(component.inventoryItems()).toEqual([]);
    expect(component.itemsFailed()).toBeTrue();
    const alert: HTMLElement = Array.from(
      fixture.nativeElement.querySelectorAll('[role="alert"]') as NodeListOf<HTMLElement>,
    ).find((el) => el.textContent?.includes('PHARMACY.INVENTORY_LOAD_FAILED'))!;
    expect(alert).toBeDefined();
    svc.listInventoryByPharmacy.and.returnValue(of({ data: { content: items } } as any));
    alert.querySelector<HTMLButtonElement>('button')!.click();
    fixture.detectChanges();
    expect(component.itemsFailed()).toBeFalse();
    expect(component.lotMedication(component.recentLots()[0])).toBe('Morphine');
    expect(fixture.nativeElement.textContent).not.toContain('PHARMACY.INVENTORY_LOAD_FAILED');
  });

  it('ignores late inventory results and errors from a previous pharmacy', () => {
    const old = new Subject<any>();
    svc.listInventoryByPharmacy.and.returnValue(old);
    component.onPharmacyChange();
    svc.listInventoryByPharmacy.and.returnValue(of({ data: { content: [] } } as any));
    component.selectedPharmacyId = 'new';
    component.onPharmacyChange();
    old.next({ data: { content: items } });
    old.error(new Error('offline'));
    expect(component.inventoryItems()).toEqual([]);
    expect(component.itemsFailed()).toBeFalse();
  });
  it('ignores a late recent-lots response from the previous pharmacy', () => {
    const old = new Subject<any>();
    svc.listLotsByPharmacy.and.returnValue(old);
    component.selectedPharmacyId = 'old';
    component.onPharmacyChange();
    svc.listLotsByPharmacy.and.returnValue(of({ data: { content: [] } }) as any);
    component.selectedPharmacyId = 'new';
    component.onPharmacyChange();
    old.next({ data: { content: [{ id: 'old-lot' }] } });
    expect(component.recentLots()).toEqual([]);
    expect(component.lotsLoading()).toBeFalse();
  });
  it('distinguishes an unavailable lot list from an empty one and retries', () => {
    svc.listLotsByPharmacy.and.returnValue(throwError(() => new Error('offline')));
    component.loadRecentLots();
    expect(component.lotsFailed()).toBeTrue();
    svc.listLotsByPharmacy.and.returnValue(of({ data: { content: [] } }) as any);
    component.loadRecentLots();
    expect(component.lotsFailed()).toBeFalse();
    expect(component.recentLots()).toEqual([]);
  });

  beforeEach(async () => {
    svc = jasmine.createSpyObj('PharmacyService', [
      'listStores',
      'listInventoryByPharmacy',
      'listLotsByInventoryItem',
      'listLotsByPharmacy',
      'listWitnessCandidates',
      'receiveStock',
    ]);
    toast = jasmine.createSpyObj('ToastService', ['success', 'error']);
    svc.listStores.and.returnValue(of({ content: [{ id: 'ph-1', name: 'Main' }] } as any));
    svc.listInventoryByPharmacy.and.returnValue(of({ data: { content: items } } as any));
    svc.listLotsByInventoryItem.and.returnValue(of({ data: { content: [] } } as any));
    svc.listLotsByPharmacy.and.returnValue(of({ data: { content: [] } } as any));
    svc.listWitnessCandidates.and.returnValue(
      of({ data: [{ userId: 'user-2', displayName: 'Pharmacist B' }] } as any),
    );
    svc.receiveStock.and.returnValue(of({ data: { id: 'lot-new' } } as any));

    await TestBed.configureTestingModule({
      imports: [GoodsReceiptComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        { provide: PharmacyService, useValue: svc },
        { provide: ToastService, useValue: toast },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(GoodsReceiptComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  });

  it('D3650 renders received and remaining counts with the shared French plural rules', () => {
    const translate = TestBed.inject(TranslateService);
    translate.use('fr').subscribe();
    component.recentLots.set([
      {
        id: 'plural',
        inventoryItemId: 'inv-pack',
        lotNumber: 'CDX-PLURAL',
        initialQuantity: 24,
        remainingQuantity: 2,
      },
      {
        id: 'singular',
        inventoryItemId: 'inv-pack',
        lotNumber: 'CDX-SINGULAR',
        initialQuantity: 1,
        remainingQuantity: 0,
      },
    ] as any);
    fixture.detectChanges();
    const rows = Array.from(fixture.nativeElement.querySelectorAll('tbody tr')) as HTMLElement[];
    const plural = rows.find((row) => row.textContent?.includes('CDX-PLURAL'))!;
    const singular = rows.find((row) => row.textContent?.includes('CDX-SINGULAR'))!;
    expect(plural.textContent).toContain('24 comprimés');
    expect(plural.textContent).toContain('2 comprimés');
    expect(singular.textContent).toContain('1 comprimé');
    expect(singular.textContent).toContain('0 comprimé');
  });

  it('does not open a receipt form when the hospital denies stock writes', () => {
    spyOn(TestBed.inject(ActingCapabilitiesService), 'canWrite').and.returnValue(false);
    component.openReceiveForm();
    fixture.detectChanges();
    expect(component.showForm()).toBeFalse();
    expect(fixture.nativeElement.querySelector('.receive-card')).toBeNull();
  });

  function fillForm(itemId: string): void {
    component.openReceiveForm();
    component.selectedInventoryItemId = itemId;
    component.form.lotNumber = 'QA-MOR-1';
    component.form.expiryDate = '2099-03-31';
    component.form.initialQuantity = 10;
    fixture.detectChanges();
  }

  it('warns without blocking receipt of a medicine with no sale price', () => {
    fillForm('inv-par');
    const warning = () =>
      fixture.nativeElement.querySelector('[data-testid="receipt-no-sale-price"]');
    expect(warning()).not.toBeNull();
    component.inventoryItems.update((rows) => rows.map((row) => ({ ...row, freeOfCharge: true })));
    fixture.detectChanges();
    expect(warning()).toBeNull();
    component.inventoryItems.update((rows) =>
      rows.map((row) => ({ ...row, freeOfCharge: false, unitPrice: 0 })),
    );
    fixture.detectChanges();
    expect(warning()).not.toBeNull();
    component.submitForm();
    expect(svc.receiveStock).toHaveBeenCalled();
  });

  it('QA D655: a controlled item shows the witness picker and is not received without one', () => {
    fillForm('inv-mor');
    const el: HTMLElement = fixture.nativeElement;
    const picker = el.querySelector<HTMLSelectElement>('#grWitness');
    expect(picker).not.toBeNull();
    expect(picker!.textContent).toContain('Pharmacist B');

    component.submitForm();
    expect(svc.receiveStock).not.toHaveBeenCalled();
    expect(toast.error).toHaveBeenCalledWith('PHARMACY.WITNESS_REQUIRED');

    component.form.witnessedBy = 'user-2';
    component.submitForm();
    expect(svc.receiveStock.calls.mostRecent().args[0].witnessedBy).toBe('user-2');
  });

  it('QA D655: an ordinary item has no witness picker and sends no witness', () => {
    fillForm('inv-par');
    expect(fixture.nativeElement.querySelector('#grWitness')).toBeNull();

    component.form.witnessedBy = 'user-2';
    component.submitForm();
    expect(svc.receiveStock.calls.mostRecent().args[0].witnessedBy).toBeUndefined();
  });

  it('QA D3401: an item with a pack size is received in packs or units, said, and inPacks is sent', () => {
    fillForm('inv-pack');
    const el: HTMLElement = fixture.nativeElement;
    expect(el.querySelector('#grQtyIn')).not.toBeNull();
    expect(el.querySelector('[data-testid="gr-qty-unit"]')).toBeNull();

    component.submitForm();
    expect(svc.receiveStock).not.toHaveBeenCalled();
    expect(toast.error).toHaveBeenCalledWith('PHARMACY.RECEIVED_IN_REQUIRED');

    component.receivedIn = 'PACKS';
    component.form.initialQuantity = 50;
    fixture.detectChanges();
    expect(component.receivedUnits()).toBe(500);
    expect(el.querySelector('[data-testid="gr-qty-unit"]')?.textContent).toContain('plaquette');
    component.submitForm();
    expect(svc.receiveStock.calls.mostRecent().args[0]).toEqual(
      jasmine.objectContaining({ initialQuantity: 50, inPacks: true }),
    );

    fillForm('inv-pack');
    component.receivedIn = 'UNITS';
    fixture.detectChanges();
    expect(el.querySelector('[data-testid="gr-qty-unit"]')?.textContent).toContain('comprimé');
    component.submitForm();
    expect(svc.receiveStock.calls.mostRecent().args[0].inPacks).toBeFalse();
  });

  it('QA D3401: an item without a pack size asks nothing and sends units', () => {
    fillForm('inv-par');
    expect(fixture.nativeElement.querySelector('#grQtyIn')).toBeNull();
    component.submitForm();
    expect(svc.receiveStock.calls.mostRecent().args[0].inPacks).toBeFalse();
  });

  it('QA D778: a negative unit cost is not sent', () => {
    fillForm('inv-par');
    component.form.unitCost = -10;
    component.submitForm();
    expect(svc.receiveStock).not.toHaveBeenCalled();
    expect(toast.error).toHaveBeenCalledWith('PHARMACY.UNIT_COST_NEGATIVE');
  });

  it('r100 review: a valid expiry replaced by an impossible date is not received with the old one', async () => {
    fillForm('inv-par');
    await fixture.whenStable();
    const expiry = fixture.nativeElement.querySelector('#grExpiry') as HTMLInputElement;
    const type = async (text: string) => {
      expiry.value = text;
      expiry.dispatchEvent(new Event('input'));
      fixture.detectChanges();
      await fixture.whenStable();
    };
    await type('31/12/2027');
    expect(component.form.expiryDate).toBe('2027-12-31');
    await type('31/02/2027');
    // The model keeps the last valid day, so a submit that read it would send 2027-12-31.
    expect(component.form.expiryDate).toBe('2027-12-31');
    const submit = fixture.nativeElement.querySelector(
      'button[type="submit"]',
    ) as HTMLButtonElement;
    submit.click();
    fixture.detectChanges();
    expect(svc.receiveStock).not.toHaveBeenCalled();
    expect(expiry.getAttribute('aria-invalid')).toBe('true');
    expect(fixture.nativeElement.querySelector('.invalid-field-msg')).not.toBeNull();
    // Fixing the date lets it through.
    await type('30/11/2027');
    submit.click();
    expect(svc.receiveStock).toHaveBeenCalledTimes(1);
    expect(svc.receiveStock.calls.mostRecent().args[0].expiryDate).toBe('2027-11-30');
  });

  it('QA D1233: recent lots are the newest received across every item, in one sorted read', () => {
    const newest = { id: 'lot-03c', lotNumber: 'LOT-A-R24-03c', receivedDate: '2026-11-02' };
    svc.listLotsByPharmacy.and.returnValue(of({ data: { content: [newest] } } as any));
    svc.listLotsByInventoryItem.calls.reset();
    component.selectedPharmacyId = 'ph-1';
    component.onPharmacyChange();

    expect(svc.listLotsByPharmacy).toHaveBeenCalledWith('ph-1', 0, 20, [
      'receivedDate,desc',
      'createdAt,desc',
    ]);
    expect(svc.listLotsByInventoryItem).not.toHaveBeenCalled();
    expect(component.recentLots().map((l) => l.id)).toEqual(['lot-03c']);
  });
});
