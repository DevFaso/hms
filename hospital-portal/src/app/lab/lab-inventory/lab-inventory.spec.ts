import { formatDate } from '@angular/common';
import { TestBed, ComponentFixture } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting, HttpTestingController } from '@angular/common/http/testing';
import { provideRouter } from '@angular/router';
import { LabInventoryComponent } from './lab-inventory';
import { AuthService } from '../../auth/auth.service';
import { LabInventoryItemResponse } from '../../services/lab-instrument.service';
import { PagedResponse } from '../../services/staff.service';
import { ConfirmService } from '../../shared/confirm-dialog/confirm.service';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

function mockItem(overrides: Partial<LabInventoryItemResponse> = {}): LabInventoryItemResponse {
  return {
    id: 'item-1',
    name: 'Test Tubes',
    itemCode: 'TT-001',
    category: 'Consumables',
    hospitalId: 'h-1',
    hospitalName: 'Test Hospital',
    quantity: 500,
    unit: 'pcs',
    reorderThreshold: 100,
    supplier: 'MedSupply Co.',
    lotNumber: 'LOT-2025-A',
    expirationDate: '2026-06-01',
    lowStock: false,
    expired: false,
    createdAt: '2025-01-01T00:00:00Z',
    ...overrides,
  };
}

const PAGED: PagedResponse<LabInventoryItemResponse> = {
  content: [
    mockItem(),
    mockItem({
      id: 'item-2',
      name: 'Reagent X',
      itemCode: 'RX-001',
      category: 'Reagents',
      quantity: 5,
      reorderThreshold: 10,
      lowStock: true,
    }),
    mockItem({
      id: 'item-3',
      name: 'Expired Reagent',
      itemCode: 'ER-001',
      expired: true,
      expirationDate: '2024-01-01',
    }),
  ],
  totalElements: 3,
  totalPages: 1,
  number: 0,
  size: 20,
};

describe('LabInventoryComponent', () => {
  let fixture: ComponentFixture<LabInventoryComponent>;
  let component: LabInventoryComponent;
  let httpMock: HttpTestingController;
  let authSpy: jasmine.SpyObj<AuthService>;

  beforeEach(() => {
    authSpy = jasmine.createSpyObj('AuthService', ['getRoles', 'getHospitalId']);
    authSpy.getRoles.and.returnValue(['ROLE_LAB_DIRECTOR']);
    authSpy.getHospitalId.and.returnValue('h-1');

    TestBed.configureTestingModule({
      imports: [LabInventoryComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: AuthService, useValue: authSpy },
      ],
    });

    fixture = TestBed.createComponent(LabInventoryComponent);
    component = fixture.componentInstance;
    httpMock = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    httpMock.verify();
  });

  function flushItems(data: PagedResponse<LabInventoryItemResponse> = PAGED): void {
    const req = httpMock.expectOne((r) => r.url.includes('/lab/inventory/hospital/h-1'));
    expect(req.request.method).toBe('GET');
    req.flush(data);
  }

  it('r101 follow-up: a search or a page never reads while the lot form shows a day the field refuses; a re-read after a change still does', () => {
    fixture.detectChanges();
    flushItems();
    component.openCreate();
    fixture.detectChanges();
    const input = (fixture.nativeElement as HTMLElement).querySelector<HTMLInputElement>(
      'input[name="expirationDate"]',
    )!;
    const type = (input: HTMLInputElement, text: string) => {
      input.value = text;
      input.dispatchEvent(new Event('input'));
      fixture.detectChanges();
    };
    type(input, '31/02/2026');
    component.loadItems();
    httpMock.expectNone((r) => r.url.includes('/lab/inventory/hospital/h-1'));
    // Review of #1674: a refused search or page changes neither the applied search nor the page.
    component.searchText = 'pipette';
    component.search();
    expect(component.activeSearch()).toBe('');
    component.totalPages.set(3);
    component.goToPage(1);
    expect(component.pageIndex()).toBe(0);
    httpMock.expectNone((r) => r.url.includes('/lab/inventory/hospital/h-1'));
    expect(input.getAttribute('aria-invalid')).toBe('true');
    component.reloadItemsAfterChange();
    flushItems();
    type(input, '01/02/2026');
    component.loadItems();
    flushItems();
  });

  it('r94: a laboratory reader gets an explanation and no inventory-write invitation', () => {
    authSpy.getRoles.and.returnValue(['ROLE_LAB_SCIENTIST']);
    fixture = TestBed.createComponent(LabInventoryComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
    flushItems();
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('.page-subtitle')?.textContent).toContain(
      'LAB_INVENTORY.READER_SUBTITLE',
    );
    expect(host.querySelector('.header-right .btn-primary')).toBeNull();
    expect(component.canManage()).toBeFalse();
  });

  it('should create the component', () => {
    expect(component).toBeTruthy();
    fixture.detectChanges();
    flushItems();
  });

  it('should load inventory items on init', () => {
    fixture.detectChanges();
    flushItems();

    expect(component.loading()).toBeFalse();
    expect(component.items().length).toBe(3);
    expect(component.totalElements()).toBe(3);
  });

  it('distinguishes empty stock from low stock and displays the reorder threshold', () => {
    fixture.detectChanges();
    flushItems({
      ...PAGED,
      content: [mockItem({ name: 'Reagent', quantity: 0, reorderThreshold: 10, lowStock: true })],
    });
    fixture.detectChanges();
    const row = (fixture.nativeElement as HTMLElement).querySelector('tbody tr') as HTMLElement;
    expect(row.textContent).toContain('PHARMACY.OUT_OF_STOCK');
    expect(row.textContent).not.toContain('LAB_INVENTORY.LOW_STOCK');
    expect(row.querySelectorAll('td')[4].textContent).toContain('10');
  });

  it('D4154: a lot expiring within the window shows an expires-soon state', () => {
    fixture.detectChanges();
    const soon = new Date();
    soon.setDate(soon.getDate() + 13);
    const iso = `${soon.getFullYear()}-${String(soon.getMonth() + 1).padStart(2, '0')}-${String(soon.getDate()).padStart(2, '0')}`;
    flushItems({
      ...PAGED,
      content: [
        mockItem({ name: 'Soon', expirationDate: iso }),
        mockItem({ id: 'x', name: 'Far' }),
      ],
    });
    fixture.detectChanges();
    const rows = (fixture.nativeElement as HTMLElement).querySelectorAll('tbody tr');
    expect(rows[0].textContent).toContain('LAB_INVENTORY.EXPIRING_SOON');
    expect(rows[1].textContent).not.toContain('LAB_INVENTORY.EXPIRING_SOON');
  });

  it('pluralizes counted units while leaving measured units unchanged', () => {
    fixture.detectChanges();
    flushItems({
      ...PAGED,
      content: [
        mockItem({ id: 'vial', name: 'Reagent', quantity: 4, unit: 'flacon' }),
        mockItem({ id: 'weight', name: 'Powder', quantity: 4, unit: 'mg' }),
      ],
    });
    fixture.detectChanges();
    const rows = (fixture.nativeElement as HTMLElement).querySelectorAll('tbody tr');
    expect(rows[0].textContent).toContain('4 flacons');
    expect(rows[1].textContent).toContain('4 mg');
    expect(rows[1].textContent).not.toContain('4 mgs');
  });

  it('searches across inventory pages and retains the search on navigation', () => {
    fixture.detectChanges();
    flushItems();
    component.searchText = ' reagent ';
    component.search();
    let req = httpMock.expectOne((r) => r.url.includes('/lab/inventory/hospital/h-1'));
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual({ query: 'reagent' });
    expect(req.request.urlWithParams).not.toContain('reagent');
    expect(req.request.params.get('page')).toBe('0');
    req.flush({ ...PAGED, totalPages: 2 });
    component.goToPage(1);
    req = httpMock.expectOne((r) => r.url.includes('/lab/inventory/hospital/h-1'));
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual({ query: 'reagent' });
    expect(req.request.urlWithParams).not.toContain('reagent');
    expect(req.request.params.get('page')).toBe('1');
    req.flush({ ...PAGED, number: 1, totalPages: 2 });
  });

  it('searches with Enter and clears the filter with an empty search', () => {
    fixture.detectChanges();
    flushItems();
    const host = fixture.nativeElement as HTMLElement;
    const input = host.querySelector<HTMLInputElement>('#lab-inventory-search')!;
    input.value = 'reagent';
    input.dispatchEvent(new Event('input'));
    input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter' }));
    let req = httpMock.expectOne((r) => r.url.includes('/lab/inventory/hospital/h-1'));
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual({ query: 'reagent' });
    expect(req.request.urlWithParams).not.toContain('reagent');
    req.flush(PAGED);
    fixture.detectChanges();
    input.value = '';
    input.dispatchEvent(new Event('input'));
    host.querySelector<HTMLButtonElement>('[role="search"] button')!.click();
    req = httpMock.expectOne((r) => r.url.includes('/lab/inventory/hospital/h-1'));
    expect(req.request.method).toBe('GET');
    expect(req.request.params.has('search')).toBeFalse();
    req.flush(PAGED);
  });

  it("shows expiration dates in the reader's order, with the year", () => {
    fixture.detectChanges();
    flushItems({ ...PAGED, content: [mockItem({ expirationDate: '2025-03-15' })] });
    fixture.detectChanges();
    expect((fixture.nativeElement as HTMLElement).querySelector('tbody tr')!.textContent).toContain(
      formatDate('2025-03-15', 'mediumDate', 'en-US'),
    );
  });

  it('should show loading state initially', () => {
    fixture.detectChanges();
    expect(component.loading()).toBeTrue();
    flushItems();
  });

  it('should handle load error', () => {
    fixture.detectChanges();
    const req = httpMock.expectOne((r) => r.url.includes('/lab/inventory/hospital/h-1'));
    req.error(new ProgressEvent('error'));

    expect(component.loading()).toBeFalse();
    expect(component.error()).toBeTruthy();
    expect(component.items().length).toBe(0);
  });

  it('should set error if no hospital context', () => {
    authSpy.getHospitalId.and.returnValue(null);
    component.loadItems();

    expect(component.error()).toBeTruthy();
    expect(component.loading()).toBeFalse();
  });

  it('should allow management for lab director role', () => {
    expect(component.canManage()).toBeTrue();
    fixture.detectChanges();
    flushItems();
  });

  it('should allow management for hospital admin role', () => {
    authSpy.getRoles.and.returnValue(['ROLE_HOSPITAL_ADMIN']);
    fixture = TestBed.createComponent(LabInventoryComponent);
    component = fixture.componentInstance;

    expect(component.canManage()).toBeTrue();
    fixture.detectChanges();
    const req = httpMock.expectOne((r) => r.url.includes('/lab/inventory/hospital/h-1'));
    req.flush(PAGED);
  });

  it('should not allow management for lab technician role', () => {
    authSpy.getRoles.and.returnValue(['ROLE_LAB_TECHNICIAN']);
    fixture = TestBed.createComponent(LabInventoryComponent);
    component = fixture.componentInstance;

    expect(component.canManage()).toBeFalse();
    fixture.detectChanges();
    const req = httpMock.expectOne((r) => r.url.includes('/lab/inventory/hospital/h-1'));
    req.flush(PAGED);
  });

  it('should open create form', () => {
    fixture.detectChanges();
    flushItems();

    component.openCreate();

    expect(component.showForm()).toBeTrue();
    expect(component.editingId()).toBeNull();
    expect(component.form.name).toBe('');
    expect(component.form.quantity).toBe(0);
  });

  it('should open edit form with item data', () => {
    fixture.detectChanges();
    flushItems();

    const item = component.items()[0];
    component.openEdit(item);

    expect(component.showForm()).toBeTrue();
    expect(component.editingId()).toBe('item-1');
    expect(component.form.name).toBe('Test Tubes');
    expect(component.form.itemCode).toBe('TT-001');
    expect(component.form.quantity).toBe(500);
  });

  it('should cancel form', () => {
    fixture.detectChanges();
    flushItems();

    component.openCreate();
    component.form.name = 'Draft Item';
    component.cancelForm();

    expect(component.showForm()).toBeFalse();
    expect(component.editingId()).toBeNull();
    expect(component.form.name).toBe('');
  });

  // QA D1193 (round 22): an empty "Créer" posted and showed the server's raw
  // "ne doit pas être vide" (instruments) or a generic toast (inventory).
  it('QA D1193: an empty "Créer" sends nothing and names the missing fields', () => {
    fixture.detectChanges();
    flushItems();
    component.openCreate();
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    host.querySelector<HTMLButtonElement>('button[type="submit"]')!.click();
    fixture.detectChanges();
    httpMock.expectNone((r) => r.url.includes('/lab/inventory') && r.method === 'POST');
    const reason = host.querySelector('[data-testid="submit-guard-reason"]')?.textContent ?? '';
    expect(reason).toContain('COMMON.MISSING_REQUIRED_FIELDS');
    host
      .querySelectorAll('input[required]')
      .forEach((f) => expect(f.getAttribute('aria-invalid')).toBe('true'));
  });

  it('should save new inventory item', () => {
    fixture.detectChanges();
    flushItems();

    component.openCreate();
    component.form.name = 'New Reagent';
    component.form.itemCode = 'NR-001';
    component.form.quantity = 100;
    component.form.reorderThreshold = 20;
    component.save();

    const req = httpMock.expectOne(
      (r) => r.url.includes('/lab/inventory/hospital/h-1') && r.method === 'POST',
    );
    expect(req.request.body.name).toBe('New Reagent');
    expect(req.request.body.quantity).toBe(100);
    req.flush(mockItem({ id: 'item-new', name: 'New Reagent', itemCode: 'NR-001' }));

    expect(component.showForm()).toBeFalse();
    expect(component.saving()).toBeFalse();

    // Reload triggered
    flushItems();
  });

  it('should save updated inventory item', () => {
    fixture.detectChanges();
    flushItems();

    const item = component.items()[0];
    component.openEdit(item);
    component.form.quantity = 800;
    component.save();

    const req = httpMock.expectOne(
      (r) => r.url.includes('/lab/inventory/item-1') && r.method === 'PUT',
    );
    expect(req.request.body.quantity).toBe(800);
    req.flush(mockItem({ quantity: 800 }));

    expect(component.showForm()).toBeFalse();
    flushItems();
  });

  // QA D4146 (r81, r82): a second lot of the same reagent could not be recorded.
  it('r100 review: a lot Save is refused while its expiry shows an impossible date', async () => {
    fixture.detectChanges();
    flushItems({
      ...PAGED,
      content: [
        mockItem({
          lots: [{ id: 'l-1', lotNumber: 'LOT-01', quantity: 3, expirationDate: '2026-12-20' }],
        }),
      ],
    });
    fixture.detectChanges();
    component.openEdit(component.items()[0]);
    fixture.detectChanges();
    await fixture.whenStable();
    const host = fixture.nativeElement as HTMLElement;
    const row = host.querySelector('[data-testid="inventory-lot-row-l-1"]') as HTMLElement;
    const expiry = row.querySelector('input[data-date-field]') as HTMLInputElement;
    expiry.value = '31/02/2027';
    expiry.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    const save = Array.from(row.querySelectorAll('button')).find((b) =>
      b.textContent?.includes('COMMON.SAVE'),
    ) as HTMLButtonElement;
    save.click();
    httpMock.expectNone((r) => r.method === 'PUT' && r.url.includes('/lots/'));
    expect(expiry.getAttribute('aria-invalid')).toBe('true');
    // The lot is still on the old expiry, and a valid day lets the save through.
    expiry.value = '31/03/2027';
    expiry.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    save.click();
    const put = httpMock.expectOne((r) => r.method === 'PUT' && r.url.includes('/lots/'));
    expect(put.request.body.expirationDate).toBe('2027-03-31');
    put.flush(mockItem());
    flushItems();
  });

  it('r100 review: an unfinished new-lot expiry blocks adding it, not the existing lots', async () => {
    fixture.detectChanges();
    flushItems({
      ...PAGED,
      content: [
        mockItem({
          lots: [{ id: 'l-1', lotNumber: 'LOT-01', quantity: 3, expirationDate: '2026-12-20' }],
        }),
      ],
    });
    fixture.detectChanges();
    component.openEdit(component.items()[0]);
    fixture.detectChanges();
    await fixture.whenStable();
    const host = fixture.nativeElement as HTMLElement;
    const fresh = host.querySelector('[data-testid="inventory-lot-new"]') as HTMLElement;
    const draft = fresh.querySelector('input[data-date-field]') as HTMLInputElement;
    draft.value = '31/0';
    draft.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    const row = host.querySelector('[data-testid="inventory-lot-row-l-1"]') as HTMLElement;
    const buttons = Array.from(row.querySelectorAll('button'));
    // Adding the new lot is refused while its own expiry is unfinished ...
    (fresh.querySelector('button') as HTMLButtonElement).click();
    httpMock.expectNone((r) => r.method === 'POST' && r.url.endsWith('/lots'));
    expect(draft.getAttribute('aria-invalid')).toBe('true');
    // ... but the existing lot is a separate action and still saves and removes.
    buttons[0].click();
    httpMock.expectOne((r) => r.method === 'PUT' && r.url.includes('/lots/l-1')).flush(mockItem());
    const remove = spyOn(component, 'removeLot').and.resolveTo();
    buttons[1].click();
    expect(remove).toHaveBeenCalledTimes(1);
    flushItems();
  });

  it('QA D4146 — lists the other lots and adds a lot to the item being edited', () => {
    fixture.detectChanges();
    flushItems({
      ...PAGED,
      content: [
        mockItem({
          lotNumber: 'LOT-01',
          lots: [
            { id: 'l-1', lotNumber: 'LOT-01', quantity: 3, expirationDate: '2026-12-20' },
            { id: 'l-2', lotNumber: 'LOT-02', quantity: 10, expirationDate: '2027-06-30' },
          ],
        }),
      ],
    });
    fixture.detectChanges();
    expect(
      (fixture.nativeElement as HTMLElement).querySelector('[data-testid="inventory-more-lots"]')
        ?.textContent,
    ).toContain('LAB_INVENTORY.MORE_LOTS_ONE');

    component.openEdit(component.items()[0]);
    expect(component.hasLots()).toBeTrue();
    component.newLot = { lotNumber: 'LOT-03', expirationDate: '2027-09-30', quantity: 5 };
    component.addLot();

    const req = httpMock.expectOne(
      (r) => r.url.endsWith('/lab/inventory/item-1/lots') && r.method === 'POST',
    );
    expect(req.request.body.lotNumber).toBe('LOT-03');
    req.flush(
      mockItem({
        quantity: 18,
        lots: [
          { id: 'l-1', lotNumber: 'LOT-01', quantity: 3 },
          { id: 'l-2', lotNumber: 'LOT-02', quantity: 10 },
          { id: 'l-3', lotNumber: 'LOT-03', quantity: 5 },
        ],
      }),
    );
    expect(component.editingLots().length).toBe(3);
    expect(component.form.quantity).toBe(18);
    flushItems();
  });

  it('QA D4146 — changes and removes a lot, and names a refused lot field', async () => {
    fixture.detectChanges();
    flushItems({
      ...PAGED,
      content: [mockItem({ lots: [{ id: 'l-1', lotNumber: 'LOT-01', quantity: 3 }] })],
    });
    component.openEdit(component.items()[0]);
    const lot = component.editingLots()[0];
    lot.quantity = 7;
    component.saveLot(lot);
    const put = httpMock.expectOne(
      (r) => r.url.endsWith('/lab/inventory/item-1/lots/l-1') && r.method === 'PUT',
    );
    expect(put.request.body.quantity).toBe(7);
    put.flush(mockItem({ quantity: 7, lots: [{ id: 'l-1', lotNumber: 'LOT-01', quantity: 7 }] }));
    flushItems();
    expect(component.form.quantity).toBe(7);

    spyOn(TestBed.inject(ConfirmService), 'ask').and.resolveTo(true);
    await component.removeLot(component.editingLots()[0]);
    const del = httpMock.expectOne(
      (r) => r.url.endsWith('/lab/inventory/item-1/lots/l-1') && r.method === 'DELETE',
    );
    del.flush(mockItem({ quantity: 0, lots: [] }));
    flushItems();
    expect(component.editingLots().length).toBe(0);

    component.newLot = { lotNumber: '', quantity: 1 };
    component.addLot();
    httpMock
      .expectOne((r) => r.url.endsWith('/lab/inventory/item-1/lots') && r.method === 'POST')
      .flush(
        { fieldErrors: { lotNumber: 'Saisissez le numéro de lot.' } },
        { status: 400, statusText: 'Bad Request' },
      );
    expect(component.lotBusy()).toBeFalse();
  });

  it('should handle save error', () => {
    fixture.detectChanges();
    flushItems();

    component.openCreate();
    component.form.name = 'Fail';
    component.form.itemCode = 'FAIL-001';
    component.save();

    const req = httpMock.expectOne((r) => r.method === 'POST');
    req.error(new ProgressEvent('error'));

    expect(component.saving()).toBeFalse();
  });

  it('should deactivate inventory item', async () => {
    fixture.detectChanges();
    flushItems();

    spyOn(TestBed.inject(ConfirmService), 'ask').and.resolveTo(true);

    const item = component.items()[0];
    await component.deactivate(item);

    const req = httpMock.expectOne(
      (r) => r.url.includes('/lab/inventory/item-1') && r.method === 'DELETE',
    );
    req.flush(null);

    // Reload triggered
    flushItems();
  });

  it('should not deactivate if user cancels confirm', async () => {
    fixture.detectChanges();
    flushItems();

    spyOn(TestBed.inject(ConfirmService), 'ask').and.resolveTo(false);

    const item = component.items()[0];
    await component.deactivate(item);

    // No HTTP request should fire
  });

  it('should handle deactivate error', async () => {
    fixture.detectChanges();
    flushItems();

    spyOn(TestBed.inject(ConfirmService), 'ask').and.resolveTo(true);

    const item = component.items()[0];
    await component.deactivate(item);

    const req = httpMock.expectOne((r) => r.method === 'DELETE');
    req.error(new ProgressEvent('error'));

    // Component stays operational
    expect(component.items().length).toBe(3);
  });

  it('should not save when no hospitalId', () => {
    fixture.detectChanges();
    flushItems();

    authSpy.getHospitalId.and.returnValue(null);
    component.openCreate();
    component.save();

    // No HTTP request
    expect(component.saving()).toBeFalse();
  });

  it('should refresh on reload', () => {
    fixture.detectChanges();
    flushItems();

    component.loadItems();
    flushItems();

    expect(component.items().length).toBe(3);
  });
});
