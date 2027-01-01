import { countUnit } from '../shared/pipes/count-unit.pipe';
import { AuthService } from '../auth/auth.service';
import { TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { Observable, of, NEVER, throwError } from 'rxjs';
import { StockAdjustmentComponent } from './stock-adjustment';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { RoleContextService } from '../core/role-context.service';
import { PharmacyService } from '../services/pharmacy.service';
import { PharmacyMoneyService } from '../services/pharmacy-money.service';
import { ToastService } from '../core/toast.service';
import { expectEmptySubmitRefusal } from '../testing/form-refusal-behaviour';
import { TranslateTestingModule } from '../testing/translate-testing.module';

type LotsPage =
  ReturnType<PharmacyService['listLotsByInventoryItem']> extends Observable<infer T> ? T : never;
type PharmaciesPage =
  ReturnType<PharmacyService['listStores']> extends Observable<infer T> ? T : never;

describe('StockAdjustmentComponent (D82 / D108)', () => {
  let svc: jasmine.SpyObj<PharmacyService>;
  let toast: jasmine.SpyObj<ToastService>;
  /** Whether the signed-in user is a pharmacist (the closed-circuit sign-off is theirs alone). */
  let pharmacist = false;
  /** The role the user acts in (R1754-03: an administrator alone returns no patient fill). */
  let actingRole = 'ROLE_PHARMACIST';
  afterEach(() => {
    pharmacist = false;
    actingRole = 'ROLE_PHARMACIST';
  });

  function create(): StockAdjustmentComponent {
    svc = jasmine.createSpyObj<PharmacyService>('PharmacyService', [
      'listStores',
      'listInventoryByPharmacy',
      'listTransactionsByPharmacy',
      'listTransactionsByType',
      'listLotsByInventoryItem',
      'recordTransaction',
      'receiveStock',
      'listWitnessCandidates',
      'listAdjustmentSecondPersons',
      'confirmAdjustmentSecondPerson',
      'listReturnableDispenses',
      'listReturnableTransfers',
      'listQuarantine',
      'destroyQuarantined',
    ]);
    svc.listReturnableDispenses.and.returnValue(of({ data: [] }) as never);
    svc.listReturnableTransfers.and.returnValue(of({ data: [] }) as never);
    svc.listQuarantine.and.returnValue(of({ data: [] }) as never);
    // QA R117-D-13: nobody else holds a stock role unless a test says so.
    svc.listAdjustmentSecondPersons.and.returnValue(of({ data: [] }) as never);
    svc.listWitnessCandidates.and.returnValue(
      of({ data: [{ userId: 'u-2', displayName: 'Awa Traore' }] } as unknown as ReturnType<
        PharmacyService['listWitnessCandidates']
      > extends Observable<infer T>
        ? T
        : never),
    );
    svc.listStores.and.returnValue(of({ content: [] } as unknown as PharmaciesPage));
    svc.listLotsByInventoryItem.and.returnValue(
      of({
        data: { content: [{ id: 'lot-1', lotNumber: 'L1', remainingQuantity: 50 }] },
      } as unknown as LotsPage),
    );
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error', 'info']);
    TestBed.configureTestingModule({
      imports: [StockAdjustmentComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        { provide: PharmacyService, useValue: svc },
        { provide: ToastService, useValue: toast },
        { provide: AuthService, useValue: { hasAnyRole: () => pharmacist } },
        {
          provide: RoleContextService,
          useValue: { hasAnyActiveRole: (roles: string[]) => roles.includes(actingRole) },
        },
      ],
    });
    return TestBed.createComponent(StockAdjustmentComponent).componentInstance;
  }

  it('review of #1831: with the pharmacies unread the ledger was never asked: no « 0 movement », no « no transaction »', () => {
    create();
    svc.listStores.and.returnValue(throwError(() => ({ status: 504 })) as never);
    const fixture = TestBed.createComponent(StockAdjustmentComponent);
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    const shown = (id: string) => el.querySelector(`[data-testid="${id}"]`);
    expect(svc.listTransactionsByPharmacy).not.toHaveBeenCalled();
    expect(shown('pharmacies-load-failed')).not.toBeNull();
    expect(shown('ledger-count')?.textContent?.trim()).toBe('—');
    expect(shown('ledger-empty')).toBeNull();
    expect(shown('ledger-no-match')).toBeNull();

    // The pharmacies read again, the ledger answers with nothing: now « none » is the truth.
    svc.listStores.and.returnValue(of({ content: [{ id: 'p-1', name: 'Pharmacie' }] }) as never);
    svc.listInventoryByPharmacy.and.returnValue(of({ data: { content: [] } }) as never);
    svc.listTransactionsByPharmacy.and.returnValue(of({ data: { content: [] } }) as never);
    shown('pharmacies-load-failed')!.querySelector('button')!.click();
    fixture.detectChanges();
    expect(shown('ledger-count')?.textContent?.trim()).toBe('0');
    expect(shown('ledger-empty')).not.toBeNull();
  });

  it('QA r117: a ledger that could not be read says so with « Réessayer », never « no transaction » nor « 0 movement »', () => {
    create();
    svc.listStores.and.returnValue(of({ content: [{ id: 'p-1', name: 'Pharmacie' }] }) as never);
    svc.listInventoryByPharmacy.and.returnValue(of({ data: { content: [] } }) as never);
    svc.listTransactionsByPharmacy.and.returnValue(throwError(() => ({ status: 504 })) as never);
    const fixture = TestBed.createComponent(StockAdjustmentComponent);
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    const shown = (id: string) => el.querySelector(`[data-testid="${id}"]`);
    expect(shown('ledger-load-failed')).not.toBeNull();
    expect(shown('ledger-empty')).toBeNull();
    expect(shown('ledger-no-match')).toBeNull();
    expect(shown('ledger-count')?.textContent?.trim()).toBe('—');

    svc.listTransactionsByPharmacy.and.returnValue(
      of({
        data: {
          content: [
            {
              id: 't-1',
              inventoryItemId: 'i-9',
              transactionType: 'ADJUSTMENT',
              quantity: -2,
              createdAt: '2026-11-10T09:00:00',
            },
          ],
        },
      }) as never,
    );
    shown('ledger-load-failed')!.querySelector('button')!.click();
    fixture.detectChanges();
    expect(shown('ledger-load-failed')).toBeNull();
    expect(el.querySelectorAll('[data-testid="ledger-row"]').length).toBe(1);
    expect(shown('ledger-count')?.textContent?.trim()).toBe('1');

    // A refresh that fails keeps the rows, marked as possibly out of date.
    svc.listTransactionsByPharmacy.and.returnValue(throwError(() => ({ status: 504 })) as never);
    fixture.componentInstance.loadTransactions();
    fixture.detectChanges();
    expect(shown('ledger-load-failed')).not.toBeNull();
    expect(el.querySelectorAll('[data-testid="ledger-row"]').length).toBe(1);

    // An answer with nothing is the empty state.
    svc.listTransactionsByPharmacy.and.returnValue(of({ data: { content: [] } }) as never);
    fixture.componentInstance.loadTransactions();
    fixture.detectChanges();
    expect(shown('ledger-load-failed')).toBeNull();
    expect(shown('ledger-empty')).not.toBeNull();
  });

  it('QA r117: pharmacies and witnesses that could not be read say so, with a retry', () => {
    create();
    svc.listStores.and.returnValue(throwError(() => ({ status: 504 })) as never);
    const fixture = TestBed.createComponent(StockAdjustmentComponent);
    fixture.detectChanges();
    const c = fixture.componentInstance;
    const el = fixture.nativeElement as HTMLElement;
    const shown = (id: string) => el.querySelector(`[data-testid="${id}"]`);
    expect(shown('pharmacies-load-failed')).not.toBeNull();
    expect(shown('no-pharmacy-hint')).toBeNull();

    svc.listStores.and.returnValue(of({ content: [] }) as never);
    shown('pharmacies-load-failed')!.querySelector('button')!.click();
    fixture.detectChanges();
    expect(shown('pharmacies-load-failed')).toBeNull();
    expect(shown('no-pharmacy-hint')).not.toBeNull();

    // Witnesses: a failed read is not « nobody can witness ».
    svc.listWitnessCandidates.and.returnValue(throwError(() => ({ status: 504 })) as never);
    c.loadWitnessCandidates();
    expect(c.witnessLoadFailed()).toBeTrue();
    svc.listWitnessCandidates.and.returnValue(of({ data: [] }) as never);
    c.loadWitnessCandidates();
    expect(c.witnessLoadFailed()).toBeFalse();
  });

  it('D3943: lists every other active store of the source hospital, including ward stores', () => {
    const c = create();
    c.selectedPharmacyId = 'source';
    const timestamps = { createdAt: '2026-11-25T00:00:00', updatedAt: '2026-11-25T00:00:00' };
    c.pharmacies.set([
      { ...timestamps, id: 'source', hospitalId: 'A', name: 'Central', active: true },
      {
        ...timestamps,
        id: 'ward',
        hospitalId: 'A',
        name: 'Ward store',
        active: true,
        pharmacyType: 'HOSPITAL_DISPENSARY',
      },
      { ...timestamps, id: 'foreign', hospitalId: 'B', name: 'Other hospital', active: true },
      { ...timestamps, id: 'closed', hospitalId: 'A', name: 'Closed', active: false },
    ]);
    expect(c.transferDestinationOptions().map((p) => p.id)).toEqual(['ward']);
    c.selectedPharmacyId = 'missing';
    expect(c.transferDestinationOptions()).toEqual([]);
  });

  it('R1754-03: offers an administrator the transfers to return, never a patient fill', () => {
    const load = () => {
      const c = create();
      c.form = { ...c.form, inventoryItemId: 'item-1' };
      c.txType.set('RETURN');
      c.loadReturnableDispenses();
      return c;
    };
    actingRole = 'ROLE_HOSPITAL_ADMIN';
    expect(load().canReturnFill()).toBeFalse();
    expect(svc.listReturnableDispenses).not.toHaveBeenCalled();
    expect(svc.listReturnableTransfers).toHaveBeenCalled();
    TestBed.resetTestingModule();
    actingRole = 'ROLE_STORE_MANAGER';
    expect(load().canReturnFill()).toBeTrue();
    expect(svc.listReturnableDispenses).toHaveBeenCalled();
  });

  it('does not offer DISPENSE as a manual stock movement', () => {
    const c = create();
    expect(c.formTransactionTypes).not.toContain('DISPENSE');
  });

  it('does not open stock changes when the hospital denies them', () => {
    const c = create();
    spyOn(TestBed.inject(ActingCapabilitiesService), 'canWrite').and.returnValue(false);
    c.openForm();
    expect(c.showForm()).toBeFalse();
    c.confirmDestroy();
    expect(svc.destroyQuarantined).not.toHaveBeenCalled();
  });

  it('QA D710: refuses to receive a lot that expires today', () => {
    const c = create();
    c.openForm();
    c.onTypeChange('RECEIPT');
    c.form.inventoryItemId = 'item-1';
    c.form.quantity = 10;
    c.receiptLotNumber = 'TODAY-1';
    const d = new Date();
    c.receiptExpiryDate = `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;

    c.submitForm();

    expect(toast.error).toHaveBeenCalledWith('PHARMACY.RECEIPT_LOT_EXPIRED');
    expect(svc.receiveStock).not.toHaveBeenCalled();
  });

  it('refuses to receive a lot that is already expired', () => {
    const c = create();
    c.openForm();
    c.onTypeChange('RECEIPT');
    c.form.inventoryItemId = 'item-1';
    c.form.quantity = 10;
    c.receiptLotNumber = 'OLD-1';
    c.receiptExpiryDate = '2000-01-01';

    c.submitForm();

    expect(toast.error).toHaveBeenCalledWith('PHARMACY.RECEIPT_LOT_EXPIRED');
    expect(svc.receiveStock).not.toHaveBeenCalled();
    expect(svc.recordTransaction).not.toHaveBeenCalled();
  });

  it('QA D143: sends a negative adjustment (a write-off) instead of refusing it', () => {
    const c = create();
    svc.recordTransaction.and.returnValue(of({}) as never);
    svc.listTransactionsByPharmacy.and.returnValue(of({}) as never);
    svc.listInventoryByPharmacy.and.returnValue(of({}) as never);
    c.openForm();
    c.onTypeChange('ADJUSTMENT');
    c.onItemChange('item-1');
    c.form.stockLotId = 'lot-1';
    c.form.quantity = -1;
    c.adjustmentReasonCode = 'CONTROLLED_DISCREPANCY';
    c.adjustmentNotes = 'count';

    c.submitForm();

    expect(toast.error).not.toHaveBeenCalled();
    expect(svc.recordTransaction).toHaveBeenCalledWith(
      jasmine.objectContaining({ transactionType: 'ADJUSTMENT', quantity: -1 }),
    );
  });

  it('QA D143: a zero adjustment and a negative receipt get their own message', () => {
    const c = create();
    c.openForm();
    c.onTypeChange('ADJUSTMENT');
    c.form.inventoryItemId = 'item-1';
    c.form.quantity = 0;
    c.submitForm();
    expect(toast.error).toHaveBeenCalledWith('PHARMACY.ADJUSTMENT_QUANTITY_NONZERO');

    c.onTypeChange('RETURN');
    c.form.quantity = -3;
    c.submitForm();
    expect(toast.error).toHaveBeenCalledWith('PHARMACY.TX_QUANTITY_POSITIVE');
    expect(svc.recordTransaction).not.toHaveBeenCalled();
  });

  it('QA D157: a controlled item needs a witness before anything is sent', () => {
    const c = create();
    c.inventoryItems.set([{ id: 'morph', controlled: true, quantityOnHand: 10 } as never]);
    c.openForm();
    c.onTypeChange('ADJUSTMENT');
    c.onItemChange('morph');
    c.form.stockLotId = 'lot-1';
    c.form.quantity = -1;
    c.adjustmentReasonCode = 'CONTROLLED_DISCREPANCY';
    c.adjustmentNotes = 'count';

    expect(c.needsWitness()).toBeTrue();
    expect(c.witnessCandidates().length).toBe(1);
    c.submitForm();

    expect(toast.error).toHaveBeenCalledWith('PHARMACY.WITNESS_REQUIRED');
    expect(svc.recordTransaction).not.toHaveBeenCalled();
  });

  describe('QA R117-D-13: a manual adjustment has a second person', () => {
    function adjusting(c: StockAdjustmentComponent): void {
      svc.recordTransaction.and.returnValue(of({}) as never);
      svc.listTransactionsByPharmacy.and.returnValue(of({}) as never);
      svc.listInventoryByPharmacy.and.returnValue(of({}) as never);
      c.inventoryItems.set([{ id: 'para', controlled: false, quantityOnHand: 10 } as never]);
      c.openForm();
      c.onTypeChange('ADJUSTMENT');
      c.onItemChange('para');
      c.form.stockLotId = 'lot-1';
      c.form.quantity = -1;
      c.adjustmentReasonCode = 'CONTROLLED_DISCREPANCY';
      c.adjustmentNotes = 'count';
    }

    it('with a colleague at the hospital, nothing is sent until one is chosen; then they are sent', () => {
      const c = create();
      svc.listAdjustmentSecondPersons.and.returnValue(
        of({ data: [{ userId: 'u-3', displayName: 'Binta Store' }] }) as never,
      );
      adjusting(c);

      expect(c.needsSecondPerson()).toBeTrue();
      expect(c.needsWitness()).toBeFalse();
      c.submitForm();
      expect(toast.error).toHaveBeenCalledWith('PHARMACY.SECOND_PERSON_REQUIRED');
      expect(svc.recordTransaction).not.toHaveBeenCalled();

      // Review of #1926: picked is not confirmed; nothing is sent on a name alone.
      c.form.witnessedBy = 'u-3';
      c.submitForm();
      expect(toast.error).toHaveBeenCalledWith('PHARMACY.SECOND_PERSON_CONFIRM_REQUIRED');
      expect(svc.recordTransaction).not.toHaveBeenCalled();

      c.onSecondPersonConfirmed({ witnessedBy: 'u-3' });
      c.submitForm();
      expect(svc.recordTransaction).toHaveBeenCalledWith(
        jasmine.objectContaining({ transactionType: 'ADJUSTMENT', witnessedBy: 'u-3' }),
      );
    });

    it('review of #1926: one confirmation, one adjustment: after a save the second person is asked again', () => {
      const c = create();
      svc.listAdjustmentSecondPersons.and.returnValue(
        of({ data: [{ userId: 'u-3', displayName: 'Binta Store' }] }) as never,
      );
      adjusting(c);
      c.form.witnessedBy = 'u-3';
      c.onSecondPersonConfirmed({ witnessedBy: 'u-3' });
      c.submitForm();
      expect(svc.recordTransaction).toHaveBeenCalledTimes(1);
      expect(c.secondPersonHasConfirmed()).toBeFalse();

      // The next adjustment, the same colleague picked again: not sent until they confirm again.
      adjusting(c);
      c.form.witnessedBy = 'u-3';
      c.submitForm();
      expect(toast.error).toHaveBeenCalledWith('PHARMACY.SECOND_PERSON_CONFIRM_REQUIRED');
      expect(svc.recordTransaction).toHaveBeenCalledTimes(1);
    });

    it('review of #1926: a confirmation stands for the colleague who gave it, and ends when it runs out', () => {
      const c = create();
      svc.listAdjustmentSecondPersons.and.returnValue(
        of({
          data: [
            { userId: 'u-3', displayName: 'Binta Store' },
            { userId: 'u-4', displayName: 'Awa Clerk' },
          ],
        }) as never,
      );
      adjusting(c);
      c.form.witnessedBy = 'u-3';
      c.onSecondPersonConfirmed({ witnessedBy: 'u-3' });
      c.form.witnessedBy = 'u-4';
      expect(c.secondPersonHasConfirmed()).toBeFalse();

      c.form.witnessedBy = 'u-3';
      expect(c.secondPersonHasConfirmed()).toBeTrue();
      c.secondPersonConfirmedId.set(null);
      c.submitForm();
      expect(svc.recordTransaction).not.toHaveBeenCalled();
    });

    it('review of #1926: a save the server refuses keeps the confirmation: it was not spent', () => {
      const c = create();
      svc.listAdjustmentSecondPersons.and.returnValue(
        of({ data: [{ userId: 'u-3', displayName: 'Binta Store' }] }) as never,
      );
      adjusting(c);
      svc.recordTransaction.and.returnValue(throwError(() => ({ status: 400 })) as never);
      c.form.witnessedBy = 'u-3';
      c.onSecondPersonConfirmed({ witnessedBy: 'u-3' });
      c.submitForm();

      expect(c.secondPersonHasConfirmed()).toBeTrue();
    });

    it('where nobody else holds a stock role, the adjustment is sent by one person and no name with it', () => {
      const c = create();
      adjusting(c);
      c.form.witnessedBy = 'left-over';

      expect(c.needsSecondPerson()).toBeFalse();
      c.submitForm();

      expect(toast.error).not.toHaveBeenCalled();
      const sent = svc.recordTransaction.calls.mostRecent().args[0] as { witnessedBy?: string };
      expect(sent.witnessedBy).toBeUndefined();
    });

    it('colleagues that could not be read are not « nobody »: a second person is still asked for', () => {
      const c = create();
      svc.listAdjustmentSecondPersons.and.returnValue(throwError(() => ({ status: 504 })) as never);
      adjusting(c);

      expect(c.secondPersonLoadFailed()).toBeTrue();
      expect(c.needsSecondPerson()).toBeTrue();
      c.submitForm();
      expect(svc.recordTransaction).not.toHaveBeenCalled();
    });

    it('another movement, or a controlled drug, is not asked for a second person', () => {
      const c = create();
      svc.listAdjustmentSecondPersons.and.returnValue(
        of({ data: [{ userId: 'u-3', displayName: 'Binta Store' }] }) as never,
      );
      adjusting(c);
      c.onTypeChange('TRANSFER');
      expect(c.needsSecondPerson()).toBeFalse();

      c.inventoryItems.set([{ id: 'morph', controlled: true, quantityOnHand: 10 } as never]);
      c.onTypeChange('ADJUSTMENT');
      c.onItemChange('morph');
      expect(c.needsSecondPerson()).toBeFalse();
      expect(c.needsWitness()).toBeTrue();
    });

    it('the second person’s secret goes through the pharmacy service’s own call', () => {
      const c = create();
      svc.confirmAdjustmentSecondPerson.and.returnValue(
        of({ data: { witnessedBy: 'u-3' } }) as never,
      );
      let confirmed: unknown;
      (
        c as unknown as {
          confirmSecondPerson: (id: string, secret: string) => Observable<unknown>;
        }
      )
        .confirmSecondPerson('u-3', 's3cret')
        .subscribe((value) => (confirmed = value));
      expect(svc.confirmAdjustmentSecondPerson).toHaveBeenCalledWith('u-3', 's3cret');
      expect(confirmed).toEqual({ witnessedBy: 'u-3' });
    });
  });

  it('QA D655: a controlled receipt needs a witness and sends it with the lot', () => {
    const c = create();
    // Never answers: the reload after a success is not what this test is about.
    svc.receiveStock.and.returnValue(NEVER as never);
    c.inventoryItems.set([{ id: 'morph', controlled: true, quantityOnHand: 10 } as never]);
    c.openForm();
    c.onTypeChange('RECEIPT');
    c.onItemChange('morph');
    c.form.quantity = 10;
    c.receiptLotNumber = 'MOR-1';
    c.receiptExpiryDate = '2099-01-31';

    expect(c.needsWitness()).toBeTrue();
    c.submitForm();
    expect(toast.error).toHaveBeenCalledWith('PHARMACY.WITNESS_REQUIRED');
    expect(svc.receiveStock).not.toHaveBeenCalled();

    c.form.witnessedBy = 'u-2';
    c.submitForm();
    expect(svc.receiveStock.calls.mostRecent().args[0].witnessedBy).toBe('u-2');
  });

  describe('QA D4184: the movement list names what moved', () => {
    const ledger = [
      {
        id: 't-1',
        inventoryItemId: 'i-1',
        transactionType: 'TRANSFER',
        quantity: 20,
        stockLotNumber: 'R81-A-1',
        medicationName: 'Métronidazole 250 mg',
        form: 'TABLET',
        unit: 'comprimé',
        counterpartPharmacyName: 'Réserve de service',
        reason: 'TRANSFER to Réserve de service',
        createdAt: '2026-11-27T05:41:00',
      },
      {
        id: 't-2',
        inventoryItemId: 'i-2',
        transactionType: 'DISPENSE',
        quantity: 1,
        stockLotNumber: 'R81-A-1',
        medicationName: 'Métronidazole 500 mg',
        form: 'CAPSULE',
        unit: 'gélule',
        reason: 'Dispense for prescription 4f0c',
        createdAt: '2026-11-20T09:00:00',
      },
      {
        id: 't-3',
        inventoryItemId: 'i-9',
        transactionType: 'ADJUSTMENT',
        quantity: -2,
        reason: 'DAMAGE: flacon cassé au déballage, constaté par le magasinier',
        createdAt: '2026-11-10T09:00:00',
      },
    ];

    function withLedger() {
      const c = create();
      svc.listStores.and.returnValue(of({ content: [{ id: 'p-1', name: 'Pharmacie' }] }) as never);
      svc.listInventoryByPharmacy.and.returnValue(
        of({ data: { content: [{ id: 'i-9', medicationName: 'Sirop Paracétamol' }] } }) as never,
      );
      svc.listTransactionsByPharmacy.and.returnValue(of({ data: { content: ledger } }) as never);
      const fixture = TestBed.createComponent(StockAdjustmentComponent);
      fixture.detectChanges();
      return {
        c: fixture.componentInstance,
        fixture,
        el: fixture.nativeElement as HTMLElement,
        unused: c,
      };
    }

    it('each row names its medicine and form, its unit and a transfer its destination; the reason is whole', () => {
      const { el } = withLedger();
      const rows = Array.from(el.querySelectorAll('[data-testid="ledger-row"]')).map((row) =>
        row.textContent!.replace(/\s+/g, ' '),
      );
      // The same lot number on two medicines: each row says which.
      expect(rows[0]).toContain('Métronidazole 250 mg');
      expect(rows[0]).toContain('PHARMACY.FORM_OPTION.TABLET');
      expect(rows[0]).toContain('-20 comprimés');
      expect(rows[1]).toContain('Métronidazole 500 mg');
      expect(rows[1]).toContain('-1 gélule');
      expect(el.querySelector('[data-testid="ledger-transfer-store"]')!.textContent).toContain(
        'PHARMACY.LEDGER.TRANSFER_TO',
      );
      // A movement from a server that sends no name falls back to the store's own item list.
      expect(rows[2]).toContain('Sirop Paracétamol');
      expect(rows[2]).toContain('flacon cassé au déballage, constaté par le magasinier');
      expect(el.querySelector('.reason-cell')!.hasAttribute('title')).toBeFalse();
    });

    it('R102-01: the ledger medicine filter ignores accents', () => {
      const { c } = withLedger();
      c.filterMedicine = 'metronidazole';
      expect(c.visibleTransactions().map((tx) => tx.id)).toContain('t-2');
      c.filterMedicine = 'paracet';
      expect(c.visibleTransactions().length).toBeGreaterThan(0);
    });

    it('filters by medicine or lot and by period, and says when nothing matches', () => {
      const { c, fixture, el } = withLedger();
      c.filterMedicine = '500';
      expect(c.visibleTransactions().map((tx) => tx.id)).toEqual(['t-2']);
      c.filterMedicine = 'r81-a-1';
      expect(c.visibleTransactions().length).toBe(2);
      c.filterMedicine = '';
      c.filterFrom = '2026-11-15';
      c.filterTo = '2026-11-25';
      expect(c.visibleTransactions().map((tx) => tx.id)).toEqual(['t-2']);
      c.filterMedicine = 'aucun';
      fixture.detectChanges();
      expect(el.querySelector('[data-testid="ledger-no-match"]')).not.toBeNull();
      c.clearLedgerFilters();
      expect(c.visibleTransactions().length).toBe(3);
    });
  });

  it('QA D158: the ledger signs receipts positive and an adjustment by its own sign', () => {
    const c = create();
    expect(c.signedQuantity({ transactionType: 'RECEIPT', quantity: 20 } as never)).toBe('+20');
    expect(c.signedQuantity({ transactionType: 'ADJUSTMENT', quantity: -1 } as never)).toBe('-1');
    expect(c.signedQuantity({ transactionType: 'ADJUSTMENT', quantity: 4 } as never)).toBe('+4');
    expect(c.signedQuantity({ transactionType: 'DISPENSE', quantity: 2 } as never)).toBe('-2');
  });

  it('QA R97-35: a pack conversion reads as a conversion of packs to units, never an adjustment of +900', () => {
    const c = create();
    const translate = TestBed.inject(TranslateService);
    const instant = spyOn(translate, 'instant').and.callThrough();
    const conversion = {
      transactionType: 'CONVERSION',
      quantity: 900,
      unit: 'comprimé',
      reason: 'Stock reçu en plaquettes',
      conversionPacks: 100,
      conversionPackUnit: 'plaquette',
      conversionPerPack: 10,
      conversionUnit: 'comprimé',
    } as never;

    expect(c.quantityLabel(conversion)).toBe('R97.STOCK.CONVERSION_QUANTITY');
    const quantity = instant.calls.mostRecent().args[1] as { packs: string; units: string };
    expect(quantity.packs).toContain('100');
    expect(quantity.units).toContain('1000');
    expect(c.reasonLabel(conversion)).toBe('R97.STOCK.CONVERSION_REASON');
    expect(instant.calls.mostRecent().args[1]).toEqual({
      pack: countUnit(1, 'plaquette'),
      content: countUnit(10, 'comprimé'),
      reason: 'Stock reçu en plaquettes',
    });
    expect(c.getTypeClass('CONVERSION')).toBe('tx-neutral');
    expect(c.signedQuantity({ transactionType: 'CONVERSION', quantity: 900 } as never)).toBe(
      '+900',
    );
    expect(c.transactionTypes).toContain('CONVERSION');
    // An adjustment somebody typed keeps its sign and its quantity.
    expect(c.quantityLabel({ transactionType: 'ADJUSTMENT', quantity: 900 } as never)).toContain(
      '+900',
    );
  });

  it('QA D227: shows ledger reasons translated, with no raw code or prescription id', () => {
    const c = create();
    const label = (reason: string) => c.reasonLabel({ reason } as never);
    expect(label('Stock receipt: lot QA-PARA-L1')).toBe('PHARMACY.LEDGER_REASON_RECEIPT_LOT');
    expect(label('Dispense for prescription 3105c0de-0000-4000-8000-000000000000')).toBe(
      'PHARMACY.LEDGER_REASON_DISPENSE',
    );
    expect(label('RETURN ref QA-RET-001')).toBe('PHARMACY.LEDGER_REASON_RETURN');
    // QA D1000: every ledger shape PharmacyUserFacingTextGuardTest#LEDGER_REASON_PREFIXES
    // lets the server store is translated here.
    expect(label('Dispense cancelled — stock returned for prescription 3105c0de')).toBe(
      'PHARMACY.LEDGER_REASON_DISPENSE_CANCELLED',
    );
    expect(label('Prepared fill cancelled — stock returned for prescription unknown')).toBe(
      'PHARMACY.LEDGER_REASON_PREPARED_CANCELLED',
    );
    expect(label('CYCLE_COUNT_VARIANCE: recount')).toBe(
      // QA D1051: the colon is the reader's (COMMON.COLON), not a French space typed in.
      'PHARMACY.ADJ_REASON_CYCLE_COUNT_VARIANCECOMMON.COLON recount',
    );
    expect(label('CONTROLLED_DISCREPANCY')).toBe('PHARMACY.ADJ_REASON_CONTROLLED_DISCREPANCY');
    expect(label('Broken bottle')).toBe('Broken bottle');
    // QA D337: the API's DAMAGED / EXPIRED spellings are translated too.
    expect(label('DAMAGED: QA R6 ampoule cassée')).toBe(
      'PHARMACY.ADJ_REASON_DAMAGECOMMON.COLON QA R6 ampoule cassée',
    );
    expect(label('EXPIRED: QA R6')).toBe('PHARMACY.ADJ_REASON_EXPIRY_WRITE_OFFCOMMON.COLON QA R6');
    expect(c.reasonLabel({ reason: null } as never)).toBe('—');
  });

  it('QA D1051: a return against a fill reads its lot and date in the reader language, old and new rows', () => {
    const c = create();
    const translate = TestBed.inject(TranslateService);
    const seen: { key: string; params?: Record<string, unknown> }[] = [];
    spyOn(translate, 'instant').and.callFake(((key: string, params?: Record<string, unknown>) => {
      seen.push({ key, params });
      return key;
    }) as never);
    expect(c.reasonLabel({ reason: 'RETURN ref R16-MOR-01 2026-10-27T09:00' } as never)).toBe(
      'PHARMACY.LEDGER_REASON_RETURN_FILL',
    );
    expect(c.reasonLabel({ reason: 'RETURN ref lot R16-MOR-01 2026-10-27 09:00' } as never)).toBe(
      'PHARMACY.LEDGER_REASON_RETURN_FILL',
    );
    const fill = seen.filter((s) => s.key === 'PHARMACY.LEDGER_REASON_RETURN_FILL');
    expect(fill.map((s) => s.params?.['lot'])).toEqual(['R16-MOR-01', 'R16-MOR-01']);
    // Never the raw ISO timestamp, never the English word "lot" from the stored text.
    for (const s of fill) expect(String(s.params?.['date'])).not.toContain('2026-10-27');
    expect(c.reasonLabel({ reason: 'RETURN ref QA-RET-001' } as never)).toBe(
      'PHARMACY.LEDGER_REASON_RETURN',
    );
  });

  it('requires a lot to adjust a lot-tracked item', () => {
    const c = create();
    c.openForm();
    c.onTypeChange('ADJUSTMENT');
    c.onItemChange('item-1');
    // QA D1243: the first reason is DAMAGE, a write-off: it takes stock off.
    c.form.quantity = -5;
    c.adjustmentReasonCode = c.adjustmentReasonCodes[0];
    c.adjustmentNotes = 'count';

    c.submitForm();

    expect(toast.error).toHaveBeenCalledWith('PHARMACY.LOT_REQUIRED_FOR_MOVEMENT');
    expect(svc.recordTransaction).not.toHaveBeenCalled();
  });

  describe('QA D1243: a write-off reason only takes stock off', () => {
    for (const code of ['DAMAGE', 'EXPIRY_WRITE_OFF']) {
      it(`refuses a positive ${code} adjustment and sends nothing`, () => {
        const c = create();
        c.openForm();
        c.onTypeChange('ADJUSTMENT');
        c.onItemChange('item-1');
        c.form.stockLotId = 'lot-1';
        c.form.quantity = 2;
        c.adjustmentReasonCode = code;
        c.adjustmentNotes = 'Flacon cassé';
        expect(c.writeOffReason()).toBeTrue();

        c.submitForm();

        expect(toast.error).toHaveBeenCalledWith('PHARMACY.WRITE_OFF_REMOVES_ONLY');
        expect(svc.recordTransaction).not.toHaveBeenCalled();
      });
    }

    it('sends a negative DAMAGE adjustment, and a count variance either way', () => {
      const c = create();
      svc.recordTransaction.and.returnValue(of({}) as never);
      svc.listTransactionsByPharmacy.and.returnValue(of({}) as never);
      svc.listInventoryByPharmacy.and.returnValue(of({}) as never);
      c.openForm();
      c.onTypeChange('ADJUSTMENT');
      c.onItemChange('item-1');
      c.form.stockLotId = 'lot-1';
      c.form.quantity = -2;
      c.adjustmentReasonCode = 'CYCLE_COUNT_VARIANCE';
      expect(c.writeOffReason()).toBeFalse();
      c.adjustmentReasonCode = 'DAMAGE';
      c.adjustmentNotes = 'Flacon cassé';
      c.submitForm();
      expect(toast.error).not.toHaveBeenCalled();
      expect(svc.recordTransaction).toHaveBeenCalledTimes(1);
    });
  });

  describe('paired transfer returns', () => {
    const transfer = {
      transferId: 'transfer-77',
      stockLotId: 'lot-1',
      destinationName: 'Ward store',
      transferredAt: '2026-11-26T08:00:00',
      returnableQuantity: 6,
    };

    function open(c: StockAdjustmentComponent): void {
      svc.listReturnableTransfers.and.returnValue(of({ data: [transfer] }) as never);
      c.openForm();
      c.onTypeChange('RETURN');
      c.onItemChange('item-1');
      c.form.quantity = 2;
      c.returnCondition = 'INTACT';
    }

    it('selects the original transfer and lot and sends no request before explicit save', () => {
      const c = create();
      open(c);
      c.returnTransferId = transfer.transferId;
      c.onReturnTransferChange();
      expect(c.form.stockLotId).toBe('lot-1');
      expect(svc.recordTransaction).not.toHaveBeenCalled();
      svc.recordTransaction.and.returnValue(NEVER);
      c.submitForm();
      expect(svc.recordTransaction).toHaveBeenCalled();
      const request = svc.recordTransaction.calls.mostRecent().args[0];
      expect(request.referenceId).toBe(transfer.transferId);
      expect(request.reason).toContain(transfer.destinationName);
    });

    it('an internal transfer return never offers a patient refund', () => {
      const c = create();
      open(c);
      c.returnTransferId = transfer.transferId;
      c.onReturnTransferChange();
      svc.listInventoryByPharmacy.and.returnValue(of({ data: { content: [] } }) as never);
      svc.listTransactionsByPharmacy.and.returnValue(of({ data: { content: [] } }) as never);
      svc.listTransactionsByType.and.returnValue(of({ data: { content: [] } }) as never);
      svc.recordTransaction.and.returnValue(of({ data: { id: 'internal-return-77' } }) as never);
      c.submitForm();
      expect(svc.recordTransaction).toHaveBeenCalled();
      expect(c.refundPrompt()).toBeNull();
    });

    it('requires a real source choice rather than treating typed text as a transfer ID', () => {
      const c = create();
      open(c);
      c.returnReference = 'typed reference';
      c.submitForm();
      expect(svc.recordTransaction).not.toHaveBeenCalled();
      expect(toast.error).toHaveBeenCalledWith('PHARMACY.RETURN_SOURCE_REQUIRED');
    });

    it('refuses an excessive quantity and keeps patient dispenses and transfer choices exclusive', () => {
      const c = create();
      open(c);
      c.returnDispenseId = 'earlier-fill';
      c.returnTransferId = transfer.transferId;
      c.onReturnTransferChange();
      expect(c.returnDispenseId).toBe('');
      c.form.quantity = 7;
      c.submitForm();
      expect(svc.recordTransaction).not.toHaveBeenCalled();
      expect(toast.error).toHaveBeenCalledWith('PHARMACY.RETURN_EXCEEDS_TRANSFER');
    });

    it('a failed source lookup shows a refusal and remains retryable', () => {
      const c = create();
      svc.listReturnableTransfers.and.returnValue(
        throwError(() => new Error('Synthetic lookup failure')),
      );
      c.openForm();
      c.onTypeChange('RETURN');
      c.onItemChange('item-1');
      c.form.quantity = 1;
      c.returnReference = 'legacy';
      c.returnCondition = 'INTACT';
      c.submitForm();
      expect(c.returnableFailed()).toBeTrue();
      expect(svc.recordTransaction).not.toHaveBeenCalled();
      svc.listReturnableTransfers.and.returnValue(of({ data: [transfer] }) as never);
      c.loadReturnableDispenses();
      expect(c.returnableFailed()).toBeFalse();
      expect(c.returnableTransfers()).toEqual([transfer]);
    });
  });

  describe('QA D932: a return is booked against its dispense', () => {
    const fill = {
      dispenseId: '3105c0de-1111-4000-8000-000000000000',
      patientName: 'Awa Ouedraogo',
      dispensedAt: '2026-10-27T09:00:00',
      quantityDispensed: 10,
      returnableQuantity: 6,
      lotNumber: 'R16-MOR-01',
    };

    function openReturn(c: StockAdjustmentComponent): void {
      svc.listReturnableDispenses.and.returnValue(of({ data: [fill] }) as never);
      c.openForm();
      c.onTypeChange('RETURN');
      c.onItemChange('item-1');
      c.form.stockLotId = 'lot-1';
      c.onLotChange();
      c.form.quantity = 2;
      c.returnCondition = 'INTACT';
    }

    it('forgets the chosen dispense when the item changes', () => {
      const c = create();
      openReturn(c);
      c.returnDispenseId = fill.dispenseId;
      c.onItemChange('item-2');
      expect(c.returnDispenseId).toBe('');
    });

    it('r117: a returnable fill says the unit of its quantities', () => {
      create();
      const fixture = TestBed.createComponent(StockAdjustmentComponent);
      const translate = TestBed.inject(TranslateService);
      translate.setTranslation(
        'fr',
        { PHARMACY: { RETURNABLE_OF: '{{left}} sur {{given}}' } },
        true,
      );
      translate.use('fr');
      const shown = fixture.componentInstance;
      svc.listReturnableDispenses.and.returnValue(
        of({
          data: [{ ...fill, unit: 'gélule', quantityDispensed: 12, returnableQuantity: 8 }],
        }) as never,
      );
      shown.openForm();
      shown.onTypeChange('RETURN');
      shown.onItemChange('item-1');
      shown.form.stockLotId = 'lot-1';
      shown.onLotChange();
      fixture.detectChanges();
      const options = Array.from(
        (fixture.nativeElement as HTMLElement).querySelectorAll(
          '[data-testid="return-dispense"] option',
        ),
      ).map((o) => o.textContent?.replace(/\s+/g, ' ').trim() ?? '');
      // The quantity and its unit open the label, so the closed list still shows them.
      expect(options.some((o) => o.startsWith('8 gélules sur 12 ·'))).toBeTrue();
      // The fill chosen is written whole under the list: a closed list cuts its text.
      const root = fixture.nativeElement as HTMLElement;
      expect(root.querySelector('[data-testid="return-dispense-chosen"]')).toBeNull();
      shown.returnDispenseId = fill.dispenseId;
      fixture.detectChanges();
      const chosen = root.querySelector('[data-testid="return-dispense-chosen"]');
      expect(chosen?.textContent?.replace(/\s+/g, ' ').trim()).toContain('8 gélules sur 12 ·');
    });

    it('r117: the refund panel says the amount that will be asked for, before the request', () => {
      const c = create();
      const fixture = TestBed.createComponent(StockAdjustmentComponent);
      const shown = fixture.componentInstance;
      const money = TestBed.inject(PharmacyMoneyService);
      const proposed = spyOn(money, 'proposedRefund').and.returnValue(of({ data: 708 }) as never);
      expect(c).toBeTruthy();
      openReturn(shown);
      svc.listInventoryByPharmacy.and.returnValue(of({ data: { content: [] } }) as never);
      svc.listTransactionsByPharmacy.and.returnValue(of({ data: { content: [] } }) as never);
      svc.listTransactionsByType.and.returnValue(of({ data: { content: [] } }) as never);
      svc.recordTransaction.and.returnValue(of({ data: { id: 'return-9' } }) as never);
      shown.returnDispenseId = fill.dispenseId;
      shown.submitForm();
      fixture.detectChanges();

      expect(proposed).toHaveBeenCalledOnceWith('return-9');
      expect(shown.refundProposed()).toBe(708);
      const root = fixture.nativeElement as HTMLElement;
      expect(root.querySelector('[data-testid="refund-proposed"]')).not.toBeNull();
      expect(root.querySelector('[data-testid="refund-nothing-due"]')).toBeNull();

      // Nothing left to give back: said before the reason is typed.
      shown.refundProposed.set(0);
      fixture.detectChanges();
      expect(root.querySelector('[data-testid="refund-proposed"]')).toBeNull();
      expect(root.querySelector('[data-testid="refund-nothing-due"]')).not.toBeNull();

      // The amount could not be read: the panel says nothing and the request is still offered.
      shown.refundProposed.set(null);
      fixture.detectChanges();
      expect(root.querySelector('[data-testid="refund-proposed"]')).toBeNull();
      expect(root.querySelector('[data-testid="refund-nothing-due"]')).toBeNull();
      expect(root.querySelector('[data-testid="refund-request"]')).not.toBeNull();
    });

    it('lists the fills of the chosen item and lot', () => {
      const c = create();
      openReturn(c);
      expect(svc.listReturnableDispenses).toHaveBeenCalledWith('item-1', 'lot-1');
      expect(c.returnableDispenses()).toEqual([fill] as never);
    });

    it('sends the dispense as the reference, so the stock goes back on the lot', () => {
      const c = create();
      openReturn(c);
      svc.recordTransaction.and.returnValue(NEVER);
      c.returnDispenseId = fill.dispenseId;

      c.submitForm();

      const body = svc.recordTransaction.calls.mostRecent().args[0];
      expect(body.transactionType).toBe('RETURN');
      expect(body.referenceId).toBe(fill.dispenseId);
      expect(body.stockLotId).toBe('lot-1');
      // QA D992 class: the fill's lot and time, not a slice of its id (was 'RETURN ref D-3105c0de').
      // QA D1051: stored as data (lot, then the ISO minute); the words and the
      // date are put in the reader's language where it is shown (was
      // 'RETURN ref lot R16-MOR-01 2026-10-27 09:00': English "lot", raw date).
      expect(body.reason).toBe('RETURN ref R16-MOR-01 2026-10-27T09:00');
      // QA D3415: the state of the returned units is sent.
      expect(body.stockCondition).toBe('INTACT');
    });

    it('QA D3415: no state, no return; a damaged return is said to go to quarantine', () => {
      const c = create();
      openReturn(c);
      c.returnDispenseId = fill.dispenseId;
      c.returnCondition = null;
      c.submitForm();
      expect(toast.error).toHaveBeenCalledWith('PHARMACY.RETURN_CONDITION_REQUIRED');
      expect(svc.recordTransaction).not.toHaveBeenCalled();

      c.returnCondition = 'DAMAGED';
      expect(c.returnGoesToQuarantine()).toBeTrue();
      // A dispensed medicine never goes back on sale, intact or not.
      c.returnCondition = 'INTACT';
      expect(c.returnGoesToQuarantine()).toBeTrue();
      expect(c.returnFateKey()).toBe('PHARMACY.STOCK_CONDITION_DISPENSED_QUARANTINED');
      // An intact return that names no fill (stock back from another store) still goes back.
      c.returnDispenseId = '';
      expect(c.returnGoesToQuarantine()).toBeFalse();
      expect(c.returnFateKey()).toBe('PHARMACY.STOCK_CONDITION_BACK_ON_SALE');
    });

    it('closed circuit: offered to a pharmacist for an inpatient fill only, and sent only when ticked', () => {
      pharmacist = true;
      const c = create();
      svc.recordTransaction.and.returnValue(NEVER);
      openReturn(c);
      c.returnDispenseId = fill.dispenseId;
      c.returnCondition = 'INTACT';
      // An outpatient fill: never offered, never sent.
      expect(c.closedCircuitOffered()).toBeFalse();
      c.returnClosedCircuit = true;
      c.submitForm();
      expect(svc.recordTransaction.calls.mostRecent().args[0].closedCircuit).toBeUndefined();

      c.saving.set(false);
      svc.listReturnableDispenses.and.returnValue(
        of({ data: [{ ...fill, closedCircuitEligible: true }] }) as never,
      );
      c.loadReturnableDispenses();
      c.returnDispenseId = fill.dispenseId;
      c.onReturnDispenseChange();
      expect(c.closedCircuitOffered()).toBeTrue();
      expect(c.returnClosedCircuit).toBeFalse();
      expect(c.returnGoesToQuarantine()).toBeTrue();
      c.returnClosedCircuit = true;
      expect(c.returnGoesToQuarantine()).toBeFalse();
      // Damaged units are quarantined even when signed.
      c.returnCondition = 'DAMAGED';
      expect(c.returnGoesToQuarantine()).toBeTrue();
      c.returnCondition = 'INTACT';
      c.submitForm();
      expect(svc.recordTransaction.calls.mostRecent().args[0].closedCircuit).toBeTrue();

      // Someone who is not a pharmacist is not offered it.
      pharmacist = false;
      expect(c.closedCircuitOffered()).toBeFalse();
      expect(c.returnGoesToQuarantine()).toBeTrue();
    });

    it('QA D3409: the fills are listed before a lot is chosen, and choosing one takes its lot', () => {
      const c = create();
      svc.listReturnableDispenses.and.returnValue(
        of({ data: [{ ...fill, stockLotId: 'lot-1' }] }) as never,
      );
      c.openForm();
      c.onTypeChange('RETURN');
      c.onItemChange('item-1');
      expect(svc.listReturnableDispenses).toHaveBeenCalledWith('item-1', undefined);
      expect(c.returnableDispenses().length).toBe(1);

      c.returnDispenseId = fill.dispenseId;
      c.onReturnDispenseChange();
      expect(c.form.stockLotId).toBe('lot-1');
    });

    it('asks for the dispense when one exists and none is chosen, and caps the quantity', () => {
      const c = create();
      openReturn(c);
      c.submitForm();
      expect(toast.error).toHaveBeenCalledWith('PHARMACY.RETURN_DISPENSE_REQUIRED');

      c.returnDispenseId = fill.dispenseId;
      c.form.quantity = 7;
      c.submitForm();
      expect(toast.error).toHaveBeenCalledWith('PHARMACY.RETURN_EXCEEDS_DISPENSE');
      expect(svc.recordTransaction).not.toHaveBeenCalled();
    });
  });

  describe('QA D3415: the quarantine and its witnessed destruction', () => {
    const morphine = {
      inventoryItemId: 'item-mor',
      medicationName: 'Morphine 10 mg/mL',
      unit: 'ampoule',
      controlled: true,
      stockLotId: 'lot-mor',
      lotNumber: 'LOT-MOR-1',
      heldQuantity: 2,
    };

    it('lists what is held and destroys a controlled drug only with a witness and a reason', () => {
      const c = create();
      svc.listQuarantine.and.returnValue(of({ data: [morphine] }) as never);
      svc.destroyQuarantined.and.returnValue(of({ data: {} }) as never);
      svc.listTransactionsByPharmacy.and.returnValue(of({ data: { content: [] } }) as never);
      c.selectedPharmacyId = 'ph-1';
      c.loadQuarantine();
      expect(c.quarantine()).toEqual([morphine]);

      c.openDestroy(morphine);
      c.destroyQuantity = 3;
      c.confirmDestroy();
      expect(svc.destroyQuarantined).not.toHaveBeenCalled();

      c.destroyQuantity = 2;
      c.destroyReason = 'Incinéré';
      c.confirmDestroy();
      expect(svc.destroyQuarantined).not.toHaveBeenCalled();

      c.destroyWitness = 'user-2';
      c.confirmDestroy();
      expect(svc.destroyQuarantined).toHaveBeenCalledWith({
        inventoryItemId: 'item-mor',
        stockLotId: 'lot-mor',
        quantity: 2,
        reason: 'Incinéré',
        witnessedBy: 'user-2',
      });
      expect(toast.success).toHaveBeenCalledWith('PHARMACY.QUARANTINE.DESTROYED');
    });
  });

  it('QA D3415: an empty destruction form marks its required fields and sends nothing', () => {
    create();
    svc.listQuarantine.and.returnValue(
      of({
        data: [
          {
            inventoryItemId: 'item-mor',
            medicationName: 'Morphine 10 mg/mL',
            unit: 'ampoule',
            controlled: true,
            stockLotId: 'lot-mor',
            lotNumber: 'LOT-MOR-1',
            heldQuantity: 2,
          },
        ],
      }) as never,
    );
    const fixture = TestBed.createComponent(StockAdjustmentComponent);
    document.body.appendChild(fixture.nativeElement);
    const c = fixture.componentInstance;
    c.selectedPharmacyId = 'ph-1';
    c.loadQuarantine();
    fixture.detectChanges();
    c.openDestroy(c.quarantine()[0]);
    fixture.detectChanges();
    expectEmptySubmitRefusal(fixture, {
      button: '[data-testid="destroy-confirm"]',
      sent: svc.destroyQuarantined,
    });
    fixture.nativeElement.remove();
  });

  it('PR #1714 review: an unreadable destruction quantity is refused with the blank reason and witness, on one press', () => {
    create();
    svc.listQuarantine.and.returnValue(
      of({
        data: [
          {
            inventoryItemId: 'item-mor',
            medicationName: 'Morphine 10 mg/mL',
            unit: 'ampoule',
            controlled: true,
            stockLotId: 'lot-mor',
            lotNumber: 'LOT-MOR-1',
            heldQuantity: 2,
          },
        ],
      }) as never,
    );
    const fixture = TestBed.createComponent(StockAdjustmentComponent);
    document.body.appendChild(fixture.nativeElement);
    const c = fixture.componentInstance;
    c.selectedPharmacyId = 'ph-1';
    c.loadQuarantine();
    fixture.detectChanges();
    c.openDestroy(c.quarantine()[0]);
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;
    const qty = root.querySelector<HTMLInputElement>('#destroyQty')!;
    // "1e" is not a number in any engine: the field reads as empty (validity.badInput).
    qty.focus();
    document.execCommand('insertText', false, '1e');
    expect(qty.validity.badInput).toBeTrue();

    c.confirmDestroy();

    expect(svc.destroyQuarantined).not.toHaveBeenCalled();
    expect(root.querySelector('#destroyQty-invalid-msg')?.textContent).toBe(
      'COMMON.NUMBER_INVALID',
    );
    expect(root.querySelector('#destroyReason')?.getAttribute('aria-invalid')).toBe('true');
    expect(root.querySelector('#destroyWitness')?.getAttribute('aria-invalid')).toBe('true');
    fixture.nativeElement.remove();
  });

  describe('QA D964: a transfer sends first expired, first out', () => {
    function withTwoLots(c: StockAdjustmentComponent): void {
      svc.listLotsByInventoryItem.and.returnValue(
        of({
          data: {
            content: [
              { id: 'long', lotNumber: 'LONG', remainingQuantity: 200, expiryDate: '2099-06-30' },
              { id: 'court', lotNumber: 'COURT', remainingQuantity: 100, expiryDate: '2098-01-31' },
            ],
          },
        } as unknown as LotsPage),
      );
      c.openForm();
      c.form.quantity = 20;
      c.onTypeChange('TRANSFER');
      c.onItemChange('item-1');
      c.transferDestinationPharmacyId = 'ph-2';
    }

    it('pre-selects the shortest-dated lot', () => {
      const c = create();
      withTwoLots(c);
      expect(c.form.stockLotId).toBe('court');
      expect(c.earlierTransferLot()).toBeUndefined();
    });

    it('a later-dated lot needs a reason, which is sent with the transfer', () => {
      const c = create();
      withTwoLots(c);
      c.form.stockLotId = 'long';

      c.submitForm();
      expect(toast.error).toHaveBeenCalledWith('PHARMACY.FEFO_REASON_REQUIRED');
      expect(svc.recordTransaction).not.toHaveBeenCalled();

      svc.recordTransaction.and.returnValue(NEVER);
      c.fefoReason = ' lot court promis au CSPS ';
      c.submitForm();
      expect(svc.recordTransaction.calls.mostRecent().args[0].fefoOverrideReason).toBe(
        'lot court promis au CSPS',
      );
    });

    it('the ledger reads the FEFO override after the destination', () => {
      const c = create();
      expect(c.reasonLabel({ reason: 'TRANSFER to CSPS | FEFO: promis' } as never)).toBe(
        'PHARMACY.LEDGER_REASON_TRANSFER · PHARMACY.LEDGER_REASON_FEFO',
      );
    });
  });

  it('loader guards: another movement type is never read while a ledger date shows a refused day', () => {
    create();
    const fixture = TestBed.createComponent(StockAdjustmentComponent);
    const c = fixture.componentInstance;
    c.selectedPharmacyId = 'store-1';
    svc.listTransactionsByType.and.returnValue(of({ data: { content: [] } }) as never);
    svc.listTransactionsByPharmacy.and.returnValue(of({ data: { content: [] } }) as never);
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    const from = el.querySelector<HTMLInputElement>('#txFilterFrom')!;
    from.value = '31/02/2026';
    from.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    const reads =
      svc.listTransactionsByType.calls.count() + svc.listTransactionsByPharmacy.calls.count();
    const type = el.querySelector<HTMLSelectElement>('#txFilterType')!;
    type.value = 'ADJUSTMENT';
    type.dispatchEvent(new Event('change'));
    fixture.detectChanges();
    expect(
      svc.listTransactionsByType.calls.count() + svc.listTransactionsByPharmacy.calls.count(),
    ).toBe(reads);
    expect(from.getAttribute('aria-invalid')).toBe('true');
    // Review of #1687: the refused choice is not half taken; the select shows the rows' type again.
    expect(c.filterType).toBe('');
    expect(type.value).toBe('');
    // A day the field accepts: the type chosen now is the type read, and its rows are shown.
    from.value = '01/02/2026';
    from.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    svc.listTransactionsByType.and.returnValue(
      of({
        data: {
          content: [{ id: 't-1', transactionType: 'ADJUSTMENT', createdAt: '2026-02-01T09:00:00' }],
        },
      }) as never,
    );
    type.value = 'ADJUSTMENT';
    type.dispatchEvent(new Event('change'));
    fixture.detectChanges();
    expect(c.filterType).toBe('ADJUSTMENT');
    expect(svc.listTransactionsByType.calls.mostRecent().args[1]).toBe('ADJUSTMENT');
    expect(c.transactions().every((tx) => tx.transactionType === 'ADJUSTMENT')).toBeTrue();
  });
});
