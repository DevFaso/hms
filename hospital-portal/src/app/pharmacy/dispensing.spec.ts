import { ComponentFixture, TestBed } from '@angular/core/testing';
import { typeKeys } from '../shared/forms/number-entry.testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { TranslateService } from '@ngx-translate/core';
import { Router } from '@angular/router';
import { DispensingComponent, lotFitsOrderUnit } from './dispensing';
import { PharmacyService } from '../services/pharmacy.service';
import { AuthService } from '../auth/auth.service';
import { ToastService } from '../core/toast.service';
import { OfflineDispenseQueueService } from './offline-dispense-queue.service';
import { By } from '@angular/platform-browser';
import { WitnessConfirmComponent } from './witness-confirm/witness-confirm.component';
import { BehaviorSubject, of, Subject, takeUntil, throwError } from 'rxjs';
import { BlockedPdfService } from '../shared/blocked-pdf/blocked-pdf.service';
import { DocumentContextService } from '../core/document-context.service';
import { RoleContextService } from '../core/role-context.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { HttpTestingController } from '@angular/common/http/testing';
import { BillingDeferralService } from '../services/billing-deferral.service';
import { PrescriptionClarificationComponent } from '../shared/prescription-clarification/prescription-clarification.component';
import { PatientSafetyHeaderComponent } from '../shared/patient-safety-header/patient-safety-header.component';
import { expectReadableSeparator } from '../testing/readable-separators';
import { TranslateTestingModule } from '../testing/translate-testing.module';

describe('DispensingComponent', () => {
  let component: DispensingComponent;
  let fixture: ComponentFixture<DispensingComponent>;
  let pharmacySvc: jasmine.SpyObj<PharmacyService>;
  let authSvc: jasmine.SpyObj<AuthService>;
  /** Review of #1750 (F5): a sign-out or a support session started or stopped. */
  let identityEnded: Subject<void>;
  let toastSvc: jasmine.SpyObj<ToastService>;
  /** Policy rule 6: the deferrals the counter reads before an unpaid fill leaves. */
  let deferralSvc: jasmine.SpyObj<BillingDeferralService>;

  const mockPharmacies = {
    content: [{ id: 'ph-1', name: 'Main Pharmacy' }],
    totalElements: 1,
    totalPages: 1,
    size: 100,
    number: 0,
  };

  const mockWorkQueue = {
    data: {
      content: [
        {
          id: 'rx-1',
          medicationName: 'Amoxicillin',
          dosage: '500mg',
          quantity: 30,
          status: 'SIGNED',
          patient: { id: 'pat-1', firstName: 'John', lastName: 'Doe' },
          staff: { id: 'staff-1', user: { id: 'user-1', firstName: 'Dr.', lastName: 'Smith' } },
        },
      ],
      totalElements: 1,
      totalPages: 1,
      size: 20,
      number: 0,
    },
  };

  const mockDispenses = {
    data: {
      content: [
        {
          id: 'd-1',
          medicationName: 'Amoxicillin',
          quantityDispensed: 30,
          unit: 'tablets',
          status: 'COMPLETED',
          dispensedByName: 'Pharmacist A',
          dispensedAt: '2025-06-01T10:00:00',
        },
      ],
      totalElements: 1,
      totalPages: 1,
      size: 10,
      number: 0,
    },
  };

  const mockInventory = {
    data: {
      // Review of #1380 (F3): documented free, so a fill needs no price (an unpriced item asks for an urgency reason).
      content: [
        {
          id: 'inv-1',
          medicationName: 'Amoxicillin',
          quantityOnHand: 100,
          freeOfChargeReason: 'Programme national (fixture)',
        },
      ],
      totalElements: 1,
      totalPages: 1,
      size: 200,
      number: 0,
    },
  };

  // Tier 2 item 34 — real stock lots. The picker used to be fed INVENTORY
  // ITEMS, whose ids the backend then failed to find in the stock-lot table,
  // so choosing a lot always 404'd.
  const mockLots = {
    data: {
      content: [
        {
          id: 'lot-fresh',
          inventoryItemId: 'inv-1',
          lotNumber: 'AMX-2291',
          expiryDate: '2099-03-31',
          initialQuantity: 100,
          remainingQuantity: 60,
          barcodeValue: 'LOT-4f2a91c07b3e',
        },
        {
          id: 'lot-expired',
          inventoryItemId: 'inv-1',
          lotNumber: 'AMX-1180',
          expiryDate: '2020-01-31',
          initialQuantity: 100,
          remainingQuantity: 40,
          barcodeValue: 'LOT-aaaaaaaaaaaa',
        },
        {
          id: 'lot-empty',
          inventoryItemId: 'inv-1',
          lotNumber: 'AMX-9000',
          expiryDate: '2099-12-31',
          initialQuantity: 100,
          remainingQuantity: 0,
          barcodeValue: 'LOT-bbbbbbbbbbbb',
        },
        {
          id: 'lot-unlabelled',
          inventoryItemId: 'inv-1',
          lotNumber: 'AMX-7777',
          expiryDate: '2098-06-30',
          initialQuantity: 50,
          remainingQuantity: 50,
        },
      ],
      totalElements: 4,
      totalPages: 1,
      size: 200,
      number: 0,
    },
  };

  beforeEach(async () => {
    pharmacySvc = jasmine.createSpyObj('PharmacyService', [
      'reviewForDispense',
      'listStores',
      'getDispenseWorkQueue',
      'listDispensesByPharmacy',
      'listInventoryByPharmacy',
      'listLotsByPharmacy',
      'listDispensableLots',
      'createDispense',
      'cancelDispense',
      'listWitnessCandidates',
      'getDispenseSettings',
      'markReady',
      'handOver',
      'cancelReady',
    ]);
    identityEnded = new Subject<void>();
    authSvc = jasmine.createSpyObj('AuthService', [], {
      currentProfile: () => ({ id: 'user-1' }),
      identityEnded$: identityEnded,
    });
    toastSvc = jasmine.createSpyObj('ToastService', ['success', 'error']);
    deferralSvc = jasmine.createSpyObj('BillingDeferralService', ['counter', 'request', 'list']);
    deferralSvc.counter.and.returnValue(of({ data: { onOpenStay: false, open: [] } }) as never);

    pharmacySvc.listStores.and.returnValue(of(mockPharmacies as any));
    pharmacySvc.getDispenseWorkQueue.and.returnValue(of(mockWorkQueue as any));
    pharmacySvc.listDispensesByPharmacy.and.returnValue(of(mockDispenses as any));
    pharmacySvc.listInventoryByPharmacy.and.returnValue(of(mockInventory as any));
    pharmacySvc.listLotsByPharmacy.and.returnValue(of(mockLots as any));
    pharmacySvc.listDispensableLots.and.returnValue(of({ data: mockLots.data.content } as any));
    pharmacySvc.getDispenseSettings.and.returnValue(
      of({ data: { readyForCollectionEnabled: true } } as any),
    );
    pharmacySvc.listWitnessCandidates.and.returnValue(
      of({ data: [{ userId: 'user-2', displayName: 'Pharmacist B' }] } as any),
    );

    // Roadmap row 4 / T-68 — substitute the offline queue with a stub so the
    // existing dispensing tests don't open the real IndexedDB. The pending$
    // BehaviorSubject keeps the component's subscription happy with a
    // deterministic value.
    const offlineQueueStub: Pick<
      OfflineDispenseQueueService,
      'pending$' | 'pending' | 'enqueue' | 'replayAll' | 'clear'
    > = {
      pending$: new BehaviorSubject<number>(0).asObservable(),
      pending: 0,
      enqueue: () => Promise.resolve({ id: 'k', request: {} as any, enqueuedAt: 0, attempts: 0 }),
      replayAll: () => Promise.resolve({ succeeded: 0, failed: 0, remaining: 0 }),
      clear: () => Promise.resolve(),
    };

    await TestBed.configureTestingModule({
      imports: [DispensingComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: PharmacyService, useValue: pharmacySvc },
        { provide: AuthService, useValue: authSvc },
        { provide: ToastService, useValue: toastSvc },
        { provide: OfflineDispenseQueueService, useValue: offlineQueueStub },
        { provide: BillingDeferralService, useValue: deferralSvc },
      ],
    }).compileComponents();
    // QA D2120: the actions are a pharmacist's (a super-admin only reads the queue).
    TestBed.inject(RoleContextService).setRoles(['ROLE_PHARMACIST']);

    pharmacySvc.reviewForDispense.and.returnValue(of({ data: { alerts: [] } }) as never);
    fixture = TestBed.createComponent(DispensingComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  });

  it('should create', () => {
    expect(component).toBeTruthy();
  });

  it('re-asks for the write capabilities when the pharmacies load', () => {
    const refresh = spyOn(TestBed.inject(ActingCapabilitiesService), 'refresh');
    component['loadPharmacies']();
    expect(refresh).toHaveBeenCalledTimes(1);
  });

  it('closes the dispense form and refuses submission when the hospital denies dispensing', () => {
    component.showForm.set(true);
    spyOn(TestBed.inject(ActingCapabilitiesService), 'canWrite').and.returnValue(false);
    fixture.detectChanges();
    expect(component.canAct).toBeFalse();
    component.selectPrescription(mockWorkQueue.data.content[0]);
    expect(pharmacySvc.reviewForDispense).not.toHaveBeenCalled();
    expect(fixture.nativeElement.querySelector('[data-testid="dispense-form"]')).toBeNull();
    component.submitDispense();
    expect(pharmacySvc.createDispense).not.toHaveBeenCalled();
  });

  it('shows a hint instead of a blank selector when no pharmacy exists (QA D59)', () => {
    const el: HTMLElement = fixture.nativeElement;
    expect(el.querySelector('[data-testid="no-pharmacy-hint"]')).toBeNull();
    expect(el.querySelector('select.pharmacy-select')).not.toBeNull();

    component.pharmacies.set([]);
    fixture.detectChanges();

    expect(el.querySelector('[data-testid="no-pharmacy-hint"]')?.textContent?.trim()).toBe(
      'PHARMACY.NO_PHARMACY_HINT',
    );
    expect(el.querySelector('select.pharmacy-select')).toBeNull();
  });

  it('should load pharmacies on init', () => {
    expect(pharmacySvc.listStores).toHaveBeenCalled();
    expect(component.pharmacies().length).toBe(1);
  });

  it('should load work queue after pharmacies', () => {
    expect(pharmacySvc.getDispenseWorkQueue).toHaveBeenCalled();
    expect(component.workQueue().length).toBe(1);
  });

  describe('QA r117: a queue that could not be read is not an empty queue', () => {
    const host = () => fixture.nativeElement as HTMLElement;
    const shown = (testId: string) => host().querySelector(`[data-testid="${testId}"]`);
    const emptyPage = () => of({ data: { content: [], totalPages: 0 } }) as never;
    const refused = () => throwError(() => ({ status: 504 })) as never;
    const reopen = () => {
      fixture = TestBed.createComponent(DispensingComponent);
      component = fixture.componentInstance;
      fixture.detectChanges();
    };

    it('a failed first read shows the failure with a retry, never « no prescription »', () => {
      pharmacySvc.getDispenseWorkQueue.and.returnValue(refused());
      reopen();

      expect(shown('queue-load-failed')!.textContent).toContain('COMMON.LIST_LOAD_FAILED');
      expect(shown('queue-load-failed')!.querySelector('[role="alert"]')).not.toBeNull();
      expect(shown('queue-empty')).toBeNull();
      expect(host().textContent).not.toContain('PHARMACY.NO_PENDING_RX');
      // No count of a queue nobody read.
      expect(shown('queue-count')!.textContent!.trim()).toBe('—');
    });

    it('« Réessayer » reads the queue again and shows its rows', () => {
      pharmacySvc.getDispenseWorkQueue.and.returnValue(refused());
      reopen();
      pharmacySvc.getDispenseWorkQueue.and.returnValue(of(mockWorkQueue) as never);

      shown('queue-load-failed')!.querySelector('button')!.click();
      fixture.detectChanges();

      expect(shown('queue-load-failed')).toBeNull();
      expect(component.workQueue().length).toBe(1);
      expect(host().querySelector('.queue-table')).not.toBeNull();
      expect(shown('queue-count')!.textContent!.trim()).toBe('1');
    });

    it('a failed refresh keeps the rows on screen and says they may be out of date', () => {
      pharmacySvc.getDispenseWorkQueue.and.returnValue(refused());
      component.loadWorkQueue(true);
      fixture.detectChanges();

      expect(component.workQueue().length).toBe(1);
      expect(host().querySelector('.queue-table')).not.toBeNull();
      expect(shown('queue-load-failed')!.textContent).toContain('COMMON.LIST_STALE');
      expect(shown('queue-load-failed')!.textContent).not.toContain('COMMON.LIST_LOAD_FAILED');
      expect(shown('queue-empty')).toBeNull();

      // The next read that answers clears the notice.
      pharmacySvc.getDispenseWorkQueue.and.returnValue(of(mockWorkQueue) as never);
      shown('queue-load-failed')!.querySelector('button')!.click();
      fixture.detectChanges();
      expect(shown('queue-load-failed')).toBeNull();
    });

    it('a failed read of another page drops the rows of the page before', () => {
      pharmacySvc.getDispenseWorkQueue.and.returnValue(refused());
      component.queuePage = 1;
      component.loadWorkQueue();
      fixture.detectChanges();

      expect(component.workQueue()).toEqual([]);
      expect(shown('queue-load-failed')).not.toBeNull();
      expect(shown('queue-empty')).toBeNull();
    });

    it('a read that answers with no row shows the empty state, and no failure', () => {
      pharmacySvc.getDispenseWorkQueue.and.returnValue(emptyPage());
      component.loadWorkQueue();
      fixture.detectChanges();

      expect(shown('queue-empty')!.textContent).toContain('PHARMACY.NO_PENDING_RX');
      expect(shown('queue-load-failed')).toBeNull();
      expect(shown('queue-count')!.textContent!.trim()).toBe('0');

      // An empty queue whose refresh then fails is no longer known to be empty.
      pharmacySvc.getDispenseWorkQueue.and.returnValue(refused());
      component.loadWorkQueue(true);
      fixture.detectChanges();
      expect(shown('queue-empty')).toBeNull();
      expect(shown('queue-load-failed')).not.toBeNull();
      // Review of #1822: no « 0 » beside « could not load ».
      expect(shown('queue-count')!.textContent!.trim()).toBe('—');
    });

    it('review of #1822: « Réessayer » stays, focused and busy, while the read is on its way', () => {
      pharmacySvc.getDispenseWorkQueue.and.returnValue(refused());
      reopen();
      document.body.appendChild(host());
      const answer = new Subject<never>();
      pharmacySvc.getDispenseWorkQueue.and.returnValue(answer as never);
      const button = shown('queue-load-failed')!.querySelector('button')!;
      button.focus();
      button.click();
      fixture.detectChanges();

      expect(shown('queue-load-failed')!.querySelector('button')).toBe(button);
      expect(document.activeElement).toBe(button);
      expect(button.getAttribute('aria-disabled')).toBe('true');
      expect(host().querySelector('.section-card .loading-bar')).toBeNull();

      answer.next(mockWorkQueue as never);
      fixture.detectChanges();
      expect(shown('queue-load-failed')).toBeNull();
      expect(component.workQueue().length).toBe(1);
      host().remove();
    });

    it('review of #1822: with no pharmacy the sections say there is nothing, and a retry that finds none clears the failure', () => {
      pharmacySvc.listStores.and.returnValue(refused());
      reopen();
      expect(shown('queue-load-failed')).not.toBeNull();

      pharmacySvc.listStores.and.returnValue(of({ content: [] }) as never);
      shown('queue-load-failed')!.querySelector('button')!.click();
      fixture.detectChanges();

      expect(component.queueLoadFailed()).toBeFalse();
      expect(shown('queue-load-failed')).toBeNull();
      expect(shown('queue-empty')!.textContent).toContain('PHARMACY.NO_PENDING_RX');
      expect(shown('dispenses-empty')!.textContent).toContain('PHARMACY.NO_DISPENSES_YET');
      expect(shown('no-pharmacy-hint')).not.toBeNull();
    });

    it('review of #1822: with the pharmacies unread, the recent dispenses show the failure, not an endless loading bar', () => {
      pharmacySvc.listStores.and.returnValue(refused());
      reopen();
      const block = shown('dispenses-no-pharmacy')!;
      expect(block.textContent).toContain('COMMON.LIST_LOAD_FAILED');
      expect(shown('dispenses-empty')).toBeNull();
      expect(block.parentElement!.querySelector('.loading-bar')).toBeNull();

      pharmacySvc.listStores.and.returnValue(of(mockPharmacies) as never);
      block.querySelector('button')!.click();
      fixture.detectChanges();
      expect(shown('dispenses-no-pharmacy')).toBeNull();
      expect(component.recentDispenses().length).toBeGreaterThan(0);
    });

    it('review of #1822: an older answer for the recent dispenses, landing late, changes nothing', () => {
      const older = new Subject<never>();
      const newer = new Subject<never>();
      pharmacySvc.listDispensesByPharmacy.and.returnValues(older as never, newer as never);
      component.retryRecentDispenses();
      component.retryRecentDispenses();

      // The newer read fails; the older one answers after it.
      newer.error({ status: 504 });
      older.next({ data: { content: [] } } as never);
      fixture.detectChanges();
      expect(component.dispensesLoadFailed()).toBeTrue();
      expect(shown('dispenses-load-failed')).not.toBeNull();
      expect(shown('dispenses-empty')).toBeNull();

      // And an older failure does not mark the newer rows as out of date.
      const failing = new Subject<never>();
      pharmacySvc.listDispensesByPharmacy.and.returnValues(
        failing as never,
        of(mockDispenses) as never,
      );
      component.retryRecentDispenses();
      component.retryRecentDispenses();
      failing.error({ status: 504 });
      fixture.detectChanges();
      expect(component.dispensesLoadFailed()).toBeFalse();
      expect(shown('dispenses-load-failed')).toBeNull();
    });

    it('pharmacies that could not be read leave a failure, and the retry reads them again', () => {
      pharmacySvc.listStores.and.returnValue(refused());
      reopen();

      expect(shown('queue-load-failed')).not.toBeNull();
      expect(shown('queue-empty')).toBeNull();

      pharmacySvc.listStores.and.returnValue(of(mockPharmacies) as never);
      shown('queue-load-failed')!.querySelector('button')!.click();
      fixture.detectChanges();
      expect(shown('queue-load-failed')).toBeNull();
      expect(component.workQueue().length).toBe(1);
    });

    it('recent dispenses that could not be read are not « none yet »', () => {
      pharmacySvc.listDispensesByPharmacy.and.returnValue(refused());
      reopen();

      expect(shown('dispenses-load-failed')).not.toBeNull();
      expect(shown('dispenses-empty')).toBeNull();
      expect(host().textContent).not.toContain('PHARMACY.NO_DISPENSES_YET');

      pharmacySvc.listDispensesByPharmacy.and.returnValue(of({ data: { content: [] } }) as never);
      shown('dispenses-load-failed')!.querySelector('button')!.click();
      fixture.detectChanges();
      expect(shown('dispenses-empty')!.textContent).toContain('PHARMACY.NO_DISPENSES_YET');
    });

    it('witnesses that could not be read are not « nobody can witness »', () => {
      pharmacySvc.listWitnessCandidates.and.returnValue(refused());
      reopen();
      expect(component.witnessLoadFailed()).toBeTrue();

      pharmacySvc.listWitnessCandidates.and.returnValue(of({ data: [] }) as never);
      component.loadWitnessCandidates();
      expect(component.witnessLoadFailed()).toBeFalse();
    });
  });

  it('QA D2319: the queue search reads the whole queue for the term, from the first page', () => {
    const box = (fixture.nativeElement as HTMLElement).querySelector<HTMLInputElement>(
      '#queueSearch',
    )!;
    expect(box).withContext('the queue has a search box').not.toBeNull();
    component.queuePage = 1;
    pharmacySvc.getDispenseWorkQueue.calls.reset();
    component.queueSearch = '  Kaboré ';

    component.runQueueSearch();

    expect(component.queuePage).toBe(0);
    expect(pharmacySvc.getDispenseWorkQueue.calls.mostRecent().args).toEqual([
      0,
      20,
      'ALL',
      undefined,
      'Kaboré',
    ]);
    expect(component.queueSearchApplied()).toBe('Kaboré');
  });

  it('QA D2319: a search with no match says so, with the term, not « nothing to dispense »', () => {
    pharmacySvc.getDispenseWorkQueue.and.returnValue(
      of({ data: { content: [], totalPages: 0 } }) as never,
    );
    component.queueSearch = 'zzz';
    component.runQueueSearch();
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('[data-testid="queue-search-empty"]')!.textContent).toContain(
      'PHARMACY.QUEUE_SEARCH_EMPTY',
    );

    // Clearing the box reads the queue itself again.
    pharmacySvc.getDispenseWorkQueue.calls.reset();
    component.clearQueueSearch();
    expect(pharmacySvc.getDispenseWorkQueue.calls.mostRecent().args).toEqual([0, 20, 'ALL']);
    expect(component.queueSearchApplied()).toBe('');
  });

  it('should open dispense form when prescription selected', () => {
    const rx = mockWorkQueue.data.content[0];
    pharmacySvc.reviewForDispense.and.returnValue(
      of({ data: { alerts: ['Check'], prescriberReason: 'Reviewed' } }) as never,
    );
    component.selectPrescription(rx);
    expect(component.review()?.alerts).toEqual(['Check']);
    expect(component.review()?.prescriberReason).toBe('Reviewed');

    expect(component.showForm()).toBeTrue();
    expect(component.form.prescriptionId).toBe('rx-1');
    expect(component.form.patientId).toBe('pat-1');
    expect(component.form.medicationName).toBe('Amoxicillin');
  });

  it('QA D1141: the dispense form starts with the unit the order was written in', () => {
    component.selectPrescription({
      ...mockWorkQueue.data.content[0],
      quantityUnit: 'comprimé',
    } as any);
    expect(component.form.unit).toBe('comprimé');
  });

  it('QA R110-04: a quantity that is not a number says so, once — never also "greater than zero"', async () => {
    const el: HTMLElement = fixture.nativeElement;
    document.body.appendChild(el);
    component.selectPrescription({
      ...mockWorkQueue.data.content[0],
      quantityUnit: 'comprimé',
    } as any);
    fixture.detectChanges();
    // ngModel writes the prefilled quantity a tick later; the pharmacist types after that.
    await new Promise((resolve) => setTimeout(resolve));
    fixture.detectChanges();
    const qty = el.querySelector<HTMLInputElement>('#qtyDispensed')!;
    typeKeys(qty, ['1', 'e'], () => fixture.detectChanges());
    expect(qty.validity.badInput).toBeTrue();
    expect(component.dispenseBlockReason(false) ?? '').not.toContain('SUBMIT_GUARD.QUANTITY');

    el.querySelector<HTMLButtonElement>('[data-testid="dispense-submit"]')!.click();
    fixture.detectChanges();
    expect(pharmacySvc.createDispense).not.toHaveBeenCalled();
    const said = el.querySelector('[data-testid="submit-guard-reason"]')?.textContent ?? '';
    expect(said).toContain('COMMON.NUMBER_INVALID');
    expect(said).not.toContain('SUBMIT_GUARD.QUANTITY');
    expect(el.querySelectorAll('#qtyDispensed-invalid-msg').length).toBe(1);
    expect(el.querySelector('#qtyDispensed-invalid-msg')?.textContent).toBe(
      'COMMON.NUMBER_INVALID',
    );
    expect(qty.validity.badInput).toBeTrue();
    // An empty quantity still says "greater than zero" (negative control).
    qty.select();
    document.execCommand('delete');
    fixture.detectChanges();
    expect(component.dispenseBlockReason(false)).toContain('SUBMIT_GUARD.QUANTITY');
    el.remove();
  });

  it('QA D1124 / D1141: "Dispenser" stays clickable and says why it refuses (no unit, no attestation)', () => {
    component.selectPrescription({ ...mockWorkQueue.data.content[0], quantityUnit: '' } as any);
    component.form.quantityDispensed = 30;
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    const submit = el.querySelector<HTMLButtonElement>('[data-testid="dispense-submit"]')!;
    expect(submit.disabled).toBeFalse();

    submit.click();
    fixture.detectChanges();
    expect(pharmacySvc.createDispense).not.toHaveBeenCalled();
    // QA D1256 class (round 27): every gap on the first press — the unit AND
    // the attestation (it said the unit, then the attestation on the next press).
    const first = el.querySelector('[data-testid="submit-guard-reason"]')?.textContent ?? '';
    expect(first).toContain('SUBMIT_GUARD.UNIT');
    expect(first).toContain('SUBMIT_GUARD.ATTESTATION');
    expect(el.querySelector('#unit')!.getAttribute('aria-invalid')).toBe('true');

    component.form.unit = 'comprimé';
    fixture.detectChanges();
    submit.click();
    fixture.detectChanges();
    expect(pharmacySvc.createDispense).not.toHaveBeenCalled();
    const second = el.querySelector('[data-testid="submit-guard-reason"]')?.textContent ?? '';
    expect(second).toContain('SUBMIT_GUARD.ATTESTATION');
    expect(second).not.toContain('SUBMIT_GUARD.UNIT');
  });

  it('should close form', () => {
    component.showForm.set(true);
    component.closeForm();

    expect(component.showForm()).toBeFalse();
    expect(component.selectedPrescription).toBeNull();
  });

  it('should dispense medication', () => {
    const mockResponse = { data: { id: 'd-new', status: 'COMPLETED' } };
    pharmacySvc.createDispense.and.returnValue(of(mockResponse as any));

    component.form = {
      prescriptionId: 'rx-1',
      patientId: 'pat-1',
      pharmacyId: 'ph-1',
      dispensedBy: 'user-1',
      medicationName: 'Amoxicillin',
      quantityRequested: 30,
      quantityDispensed: 30,
    };
    // The form is on screen when it is submitted (review of #1750: a closed form's answer is a late one).
    component.showForm.set(true);
    component.submitDispense();

    expect(pharmacySvc.createDispense).toHaveBeenCalledWith(component.form);
    expect(toastSvc.success).toHaveBeenCalledWith('PHARMACY.DISPENSE_SUCCESS');
    expect(component.showForm()).toBeFalse();
  });

  it('QA D512: the pharmacist attestation is sent as verifiedBy, and only when ticked', () => {
    pharmacySvc.createDispense.and.returnValue(of({ data: { id: 'd-new' } } as any));
    const form = {
      prescriptionId: 'rx-1',
      patientId: 'pat-1',
      pharmacyId: 'ph-1',
      dispensedBy: 'user-1',
      medicationName: 'Amoxicillin',
      quantityRequested: 30,
      quantityDispensed: 30,
    };
    component.form = { ...form };
    component.verifyAttested.set(false);
    component.submitDispense();
    expect(pharmacySvc.createDispense.calls.mostRecent().args[0].verifiedBy).toBeUndefined();

    component.form = { ...form };
    component.verifyAttested.set(true);
    component.submitDispense();
    expect(pharmacySvc.createDispense.calls.mostRecent().args[0].verifiedBy).toBe('user-1');
  });

  it('should show error on dispense failure', () => {
    pharmacySvc.createDispense.and.returnValue(
      throwError(() => ({ status: 409, error: { message: 'Insufficient stock' } })),
    );

    component.form = {
      prescriptionId: 'rx-1',
      patientId: 'pat-1',
      pharmacyId: 'ph-1',
      dispensedBy: 'user-1',
      medicationName: 'Amoxicillin',
      quantityRequested: 30,
      quantityDispensed: 30,
    };
    // The form is on screen when it is submitted (review of #1750: a closed form's answer is a late one).
    component.showForm.set(true);
    component.submitDispense();

    expect(toastSvc.error).toHaveBeenCalledWith('Insufficient stock');
  });

  it('QA D1102 class: a serious interaction refusal opens the override field and the reason is sent', () => {
    const message = 'A serious interaction alert stops this dispense: [major] A ↔ B: bleeding.';
    pharmacySvc.createDispense.and.returnValue(
      throwError(() => ({
        status: 422,
        error: {
          message,
          cdsAdvisories: [{ summary: '[major] A ↔ B: bleeding', indicator: 'critical' }],
        },
      })),
    );
    const form = {
      prescriptionId: 'rx-1',
      patientId: 'pat-1',
      pharmacyId: 'ph-1',
      dispensedBy: 'user-1',
      medicationName: 'Amoxicillin',
      quantityRequested: 30,
      quantityDispensed: 30,
    };
    component.form = { ...form };
    component.showForm.set(true);
    component.submitDispense();
    fixture.detectChanges();

    expect(toastSvc.error).toHaveBeenCalledWith(message);
    expect(component.cdsAlerts()).toEqual(['[major] A ↔ B: bleeding']);
    expect(
      (fixture.nativeElement as HTMLElement).querySelector('[data-testid="cds-override-reason"]'),
    ).not.toBeNull();

    pharmacySvc.createDispense.and.returnValue(of({ data: { id: 'd-new' } } as any));
    component.form.cdsOverrideReason = '  Benefit outweighs the risk, INR monitored  ';
    component.submitDispense();
    expect(pharmacySvc.createDispense.calls.mostRecent().args[0].cdsOverrideReason).toBe(
      'Benefit outweighs the risk, INR monitored',
    );
  });

  it('should cancel dispense', () => {
    // QA D1069 (declared change): the cancel is no longer a bare confirm(); it
    // opens the panel that asks why, and sends the reason.
    const confirmSpy = spyOn(window, 'confirm').and.returnValue(true);
    const mockResponse = { data: { id: 'd-1', status: 'CANCELLED' } };
    pharmacySvc.cancelDispense.and.returnValue(of(mockResponse as any));

    component.cancelDispense('d-1');
    expect(confirmSpy).not.toHaveBeenCalled();
    expect(pharmacySvc.cancelDispense).not.toHaveBeenCalled();
    component.dispenseCancelReason = '  Erreur de patient  ';
    component.confirmWitnessedCancel();

    expect(pharmacySvc.cancelDispense).toHaveBeenCalledWith(
      'd-1',
      'Erreur de patient',
      undefined,
      false,
    );
    expect(toastSvc.success).toHaveBeenCalledWith('PHARMACY.DISPENSE_CANCELLED');
  });

  it('a cancelled fill goes to quarantine; a pharmacist may sign the closed circuit of an inpatient fill only', () => {
    pharmacySvc.cancelDispense.and.returnValue(of({ data: { id: 'd-1' } } as any));
    (authSvc as any).hasAnyRole = (roles: string[]) => roles.includes('ROLE_PHARMACIST');
    // An outpatient fill: the sign-off is not offered, and never sent.
    component.recentDispenses.set([{ id: 'd-1', status: 'COMPLETED' } as any]);
    component.cancelDispense('d-1');
    expect(component.cancelClosedCircuitOffered()).toBeFalse();
    component.cancelClosedCircuit = true;
    component.dispenseCancelReason = 'Erreur';
    component.confirmWitnessedCancel();
    expect(pharmacySvc.cancelDispense).toHaveBeenCalledWith('d-1', 'Erreur', undefined, false);

    // An inpatient order's fill: offered, unticked by default, sent only when ticked.
    component.recentDispenses.set([
      { id: 'd-2', status: 'COMPLETED', closedCircuitEligible: true } as any,
    ]);
    component.cancelDispense('d-2');
    expect(component.cancelClosedCircuitOffered()).toBeTrue();
    expect(component.cancelClosedCircuit).toBeFalse();
    component.cancelClosedCircuit = true;
    component.dispenseCancelReason = 'Dose non administrée';
    component.confirmWitnessedCancel();
    expect(pharmacySvc.cancelDispense).toHaveBeenCalledWith(
      'd-2',
      'Dose non administrée',
      undefined,
      true,
    );

    // Someone who is not a pharmacist is not offered it.
    (authSvc as any).hasAnyRole = () => false;
    component.cancelDispense('d-2');
    expect(component.cancelClosedCircuitOffered()).toBeFalse();
  });

  it('QA D1069: a cancel with no reason is refused where the reason is typed, never sent', () => {
    pharmacySvc.cancelDispense.and.returnValue(of({ data: { id: 'd-1' } } as any));
    component.recentDispenses.set([
      { id: 'd-1', medicationName: 'Amoxicillin', status: 'COMPLETED' } as any,
    ]);
    fixture.detectChanges();

    component.cancelDispense('d-1');
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    const reason = el.querySelector<HTMLTextAreaElement>(
      '[data-testid="cancel-witness"] #dispenseCancelReason',
    );
    expect(reason).not.toBeNull();
    // An ordinary fill asks for no witness.
    expect(el.querySelector('#cancelWitness')).toBeNull();
    const confirmButton = Array.from(
      el.querySelectorAll<HTMLButtonElement>('[data-testid="cancel-witness"] button'),
    ).find((b) => b.textContent?.includes('COMMON.CONFIRM'))!;
    expect(confirmButton.disabled).toBeFalse();

    confirmButton.click();
    fixture.detectChanges();

    expect(pharmacySvc.cancelDispense).not.toHaveBeenCalled();
    expect(toastSvc.error).toHaveBeenCalledWith('PHARMACY.CANCEL_REASON_REQUIRED');
    expect(reason!.getAttribute('aria-invalid')).toBe('true');
  });

  // QA D1307 (round 28): the row's cancel button opened the reason form ABOVE
  // the table and kept the focus; a keyboard user never reached the reason.
  it('QA D1307: the cancel form takes the keyboard, and Escape on it gives focus back to the row', async () => {
    const settle = () => new Promise((resolve) => setTimeout(resolve, 0));
    component.recentDispenses.set([
      { id: 'd-1', medicationName: 'Paracétamol', status: 'COMPLETED', patientName: 'Awa' } as any,
    ]);
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    document.body.appendChild(el);
    try {
      const rowButton = el
        .querySelector('[data-testid="recent-dispense-patient"]')!
        .closest('tr')!
        .querySelector<HTMLButtonElement>('button.btn-action')!;
      rowButton.focus();
      rowButton.click();
      fixture.detectChanges();
      await settle();
      await settle();
      expect(document.activeElement).toBe(el.querySelector('#dispenseCancelReason'));

      // Nothing typed: Escape closes the form and the row's button has the keyboard again.
      document.activeElement!.dispatchEvent(
        new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true }),
      );
      fixture.detectChanges();
      await settle();
      await settle();
      expect(el.querySelector('[data-testid="cancel-witness"]')).toBeNull();
      expect(document.activeElement).toBe(rowButton);
    } finally {
      el.remove();
    }
  });

  // QA D1335 (round 29): the queue's "Dispenser" opened the form above the
  // queue and left focus on the row; Escape did nothing.
  it('QA D1335: the dispense form takes the keyboard, Escape closes it, focus goes back to the row', async () => {
    const settle = () => new Promise((resolve) => setTimeout(resolve, 0));
    const el: HTMLElement = fixture.nativeElement;
    document.body.appendChild(el);
    try {
      fixture.detectChanges();
      const row = el.querySelector<HTMLButtonElement>('[data-testid="rx-dispense-rx-1"]')!;
      row.focus();
      row.click();
      fixture.detectChanges();
      await settle();
      await settle();
      const form = el.querySelector('[data-testid="dispense-form"]')!;
      expect(form).not.toBeNull();
      expect(form.contains(document.activeElement)).withContext('focus is in the form').toBeTrue();
      document.activeElement!.dispatchEvent(
        new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true }),
      );
      fixture.detectChanges();
      await settle();
      await settle();
      expect(el.querySelector('[data-testid="dispense-form"]')).toBeNull();
      expect(document.activeElement?.getAttribute('data-testid')).toBe('rx-dispense-rx-1');
    } finally {
      el.remove();
    }
  });

  // QA D1336 (round 29): after a cancel the history reloaded and focus went
  // to another patient's claim button in the queue.
  it('QA D1336: after a dispense cancel, focus is on the history heading, not a queue row', async () => {
    const settle = () => new Promise((resolve) => setTimeout(resolve, 0));
    pharmacySvc.cancelDispense.and.returnValue(of({ data: { id: 'd-1' } } as any));
    const el: HTMLElement = fixture.nativeElement;
    document.body.appendChild(el);
    try {
      component.recentDispenses.set([
        {
          id: 'd-1',
          medicationName: 'Paracétamol',
          status: 'COMPLETED',
          patientName: 'Awa',
        } as any,
      ]);
      fixture.detectChanges();
      component.cancelDispense('d-1');
      fixture.detectChanges();
      await settle();
      component.dispenseCancelReason = 'Mauvais patient';
      component.confirmWitnessedCancel();
      fixture.detectChanges();
      await settle();
      await settle();
      expect(document.activeElement?.id).toBe('recent-dispenses-title');
    } finally {
      el.remove();
    }
  });

  // ── QA D654: a controlled substance moves only in front of a witness ──

  function makeAmoxicillinControlled(): void {
    component.inventoryItems.set([
      {
        id: 'inv-1',
        medicationCatalogItemId: 'cat-1',
        medicationName: 'Morphine',
        quantityOnHand: 100,
        controlled: true,
        freeOfChargeReason: 'Programme national (fixture)',
      } as any,
    ]);
  }

  it('QA D654: a fill from a controlled lot shows the witness picker and sends the witness', () => {
    pharmacySvc.createDispense.and.returnValue(of({ data: { id: 'd-new' } } as any));
    makeAmoxicillinControlled();
    component.selectPrescription(mockWorkQueue.data.content[0]);
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    // QA D964: the shortest-dated lot is pre-selected, so the witness picker
    // of a controlled lot shows as soon as the form opens.
    expect(component.form.stockLotId).toBeTruthy();

    component.form.stockLotId = 'lot-fresh';
    component.onLotChange();
    // QA D964: a later lot needs its reason; the dispense now refuses without one (round 19).
    component.form.fefoOverrideReason = 'Lot entamé à finir';
    fixture.detectChanges();
    const picker = el.querySelector<HTMLSelectElement>('#dispWitness');
    expect(picker).not.toBeNull();
    expect(picker!.textContent).toContain('Pharmacist B');

    component.submitDispense();
    expect(pharmacySvc.createDispense).not.toHaveBeenCalled();
    expect(toastSvc.error).toHaveBeenCalledWith('PHARMACY.WITNESS_REQUIRED');

    // QA r99: a witness named but not confirmed sends nothing, and the form says why.
    component.form.witnessedBy = 'user-2';
    fixture.detectChanges();
    expect(component.dispenseBlockReason(false)).toContain('SUBMIT_GUARD.WITNESS_CONFIRM');
    component.submitDispense();
    expect(pharmacySvc.createDispense).not.toHaveBeenCalled();
    expect(toastSvc.error).toHaveBeenCalledWith('SUBMIT_GUARD.WITNESS_CONFIRM');

    // The picker's own confirmation output for that witness releases the fill.
    const confirmer = fixture.debugElement.query(By.directive(WitnessConfirmComponent))
      .componentInstance as WitnessConfirmComponent;
    confirmer.confirmed.emit({
      witnessedBy: 'user-2',
      method: 'PASSWORD',
      confirmedAt: '2026-12-13T10:00:00',
      expiresAt: new Date(Date.now() + 300000).toISOString(),
    });
    expect(component.dispenseBlockReason(false) ?? '').not.toContain('SUBMIT_GUARD.WITNESS');
    component.submitDispense();
    expect(pharmacySvc.createDispense.calls.mostRecent().args[0].witnessedBy).toBe('user-2');

    // Another witness is not the one who confirmed.
    pharmacySvc.createDispense.calls.reset();
    component.form.witnessedBy = 'user-3';
    expect(component.dispenseBlockReason(false)).toContain('SUBMIT_GUARD.WITNESS_CONFIRM');
    component.submitDispense();
    expect(pharmacySvc.createDispense).not.toHaveBeenCalled();
  });

  it('QA D1089 class: a later lot with no FEFO reason is refused under the reason, not by a dead button', () => {
    component.selectPrescription(mockWorkQueue.data.content[0] as any);
    component.form.quantityDispensed = 30;
    component.form.stockLotId = 'lot-fresh';
    component.onLotChange();
    component.verifyAttested.set(true);
    fixture.detectChanges();
    expect(component.fefoReasonMissing()).toBeTrue();
    const el: HTMLElement = fixture.nativeElement;
    const submit = el.querySelector<HTMLButtonElement>('.form-actions button[type="submit"]')!;
    expect(submit.disabled).toBeFalse();

    component.submitDispense();
    fixture.detectChanges();

    expect(pharmacySvc.createDispense).not.toHaveBeenCalled();
    expect(el.querySelector('#fefoReason')!.getAttribute('aria-invalid')).toBe('true');
  });

  it('policy rule 6: a priced one-step fill leaves on an approved deferral or an urgency override, never on the pharmacist’s own reason; « Prête » sends neither', () => {
    pharmacySvc.createDispense.and.returnValue(of({ data: { id: 'd-new' } } as any));
    pharmacySvc.markReady.and.returnValue(of({ data: { id: 'd-ready' } } as any));
    component.inventoryItems.set([
      {
        id: 'inv-1',
        medicationCatalogItemId: 'cat-1',
        medicationName: 'Amoxicilline',
        quantityOnHand: 100,
        unitPrice: 100,
      } as any,
    ]);
    component.selectPrescription(mockWorkQueue.data.content[0]);
    component.form.quantityDispensed = 10;
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    expect(component.form.stockLotId).toBeTruthy();
    expect(component.oneStepCharge()).toBe(1000);
    // The pharmacist's own « à facturer » reason box is gone; the deferral choice stands in its place.
    expect(el.querySelector('#dispDeferReason')).toBeNull();
    expect(
      el.querySelector('[data-testid="dispense-defer"] app-billing-deferral-choice'),
    ).not.toBeNull();
    expect(deferralSvc.counter).toHaveBeenCalledWith(mockWorkQueue.data.content[0].id);

    // Nothing chosen: the fill does not leave, and the option is marked.
    component.submitDispense();
    fixture.detectChanges();
    expect(pharmacySvc.createDispense).not.toHaveBeenCalled();
    expect(toastSvc.error).toHaveBeenCalledWith('PHARMACY_MONEY.DEFERRAL.CHOICE_REQUIRED');
    expect(el.querySelector('#dispense-deferral-mode-urgency')!.getAttribute('aria-invalid')).toBe(
      'true',
    );

    // An urgency override, with its reason.
    el.querySelector<HTMLInputElement>('[data-testid="deferral-use-urgency"]')!.click();
    fixture.detectChanges();
    const reason = el.querySelector<HTMLTextAreaElement>(
      '[data-testid="deferral-urgency-reason"]',
    )!;
    reason.value = '  Crise, caisse fermée ';
    reason.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    component.submitDispense();
    const sent = pharmacySvc.createDispense.calls.mostRecent().args[0] as unknown as Record<
      string,
      unknown
    >;
    expect(sent['billingUrgencyReason']).toBe('Crise, caisse fermée');
    expect('billingDeferralId' in sent).toBeFalse();
    expect('billingDeferredReason' in sent).toBeFalse();

    // A prepared fill is paid or deferred at hand-over: neither travels with « Prête ».
    component.selectPrescription(mockWorkQueue.data.content[0]);
    component.submitReady();
    const ready = pharmacySvc.markReady.calls.mostRecent().args[0] as unknown as Record<
      string,
      unknown
    >;
    expect('billingUrgencyReason' in ready).toBeFalse();
    expect('billingDeferralId' in ready).toBeFalse();
  });

  it('policy rule 6: a deferral somebody else approved travels with a priced one-step fill', () => {
    pharmacySvc.createDispense.and.returnValue(of({ data: { id: 'd-new' } } as any));
    deferralSvc.counter.and.returnValue(
      of({
        data: {
          onOpenStay: false,
          open: [
            {
              id: 'def-1',
              prescriptionId: 'rx-1',
              patientId: 'p-1',
              kind: 'OUTPATIENT_CREDIT',
              status: 'APPROVED',
              requestedAt: '2026-11-20T09:00:00',
              canDecide: false,
              canReview: false,
              canExecute: true,
            },
          ],
        },
      }) as never,
    );
    component.inventoryItems.set([
      {
        id: 'inv-1',
        medicationCatalogItemId: 'cat-1',
        medicationName: 'Amoxicilline',
        quantityOnHand: 100,
        unitPrice: 100,
      } as any,
    ]);
    component.selectPrescription(mockWorkQueue.data.content[0]);
    component.form.quantityDispensed = 10;
    fixture.detectChanges();

    component.submitDispense();

    const sent = pharmacySvc.createDispense.calls.mostRecent().args[0] as unknown as Record<
      string,
      unknown
    >;
    expect(sent['billingDeferralId']).toBe('def-1');
    expect('billingUrgencyReason' in sent).toBeFalse();
  });

  it('policy rule 6: an inpatient item needs no choice: it goes on the account of the stay', () => {
    pharmacySvc.createDispense.and.returnValue(of({ data: { id: 'd-new' } } as any));
    deferralSvc.counter.and.returnValue(of({ data: { onOpenStay: true, open: [] } }) as never);
    component.inventoryItems.set([
      {
        id: 'inv-1',
        medicationCatalogItemId: 'cat-1',
        medicationName: 'Amoxicilline',
        quantityOnHand: 100,
        unitPrice: 100,
      } as any,
    ]);
    component.selectPrescription(mockWorkQueue.data.content[0]);
    component.form.quantityDispensed = 10;
    fixture.detectChanges();
    expect(
      fixture.nativeElement.querySelector('[data-testid="deferral-open-stay"]'),
    ).not.toBeNull();

    component.submitDispense();

    expect(pharmacySvc.createDispense).toHaveBeenCalled();
    const sent = pharmacySvc.createDispense.calls.mostRecent().args[0] as unknown as Record<
      string,
      unknown
    >;
    expect('billingDeferralId' in sent).toBeFalse();
    expect('billingUrgencyReason' in sent).toBeFalse();
  });

  it('review of #1239: a free one-step fill shows no deferral choice, until the server refuses it as unpaid', () => {
    // Review of #1380 (F3): the item is documented as free here (an unpriced one asks for an urgency reason).
    component.inventoryItems.set([
      {
        id: 'inv-1',
        medicationCatalogItemId: 'cat-1',
        medicationName: 'Amoxicilline',
        quantityOnHand: 100,
        unitPrice: null,
        freeOfChargeReason: 'Programme national',
      } as any,
    ]);
    component.selectPrescription(mockWorkQueue.data.content[0]);
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    expect(component.oneStepCharge()).toBe(0);
    expect(el.querySelector('app-billing-deferral-choice')).toBeNull();

    pharmacySvc.createDispense.and.returnValue(
      throwError(() => ({
        status: 400,
        error: { message: 'Non payée', fieldErrors: { billingDeferralId: 'Non payée' } },
      })),
    );
    component.submitDispense();
    fixture.detectChanges();
    expect(component.deferReasonAsked()).toBeTrue();
    expect(el.querySelector('app-billing-deferral-choice')).not.toBeNull();
  });

  it('QA D654: an ordinary lot sends no witness', () => {
    pharmacySvc.createDispense.and.returnValue(of({ data: { id: 'd-new' } } as any));
    component.selectPrescription(mockWorkQueue.data.content[0]);
    component.form.stockLotId = 'lot-fresh';
    component.form.witnessedBy = 'user-2';
    component.onLotChange();
    // QA D964: a later lot needs its reason; the dispense now refuses without one (round 19).
    component.form.fefoOverrideReason = 'Lot entamé à finir';
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('#dispWitness')).toBeNull();
    component.submitDispense();
    expect(pharmacySvc.createDispense.calls.mostRecent().args[0].witnessedBy).toBeUndefined();
  });

  it('requires fresh confirmation after a witness change or expiry', () => {
    component.changeWitness('a');
    component.confirmWitness({ witnessedBy: 'a', expiresAt: '2099-01-01T00:00:00' });
    expect(component.dispWitnessConfirmed()).toBeTrue();
    component.changeWitness('b');
    component.changeWitness('a');
    expect(component.dispWitnessConfirmed()).toBeFalse();
    component.confirmWitness({ witnessedBy: 'a', expiresAt: '2000-01-01T00:00:00' });
    expect(component.dispWitnessConfirmed()).toBeFalse();
  });

  it('QA D654: cancelling a controlled fill asks for the witness and sends it', () => {
    const confirmSpy = spyOn(window, 'confirm').and.returnValue(true);
    pharmacySvc.cancelDispense.and.returnValue(of({ data: { id: 'd-1' } } as any));
    makeAmoxicillinControlled();
    component.recentDispenses.set([
      {
        id: 'd-1',
        medicationName: 'Morphine',
        medicationCatalogItemId: 'cat-1',
        stockLotId: 'lot-fresh',
        status: 'COMPLETED',
      } as any,
    ]);
    fixture.detectChanges();

    component.cancelDispense('d-1');
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    expect(confirmSpy).not.toHaveBeenCalled();
    expect(pharmacySvc.cancelDispense).not.toHaveBeenCalled();
    expect(el.querySelector('[data-testid="cancel-witness"] #cancelWitness')).not.toBeNull();

    component.dispenseCancelReason = 'Mauvais lot';
    component.confirmWitnessedCancel();
    expect(pharmacySvc.cancelDispense).not.toHaveBeenCalled();
    expect(toastSvc.error).toHaveBeenCalledWith('PHARMACY.WITNESS_REQUIRED');

    component.cancelWitnessId = 'user-2';
    component.confirmWitnessedCancel();
    fixture.detectChanges();
    expect(pharmacySvc.cancelDispense).toHaveBeenCalledWith('d-1', 'Mauvais lot', 'user-2', false);
    expect(el.querySelector('[data-testid="cancel-witness"]')).toBeNull();
  });

  // ── Tier 2 item 34 — the lot picker and the counter-side scan ────────

  it('asks for the lots of the prescribed drug only (QA D241)', () => {
    expect(component.dispensableLots()).toEqual([]);

    component.selectPrescription(mockWorkQueue.data.content[0] as any);

    expect(pharmacySvc.listDispensableLots).toHaveBeenCalledWith(
      mockWorkQueue.data.content[0].id,
      component.selectedPharmacyId,
    );
    expect(pharmacySvc.listLotsByPharmacy).not.toHaveBeenCalled();
  });

  it('offers real stock lots, not inventory items', () => {
    // The defect this replaces: the picker listed inventory items and put
    // their ids into stockLotId, so the backend looked each one up in the
    // stock-lot table and 404'd. Selecting a lot could never succeed.
    component.selectPrescription(mockWorkQueue.data.content[0] as any);
    const ids = component.dispensableLots().map((lot) => lot.id);

    expect(ids).toContain('lot-fresh');
    expect(ids).not.toContain('inv-1');
  });

  it('QA D710: treats a lot expiring today as expired, and tomorrow as good', () => {
    const d = new Date();
    const iso = (x: Date) =>
      `${x.getFullYear()}-${String(x.getMonth() + 1).padStart(2, '0')}-${String(x.getDate()).padStart(2, '0')}`;
    const tomorrow = new Date(d.getFullYear(), d.getMonth(), d.getDate() + 1);
    expect(component.isExpired({ expiryDate: iso(d) } as any)).toBeTrue();
    expect(component.isExpired({ expiryDate: iso(tomorrow) } as any)).toBeFalse();
  });

  it('keeps expired and empty lots out of the picker', () => {
    component.selectPrescription(mockWorkQueue.data.content[0] as any);
    const ids = component.dispensableLots().map((lot) => lot.id);

    expect(ids).not.toContain('lot-expired');
    expect(ids).not.toContain('lot-empty');
  });

  it('offers the shortest-dated lot first so stock is used before it expires', () => {
    component.selectPrescription(mockWorkQueue.data.content[0] as any);
    const ids = component.dispensableLots().map((lot) => lot.id);

    // lot-unlabelled expires 2098, lot-fresh 2099.
    expect(ids[0]).toBe('lot-unlabelled');
  });

  it('clears a product scan when the lot changes', () => {
    component.selectPrescription(mockWorkQueue.data.content[0] as any);
    // The scan was taken against the previous pack; carrying it over would
    // send the server a value that cannot match the new lot.
    component.form.stockLotId = 'lot-fresh';
    component.onLotChange();
    component.form.productScanValue = 'LOT-4f2a91c07b3e';

    component.form.stockLotId = 'lot-unlabelled';
    component.onLotChange();

    expect(component.form.productScanValue).toBe('');
    expect(component.selectedLot()?.id).toBe('lot-unlabelled');
  });

  it('sends the scan values through to the backend', () => {
    pharmacySvc.createDispense.and.returnValue(of({ data: { id: 'd-2' } } as any));
    component.selectPrescription(mockWorkQueue.data.content[0] as any);
    component.form.quantityDispensed = 30;
    component.form.stockLotId = 'lot-fresh';
    component.onLotChange();
    // QA D964: a later lot needs its reason; the dispense now refuses without one (round 19).
    component.form.fefoOverrideReason = 'Lot entamé à finir';
    component.form.patientScanValue = 'pat-1';
    component.form.productScanValue = 'LOT-4f2a91c07b3e';

    component.submitDispense();

    const sent = pharmacySvc.createDispense.calls.mostRecent().args[0];
    expect(sent.patientScanValue).toBe('pat-1');
    expect(sent.productScanValue).toBe('LOT-4f2a91c07b3e');
    expect(sent.stockLotId).toBe('lot-fresh');
  });

  it('starts every new dispense with the previous scans cleared', () => {
    // Otherwise the wristband from the last patient at the counter would be
    // submitted against the next one, and the server would refuse a dispense
    // that is actually correct.
    component.form.patientScanValue = 'pat-1';
    component.form.productScanValue = 'LOT-4f2a91c07b3e';

    component.selectPrescription(mockWorkQueue.data.content[0] as any);

    expect(component.form.patientScanValue).toBe('');
    expect(component.form.productScanValue).toBe('');
  });

  it('should return correct badge class for status', () => {
    expect(component.getStatusClass('COMPLETED')).toBe('badge-success');
    expect(component.getStatusClass('PARTIAL')).toBe('badge-warning');
    expect(component.getStatusClass('CANCELLED')).toBe('badge-danger');
    expect(component.getStatusClass('PENDING')).toBe('badge-info');
  });

  it('should handle pagination', () => {
    component.queueTotalPages = 3;
    component.queuePage = 0;

    component.nextPage();
    expect(component.queuePage).toBe(1);

    component.prevPage();
    expect(component.queuePage).toBe(0);

    component.prevPage();
    expect(component.queuePage).toBe(0); // Should not go below 0
  });
  // ── G15 — ready for collection ───────────────────────────────────────

  const preparedRow = {
    id: 'rx-ready',
    medicationName: 'Amoxicillin',
    quantity: 30,
    status: 'SIGNED',
    patient: { id: 'pat-1', firstName: 'John', lastName: 'Doe' },
    readyForCollection: {
      dispenseId: 'd-ready',
      readyAt: '2026-10-06T09:00:00',
      preparedByName: 'Awa Ouedraogo',
      quantity: 30,
      unit: 'tablets',
    },
  };

  function showQueue(rows: unknown[]): void {
    component.workQueue.set(rows as any);
    fixture.detectChanges();
  }

  function byTestId(id: string): HTMLElement | null {
    return fixture.nativeElement.querySelector(`[data-testid="${id}"]`);
  }

  it('reads the ready-for-collection switch from the server', () => {
    expect(pharmacySvc.getDispenseSettings).toHaveBeenCalled();
    expect(component.readyForCollectionEnabled()).toBeTrue();
  });

  it('shows Mark ready next to Dispense only when the server switch is on', () => {
    component.selectPrescription(mockWorkQueue.data.content[0]);
    fixture.detectChanges();
    expect(byTestId('mark-ready')).not.toBeNull();

    component.readyForCollectionEnabled.set(false);
    fixture.detectChanges();
    expect(byTestId('mark-ready')).toBeNull();
  });

  it('keeps Mark ready hidden when the settings cannot be read', () => {
    pharmacySvc.getDispenseSettings.and.returnValue(throwError(() => new Error('down')));
    const again = TestBed.createComponent(DispensingComponent);
    again.detectChanges();
    expect(again.componentInstance.readyForCollectionEnabled()).toBeFalse();
  });

  it('marks ready through its own endpoint, never sending a wristband scan', () => {
    pharmacySvc.markReady.and.returnValue(of({ data: { id: 'd-new', status: 'PENDING' } } as any));
    component.form = {
      prescriptionId: 'rx-1',
      patientId: 'pat-1',
      pharmacyId: 'ph-1',
      dispensedBy: 'user-1',
      medicationName: 'Amoxicillin',
      quantityRequested: 30,
      quantityDispensed: 30,
      patientScanValue: 'someone',
    };

    // The form is on screen when it is submitted (review of #1750: a closed form's answer is a late one).
    component.showForm.set(true);
    component.submitReady();

    expect(pharmacySvc.markReady).toHaveBeenCalledWith(
      jasmine.objectContaining({ prescriptionId: 'rx-1', patientScanValue: '' }),
    );
    expect(pharmacySvc.createDispense).not.toHaveBeenCalled();
    expect(toastSvc.success).toHaveBeenCalledWith('PHARMACY.READY_SUCCESS');
  });

  it('a prepared row offers Hand over and Cancel preparation instead of Dispense and Route', () => {
    showQueue([preparedRow, mockWorkQueue.data.content[0]]);

    expect(byTestId('rx-hand-over-rx-ready')).not.toBeNull();
    expect(byTestId('rx-cancel-ready-rx-ready')).not.toBeNull();
    expect(byTestId('rx-dispense-rx-ready')).toBeNull();
    expect(byTestId('rx-ready-rx-ready')).not.toBeNull();
    // the plain row keeps Dispense and has no hand-over
    expect(byTestId('rx-dispense-rx-1')).not.toBeNull();
    expect(byTestId('rx-hand-over-rx-1')).toBeNull();
    // and no "ask the prescriber" control on the prepared row: the server
    // refuses a question while a fill is waiting (AC-10)
    const rows = fixture.debugElement.queryAll(By.css('tbody tr'));
    const prepared = rows.find((r) => r.query(By.css('[data-testid="rx-ready-rx-ready"]')));
    const plain = rows.find((r) => r.query(By.css('[data-testid="rx-dispense-rx-1"]')));
    expect(prepared?.query(By.css('app-prescription-clarification'))).toBeNull();
    expect(plain?.query(By.css('app-prescription-clarification'))).not.toBeNull();
  });

  it('QA D3942: the queue and the hand-over card name the product prepared and the substitution', () => {
    const substituted = {
      ...preparedRow,
      medicationName: 'P77 Ibuprofène 400 mg',
      readyForCollection: {
        ...preparedRow.readyForCollection,
        medicationName: 'P77 Ibuprofène 200 mg',
        substitution: true,
        substitutionReason: 'Rupture du 400 mg',
      },
    };
    showQueue([substituted]);
    expect(byTestId('rx-ready-sub-rx-ready')).not.toBeNull();
    expect(component.preparedProduct(substituted as any)).toBe('P77 Ibuprofène 200 mg');

    component.openHandOver(substituted as any);
    fixture.detectChanges();
    expect(byTestId('ready-product')?.textContent).toContain('P77 Ibuprofène 200 mg');
    expect(byTestId('ready-product')?.textContent).not.toContain('400 mg');
    expect(byTestId('ready-substitution')?.textContent).toContain('Rupture du 400 mg');
  });

  it('R117-D-12: the hand-over card says which product is given in place of which', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation(
      'fr',
      { PHARMACY: { READY_SUBSTITUTED_FOR: '{{given}} à la place de {{prescribed}}' } },
      true,
    );
    translate.use('fr');
    const substituted = {
      ...preparedRow,
      medicationName: 'P77 Amoxicilline 500 mg gélule',
      readyForCollection: {
        ...preparedRow.readyForCollection,
        medicationName: 'P77 Amoxicilline 500 mg comprimé',
        substitution: true,
        substitutionReason: 'Gélules en rupture',
      },
    };
    showQueue([substituted]);
    component.openHandOver(substituted as any);
    fixture.detectChanges();
    expect(byTestId('ready-substitution')?.textContent).toContain(
      'P77 Amoxicilline 500 mg comprimé à la place de P77 Amoxicilline 500 mg gélule',
    );
  });

  it('R117-D-12: the list of fills marks a substituted one, with its reason', () => {
    component.recentDispenses.set([
      {
        id: 'd-sub',
        status: 'COMPLETED',
        medicationName: 'Amoxicilline 500 mg comprimé',
        substitution: true,
        substitutionReason: 'Gélules en rupture',
      } as any,
      {
        id: 'd-plain',
        status: 'COMPLETED',
        medicationName: 'Paracétamol',
        substitution: false,
      } as any,
    ]);
    fixture.detectChanges();
    const marks = fixture.nativeElement.querySelectorAll(
      '[data-testid="recent-dispense-substitution"]',
    );
    expect(marks.length).toBe(1);
    expect(marks[0].closest('td')?.textContent).toContain('Gélules en rupture');
  });

  it('QA D6103: a prepared, uncollected fill reads as one state, not « partly given, 0 left »', () => {
    showQueue([
      {
        ...preparedRow,
        status: 'PARTIALLY_FILLED',
        remainingQuantity: 0,
        needsAttention: true,
        attentionReason: 'READY_UNCOLLECTED',
      },
    ]);
    // The ready badge is the one badge; the order's status is a discreet line.
    expect(byTestId('rx-ready-rx-ready')).not.toBeNull();
    expect(byTestId('rx-status-sub-rx-ready')).not.toBeNull();
    const row = fixture.debugElement.query(By.css('tbody tr')).nativeElement as HTMLElement;
    expect(row.querySelectorAll('.badge-info').length).toBe(0);
    // The prepared quantity waits to be handed over; no « 0 left to dispense ».
    expect(byTestId('rx-ready-qty-rx-ready')).not.toBeNull();
    expect(byTestId('rx-remaining-rx-ready')).toBeNull();
    // « Waiting N days » already says since when: no second « ready since ».
    expect(row.textContent).not.toContain('PHARMACY.READY_SINCE');
  });

  it('QA D3942: a fill of the prescribed product carries no substitution mark', () => {
    showQueue([preparedRow]);
    expect(byTestId('rx-ready-sub-rx-ready')).toBeNull();
    component.openHandOver(preparedRow as any);
    fixture.detectChanges();
    expect(byTestId('ready-product')?.textContent).toContain('Amoxicillin');
    expect(byTestId('ready-substitution')).toBeNull();
  });

  it('separates the prepared status from its ready-since note', () => {
    showQueue([preparedRow]);
    const badge = byTestId('rx-ready-rx-ready')!;
    expectReadableSeparator(badge, badge.parentElement?.querySelector('.refill-note') ?? null);
  });

  it('hands over with the optional wristband scan', () => {
    pharmacySvc.handOver.and.returnValue(
      of({ data: { id: 'd-ready', status: 'COMPLETED' } } as any),
    );
    component.openHandOver(preparedRow as any);
    component.handOverScan = ' pat-1 ';

    component.confirmHandOver();

    expect(pharmacySvc.handOver).toHaveBeenCalledWith('d-ready', { patientScanValue: 'pat-1' });
    expect(toastSvc.success).toHaveBeenCalledWith('PHARMACY.HAND_OVER_SUCCESS');
    expect(component.readyAction()).toBeNull();
  });

  it('hands over without a scan when none was taken', () => {
    pharmacySvc.handOver.and.returnValue(of({ data: {} } as any));
    component.openHandOver(preparedRow as any);

    component.confirmHandOver();

    expect(pharmacySvc.handOver).toHaveBeenCalledWith('d-ready', {});
  });

  it('policy rule 6: an unpaid hand-over needs an approved deferral or an urgency override, and sends it', () => {
    pharmacySvc.handOver.and.returnValue(of({ data: {} } as any));
    component.openHandOver(preparedRow as any);
    TestBed.inject(HttpTestingController)
      .expectOne('/pharmacy/dispense/d-ready/payment-status')
      .flush({
        data: {
          dispenseId: 'd-ready',
          quantity: 10,
          charge: 1000,
          paid: 0,
          claimed: 0,
          due: 1000,
          status: 'UNPAID',
        },
      });
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    // The pharmacist's own « à facturer » reason box is gone.
    expect(el.querySelector('[data-testid="hand-over-defer-reason"]')).toBeNull();
    expect(el.querySelector('#hand-over-deferral-mode-urgency')).not.toBeNull();

    component.confirmHandOver();
    expect(pharmacySvc.handOver).not.toHaveBeenCalled();
    expect(toastSvc.error).toHaveBeenCalledWith('PHARMACY_MONEY.DEFERRAL.CHOICE_REQUIRED');

    el.querySelector<HTMLInputElement>('[data-testid="deferral-use-urgency"]')!.click();
    fixture.detectChanges();
    const reason = el.querySelector<HTMLTextAreaElement>(
      '[data-testid="deferral-urgency-reason"]',
    )!;
    reason.value = 'Crise, caisse fermée';
    reason.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    component.confirmHandOver();
    expect(pharmacySvc.handOver).toHaveBeenCalledWith('d-ready', {
      billingUrgencyReason: 'Crise, caisse fermée',
    });
  });

  it('review of #1380 (F3): an unpriced fill leaves only on an urgency reason, sent with the hand-over', () => {
    pharmacySvc.handOver.and.returnValue(of({ data: {} } as any));
    component.openHandOver(preparedRow as any);
    TestBed.inject(HttpTestingController)
      .expectOne('/pharmacy/dispense/d-ready/payment-status')
      .flush({
        data: {
          dispenseId: 'd-ready',
          quantity: 10,
          charge: 0,
          paid: 0,
          claimed: 0,
          due: 0,
          status: 'NOT_PRICED',
          priceStanding: 'UNPRICED',
        },
      });
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    expect(el.querySelector('[data-testid="deferral-unpriced"]')).not.toBeNull();
    // Never on an approved deferral or a request: those are granted on an amount.
    expect(el.querySelector('[data-testid="deferral-use-urgency"]')).toBeNull();
    expect(el.querySelector('[data-testid="deferral-request"]')).toBeNull();

    component.confirmHandOver();
    expect(pharmacySvc.handOver).not.toHaveBeenCalled();
    expect(toastSvc.error).toHaveBeenCalledWith('PHARMACY_MONEY.DEFERRAL.URGENCY_REASON_REQUIRED');

    const reason = el.querySelector<HTMLTextAreaElement>(
      '[data-testid="deferral-urgency-reason"]',
    )!;
    reason.value = 'Crise d’asthme, nuit';
    reason.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    component.confirmHandOver();
    expect(pharmacySvc.handOver).toHaveBeenCalledWith('d-ready', {
      billingUrgencyReason: 'Crise d’asthme, nuit',
    });
  });

  it('review of #1380 (F3): an unpriced one-step fill asks for the urgency reason', () => {
    component.inventoryItems.set([
      {
        id: 'inv-1',
        medicationCatalogItemId: 'cat-1',
        medicationName: 'Amoxicilline',
        quantityOnHand: 100,
        unitPrice: null,
      } as any,
    ]);
    component.selectPrescription(mockWorkQueue.data.content[0]);
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    expect(component.oneStepUnpriced()).toBeTrue();
    expect(
      el.querySelector('[data-testid="dispense-defer"] [data-testid="deferral-unpriced"]'),
    ).not.toBeNull();
  });

  it('review of #1380 (F3): a fill the server refuses as unpriced (an item not loaded here) asks for the urgency reason', () => {
    component.inventoryItems.set([]);
    component.selectPrescription(mockWorkQueue.data.content[0]);
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    expect(component.oneStepUnpriced()).toBeFalse();
    pharmacySvc.createDispense.and.returnValue(
      throwError(() => ({
        status: 400,
        error: { message: 'Pas de prix', fieldErrors: { pharmacyId: 'Pas de prix' } },
      })),
    );
    component.submitDispense();
    fixture.detectChanges();
    expect(component.unpricedAsked()).toBeTrue();
    expect(el.querySelector('[data-testid="deferral-unpriced"]')).not.toBeNull();
  });

  describe('review of #1747: a late answer applies only to the order it was asked for', () => {
    const rxA = { ...preparedRow, id: 'rx-a', medicationName: 'Amoxicilline' };
    const rxB = {
      ...preparedRow,
      id: 'rx-b',
      medicationName: 'Paracétamol',
      readyForCollection: { ...preparedRow.readyForCollection, dispenseId: 'd-b' },
    };
    const preparedA = {
      ...rxA,
      readyForCollection: { ...preparedRow.readyForCollection, dispenseId: 'd-a' },
    };
    const openFormOf = (rx: unknown) =>
      (component as unknown as { openForm(rx: unknown): void }).openForm(rx);
    const holdError = {
      status: 400,
      error: { field: 'allergyPrescriberReview', message: 'Allergie : pénicilline' },
    };

    it("A's payment status answering after B's hand-over opened never shows on B nor feeds B's claim", () => {
      const http = TestBed.inject(HttpTestingController);
      component.openHandOver(preparedA as never);
      const statusA = http.expectOne('/pharmacy/dispense/d-a/payment-status');
      component.openHandOver(rxB as never);
      http.expectOne('/pharmacy/dispense/d-b/payment-status');

      statusA.flush({
        data: { dispenseId: 'd-a', status: 'COVERED', patientId: 'p-a', hospitalId: 'h-1' },
      });
      pharmacySvc.createClaim = jasmine.createSpy('createClaim');
      component.createHandOverClaim();

      expect(component.handOverPayment()).toBeNull();
      expect(pharmacySvc.createClaim).not.toHaveBeenCalled();
    });

    it("A's fill recorded after B's form opened leaves B's form open and names A", () => {
      const answer = new Subject<unknown>();
      pharmacySvc.createDispense.and.returnValue(answer as never);
      openFormOf(rxA);
      component.submitDispense();
      openFormOf(rxB);

      answer.next({ data: { id: 'd-new' } });

      expect(component.showForm()).toBeTrue();
      expect(component.selectedPrescription?.id).toBe('rx-b');
      expect(toastSvc.success).toHaveBeenCalledWith('PHARMACY.ANSWER_FOR_ORDER');
      expect(toastSvc.success).not.toHaveBeenCalledWith('PHARMACY.DISPENSE_SUCCESS');
      expect(component.saving()).toBeFalse();
    });

    it("A's allergy hold answered after B's form opened is said, never shown on B", () => {
      const answer = new Subject<unknown>();
      pharmacySvc.createDispense.and.returnValue(answer as never);
      openFormOf(rxA);
      component.submitDispense();
      openFormOf(rxB);

      answer.error(holdError);

      expect(component.allergyHold()).toBeNull();
      expect(toastSvc.error).toHaveBeenCalledWith('PHARMACY.HOLD_FOR_ORDER');
      expect(component.showForm()).toBeTrue();
    });

    it("A marked ready after B's form opened leaves B's form open and names A", () => {
      const answer = new Subject<unknown>();
      pharmacySvc.markReady.and.returnValue(answer as never);
      openFormOf(rxA);
      component.submitReady();
      openFormOf(rxB);

      answer.next({ data: { id: 'd-new' } });

      expect(component.showForm()).toBeTrue();
      expect(component.selectedPrescription?.id).toBe('rx-b');
      expect(toastSvc.success).toHaveBeenCalledWith('PHARMACY.ANSWER_FOR_ORDER');
    });

    it("A's hand-over answered after B's hand-over opened leaves B's dialog open and names A", () => {
      const http = TestBed.inject(HttpTestingController);
      const answer = new Subject<unknown>();
      pharmacySvc.handOver.and.returnValue(answer as never);
      component.openHandOver(preparedA as never);
      http.expectOne('/pharmacy/dispense/d-a/payment-status').flush({ data: null });
      component.confirmHandOver();
      component.openHandOver(rxB as never);

      answer.next({ data: {} });

      expect(component.readyAction()?.rx.id).toBe('rx-b');
      expect(component.readyActionSaving()).toBeFalse();
      expect(toastSvc.success).toHaveBeenCalledWith('PHARMACY.ANSWER_FOR_ORDER');
    });

    it("A's cancel refused after B's dialog opened is said for A, never on B", () => {
      const answer = new Subject<unknown>();
      pharmacySvc.cancelReady.and.returnValue(answer as never);
      component.openCancelReady(preparedA as never);
      component.cancelReason = 'NOT_COLLECTED';
      component.cancelCondition = 'INTACT';
      component.confirmCancelReady();
      component.openCancelReady(rxB as never);

      answer.error({ status: 409, error: { message: 'Déjà remise' } });

      expect(component.readyAction()?.rx.id).toBe('rx-b');
      expect(toastSvc.error).toHaveBeenCalledWith('PHARMACY.ANSWER_FOR_ORDER');
      expect(toastSvc.error).not.toHaveBeenCalledWith('Déjà remise');
    });

    it("review of #1750: A's allergy hold answered after B's hand-over opened is said, never shown over B's dialog", () => {
      const http = TestBed.inject(HttpTestingController);
      const answer = new Subject<unknown>();
      pharmacySvc.createDispense.and.returnValue(answer as never);
      openFormOf(rxA);
      component.submitDispense();
      // Opening B's hand-over closes A's form (closeForm) but keeps its object.
      component.openHandOver(rxB as never);
      http.expectOne('/pharmacy/dispense/d-b/payment-status').flush({ data: null });

      answer.error(holdError);

      expect(component.allergyHold()).toBeNull();
      expect(component.cdsAlerts()).toEqual([]);
      expect(component.readyAction()?.rx.id).toBe('rx-b');
      expect(toastSvc.error).toHaveBeenCalledWith('PHARMACY.HOLD_FOR_ORDER');
    });

    it("review of #1750: A's allergy hold answered after A's form was simply closed is said, never shown", () => {
      const answer = new Subject<unknown>();
      pharmacySvc.createDispense.and.returnValue(answer as never);
      openFormOf(rxA);
      component.submitDispense();
      component.closeForm();

      answer.error(holdError);

      expect(component.allergyHold()).toBeNull();
      expect(component.showForm()).toBeFalse();
      expect(toastSvc.error).toHaveBeenCalledWith('PHARMACY.HOLD_FOR_ORDER');
    });

    it("review of #1750: two orders of the same medication: A's late answer names A's patient", () => {
      const translate = TestBed.inject(TranslateService);
      const instant = spyOn(translate, 'instant').and.callThrough();
      // Fictional patients.
      const sameA = {
        ...rxA,
        medicationName: 'Paracétamol',
        patient: { id: 'pat-a', firstName: 'Awa', lastName: 'Exemple', mrn: 'MRN-A' },
      };
      const sameB = {
        ...rxB,
        patient: { id: 'pat-b', firstName: 'Issa', lastName: 'Fictif', mrn: 'MRN-B' },
      };
      const answer = new Subject<unknown>();
      pharmacySvc.createDispense.and.returnValue(answer as never);
      openFormOf(sameA);
      component.submitDispense();
      openFormOf(sameB);

      answer.error(holdError);

      // Follow-up to #1750 (S1750-6): the order's reference follows the patient.
      expect(instant).toHaveBeenCalledWith('PHARMACY.HOLD_FOR_ORDER', {
        order: 'Paracétamol, Awa Exemple',
      });
    });

    it('follow-up to #1750 (S1750-6): two orders of the same patient and medication are told apart', () => {
      const translate = TestBed.inject(TranslateService);
      const instant = spyOn(translate, 'instant').and.callThrough();
      // Fictional patient; two orders of the same medication, at two strengths, written two days apart.
      const patient = { id: 'pat-a', firstName: 'Awa', lastName: 'Exemple', mrn: 'MRN-A' };
      const strong = {
        ...rxA,
        medicationName: 'Paracétamol',
        dosage: '1 g',
        createdAt: '2026-11-02T09:00:00',
        patient,
      };
      const mild = {
        ...rxB,
        medicationName: 'Paracétamol',
        dosage: '1 g',
        createdAt: '2026-11-04T09:00:00',
        patient,
      };
      const answer = new Subject<unknown>();
      pharmacySvc.createDispense.and.returnValue(answer as never);
      openFormOf(strong);
      component.submitDispense();
      openFormOf(mild);

      answer.error(holdError);

      const writtenDates = instant.calls
        .allArgs()
        .filter((args) => args[0] === 'PHARMACY.ORDER_WRITTEN')
        .map((args) => (args[1] as { date: string }).date);
      expect(writtenDates.length).toBe(1);
      expect(writtenDates[0]).toContain('2');
      expect(writtenDates[0]).not.toContain('4');
      expect(instant).toHaveBeenCalledWith('PHARMACY.HOLD_FOR_ORDER', {
        order: 'Paracétamol 1 g, Awa Exemple, PHARMACY.ORDER_WRITTEN',
      });
    });

    it('review of #1750: without a patient name, the late answer names the record number', () => {
      const translate = TestBed.inject(TranslateService);
      const instant = spyOn(translate, 'instant').and.callThrough();
      const unnamed = { ...rxA, patient: { id: 'pat-a', mrn: 'MRN-A' } };
      const answer = new Subject<unknown>();
      pharmacySvc.createDispense.and.returnValue(answer as never);
      openFormOf(unnamed);
      component.submitDispense();
      openFormOf(rxB);

      answer.error(holdError);

      expect(instant).toHaveBeenCalledWith('PHARMACY.HOLD_FOR_ORDER', {
        order: 'Amoxicilline, MRN-A',
      });
    });

    it("review of #1750: a hand-over's answer never applies to the cancel dialog of the same fill", () => {
      const http = TestBed.inject(HttpTestingController);
      const answer = new Subject<unknown>();
      pharmacySvc.handOver.and.returnValue(answer as never);
      component.openHandOver(preparedA as never);
      http.expectOne('/pharmacy/dispense/d-a/payment-status').flush({ data: null });
      component.confirmHandOver();
      component.openCancelReady(preparedA as never);

      answer.next({ data: {} });

      expect(component.readyAction()?.kind).toBe('cancel');
      expect(toastSvc.success).toHaveBeenCalledWith('PHARMACY.ANSWER_FOR_ORDER');
    });

    it("review of #1750 (F4): A's late insurer claim never re-enables B's claim button while B's is on its way", () => {
      const http = TestBed.inject(HttpTestingController);
      const claimA = new Subject<unknown>();
      const claimB = new Subject<unknown>();
      pharmacySvc.createClaim = jasmine
        .createSpy('createClaim')
        .and.returnValues(claimA as never, claimB as never);
      component.openHandOver(preparedA as never);
      http.expectOne('/pharmacy/dispense/d-a/payment-status').flush({
        data: { dispenseId: 'd-a', status: 'COVERED', patientId: 'p-a', hospitalId: 'h-1' },
      });
      component.createHandOverClaim();
      component.openHandOver(rxB as never);
      http.expectOne('/pharmacy/dispense/d-b/payment-status').flush({
        data: { dispenseId: 'd-b', status: 'COVERED', patientId: 'p-b', hospitalId: 'h-1' },
      });
      component.createHandOverClaim();

      claimA.next({ data: {} });
      expect(component.handOverClaimSaving()).toBeTrue();
      component.createHandOverClaim();
      expect(pharmacySvc.createClaim).toHaveBeenCalledTimes(2);

      claimB.next({ data: {} });
      expect(component.handOverClaimSaving()).toBeFalse();
    });

    describe('review of #1750 (F5): an answer asked for under an ended identity says nothing', () => {
      it('a fill and an allergy refusal: no toast, no hold, the button freed', () => {
        const fill = new Subject<unknown>();
        pharmacySvc.createDispense.and.returnValue(fill as never);
        openFormOf(rxA);
        component.submitDispense();

        identityEnded.next();
        fill.error(holdError);

        expect(component.allergyHold()).toBeNull();
        expect(toastSvc.error).not.toHaveBeenCalled();
        expect(toastSvc.success).not.toHaveBeenCalled();
        expect(component.saving()).toBeFalse();
      });

      it('a fill marked ready: no toast', () => {
        const ready = new Subject<unknown>();
        pharmacySvc.markReady.and.returnValue(ready as never);
        openFormOf(rxA);
        component.submitReady();

        identityEnded.next();
        ready.next({ data: { id: 'd-new' } });

        expect(toastSvc.success).not.toHaveBeenCalled();
        expect(toastSvc.error).not.toHaveBeenCalled();
      });

      it('a hand-over and an insurer claim: no toast, no dialog state', () => {
        const http = TestBed.inject(HttpTestingController);
        const handOver = new Subject<unknown>();
        pharmacySvc.handOver.and.returnValue(handOver as never);
        component.openHandOver(preparedA as never);
        http.expectOne('/pharmacy/dispense/d-a/payment-status').flush({
          data: { dispenseId: 'd-a', status: 'COVERED', patientId: 'p-a', hospitalId: 'h-1' },
        });
        const claim = new Subject<unknown>();
        pharmacySvc.createClaim = jasmine.createSpy('createClaim').and.returnValue(claim as never);
        component.createHandOverClaim();
        component.confirmHandOver();

        identityEnded.next();
        handOver.next({ data: {} });
        claim.next({ data: {} });

        expect(component.handOverClaimCreated()).toBeFalse();
        expect(component.handOverClaimSaving()).toBeFalse();
        expect(toastSvc.success).not.toHaveBeenCalled();
        expect(toastSvc.error).not.toHaveBeenCalled();
      });

      it('a cancel of a prepared fill refused: no toast', () => {
        const cancel = new Subject<unknown>();
        pharmacySvc.cancelReady.and.returnValue(cancel as never);
        component.openCancelReady(preparedA as never);
        component.cancelReason = 'NOT_COLLECTED';
        component.cancelCondition = 'INTACT';
        component.confirmCancelReady();

        identityEnded.next();
        cancel.error({ status: 409, error: { message: 'Déjà remise' } });

        expect(toastSvc.error).not.toHaveBeenCalled();
        expect(component.readyActionSaving()).toBeFalse();
      });

      it('a payment status: never shown', () => {
        const http = TestBed.inject(HttpTestingController);
        component.openHandOver(preparedA as never);
        const status = http.expectOne('/pharmacy/dispense/d-a/payment-status');

        identityEnded.next();

        expect(status.cancelled).toBeTrue();
        expect(component.handOverPayment()).toBeNull();
      });
    });

    describe('review of #1750 (F7): an answer of a closed and reopened dialog never lands on the new opening', () => {
      it('payment status: an older unpaid answer after a newer paid one changes nothing', () => {
        const http = TestBed.inject(HttpTestingController);
        component.openHandOver(preparedA as never);
        const older = http.expectOne('/pharmacy/dispense/d-a/payment-status');
        component.closeReadyAction();
        component.openHandOver(preparedA as never);
        const newer = http.expectOne('/pharmacy/dispense/d-a/payment-status');

        newer.flush({
          data: { dispenseId: 'd-a', status: 'PAID', patientId: 'p-a', hospitalId: 'h-1' },
        });
        older.flush({
          data: { dispenseId: 'd-a', status: 'UNPAID', patientId: 'p-a', hospitalId: 'h-1' },
        });

        expect(component.handOverPayment()?.status).toBe('PAID');
        expect(component.handOverNeedsDeferral()).toBeFalse();
      });

      it('a hand-over answered after its dialog was closed and reopened leaves the new opening alone', () => {
        const http = TestBed.inject(HttpTestingController);
        const answer = new Subject<unknown>();
        pharmacySvc.handOver.and.returnValue(answer as never);
        component.openHandOver(preparedA as never);
        http.expectOne('/pharmacy/dispense/d-a/payment-status').flush({ data: null });
        component.confirmHandOver();
        component.closeReadyAction();
        component.openHandOver(preparedA as never);
        http.expectOne('/pharmacy/dispense/d-a/payment-status').flush({ data: null });

        answer.error({ status: 409, error: { message: 'Refusée' } });

        expect(component.readyAction()?.kind).toBe('handOver');
        expect(toastSvc.error).toHaveBeenCalledWith('PHARMACY.ANSWER_FOR_ORDER');
        expect(toastSvc.error).not.toHaveBeenCalledWith('Refusée');
      });

      it('a cancel answered after its dialog was closed and reopened leaves the new opening alone', () => {
        const answer = new Subject<unknown>();
        pharmacySvc.cancelReady.and.returnValue(answer as never);
        component.openCancelReady(preparedA as never);
        component.cancelReason = 'NOT_COLLECTED';
        component.cancelCondition = 'INTACT';
        component.confirmCancelReady();
        component.closeReadyAction();
        component.openCancelReady(preparedA as never);

        answer.next({ data: {} });

        expect(component.readyAction()?.kind).toBe('cancel');
        expect(toastSvc.success).toHaveBeenCalledWith('PHARMACY.ANSWER_FOR_ORDER');
      });
    });

    it("A's insurer claim answered after B's hand-over opened is not marked created on B", () => {
      const http = TestBed.inject(HttpTestingController);
      component.openHandOver(preparedA as never);
      http.expectOne('/pharmacy/dispense/d-a/payment-status').flush({
        data: { dispenseId: 'd-a', status: 'COVERED', patientId: 'p-a', hospitalId: 'h-1' },
      });
      const answer = new Subject<unknown>();
      pharmacySvc.createClaim = jasmine.createSpy('createClaim').and.returnValue(answer);
      component.createHandOverClaim();
      component.openHandOver(rxB as never);

      answer.next({ data: { id: 'c-1' } });

      expect(component.handOverClaimCreated()).toBeFalse();
      expect(toastSvc.success).toHaveBeenCalledWith('PHARMACY.ANSWER_FOR_ORDER');
    });
  });

  function readPaymentStatus(data: Record<string, unknown>): HTMLElement {
    component.openHandOver(preparedRow as any);
    TestBed.inject(HttpTestingController)
      .expectOne('/pharmacy/dispense/d-ready/payment-status')
      .flush({ data: { dispenseId: 'd-ready', quantity: 10, charge: 1000, ...data } });
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  it('QA D2930: an unpaid fill is said once: the choice of a basis says it, the status line does not repeat it', () => {
    const el = readPaymentStatus({ paid: 0, claimed: 0, due: 1000, status: 'UNPAID' });
    expect(el.querySelector('[data-testid="deferral-choice"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="hand-over-payment-status"]')).toBeNull();
    expect(el.querySelector('[data-testid="hand-over-due"]')).not.toBeNull();
  });

  it('QA R97-15: an insured fill whose patient share is paid offers no deferral and creates the claim', () => {
    const el = readPaymentStatus({
      paid: 250,
      claimed: 0,
      due: 0,
      status: 'COVERED',
      insurerShare: 750,
      patientShare: 250,
      patientDue: 0,
      insurerClaimMissing: true,
      patientId: 'p-1',
      hospitalId: 'h-1',
    });
    expect(el.querySelector('[data-testid="deferral-choice"]')).toBeNull();
    expect(el.querySelector('[data-testid="hand-over-insurer-to-claim"]')).not.toBeNull();
    const create = el.querySelector<HTMLButtonElement>('[data-testid="hand-over-create-claim"]')!;
    pharmacySvc.createClaim = jasmine
      .createSpy('createClaim')
      .and.returnValue(of({ data: { id: 'c-1' } } as never));
    create.click();
    expect(pharmacySvc.createClaim).toHaveBeenCalledOnceWith({
      dispenseId: 'd-ready',
      patientId: 'p-1',
      hospitalId: 'h-1',
    });
    fixture.detectChanges();
    expect(el.querySelector('[data-testid="hand-over-create-claim"]')).toBeNull();
    expect(el.querySelector('[data-testid="hand-over-claim-created"]')).not.toBeNull();
  });

  it('QA R97-15: a fill whose claim already exists offers no second one', () => {
    const el = readPaymentStatus({
      paid: 250,
      claimed: 0,
      due: 0,
      status: 'COVERED',
      insurerShare: 750,
      patientShare: 250,
      patientDue: 0,
      insurerClaimMissing: false,
    });
    expect(el.querySelector('[data-testid="hand-over-create-claim"]')).toBeNull();
  });

  it('QA D2930: a paid fill keeps its status line, and offers no basis to choose', () => {
    const el = readPaymentStatus({ paid: 1000, claimed: 0, due: 0, status: 'PAID' });
    expect(el.querySelector('[data-testid="hand-over-payment-status"]')!.textContent).toContain(
      'PAID',
    );
    expect(el.querySelector('[data-testid="deferral-choice"]')).toBeNull();
    expect(el.querySelector('[data-testid="hand-over-claim-gap"]')).toBeNull();
  });

  it('QA D2931: a claim that does not cover the fill for the reader says why before the server refuses', () => {
    let el = readPaymentStatus({
      paid: 0,
      claimed: 0,
      due: 1000,
      status: 'UNPAID',
      claimCoverGap: 'OWN_VOUCHER',
    });
    expect(el.querySelector('[data-testid="hand-over-claim-gap"]')!.textContent).toContain(
      'OWN_VOUCHER',
    );
    component.closeReadyAction();
    el = readPaymentStatus({
      paid: 0,
      claimed: 0,
      due: 1000,
      status: 'UNPAID',
      claimCoverGap: 'NO_VOUCHER',
    });
    expect(el.querySelector('[data-testid="hand-over-claim-gap"]')!.textContent).toContain(
      'NO_VOUCHER',
    );
  });

  it('policy rule 6: a hand-over the server refuses as unpaid opens the deferral choice, even with no payment status read', () => {
    pharmacySvc.handOver.and.returnValue(
      throwError(() => ({
        status: 400,
        error: { message: 'Non payée', fieldErrors: { billingDeferralId: 'Non payée' } },
      })),
    );
    component.openHandOver(preparedRow as any);
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    expect(el.querySelector('#hand-over-deferral-mode-urgency')).toBeNull();

    component.confirmHandOver();
    fixture.detectChanges();

    expect(toastSvc.error).toHaveBeenCalledWith('Non payée');
    expect(el.querySelector('#hand-over-deferral-mode-urgency')).not.toBeNull();
  });

  it('shows the server refusal when a hand-over fails', () => {
    pharmacySvc.handOver.and.returnValue(
      throwError(() => ({
        status: 400,
        error: { message: 'This prescription can no longer be handed over.' },
      })),
    );
    component.openHandOver(preparedRow as any);

    component.confirmHandOver();

    expect(toastSvc.error).toHaveBeenCalledWith('This prescription can no longer be handed over.');
    expect(component.readyAction()).not.toBeNull();
  });

  it('cancels a preparation with the chosen reason and the stock state', () => {
    pharmacySvc.cancelReady.and.returnValue(of({ data: {} } as any));
    component.openCancelReady(preparedRow as any);
    component.cancelReason = 'STOCK_UNAVAILABLE';
    component.cancelCondition = 'DAMAGED';

    component.confirmCancelReady();

    expect(pharmacySvc.cancelReady).toHaveBeenCalledWith(
      'd-ready',
      'STOCK_UNAVAILABLE',
      'DAMAGED',
      undefined,
    );
    expect(toastSvc.success).toHaveBeenCalledWith('PHARMACY.CANCEL_READY_SUCCESS');
  });

  it('QA D3403: no default reason or stock state; nothing is sent until both are chosen', () => {
    component.openCancelReady(preparedRow as any);
    expect(component.cancelReason).toBeNull();
    expect(component.cancelCondition).toBeNull();

    component.confirmCancelReady();
    expect(pharmacySvc.cancelReady).not.toHaveBeenCalled();
    expect(toastSvc.error).toHaveBeenCalledWith('PHARMACY.CANCEL_READY_CHOOSE');

    component.cancelReason = 'NOT_COLLECTED';
    component.confirmCancelReady();
    expect(pharmacySvc.cancelReady).not.toHaveBeenCalled();
  });

  it('QA D3403: offers the stock states, intact first, missing last', () => {
    expect([...component.returnedStockConditions]).toEqual([
      'INTACT',
      'DAMAGED',
      'EXPIRED',
      'CONTAMINATED',
      'MISSING',
    ]);
  });

  it('review of #1285: « stock manquant » is never intact, and a controlled fill set aside is witnessed', () => {
    pharmacySvc.cancelReady.and.returnValue(of({ data: {} } as any));
    const controlledRow = {
      ...preparedRow,
      readyForCollection: { ...preparedRow.readyForCollection, controlled: true },
    } as any;
    component.openCancelReady(controlledRow);
    component.cancelReason = 'STOCK_UNAVAILABLE';
    component.cancelCondition = 'INTACT';
    component.confirmCancelReady();
    expect(pharmacySvc.cancelReady).not.toHaveBeenCalled();
    expect(toastSvc.error).toHaveBeenCalledWith('PHARMACY.CANCEL_READY_NOT_INTACT');

    component.cancelCondition = 'MISSING';
    expect(component.cancelReadyNeedsWitness()).toBeTrue();
    component.confirmCancelReady();
    expect(pharmacySvc.cancelReady).not.toHaveBeenCalled();
    expect(toastSvc.error).toHaveBeenCalledWith('PHARMACY.WITNESS_REQUIRED');

    component.cancelReadyWitness = 'u-2';
    component.confirmCancelReady();
    expect(pharmacySvc.cancelReady).toHaveBeenCalledWith(
      'd-ready',
      'STOCK_UNAVAILABLE',
      'MISSING',
      'u-2',
    );
  });

  it('offers only the pharmacist reasons, never the system ones', () => {
    expect([...component.readyCancelReasons]).toEqual([
      'STOCK_UNAVAILABLE',
      'PATIENT_DECLINED',
      'NOT_COLLECTED',
      'OTHER',
    ]);
  });

  it('labels READY_UNCOLLECTED with the days the fill has waited', () => {
    const readyAt = new Date(Date.now() - 8 * 24 * 60 * 60 * 1000 - 60_000).toISOString();
    const row = {
      ...preparedRow,
      needsAttention: true,
      attentionReason: 'READY_UNCOLLECTED',
      readyForCollection: { ...preparedRow.readyForCollection, readyAt },
    } as any;

    expect(component.attentionKey(row)).toBe('PHARMACY.ATTENTION.READY_UNCOLLECTED');
    expect(component.attentionParams(row)).toEqual({ days: 8 });
    expect(component.attentionParams(mockWorkQueue.data.content[0] as any)).toEqual({});
  });

  it('a PENDING row in recent dispenses has no plain Cancel and sorts by when it was prepared', () => {
    component.recentDispenses.set([
      {
        id: 'd-old',
        medicationName: 'A',
        quantityDispensed: 1,
        status: 'COMPLETED',
        dispensedAt: '2026-10-01T10:00:00',
        createdAt: '2026-10-01T10:00:00',
      },
      {
        id: 'd-pending',
        medicationName: 'B',
        quantityDispensed: 1,
        status: 'PENDING',
        createdAt: '2026-10-06T10:00:00',
      },
    ] as any);
    fixture.detectChanges();

    const rows = fixture.debugElement.queryAll(By.css('.section-card:last-of-type tbody tr'));
    const pendingRow = rows.find((r) => r.nativeElement.textContent.includes('B'));
    expect(pendingRow?.query(By.css('.btn-action.danger'))).toBeNull();
    // AC-11: a PENDING row reads "Ready for collection", not "Pending"
    expect(pendingRow?.query(By.css('.badge')).nativeElement.textContent.trim()).toBe(
      'Ready for collection',
    );

    pharmacySvc.listDispensesByPharmacy.and.returnValue(
      of({
        data: {
          content: [
            {
              id: 'd-old',
              status: 'COMPLETED',
              dispensedAt: '2026-10-01T10:00:00',
              createdAt: '2026-10-01T10:00:00',
            },
            { id: 'd-pending', status: 'PENDING', createdAt: '2026-10-06T10:00:00' },
          ],
        },
      } as any),
    );
    component.onPharmacyChange();
    expect(component.recentDispenses().map((d) => d.id)).toEqual(['d-pending', 'd-old']);
  });

  it('QA D1128: each recent fill names its patient, so a wrong fill made today is found and cancelled', () => {
    component.recentDispenses.set([
      {
        id: 'd-today',
        patientName: 'Awa Kaboré',
        medicationName: 'Amoxicilline',
        quantityDispensed: 10,
        unit: 'gélule',
        status: 'COMPLETED',
        dispensedAt: '2026-10-31T16:22:00',
      },
    ] as any);
    fixture.detectChanges();
    const cell = fixture.debugElement.query(By.css('[data-testid="recent-dispense-patient"]'));
    expect(cell.nativeElement.textContent.trim()).toBe('Awa Kaboré');
    const row = cell.parent!;
    expect(row.query(By.css('.btn-action.danger'))).not.toBeNull();
  });

  /** QA D1584 / D1585: the allergy stop's review state in its three forms, as the server reads it. */
  const stopCard = {
    summary:
      'Allergy alert: Amoxicillin is ordered and the patient has a documented allergy to Penicillin',
    indicator: 'critical' as const,
    source: { label: 'HMS allergy check' },
  };
  const reviewStates = {
    AWAITING_REVIEW: { state: 'AWAITING_REVIEW' as const },
    CONTINUE: {
      state: 'CONTINUE' as const,
      reviewedByName: 'Aminata Ouedraogo',
      reviewedAt: '2026-11-10T09:30:00',
      plan: 'Surveillance 30 min après chaque dose, adrénaline au chevet',
      rationale: 'Éruption cutanée ancienne',
    },
    STOP: {
      state: 'STOP' as const,
      reviewedByName: 'Aminata Ouedraogo',
      reviewedAt: '2026-11-10T09:30:00',
    },
  };
  function expectReviewState(container: Element | null, state: keyof typeof reviewStates): void {
    const box = container?.querySelector('[data-testid="allergy-review-state"]');
    expect(box?.classList).toContain(
      `allergy-review-state--${({ AWAITING_REVIEW: 'awaiting', CONTINUE: 'continue', STOP: 'stop' } as const)[state]}`,
    );
    const title =
      box?.querySelector('[data-testid="allergy-review-state-title"]')?.textContent ?? '';
    const plan = box?.querySelector('[data-testid="allergy-review-state-plan"]');
    const by = box?.querySelector('[data-testid="allergy-review-state-by"]');
    if (state === 'AWAITING_REVIEW') {
      expect(title).toContain('ALLERGY_REVIEW_STATE.TITLE_AWAITING');
      expect(by).toBeNull();
      expect(plan).toBeNull();
    } else if (state === 'CONTINUE') {
      expect(title).toContain('ALLERGY_REVIEW_STATE.TITLE_CONTINUE');
      expect(by).not.toBeNull();
      expect(plan?.textContent).toContain('adrénaline au chevet');
      expect(box?.textContent).toContain('Éruption cutanée ancienne');
    } else {
      expect(title).toContain('ALLERGY_REVIEW_STATE.TITLE_STOP');
      expect(by).not.toBeNull();
      expect(plan).toBeNull();
    }
  }

  for (const state of ['AWAITING_REVIEW', 'CONTINUE', 'STOP'] as const) {
    it(`QA D1584: the verify/dispense panel and the hand-over show the review state (${state})`, () => {
      const rx = {
        ...mockWorkQueue.data.content[0],
        allergyAlerts: [stopCard],
        allergyReview: reviewStates[state],
      };
      component.selectPrescription(rx as any);
      fixture.detectChanges();
      expectReviewState(byTestId('dispense-allergy-alerts'), state);

      component.closeForm();
      component.openHandOver({
        ...preparedRow,
        allergyAlerts: [stopCard],
        allergyReview: reviewStates[state],
      } as any);
      fixture.detectChanges();
      expectReviewState(byTestId('hand-over-allergy-alerts'), state);
    });
  }
});

/**
 * The pharmacist decides whether to hand medication over. Until the refill
 * column existed, nothing on this screen said whether the prescriber had
 * approved, denied or held the patient's refill request — a patient could
 * arrive asking for a refill their doctor had refused and the counter had no
 * way to know.
 */
describe('DispensingComponent — refill context on the work queue', () => {
  let component: DispensingComponent;
  let fixture: ComponentFixture<DispensingComponent>;
  let pharmacySvc: jasmine.SpyObj<PharmacyService>;

  function queueWith(refill: Record<string, unknown> | undefined) {
    return {
      data: {
        content: [
          {
            id: 'rx-1',
            medicationName: 'Metformin 500mg',
            dosage: '500mg',
            quantity: 30,
            status: 'SIGNED',
            patient: { id: 'pat-1', firstName: 'John', lastName: 'Doe' },
            staff: { id: 'staff-1', user: { id: 'user-1', firstName: 'Dr.', lastName: 'Smith' } },
            refill,
          },
        ],
        totalElements: 1,
        totalPages: 1,
        size: 20,
        number: 0,
      },
    };
  }

  async function render(refill: Record<string, unknown> | undefined) {
    pharmacySvc = jasmine.createSpyObj('PharmacyService', [
      'listStores',
      'getDispenseWorkQueue',
      'listDispensesByPharmacy',
      'listInventoryByPharmacy',
      'listLotsByPharmacy',
      'listDispensableLots',
      'createDispense',
      'cancelDispense',
      'listWitnessCandidates',
      'getDispenseSettings',
    ]);
    pharmacySvc.getDispenseSettings.and.returnValue(
      of({ data: { readyForCollectionEnabled: false } }) as never,
    );
    pharmacySvc.listWitnessCandidates.and.returnValue(of({ data: [] }) as never);
    // The component only loads the work queue once a pharmacy is selected,
    // so an empty pharmacy list would leave the queue permanently unrendered.
    pharmacySvc.listStores.and.returnValue(
      of({
        content: [{ id: 'ph-1', name: 'Main Pharmacy' }],
        totalElements: 1,
        totalPages: 1,
        size: 100,
        number: 0,
      }) as never,
    );
    pharmacySvc.getDispenseWorkQueue.and.returnValue(of(queueWith(refill)) as never);
    pharmacySvc.listDispensesByPharmacy.and.returnValue(of({ data: { content: [] } }) as never);
    pharmacySvc.listInventoryByPharmacy.and.returnValue(of({ data: { content: [] } }) as never);
    pharmacySvc.listLotsByPharmacy.and.returnValue(of({ data: { content: [] } }) as never);
    pharmacySvc.listDispensableLots.and.returnValue(of({ data: [] }) as never);

    const offlineQueueStub: Pick<
      OfflineDispenseQueueService,
      'pending$' | 'pending' | 'enqueue' | 'replayAll' | 'clear'
    > = {
      pending$: new BehaviorSubject<number>(0).asObservable(),
      pending: 0,
      enqueue: () => Promise.resolve({ id: 'k', request: {} as never, enqueuedAt: 0, attempts: 0 }),
      replayAll: () => Promise.resolve({ succeeded: 0, failed: 0, remaining: 0 }),
      clear: () => Promise.resolve(),
    };

    await TestBed.configureTestingModule({
      imports: [DispensingComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: PharmacyService, useValue: pharmacySvc },
        {
          provide: AuthService,
          useValue: jasmine.createSpyObj('AuthService', [], {
            currentProfile: () => ({ id: 'user-1' }),
          }),
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error']),
        },
        { provide: OfflineDispenseQueueService, useValue: offlineQueueStub },
      ],
    }).compileComponents();
    // QA D2120: the actions are a pharmacist's (a super-admin only reads the queue).
    TestBed.inject(RoleContextService).setRoles(['ROLE_PHARMACIST']);

    fixture = TestBed.createComponent(DispensingComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  }

  afterEach(() => TestBed.resetTestingModule());

  it('shows the approved decision and flags the patient as here to collect', async () => {
    await render({
      allowed: 3,
      remaining: 1,
      used: 2,
      lastStatus: 'APPROVED',
      awaitingRefillPickup: true,
    });

    const chip = fixture.nativeElement.querySelector('[data-testid="rx-refill-status-rx-1"]');
    expect(chip).not.toBeNull();
    expect(chip.textContent).toContain('APPROVED');
    expect(
      fixture.nativeElement.querySelector('[data-testid="rx-refill-pickup-rx-1"]'),
    ).not.toBeNull();
  });

  it('shows a denial at the counter so medication is not handed over', async () => {
    await render({
      allowed: 3,
      remaining: 1,
      used: 0,
      lastStatus: 'DENIED',
      lastProviderNotes: 'Discontinued — see clinic',
    });

    const chip = fixture.nativeElement.querySelector('[data-testid="rx-refill-status-rx-1"]');
    expect(chip.textContent).toContain('DENIED');
    expect(fixture.nativeElement.textContent).toContain('Discontinued — see clinic');
    expect(fixture.nativeElement.querySelector('[data-testid="rx-refill-pickup-rx-1"]')).toBeNull();
  });

  it('shows a hold, which is not a decision to dispense', async () => {
    await render({ remaining: 2, lastStatus: 'PAUSED', lastProviderNotes: 'Need an A1c first' });

    expect(
      fixture.nativeElement.querySelector('[data-testid="rx-refill-status-rx-1"]').textContent,
    ).toContain('PAUSED');
    expect(fixture.nativeElement.querySelector('[data-testid="rx-refill-pickup-rx-1"]')).toBeNull();
  });

  it('renders a plain first fill when no refill context is attached', async () => {
    await render(undefined);

    expect(fixture.nativeElement.querySelector('[data-testid="rx-refill-status-rx-1"]')).toBeNull();
    expect(fixture.nativeElement.textContent).toContain('PHARMACY.REFILL_NONE');
  });

  it('styles a denial and a hold as stop signals, an approval as a go signal', async () => {
    await render(undefined);

    expect(component.refillBadgeClass('APPROVED')).toContain('badge-success');
    expect(component.refillBadgeClass('DENIED')).toContain('badge-danger');
    expect(component.refillBadgeClass('PAUSED')).toContain('badge-warning');
    expect(component.refillBadgeClass('REQUESTED')).toContain('badge-info');
  });
});

/**
 * Gap G5 — the clarification control on the dispense work queue. The queue
 * row is where the pharmacist decides whether to fill, so it is where the
 * question belongs; the control itself is
 * `<app-prescription-clarification>` and its own spec covers the modal.
 * What matters here is that the row wires it correctly and that the role
 * gate is honoured on the real page.
 */
describe('DispensingComponent — clarification control on the work queue', () => {
  let fixture: ComponentFixture<DispensingComponent>;
  let pharmacySvc: jasmine.SpyObj<PharmacyService>;
  let roleContext: RoleContextService;

  function queueRow(overrides: Record<string, unknown>) {
    return {
      data: {
        content: [
          {
            id: 'rx-1',
            medicationName: 'Metformin 500mg',
            dosage: '500mg',
            quantity: 30,
            status: 'SIGNED',
            patient: { id: 'pat-1', firstName: 'John', lastName: 'Doe' },
            staff: { id: 'staff-1', user: { id: 'user-1', firstName: 'Dr.', lastName: 'Smith' } },
            ...overrides,
          },
        ],
        totalElements: 1,
        totalPages: 1,
        size: 20,
        number: 0,
      },
    };
  }

  async function render(roles: string[], overrides: Record<string, unknown> = {}) {
    pharmacySvc = jasmine.createSpyObj('PharmacyService', [
      'listStores',
      'getDispenseWorkQueue',
      'listDispensesByPharmacy',
      'listInventoryByPharmacy',
      'listLotsByPharmacy',
      'listDispensableLots',
      'createDispense',
      'cancelDispense',
      'listWitnessCandidates',
      'getDispenseSettings',
    ]);
    pharmacySvc.getDispenseSettings.and.returnValue(
      of({ data: { readyForCollectionEnabled: false } }) as never,
    );
    pharmacySvc.listWitnessCandidates.and.returnValue(of({ data: [] }) as never);
    pharmacySvc.listStores.and.returnValue(
      of({
        content: [{ id: 'ph-1', name: 'Main Pharmacy' }],
        totalElements: 1,
        totalPages: 1,
        size: 100,
        number: 0,
      }) as never,
    );
    pharmacySvc.getDispenseWorkQueue.and.returnValue(of(queueRow(overrides)) as never);
    pharmacySvc.listDispensesByPharmacy.and.returnValue(of({ data: { content: [] } }) as never);
    pharmacySvc.listInventoryByPharmacy.and.returnValue(of({ data: { content: [] } }) as never);
    pharmacySvc.listLotsByPharmacy.and.returnValue(of({ data: { content: [] } }) as never);
    pharmacySvc.listDispensableLots.and.returnValue(of({ data: [] }) as never);

    const offlineQueueStub: Pick<
      OfflineDispenseQueueService,
      'pending$' | 'pending' | 'enqueue' | 'replayAll' | 'clear'
    > = {
      pending$: new BehaviorSubject<number>(0).asObservable(),
      pending: 0,
      enqueue: () => Promise.resolve({ id: 'k', request: {} as never, enqueuedAt: 0, attempts: 0 }),
      replayAll: () => Promise.resolve({ succeeded: 0, failed: 0, remaining: 0 }),
      clear: () => Promise.resolve(),
    };

    await TestBed.configureTestingModule({
      imports: [DispensingComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: PharmacyService, useValue: pharmacySvc },
        {
          provide: AuthService,
          useValue: jasmine.createSpyObj('AuthService', [], {
            currentProfile: () => ({ id: 'user-1' }),
          }),
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error']),
        },
        { provide: OfflineDispenseQueueService, useValue: offlineQueueStub },
      ],
    }).compileComponents();

    roleContext = TestBed.inject(RoleContextService);
    roleContext.setRoles(roles);
    roleContext.activeRole = roles[0] ?? null;

    fixture = TestBed.createComponent(DispensingComponent);
    fixture.detectChanges();
  }

  afterEach(() => TestBed.resetTestingModule());

  it('offers the control to a pharmacist on a fillable row', async () => {
    await render(['ROLE_PHARMACIST']);

    expect(
      fixture.nativeElement.querySelector('[data-testid="rx-clarification-open-rx-1"]'),
    ).not.toBeNull();
  });

  it('offers the control to a pharmacy verifier', async () => {
    await render(['ROLE_PHARMACY_VERIFIER']);

    expect(
      fixture.nativeElement.querySelector('[data-testid="rx-clarification-open-rx-1"]'),
    ).not.toBeNull();
  });

  it('withholds the control from a role the endpoint would reject', async () => {
    // HOSPITAL_ADMIN reaches the dispensing page but is not on
    // /request-clarification, so the button would only ever earn a 403.
    await render(['ROLE_HOSPITAL_ADMIN']);

    expect(
      fixture.nativeElement.querySelector('[data-testid="rx-clarification-open-rx-1"]'),
    ).toBeNull();
  });

  for (const role of ['ROLE_SUPER_ADMIN', 'ROLE_HOSPITAL_ADMIN']) {
    it(`QA D2120, R1754-03: shows ${role} the queue with no action on it`, async () => {
      await render([role]);

      const el: HTMLElement = fixture.nativeElement;
      expect(el.textContent).toContain('Metformin 500mg');
      expect(el.querySelector('[data-testid="rx-dispense-rx-1"]')).toBeNull();
      expect(el.querySelector('[data-testid="rx-route-rx-1"]')).toBeNull();
      expect(el.querySelector('[data-testid="rx-claim-btn-rx-1"]')).toBeNull();
      expect(el.querySelector('[data-testid="rx-clarification-open-rx-1"]')).toBeNull();
      // R116-RT1-L2: the page says so, and offers no empty column of actions.
      expect(el.querySelector('[data-testid="dispensing-subtitle"]')?.textContent).toContain(
        'PHARMACY.DISPENSING_SUBTITLE_READ_ONLY',
      );
      expect(el.querySelector('[data-testid="dispense-hint"]')).toBeNull();
      expect(el.querySelector('th.col-actions')).toBeNull();
      expect(el.querySelector('td.queue-actions')).toBeNull();
    });
  }

  for (const [role, strip] of [
    ['ROLE_PHARMACIST', null],
    ['ROLE_PHARMACY_VERIFIER', 'rx-1'],
  ] as const) {
    it(`R116-RT1-M1: gives ${role} the patient strip on the dispense form`, async () => {
      await render([role]);
      const page = fixture.componentInstance;
      page.selectedPrescription = page.workQueue()[0];
      page.showForm.set(true);
      fixture.changeDetectorRef.markForCheck();
      fixture.detectChanges();

      const header = fixture.debugElement.query(By.directive(PatientSafetyHeaderComponent));
      expect(header.componentInstance.patientId()).toBe(page.workQueue()[0].patient?.id);
      expect(header.componentInstance.dispensePrescriptionId()).toBe(strip);
      const el: HTMLElement = fixture.nativeElement;
      expect(el.querySelector('[data-testid="dispensing-subtitle"]')?.textContent).not.toContain(
        'READ_ONLY',
      );
      expect(el.querySelector('th.col-actions')).not.toBeNull();
    });
  }

  it('R1754-03: offers a pharmacist the fill', async () => {
    await render(['ROLE_PHARMACIST']);

    expect(fixture.nativeElement.querySelector('[data-testid="rx-dispense-rx-1"]')).not.toBeNull();
  });

  it('flags a row that needs a second look, in words rather than an enum name', async () => {
    await render(['ROLE_PHARMACIST'], {
      status: 'PENDING_STOCK',
      needsAttention: true,
      attentionReason: 'PENDING_STOCK',
    });

    const cue = fixture.nativeElement.querySelector('[data-testid="rx-attention-rx-1"]');
    expect(cue).not.toBeNull();
    expect(cue.textContent).toContain('PHARMACY.ATTENTION.PENDING_STOCK');
  });

  it('flags an order whose SMS dispatch failed, in words', async () => {
    await render(['ROLE_PHARMACIST'], {
      status: 'TRANSMISSION_FAILED',
      needsAttention: true,
      attentionReason: 'TRANSMISSION_FAILED',
    });

    const cue = fixture.nativeElement.querySelector('[data-testid="rx-attention-rx-1"]');
    expect(cue.textContent).toContain('PHARMACY.ATTENTION.TRANSMISSION_FAILED');
    expect(cue.textContent).not.toContain('PHARMACY.ATTENTION.UNRECOGNISED');
  });

  it('leaves a plain fill unflagged', async () => {
    await render(['ROLE_PHARMACIST']);

    expect(fixture.nativeElement.querySelector('[data-testid="rx-attention-rx-1"]')).toBeNull();
    expect(fixture.nativeElement.querySelector('[data-testid="rx-answered-rx-1"]')).toBeNull();
  });

  it('still flags a row whose attention reason this build has never heard of', async () => {
    await render(['ROLE_PHARMACIST'], {
      needsAttention: true,
      attentionReason: 'SOMETHING_ADDED_LATER',
    });

    expect(
      fixture.nativeElement.querySelector('[data-testid="rx-attention-rx-1"]').textContent,
    ).toContain('PHARMACY.ATTENTION.UNRECOGNISED');
  });

  it('says the prescriber has answered even when the status wins the attention reason', async () => {
    // resolveClarification restores the status the question was asked from,
    // and the single attentionReason reports that status by precedence — so
    // without its own cue the answer was invisible on the queue.
    await render(['ROLE_PHARMACIST'], {
      status: 'PENDING_STOCK',
      needsAttention: true,
      attentionReason: 'PENDING_STOCK',
      clarificationResolvedAt: '2026-09-24T09:00:00',
    });

    const answered = fixture.nativeElement.querySelector('[data-testid="rx-answered-rx-1"]');
    expect(answered).not.toBeNull();
    expect(answered.textContent).toContain('PHARMACY.ATTENTION.PRESCRIBER_ANSWERED');
  });

  it('says it once when the attention reason is the clarification itself', async () => {
    // With nothing of higher precedence the backend derives both fields from
    // the same timestamp, and that label already reads "the prescriber has
    // answered — read the answer first".
    await render(['ROLE_PHARMACIST'], {
      needsAttention: true,
      attentionReason: 'CLARIFICATION_RESOLVED',
      clarificationResolvedAt: '2026-09-24T09:00:00',
    });

    expect(
      fixture.nativeElement.querySelector('[data-testid="rx-attention-rx-1"]').textContent,
    ).toContain('PHARMACY.ATTENTION.CLARIFICATION_RESOLVED');
    expect(fixture.nativeElement.querySelector('[data-testid="rx-answered-rx-1"]')).toBeNull();
  });

  it('passes the answer timestamp to the clarification control', async () => {
    await render(['ROLE_PHARMACIST'], {
      status: 'PENDING_STOCK',
      attentionReason: 'PENDING_STOCK',
      clarificationResolvedAt: '2026-09-24T09:00:00',
    });

    const control = fixture.debugElement.query(By.directive(PrescriptionClarificationComponent))
      .componentInstance as PrescriptionClarificationComponent;
    expect(control.clarificationResolvedAt()).toBe('2026-09-24T09:00:00');
  });

  it('reloads the queue when a clarification is raised', async () => {
    await render(['ROLE_PHARMACIST']);
    const before = pharmacySvc.getDispenseWorkQueue.calls.count();

    const control = fixture.debugElement.query(By.directive(PrescriptionClarificationComponent))
      .componentInstance as PrescriptionClarificationComponent;
    control.changed.emit();
    fixture.detectChanges();

    expect(pharmacySvc.getDispenseWorkQueue.calls.count()).toBe(before + 1);
  });
});

describe('DispensingComponent — work-queue claim (G13)', () => {
  let fixture: ComponentFixture<DispensingComponent>;
  let component: DispensingComponent;
  let pharmacySvc: jasmine.SpyObj<PharmacyService>;
  let toast: jasmine.SpyObj<ToastService>;
  let router: Router;
  let claimIdentityEnded: Subject<void>;

  const colleagueClaim = {
    prescriptionId: 'rx-1',
    claimedByUserId: 'user-awa',
    claimedByName: 'Awa Sanou',
    claimedAt: '2026-10-07T09:05:00',
    expiresAt: '2026-10-07T09:20:00',
    mine: false,
  };
  const myClaim = { ...colleagueClaim, claimedByUserId: 'user-1', claimedByName: 'Me', mine: true };

  function row(overrides: Record<string, unknown> = {}) {
    return {
      id: 'rx-1',
      medicationName: 'Metformin 500mg',
      dosage: '500mg',
      quantity: 30,
      status: 'SIGNED',
      patient: { id: 'pat-1', firstName: 'John', lastName: 'Doe' },
      ...overrides,
    };
  }

  function page(rows: unknown[]) {
    return of({
      data: { content: rows, totalElements: rows.length, totalPages: 1, size: 20, number: 0 },
    }) as never;
  }

  async function render(rowOverrides: Record<string, unknown> = {}, claimsOn = true) {
    claimIdentityEnded = new Subject<void>();
    pharmacySvc = jasmine.createSpyObj('PharmacyService', [
      'listStores',
      'getDispenseWorkQueue',
      'listDispensesByPharmacy',
      'listInventoryByPharmacy',
      'listLotsByPharmacy',
      'listDispensableLots',
      'createDispense',
      'cancelDispense',
      'listWitnessCandidates',
      'getDispenseSettings',
      'markReady',
      'reviewForDispense',
      'claimQueueRow',
      'takeOverQueueRow',
      'releaseQueueRow',
      'getStockLotLabel',
    ]);
    pharmacySvc.getDispenseSettings.and.returnValue(
      of({
        data: {
          readyForCollectionEnabled: true,
          queueClaimEnabled: claimsOn,
          queueClaimTtlMinutes: 15,
        },
      }) as never,
    );
    pharmacySvc.listWitnessCandidates.and.returnValue(of({ data: [] }) as never);
    pharmacySvc.listStores.and.returnValue(
      of({
        content: [
          { id: 'ph-1', name: 'Main Pharmacy' },
          { id: 'ph-2', name: 'Ward Pharmacy' },
        ],
        totalElements: 2,
        totalPages: 1,
        size: 100,
        number: 0,
      }) as never,
    );
    pharmacySvc.getDispenseWorkQueue.and.returnValue(page([row(rowOverrides)]));
    pharmacySvc.listDispensesByPharmacy.and.returnValue(of({ data: { content: [] } }) as never);
    pharmacySvc.listInventoryByPharmacy.and.returnValue(of({ data: { content: [] } }) as never);
    pharmacySvc.listLotsByPharmacy.and.returnValue(of({ data: { content: [] } }) as never);
    pharmacySvc.listDispensableLots.and.returnValue(of({ data: [] }) as never);
    pharmacySvc.releaseQueueRow.and.returnValue(of({ data: null }) as never);
    toast = jasmine.createSpyObj('ToastService', ['success', 'error']);

    const offlineQueueStub: Pick<
      OfflineDispenseQueueService,
      'pending$' | 'pending' | 'enqueue' | 'replayAll' | 'clear'
    > = {
      pending$: new BehaviorSubject<number>(0).asObservable(),
      pending: 0,
      enqueue: () => Promise.resolve({ id: 'k', request: {} as never, enqueuedAt: 0, attempts: 0 }),
      replayAll: () => Promise.resolve({ succeeded: 0, failed: 0, remaining: 0 }),
      clear: () => Promise.resolve(),
    };

    await TestBed.configureTestingModule({
      imports: [DispensingComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: PharmacyService, useValue: pharmacySvc },
        {
          provide: AuthService,
          useValue: jasmine.createSpyObj('AuthService', [], {
            currentProfile: () => ({ id: 'user-1' }),
            identityEnded$: claimIdentityEnded,
          }),
        },
        { provide: ToastService, useValue: toast },
        { provide: OfflineDispenseQueueService, useValue: offlineQueueStub },
      ],
    }).compileComponents();

    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('en', {
      PHARMACY: {
        QUEUE_CLAIM: {
          BEING_PREPARED_BY: 'Being prepared by {{name}}',
          MINE: 'You are preparing this',
          SINCE: 'since {{time}}',
          TAKE_OVER_CONFIRM:
            '{{name}} has been preparing this prescription since {{time}}. Take it over?',
        },
      },
    });
    translate.use('en');
    router = TestBed.inject(Router);
    spyOn(router, 'navigate').and.resolveTo(true);
    TestBed.inject(RoleContextService).setRoles(['ROLE_PHARMACIST']);

    pharmacySvc.reviewForDispense.and.returnValue(of({ data: { alerts: [] } }) as never);
    fixture = TestBed.createComponent(DispensingComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  }

  function text(testId: string): string {
    const el = fixture.nativeElement.querySelector(
      `[data-testid="${testId}"]`,
    ) as HTMLElement | null;
    return el?.textContent?.replace(/\s+/g, ' ').trim() ?? '';
  }

  function exists(testId: string): boolean {
    return !!fixture.nativeElement.querySelector(`[data-testid="${testId}"]`);
  }

  function click(testId: string): void {
    (fixture.nativeElement.querySelector(`[data-testid="${testId}"]`) as HTMLElement).click();
    fixture.detectChanges();
  }

  const conflict = (message: string) =>
    throwError(() => ({ status: 409, error: { status: 409, message } }));

  afterEach(() => TestBed.resetTestingModule());

  // ── the row ──

  it("names a colleague's claim and how long it has run", async () => {
    await render({ claim: colleagueClaim });
    expect(text('rx-claim-rx-1')).toContain('Being prepared by Awa Sanou');
    expect(text('rx-claim-rx-1')).toContain('since');
  });

  it('says so when the claim is mine', async () => {
    await render({ claim: myClaim });
    expect(text('rx-claim-rx-1')).toContain('You are preparing this');
    expect(text('rx-claim-rx-1')).not.toContain('Being prepared by');
  });

  it('offers Claim on an unclaimed row, Release on mine, Take over on a colleague’s', async () => {
    await render();
    expect(exists('rx-claim-btn-rx-1')).toBeTrue();
    expect(exists('rx-release-btn-rx-1')).toBeFalse();
    expect(exists('rx-take-over-btn-rx-1')).toBeFalse();
    TestBed.resetTestingModule();

    await render({ claim: myClaim });
    expect(exists('rx-release-btn-rx-1')).toBeTrue();
    expect(exists('rx-claim-btn-rx-1')).toBeFalse();
    TestBed.resetTestingModule();

    await render({ claim: colleagueClaim });
    expect(exists('rx-take-over-btn-rx-1')).toBeTrue();
    expect(exists('rx-claim-btn-rx-1')).toBeFalse();
  });

  it('a prepared row offers no claim control', async () => {
    await render({ readyForCollection: { dispenseId: 'd-1', readyAt: '2026-10-07T08:00:00' } });
    expect(exists('rx-claim-btn-rx-1')).toBeFalse();
    expect(exists('rx-hand-over-rx-1')).toBeTrue();
  });

  it('shows nothing of the claim when the server has it switched off', async () => {
    await render({ claim: colleagueClaim }, false);
    expect(exists('rx-claim-rx-1')).toBeFalse();
    expect(exists('rx-take-over-btn-rx-1')).toBeFalse();
    expect(exists('rx-claim-btn-rx-1')).toBeFalse();
    expect(exists('claim-filter')).toBeFalse();

    click('rx-dispense-rx-1');
    expect(pharmacySvc.claimQueueRow).not.toHaveBeenCalled();
    expect(component.showForm()).toBeTrue();
  });

  it('Claim, Release and Take over call their endpoints', async () => {
    await render();
    pharmacySvc.claimQueueRow.and.returnValue(of({ data: myClaim }) as never);
    click('rx-claim-btn-rx-1');
    expect(pharmacySvc.claimQueueRow).toHaveBeenCalledWith('rx-1');
    expect(toast.success).toHaveBeenCalledWith('PHARMACY.QUEUE_CLAIM.CLAIMED');

    component.releaseRow(row() as never);
    expect(pharmacySvc.releaseQueueRow).toHaveBeenCalledWith('rx-1');

    pharmacySvc.takeOverQueueRow.and.returnValue(of({ data: myClaim }) as never);
    component.requestTakeOver(row({ claim: colleagueClaim }) as never);
    fixture.detectChanges();
    click('claim-take-over-confirm');
    expect(pharmacySvc.takeOverQueueRow).toHaveBeenCalledWith('rx-1');
    expect(toast.success).toHaveBeenCalledWith('PHARMACY.QUEUE_CLAIM.TAKEN_OVER');
  });

  // ── Dispense claims first ──

  it('Dispense claims the row, then opens the form', async () => {
    await render();
    pharmacySvc.claimQueueRow.and.returnValue(
      of({ data: { ...myClaim, renewed: false } }) as never,
    );

    click('rx-dispense-rx-1');

    expect(pharmacySvc.claimQueueRow).toHaveBeenCalledWith('rx-1');
    expect(component.showForm()).toBeTrue();
    expect(component.formClaimedRowId()).toBe('rx-1');
  });

  it('a 409 because a colleague holds it asks to take over, naming them; Cancel leaves the form closed', async () => {
    await render();
    pharmacySvc.claimQueueRow.and.returnValue(
      conflict('Another pharmacist is preparing this prescription.'),
    );
    pharmacySvc.getDispenseWorkQueue.and.returnValue(page([row({ claim: colleagueClaim })]));

    click('rx-dispense-rx-1');

    expect(component.showForm()).toBeFalse();
    expect(exists('claim-take-over')).toBeTrue();
    expect(text('claim-take-over-text')).toContain(
      'Awa Sanou has been preparing this prescription since',
    );

    click('claim-take-over-cancel');
    expect(exists('claim-take-over')).toBeFalse();
    expect(component.showForm()).toBeFalse();
    expect(pharmacySvc.takeOverQueueRow).not.toHaveBeenCalled();
  });

  it('Take over in that confirm takes the claim and opens the form', async () => {
    await render({ claim: colleagueClaim });
    pharmacySvc.takeOverQueueRow.and.returnValue(
      of({ data: { ...myClaim, renewed: false } }) as never,
    );

    click('rx-dispense-rx-1');
    expect(pharmacySvc.claimQueueRow).not.toHaveBeenCalled();
    click('claim-take-over-confirm');

    expect(pharmacySvc.takeOverQueueRow).toHaveBeenCalledWith('rx-1');
    expect(component.showForm()).toBeTrue();
    expect(component.formClaimedRowId()).toBe('rx-1');
  });

  it('a 409 under the Unclaimed filter still offers the take-over, though the row left that list', async () => {
    await render();
    click('claim-filter-UNCLAIMED');
    pharmacySvc.claimQueueRow.and.returnValue(
      conflict('Another pharmacist is preparing this prescription.'),
    );
    // The server omits a claimed row from UNCLAIMED; the unfiltered queue still has it.
    pharmacySvc.getDispenseWorkQueue.and.callFake(((_p: number, _s: number, filter: string) =>
      filter === 'UNCLAIMED' ? page([]) : page([row({ claim: colleagueClaim })])) as never);

    click('rx-dispense-rx-1');

    expect(pharmacySvc.getDispenseWorkQueue).toHaveBeenCalledWith(0, 20, 'UNCLAIMED');
    expect(component.workQueue()).toEqual([]);
    expect(exists('claim-take-over')).toBeTrue();
    expect(text('claim-take-over-text')).toContain(
      'Awa Sanou has been preparing this prescription',
    );
    expect(component.showForm()).toBeFalse();
    expect(toast.error).not.toHaveBeenCalled();
  });

  it('a 409 for a row no longer claimable says why, reloads the queue and opens no form', async () => {
    await render();
    pharmacySvc.claimQueueRow.and.returnValue(
      conflict('This prescription is no longer on the work queue.'),
    );
    pharmacySvc.getDispenseWorkQueue.and.returnValue(page([]));
    const before = pharmacySvc.getDispenseWorkQueue.calls.count();

    click('rx-dispense-rx-1');

    // the visible list, and the unfiltered lookup of the row
    expect(pharmacySvc.getDispenseWorkQueue.calls.count()).toBe(before + 2);
    expect(toast.error).toHaveBeenCalledWith('This prescription is no longer on the work queue.');
    expect(component.showForm()).toBeFalse();
    expect(component.claimAction()).toBeNull();
  });

  it('a network failure of the claim still opens the form (advisory), with a warning', async () => {
    await render();
    pharmacySvc.claimQueueRow.and.returnValue(throwError(() => ({ status: 0 })));

    click('rx-dispense-rx-1');

    expect(component.showForm()).toBeTrue();
    expect(component.formClaimedRowId()).toBeNull();
    expect(toast.error).toHaveBeenCalledWith('PHARMACY.QUEUE_CLAIM.FAILED');
  });

  // ── the form's own claim ──

  it('closing the form releases the claim the form made', async () => {
    await render();
    pharmacySvc.claimQueueRow.and.returnValue(
      of({ data: { ...myClaim, renewed: false } }) as never,
    );
    click('rx-dispense-rx-1');

    component.closeForm();

    expect(pharmacySvc.releaseQueueRow).toHaveBeenCalledOnceWith('rx-1');
    expect(component.formClaimedRowId()).toBeNull();
  });

  it('closing the form keeps a claim the form only renewed', async () => {
    await render({ claim: myClaim });
    pharmacySvc.claimQueueRow.and.returnValue(of({ data: { ...myClaim, renewed: true } }) as never);
    click('rx-dispense-rx-1');

    component.closeForm();

    expect(pharmacySvc.releaseQueueRow).not.toHaveBeenCalled();
  });

  it('a dispense keeps nothing to release: the server ended the claim', async () => {
    await render();
    pharmacySvc.claimQueueRow.and.returnValue(
      of({ data: { ...myClaim, renewed: false } }) as never,
    );
    pharmacySvc.createDispense.and.returnValue(of({ data: { id: 'd-1' } }) as never);
    click('rx-dispense-rx-1');

    component.submitDispense();
    component.closeForm();

    expect(pharmacySvc.releaseQueueRow).not.toHaveBeenCalled();
  });

  it('a pharmacy change, opening a hand-over, or leaving the page releases the form’s claim', async () => {
    await render();
    pharmacySvc.claimQueueRow.and.returnValue(
      of({ data: { ...myClaim, renewed: false } }) as never,
    );

    click('rx-dispense-rx-1');
    component.onPharmacyChange();
    expect(pharmacySvc.releaseQueueRow).toHaveBeenCalledTimes(1);

    click('rx-dispense-rx-1');
    component.openHandOver(row({ id: 'rx-2' }) as never);
    expect(pharmacySvc.releaseQueueRow).toHaveBeenCalledTimes(2);

    click('rx-dispense-rx-1');
    fixture.destroy();
    expect(pharmacySvc.releaseQueueRow).toHaveBeenCalledTimes(3);
  });

  // ── Route ──

  it('Route on a colleague’s row asks first; Cancel stays on the queue', async () => {
    await render({ claim: colleagueClaim });

    click('rx-route-rx-1');
    expect(router.navigate).not.toHaveBeenCalled();
    expect(exists('claim-take-over')).toBeTrue();

    click('claim-take-over-cancel');
    expect(router.navigate).not.toHaveBeenCalled();
  });

  it('Route on an unclaimed row goes straight to routing', async () => {
    await render();
    click('rx-route-rx-1');
    expect(router.navigate).toHaveBeenCalledWith(['/pharmacy/stock-routing', 'rx-1']);
  });

  // ── the filter ──

  it('the filter asks the server for claim=MINE / UNCLAIMED', async () => {
    await render();

    click('claim-filter-MINE');
    expect(pharmacySvc.getDispenseWorkQueue).toHaveBeenCalledWith(0, 20, 'MINE');
    click('claim-filter-UNCLAIMED');
    expect(pharmacySvc.getDispenseWorkQueue).toHaveBeenCalledWith(0, 20, 'UNCLAIMED');
    click('claim-filter-ALL');
    expect(pharmacySvc.getDispenseWorkQueue).toHaveBeenCalledWith(0, 20, 'ALL');
  });

  // ── review round 1: the latest queue answer wins ──

  function pageValue(rows: unknown[]) {
    return {
      data: { content: rows, totalElements: rows.length, totalPages: 1, size: 20, number: 0 },
    };
  }

  it('the latest queue answer wins: an older ALL poll landing after the MINE answer is ignored', async () => {
    await render();
    const olderAll = new Subject<unknown>();
    const newerMine = new Subject<unknown>();
    pharmacySvc.getDispenseWorkQueue.and.returnValues(olderAll as never, newerMine as never);

    component.loadWorkQueue(true); // the 60 s poll, still ALL
    click('claim-filter-MINE');
    newerMine.next(pageValue([row({ id: 'rx-mine', claim: myClaim })]));
    olderAll.next(pageValue([row(), row({ id: 'rx-2' })]));

    expect(component.claimFilter()).toBe('MINE');
    expect(component.workQueue().map((r) => r.id)).toEqual(['rx-mine']);
  });

  it('two polls of the same filter: the older answer arriving last does not overwrite the newer', async () => {
    await render();
    const older = new Subject<unknown>();
    const newer = new Subject<unknown>();
    pharmacySvc.getDispenseWorkQueue.and.returnValues(older as never, newer as never);

    component.loadWorkQueue(true);
    component.loadWorkQueue(true);
    newer.next(pageValue([row({ claim: colleagueClaim })]));
    older.next(pageValue([row()]));

    expect(component.workQueue()[0].claim?.claimedByName).toBe('Awa Sanou');
  });

  // ── review round 1: the form keeps its claim ──

  function twoRows(): void {
    pharmacySvc.getDispenseWorkQueue.and.returnValue(
      page([row(), row({ id: 'rx-2', claim: { ...colleagueClaim, prescriptionId: 'rx-2' } })]),
    );
    component.loadWorkQueue();
    fixture.detectChanges();
  }

  it('Dispense on the row whose form is open does nothing, and Cancel still releases the form’s claim', async () => {
    await render();
    pharmacySvc.claimQueueRow.and.returnValue(
      of({ data: { ...myClaim, renewed: false } }) as never,
    );
    click('rx-dispense-rx-1');

    pharmacySvc.claimQueueRow.and.returnValue(of({ data: { ...myClaim, renewed: true } }) as never);
    click('rx-dispense-rx-1');

    expect(pharmacySvc.claimQueueRow).toHaveBeenCalledTimes(1);
    expect(component.formClaimedRowId()).toBe('rx-1');
    component.closeForm();
    expect(pharmacySvc.releaseQueueRow).toHaveBeenCalledOnceWith('rx-1');
  });

  it('review of #1750 (F2): a pharmacy change during a claim lets the row be chosen again', async () => {
    await render();
    const first = new Subject<unknown>();
    pharmacySvc.claimQueueRow.and.returnValues(
      first as never,
      of({ data: { ...myClaim, renewed: false } }) as never,
    );
    component.selectPrescription(row() as never);
    component.selectedPharmacyId = 'ph-2';
    component.onPharmacyChange();
    // A's answer for the previous pharmacy arrives late and decides nothing.
    first.next({ data: { ...myClaim, renewed: false } });

    component.selectPrescription(row() as never);

    expect(pharmacySvc.claimQueueRow).toHaveBeenCalledTimes(2);
    expect(component.showForm()).toBeTrue();
    expect(component.claimPendingRowId()).toBeNull();
  });

  it("review of #1750 (F3): A's refused-claim lookup never replaces B's take-over confirmation", async () => {
    await render();
    pharmacySvc.claimQueueRow.and.returnValue(
      throwError(() => ({ status: 409, error: { message: 'Déjà prise' } })) as never,
    );
    const lookup = new Subject<unknown>();
    pharmacySvc.getDispenseWorkQueue.and.returnValue(lookup as never);
    component.selectPrescription(row() as never);
    // B, held by a colleague: its take-over confirmation opens while A's row is looked up.
    const rowB = row({ id: 'rx-2', claim: { ...colleagueClaim, prescriptionId: 'rx-2' } });
    component.selectPrescription(rowB as never);
    expect(component.claimAction()?.rx.id).toBe('rx-2');

    lookup.next({
      data: {
        content: [row({ claim: colleagueClaim })],
        totalElements: 1,
        totalPages: 1,
        size: 100,
        number: 0,
      },
    });

    expect(component.claimAction()?.rx.id).toBe('rx-2');
  });

  it('a double click on Dispense sends one claim, and Cancel still releases it', async () => {
    await render();
    const first = new Subject<unknown>();
    const second = new Subject<unknown>();
    pharmacySvc.claimQueueRow.and.returnValues(first as never, second as never);

    click('rx-dispense-rx-1');
    click('rx-dispense-rx-1');
    first.next({ data: { ...myClaim, renewed: false } });
    second.next({ data: { ...myClaim, renewed: true } });
    fixture.detectChanges();

    expect(pharmacySvc.claimQueueRow).toHaveBeenCalledTimes(1);
    expect(component.formClaimedRowId()).toBe('rx-1');
    component.closeForm();
    expect(pharmacySvc.releaseQueueRow).toHaveBeenCalledOnceWith('rx-1');
  });

  it('a renewed answer for the row the form already claimed keeps the form’s claim and the form', async () => {
    await render();
    pharmacySvc.claimQueueRow.and.returnValue(
      of({ data: { ...myClaim, renewed: false } }) as never,
    );
    click('rx-dispense-rx-1');
    component.form.notes = 'typed already';

    (
      component as unknown as { openFormFor(rx: unknown, claimedByForm: boolean): void }
    ).openFormFor(row(), false);

    expect(component.formClaimedRowId()).toBe('rx-1');
    expect(component.form.notes).toBe('typed already');
  });

  it('QA D432: the dispense form starts at the prescribed quantity, not 0', async () => {
    await render();
    pharmacySvc.claimQueueRow.and.returnValue(
      of({ data: { ...myClaim, renewed: false } }) as never,
    );
    click('rx-dispense-rx-1');

    expect(component.form.quantityRequested).toBe(30);
    expect(component.form.quantityDispensed).toBe(30);
  });

  it('QA D1001: a partly filled order starts at what remains, and the queue says so', async () => {
    await render({ remainingQuantity: 10 });
    pharmacySvc.claimQueueRow.and.returnValue(
      of({ data: { ...myClaim, renewed: false } }) as never,
    );
    expect(exists('rx-remaining-rx-1')).toBeTrue();
    click('rx-dispense-rx-1');

    expect(component.form.quantityRequested).toBe(10);
    expect(component.form.quantityDispensed).toBe(10);
  });

  it('QA D966: the lot label is fetched with the session and opened for printing', async () => {
    await render();
    const open = spyOn(TestBed.inject(BlockedPdfService), 'open');
    const windowOpen = spyOn(window, 'open');
    const blob = new Blob(['%PDF-1.4'], { type: 'application/pdf' });
    pharmacySvc.getStockLotLabel.and.returnValue(of(blob) as never);
    component.form.stockLotId = 'lot-9';

    component.printLotLabel();

    expect(pharmacySvc.getStockLotLabel).toHaveBeenCalledWith('lot-9');
    // Saved under this name when the browser blocks the print tab.
    expect(open).toHaveBeenCalledWith(blob, 'etiquette-lot-lot-9.pdf', jasmine.any(Number));
    expect(windowOpen).not.toHaveBeenCalledWith(
      '/pharmacy/stock-lots/lot-9/label.pdf',
      jasmine.anything(),
      jasmine.anything(),
    );
  });

  describe('Review of #1729: a lot label belongs to the lot it was printed from', () => {
    // Fictional lots. The real DocumentContextService and BlockedPdfService.
    beforeEach(async () => {
      await render();
      component.form.stockLotId = 'lot-a';
      component.onLotChange();
    });

    it("another lot clears lot A's blocked label offer", () => {
      const blocked = TestBed.inject(BlockedPdfService);
      spyOn(window, 'open').and.returnValue(null);
      blocked.open(new Blob(['%PDF-1.4']), 'etiquette-lot-lota.pdf', blocked.begin());
      expect(blocked.blocked()).not.toBeNull();

      component.form.stockLotId = 'lot-b';
      component.onLotChange();

      expect(blocked.blocked()).toBeNull();
    });

    it("another lot cancels lot A's label still on its way", () => {
      const openForPrint = spyOn(TestBed.inject(BlockedPdfService), 'open');
      const label = new Subject<Blob>();
      // What session-document.interceptor does to every blob read.
      pharmacySvc.getStockLotLabel.and.returnValue(
        label.pipe(takeUntil(TestBed.inject(DocumentContextService).contextChanged$)) as never,
      );
      component.printLotLabel();

      component.form.stockLotId = 'lot-b';
      component.onLotChange();
      label.next(new Blob(['%PDF-1.4']));

      expect(openForPrint).not.toHaveBeenCalled();
    });

    it("another pharmacy clears the previous pharmacy's blocked label offer", () => {
      const blocked = TestBed.inject(BlockedPdfService);
      spyOn(window, 'open').and.returnValue(null);
      blocked.open(new Blob(['%PDF-1.4']), 'etiquette-lot-lota.pdf', blocked.begin());
      expect(blocked.blocked()).not.toBeNull();

      component.onPharmacyChange();

      expect(blocked.blocked()).toBeNull();
    });

    it("another pharmacy cancels the previous pharmacy's label still on its way", () => {
      const openForPrint = spyOn(TestBed.inject(BlockedPdfService), 'open');
      const label = new Subject<Blob>();
      // What session-document.interceptor does to every blob read.
      pharmacySvc.getStockLotLabel.and.returnValue(
        label.pipe(takeUntil(TestBed.inject(DocumentContextService).contextChanged$)) as never,
      );
      component.printLotLabel();

      component.onPharmacyChange();
      label.next(new Blob(['%PDF-1.4']));

      expect(openForPrint).not.toHaveBeenCalled();
    });

    it('choosing the same lot again keeps its offer', () => {
      const blocked = TestBed.inject(BlockedPdfService);
      spyOn(window, 'open').and.returnValue(null);
      blocked.open(new Blob(['%PDF-1.4']), 'etiquette-lot-lota.pdf', blocked.begin());

      component.onLotChange();

      expect(blocked.blocked()).not.toBeNull();
    });
  });

  describe('QA D964: first expired, first out', () => {
    const lot = (id: string, expiryDate: string, remainingQuantity: number) => ({
      id,
      inventoryItemId: 'inv-1',
      lotNumber: id.toUpperCase(),
      expiryDate,
      initialQuantity: 200,
      remainingQuantity,
      createdAt: '',
      updatedAt: '',
    });

    async function openWithLots(): Promise<void> {
      await render();
      pharmacySvc.listDispensableLots.and.returnValue(
        of({
          data: [lot('long', '2099-06-30', 200), lot('court', '2098-01-31', 100)],
        }) as never,
      );
      pharmacySvc.claimQueueRow.and.returnValue(
        of({ data: { ...myClaim, renewed: false } }) as never,
      );
      click('rx-dispense-rx-1');
      fixture.detectChanges();
    }

    it('QA D1163: a "flacon" order is not offered tablet lots, and says why', async () => {
      await openWithLots();
      component.orderUnit.set('flacon');
      // QA D3949: the server says which lots fit the order's unit; the panel follows it.
      component.stockLots.set([
        { ...lot('cp', '2098-01-31', 100), unit: 'comprimé', unitFits: false },
        { ...lot('fl', '2099-01-31', 10), unit: 'Flacons', unitFits: true },
      ]);
      fixture.detectChanges();
      const options = Array.from(
        (fixture.nativeElement as HTMLElement).querySelectorAll<HTMLOptionElement>(
          '#stockLot option',
        ),
      ).map((o) => o.value);
      expect(options).toEqual(['', 'fl']);
      expect(exists('other-form-lots')).toBeTrue();
      // A lot the server sends no answer for is still offered (the fill checks).
      expect(lotFitsOrderUnit({})).toBeTrue();
      expect(lotFitsOrderUnit({ unitFits: null })).toBeTrue();
      expect(lotFitsOrderUnit({ unitFits: false })).toBeFalse();
    });

    it('R116-P5-03: a lot counted in packs asks for its pack size, then is offered', async () => {
      await openWithLots();
      component.orderUnit.set('comprimé');
      component.form.stockLotId = '';
      const packs = {
        ...lot('pq', '2099-01-31', 30),
        unit: 'plaquette',
        unitFits: false,
        packStanding: 'SIZE_NEEDED' as const,
      };
      component.stockLots.set([packs]);
      fixture.detectChanges();
      const host = fixture.nativeElement as HTMLElement;
      expect(host.querySelector('app-pack-size-step')).not.toBeNull();
      expect(exists('other-form-lots')).toBeFalse();
      expect(component.dispensableLots()).toEqual([]);

      pharmacySvc.listDispensableLots.and.returnValue(
        of({
          data: [
            {
              ...packs,
              remainingQuantity: 300,
              unit: 'comprimé',
              unitFits: true,
              packStanding: null,
            },
          ],
        }) as never,
      );
      pharmacySvc.listInventoryByPharmacy.calls.reset();
      component.onPackSizeSet();
      fixture.detectChanges();
      expect(component.form.stockLotId).toBe('pq');
      expect(host.querySelector('app-pack-size-step')).toBeNull();
      // The price of one unit changed with it.
      expect(pharmacySvc.listInventoryByPharmacy).toHaveBeenCalled();
    });

    it('review of #1777: a controlled pack listed first does not hide one the pharmacist can open', async () => {
      await openWithLots();
      const inPacks = (id: string, packStanding: 'SIZE_NEEDED' | 'CONTROLLED') => ({
        ...lot(id, '2099-01-31', 30),
        unit: 'plaquette',
        unitFits: false,
        packStanding,
      });
      component.stockLots.set([inPacks('ctl', 'CONTROLLED'), inPacks('pq', 'SIZE_NEEDED')]);
      expect(component.packLot()?.id).toBe('pq');
      component.stockLots.set([inPacks('ctl', 'CONTROLLED')]);
      expect(component.packLot()?.id).toBe('ctl');
    });

    it('review of #1777: an order in packs says the units that leave, prices them and is not split', async () => {
      await openWithLots();
      component.orderUnit.set('plaquette');
      component.stockLots.set([
        {
          ...lot('a', '2099-01-31', 20),
          unit: 'comprimé',
          unitFits: true,
          unitsPerOrderedPack: 10,
        },
        {
          ...lot('b', '2099-03-31', 50),
          unit: 'comprimé',
          unitFits: true,
          unitsPerOrderedPack: 10,
        },
      ]);
      component.form.stockLotId = 'a';
      component.onLotChange();
      component.form.quantityDispensed = 3;
      fixture.detectChanges();
      expect(component.unitsLeaving()).toBe(30);
      expect(exists('pack-order-units')).toBeTrue();
      component.form.quantityDispensed = 30;
      expect(component.fefoSplit()).toEqual([]);
      const itemId = component.selectedLot()!.inventoryItemId;
      component.inventoryItems.set([{ id: itemId, unitPrice: 25 } as never]);
      component.form.quantityDispensed = 3;
      expect(component.oneStepCharge()).toBe(750);
    });

    it('R117-D-11: an order in mL says the bottles that leave, prices them and is not split', async () => {
      await openWithLots();
      component.orderUnit.set('mL');
      component.stockLots.set([
        {
          ...lot('a', '2099-01-31', 1),
          unit: 'flacon de 100 mL',
          unitFits: true,
          orderMeasurePerContainer: 100,
        },
        {
          ...lot('b', '2099-03-31', 18),
          unit: 'flacon de 100 mL',
          unitFits: true,
          orderMeasurePerContainer: 100,
        },
      ]);
      component.form.stockLotId = 'a';
      component.onLotChange();
      component.form.quantityDispensed = 150;
      fixture.detectChanges();
      // 150 mL from bottles of 100 mL: 2 whole bottles, never 150.
      expect(component.unitsLeaving()).toBe(2);
      expect(exists('pack-order-units')).toBeTrue();
      // Review of #1798: decimal containers are counted as the server counts them (floating point gave 8).
      component.stockLots.update((lots) =>
        lots.map((l) => ({ ...l, orderMeasurePerContainer: 0.3 })),
      );
      component.form.quantityDispensed = 2.1;
      expect(component.unitsLeaving()).toBe(7);
      component.stockLots.update((lots) =>
        lots.map((l) => ({ ...l, orderMeasurePerContainer: 100 })),
      );
      component.form.quantityDispensed = 150;
      // Review of #1798: the bottle leaves whole and counts whole on the order; said before it leaves.
      expect(exists('container-counts-whole')).toBeTrue();
      expect(component.fefoSplit()).toEqual([]);
      const itemId = component.selectedLot()!.inventoryItemId;
      component.inventoryItems.set([{ id: itemId, unitPrice: 900 } as never]);
      expect(component.oneStepCharge()).toBe(1800);
      component.form.quantityDispensed = 100;
      expect(component.unitsLeaving()).toBe(1);
      expect(component.oneStepCharge()).toBe(900);
    });

    it('R117-D-12: « Substitution » ticked on a lot of the prescribed product says to choose the product given', async () => {
      await openWithLots();
      component.stockLots.set([
        { ...lot('own', '2099-01-31', 20), unitFits: true, productMatch: 'PRESCRIBED' },
        { ...lot('generic', '2099-03-31', 20), unitFits: true, productMatch: 'EQUIVALENT' },
      ]);
      component.form.stockLotId = 'own';
      component.onLotChange();
      fixture.detectChanges();
      expect(exists('substitution-same-product')).toBeFalse();
      component.form.substitution = true;
      fixture.detectChanges();
      expect(component.substitutionNamesNoProduct()).toBeTrue();
      expect(exists('substitution-same-product')).toBeTrue();
      const hint = () =>
        (fixture.nativeElement as HTMLElement)
          .querySelector('[data-testid="substitution-same-product"]')!
          .textContent!.trim();
      expect(hint()).toBe('PHARMACY.SUBSTITUTION_SAME_PRODUCT');
      // QA r117: with no lot of another product on the list, nothing is to be chosen from it.
      component.stockLots.update((lots) => lots.filter((l) => l.id === 'own'));
      fixture.detectChanges();
      expect(hint()).toBe('PHARMACY.SUBSTITUTION_NONE_OFFERED');
      component.stockLots.set([
        { ...lot('own', '2099-01-31', 20), unitFits: true, productMatch: 'PRESCRIBED' },
        { ...lot('generic', '2099-03-31', 20), unitFits: true, productMatch: 'EQUIVALENT' },
      ]);
      fixture.detectChanges();
      // Another product of the same molecule, strength and form is one.
      component.form.stockLotId = 'generic';
      component.onLotChange();
      fixture.detectChanges();
      expect(component.substitutionNamesNoProduct()).toBeFalse();
      expect(exists('substitution-same-product')).toBeFalse();
    });

    it('R116-P5-03: a verifier dispenses and does not set a pack size', async () => {
      await openWithLots();
      const roles = TestBed.inject(RoleContextService);
      roles.setRoles(['ROLE_PHARMACY_VERIFIER']);
      roles.activeRole = 'ROLE_PHARMACY_VERIFIER';
      expect(component.canSetPackSize()).toBeFalse();
      roles.setRoles(['ROLE_PHARMACIST']);
      roles.activeRole = 'ROLE_PHARMACIST';
      expect(component.canSetPackSize()).toBeTrue();
    });

    it('QA D3949: a « plaquette » order is offered the lot the server accepts, counted in « plaquette de 10 comprimés »', async () => {
      await openWithLots();
      component.orderUnit.set('plaquette');
      component.stockLots.set([
        { ...lot('pq', '2099-01-31', 30), unit: 'plaquette de 10 comprimés', unitFits: true },
      ]);
      fixture.detectChanges();
      const options = Array.from(
        (fixture.nativeElement as HTMLElement).querySelectorAll<HTMLOptionElement>(
          '#stockLot option',
        ),
      ).map((o) => o.value);
      // The panel used to compare « plaquette » with « plaquette de 10 comprimés » itself: « Aucun lot ».
      expect(options).toEqual(['', 'pq']);
      expect(exists('other-form-lots')).toBeFalse();
    });

    it('QA D3949: the panel never compares units itself (a lot refused by the server is kept off the list)', async () => {
      await openWithLots();
      component.orderUnit.set('comprimé');
      // Same words, but the server decided against it: the server's answer wins.
      component.stockLots.set([
        { ...lot('same', '2099-01-31', 30), unit: 'comprimé', unitFits: false },
      ]);
      fixture.detectChanges();
      expect(component.dispensableLots().map((l) => l.id)).toEqual([]);
      expect(component.otherFormLots()).toBe(1);
    });

    it('QA D3940: a substitute lot is never preselected, is labelled, and ticks the substitution', async () => {
      await render();
      pharmacySvc.listDispensableLots.and.returnValue(
        of({
          data: [
            {
              ...lot('tab', '2098-01-31', 100),
              inventoryItemId: 'inv-2',
              productName: 'Amoxicilline 500 mg comprimé',
              strength: '500 mg',
              productMatch: 'SUBSTITUTE',
            },
            {
              ...lot('cap', '2099-06-30', 200),
              productName: 'Amoxicilline 500 mg gélule',
              strength: '500 mg',
              productMatch: 'PRESCRIBED',
            },
          ],
        }) as never,
      );
      pharmacySvc.claimQueueRow.and.returnValue(
        of({ data: { ...myClaim, renewed: false } }) as never,
      );
      click('rx-dispense-rx-1');
      fixture.detectChanges();

      // The shorter-dated lot is the substitute: the prescribed product is preselected.
      expect(component.form.stockLotId).toBe('cap');
      expect(component.form.substitution).toBeFalsy();
      const host = fixture.nativeElement as HTMLElement;
      const options = Array.from(host.querySelectorAll<HTMLOptionElement>('#stockLot option'));
      expect(options.map((o) => o.value)).toEqual(['', 'cap', 'tab']);
      expect(options[1].textContent).toContain('Amoxicilline 500 mg gélule');
      expect(host.querySelector('#stockLot optgroup option')?.textContent).toContain(
        'Amoxicilline 500 mg comprimé',
      );
      expect(exists('lot-product')).toBeTrue();

      component.form.stockLotId = 'tab';
      component.onLotChange();
      fixture.detectChanges();
      expect(component.form.substitution).toBeTrue();
      expect(exists('lot-substitute')).toBeTrue();
      component.verifyAttested.set(true);
      expect(component.dispenseBlockReason(false)).toContain('SUBMIT_GUARD.SUBSTITUTION_REASON');
      component.form.substitutionReason = 'Gélules en rupture';
      expect(component.dispenseBlockReason(false) ?? '').not.toContain(
        'SUBMIT_GUARD.SUBSTITUTION_REASON',
      );

      // Back to the prescribed product: the box the lot ticked is unticked.
      component.form.stockLotId = 'cap';
      component.onLotChange();
      expect(component.form.substitution).toBeFalse();
    });

    it('review of #1747: a claim answered after another row was chosen opens nothing and lets its claim go', async () => {
      await render();
      const claimA = new Subject<unknown>();
      pharmacySvc.claimQueueRow.and.callFake(
        (id: string) =>
          (id === 'rx-a' ? claimA : of({ data: { ...myClaim, renewed: false } })) as never,
      );
      component.selectPrescription(row({ id: 'rx-a' }) as never);
      component.selectPrescription(row({ id: 'rx-b' }) as never);
      expect(component.selectedPrescription?.id).toBe('rx-b');
      pharmacySvc.releaseQueueRow.calls.reset();

      claimA.next({ data: { ...myClaim, renewed: false } });

      expect(component.selectedPrescription?.id).toBe('rx-b');
      expect(component.formClaimedRowId()).toBe('rx-b');
      expect(pharmacySvc.releaseQueueRow).toHaveBeenCalledOnceWith('rx-a');
    });

    it("review of #1750 (F6): A's claim answered after colleague-held B was chosen is let go; only B's confirmation shows", async () => {
      await render();
      const claimA = new Subject<unknown>();
      pharmacySvc.claimQueueRow.and.returnValue(claimA as never);
      component.selectPrescription(row({ id: 'rx-a' }) as never);
      component.selectPrescription(
        row({ id: 'rx-b', claim: { ...colleagueClaim, prescriptionId: 'rx-b' } }) as never,
      );
      pharmacySvc.releaseQueueRow.calls.reset();

      claimA.next({ data: { ...myClaim, renewed: false } });

      expect(component.showForm()).toBeFalse();
      expect(component.claimAction()?.rx.id).toBe('rx-b');
      expect(pharmacySvc.releaseQueueRow).toHaveBeenCalledOnceWith('rx-a');
    });

    it('review of #1750 (F6): a second click on A while its claim is pending keeps that claim', async () => {
      await render();
      const claimA = new Subject<unknown>();
      pharmacySvc.claimQueueRow.and.returnValue(claimA as never);
      component.selectPrescription(row({ id: 'rx-a' }) as never);
      component.selectPrescription(row({ id: 'rx-a' }) as never);

      claimA.next({ data: { ...myClaim, renewed: false } });

      expect(pharmacySvc.claimQueueRow).toHaveBeenCalledTimes(1);
      expect(component.showForm()).toBeTrue();
      expect(component.formClaimedRowId()).toBe('rx-a');
    });

    describe('review of #1750 (M1): A, B, then A again: the claim follows the latest selection', () => {
      const claimed = (renewed: boolean) => ({ data: { ...myClaim, renewed } });
      function chooseAThenBThenA() {
        const a1 = new Subject<unknown>();
        const b = new Subject<unknown>();
        const a2 = new Subject<unknown>();
        pharmacySvc.claimQueueRow.and.returnValues(a1 as never, b as never, a2 as never);
        component.selectPrescription(row({ id: 'rx-a' }) as never);
        component.selectPrescription(row({ id: 'rx-b' }) as never);
        component.selectPrescription(row({ id: 'rx-a' }) as never);
        pharmacySvc.releaseQueueRow.calls.reset();
        return { a1, b, a2 };
      }
      const releasesOf = (id: string) =>
        pharmacySvc.releaseQueueRow.calls.allArgs().filter((args) => args[0] === id).length;

      it("the first A's answer first: the second A inherits its claim; closing releases it once", async () => {
        await render();
        const { a1, b, a2 } = chooseAThenBThenA();

        a1.next(claimed(false));
        b.next(claimed(false));
        a2.next(claimed(true));

        expect(component.showForm()).toBeTrue();
        expect(component.selectedPrescription?.id).toBe('rx-a');
        expect(component.formClaimedRowId()).toBe('rx-a');
        expect(releasesOf('rx-a')).toBe(0);
        expect(releasesOf('rx-b')).toBe(1);
        component.closeForm();
        expect(releasesOf('rx-a')).toBe(1);
      });

      it("the second A's renewed answer first: the first A's answer hands its claim to the open form", async () => {
        await render();
        const { a1, a2 } = chooseAThenBThenA();

        a2.next(claimed(true));
        expect(component.showForm()).toBeTrue();
        a1.next(claimed(false));

        expect(component.formClaimedRowId()).toBe('rx-a');
        expect(releasesOf('rx-a')).toBe(0);
        component.closeForm();
        expect(releasesOf('rx-a')).toBe(1);
      });

      it('a claim the pharmacist already held before is never released', async () => {
        await render();
        const { a1, a2 } = chooseAThenBThenA();

        a1.next(claimed(true));
        a2.next(claimed(true));
        component.closeForm();

        expect(releasesOf('rx-a')).toBe(0);
      });

      it("follow-up to #1750 (S1750-3): C chosen before the second A answers: A's inherited claim is released once", async () => {
        await render();
        const { a1, a2 } = chooseAThenBThenA();
        const c = new Subject<unknown>();
        pharmacySvc.claimQueueRow.and.returnValue(c as never);
        a1.next(claimed(false));
        component.selectPrescription(row({ id: 'rx-c' }) as never);

        a2.next(claimed(true));

        expect(releasesOf('rx-a')).toBe(1);
        c.next(claimed(false));
        expect(component.selectedPrescription?.id).toBe('rx-c');
        expect(releasesOf('rx-a')).toBe(1);
      });

      for (const [how, settle] of [
        ['renewed', (a2: Subject<unknown>) => a2.next(claimed(true))],
        ['failed', (a2: Subject<unknown>) => a2.error({ status: 500 })],
      ] as [string, (a2: Subject<unknown>) => void][]) {
        it(`review of #1754: A, B, A, then B again: each inherited claim is settled by its own request (second A ${how})`, async () => {
          await render();
          const { a1, b, a2 } = chooseAThenBThenA();
          const b2 = new Subject<unknown>();
          pharmacySvc.claimQueueRow.and.returnValue(b2 as never);
          a1.next(claimed(false));
          component.selectPrescription(row({ id: 'rx-b' }) as never);
          b.next(claimed(false));

          settle(a2);

          expect(releasesOf('rx-a')).toBe(1);
          expect(releasesOf('rx-b')).toBe(0);
          b2.next(claimed(true));
          expect(component.selectedPrescription?.id).toBe('rx-b');
          expect(component.formClaimedRowId()).toBe('rx-b');
          expect(releasesOf('rx-b')).toBe(0);
          component.closeForm();
          expect(releasesOf('rx-b')).toBe(1);
        });
      }

      it("follow-up to #1750 (S1750-3): C chosen, then the second A fails: A's inherited claim is released once", async () => {
        await render();
        const { a1, a2 } = chooseAThenBThenA();
        pharmacySvc.claimQueueRow.and.returnValue(new Subject<unknown>() as never);
        a1.next(claimed(false));
        component.selectPrescription(row({ id: 'rx-c' }) as never);

        a2.error({ status: 500 });

        expect(releasesOf('rx-a')).toBe(1);
        expect(component.showForm()).toBeFalse();
      });

      it('S1750-11: the second A fails (500): the form opened anyway keeps the inherited claim until it closes', async () => {
        await render();
        const { a1, a2 } = chooseAThenBThenA();
        a1.next(claimed(false));

        a2.error({ status: 500 });

        expect(component.showForm()).toBeTrue();
        expect(component.selectedPrescription?.id).toBe('rx-a');
        expect(component.formClaimedRowId()).toBe('rx-a');
        expect(releasesOf('rx-a')).toBe(0);
        component.closeForm();
        expect(releasesOf('rx-a')).toBe(1);
      });

      it('S1750-11: the second A is refused (409): no form opens and the inherited claim is let go', async () => {
        await render();
        const { a1, a2 } = chooseAThenBThenA();
        a1.next(claimed(false));

        a2.error({ status: 409, error: { status: 409, message: 'gone' } });

        expect(component.showForm()).toBeFalse();
        expect(releasesOf('rx-a')).toBe(1);
      });

      for (const [how, settle] of [
        ['renewed', (a3: Subject<unknown>) => a3.next(claimed(true))],
        ['failed', (a3: Subject<unknown>) => a3.error({ status: 500 })],
      ] as [string, (a3: Subject<unknown>) => void][]) {
        it(`S1750-13: a third A answering first (${how}) takes the claim the second A inherited; closing releases it once`, async () => {
          await render();
          const { a1, a2 } = chooseAThenBThenA();
          const a3 = new Subject<unknown>();
          pharmacySvc.claimQueueRow.and.returnValues(new Subject<unknown>() as never, a3 as never);
          a1.next(claimed(false));
          component.selectPrescription(row({ id: 'rx-b' }) as never);
          component.selectPrescription(row({ id: 'rx-a' }) as never);

          settle(a3);

          expect(component.selectedPrescription?.id).toBe('rx-a');
          expect(component.formClaimedRowId()).toBe('rx-a');
          component.closeForm();
          expect(releasesOf('rx-a')).toBe(1);
          a2.next(claimed(true));
          expect(releasesOf('rx-a')).toBe(1);
        });
      }
    });

    describe('S1750-12: a claim answer reaching a page already left', () => {
      const claimed = (renewed: boolean) => ({ data: { ...myClaim, renewed } });

      /** A is being claimed on the first page; the user leaves it and opens the page again. */
      async function leaveWhileClaimingA() {
        await render();
        const late = new Subject<unknown>();
        pharmacySvc.claimQueueRow.and.returnValue(late as never);
        component.selectPrescription(row({ id: 'rx-a' }) as never);
        fixture.destroy();
        fixture = TestBed.createComponent(DispensingComponent);
        component = fixture.componentInstance;
        fixture.detectChanges();
        pharmacySvc.releaseQueueRow.calls.reset();
        return late;
      }

      it('goes to the form the new page opened on that row, and is released when it closes', async () => {
        const late = await leaveWhileClaimingA();
        pharmacySvc.claimQueueRow.and.returnValue(of(claimed(true)) as never);
        component.selectPrescription(row({ id: 'rx-a' }) as never);

        late.next(claimed(false));

        expect(pharmacySvc.releaseQueueRow).not.toHaveBeenCalled();
        expect(component.formClaimedRowId()).toBe('rx-a');
        component.closeForm();
        expect(pharmacySvc.releaseQueueRow).toHaveBeenCalledOnceWith('rx-a');
      });

      it('goes to the request the new page has on its way for that row', async () => {
        const late = await leaveWhileClaimingA();
        const again = new Subject<unknown>();
        pharmacySvc.claimQueueRow.and.returnValue(again as never);
        component.selectPrescription(row({ id: 'rx-a' }) as never);

        late.next(claimed(false));
        again.next(claimed(true));

        expect(pharmacySvc.releaseQueueRow).not.toHaveBeenCalled();
        expect(component.formClaimedRowId()).toBe('rx-a');
      });

      it('leaves alone the claim the new page took with its Claim button', async () => {
        const late = await leaveWhileClaimingA();
        pharmacySvc.claimQueueRow.and.returnValue(of(claimed(true)) as never);
        component.claimRow(row({ id: 'rx-a' }) as never);

        late.next(claimed(false));

        expect(pharmacySvc.releaseQueueRow).not.toHaveBeenCalled();
      });

      it('is released when the new page works on another row', async () => {
        const late = await leaveWhileClaimingA();
        pharmacySvc.claimQueueRow.and.returnValue(of(claimed(false)) as never);
        component.selectPrescription(row({ id: 'rx-b' }) as never);

        late.next(claimed(false));

        expect(pharmacySvc.releaseQueueRow).toHaveBeenCalledOnceWith('rx-a');
        expect(component.formClaimedRowId()).toBe('rx-b');
      });

      it('is released when the new page was left too', async () => {
        const late = await leaveWhileClaimingA();
        fixture.destroy();

        late.next(claimed(false));

        expect(pharmacySvc.releaseQueueRow).toHaveBeenCalledOnceWith('rx-a');
      });
    });

    it('S1750-12: a late dispense answer never releases a claim taken with the Claim button', async () => {
      await render();
      const late = new Subject<unknown>();
      pharmacySvc.claimQueueRow.and.returnValue(late as never);
      component.selectPrescription(row({ id: 'rx-a' }) as never);
      pharmacySvc.claimQueueRow.and.returnValue(
        of({ data: { ...myClaim, renewed: false } }) as never,
      );
      component.selectPrescription(row({ id: 'rx-b' }) as never);
      component.claimRow(row({ id: 'rx-a' }) as never);
      pharmacySvc.releaseQueueRow.calls.reset();

      late.next({ data: { ...myClaim, renewed: false } });

      expect(pharmacySvc.releaseQueueRow).not.toHaveBeenCalled();
    });

    describe('review of #1757: a claim kept by choice', () => {
      const answer = (renewed: boolean) => ({ data: { ...myClaim, renewed } });

      for (const claimFirst of [true, false]) {
        it(`made while a dispense request is on its way outlives the form (claim answers ${claimFirst ? 'first' : 'last'})`, async () => {
          await render();
          const dispense = new Subject<unknown>();
          const claim = new Subject<unknown>();
          pharmacySvc.claimQueueRow.and.returnValues(dispense as never, claim as never);
          component.selectPrescription(row({ id: 'rx-a' }) as never);
          component.claimRow(row({ id: 'rx-a' }) as never);
          pharmacySvc.releaseQueueRow.calls.reset();

          if (claimFirst) claim.next(answer(true));
          dispense.next(answer(false));
          if (!claimFirst) claim.next(answer(true));

          expect(component.showForm()).toBeTrue();
          component.closeForm();
          expect(pharmacySvc.releaseQueueRow).not.toHaveBeenCalled();
        });
      }

      for (const formOpen of [true, false]) {
        it(`whose request fails gives the dispense claim back (${formOpen ? 'to the open form' : 'released, no form open'})`, async () => {
          await render();
          const dispense = new Subject<unknown>();
          const claim = new Subject<unknown>();
          pharmacySvc.claimQueueRow.and.returnValues(dispense as never, claim as never);
          component.selectPrescription(row({ id: 'rx-a' }) as never);
          component.claimRow(row({ id: 'rx-a' }) as never);
          pharmacySvc.releaseQueueRow.calls.reset();
          dispense.next(answer(false));
          if (!formOpen) component.closeForm();
          expect(pharmacySvc.releaseQueueRow).not.toHaveBeenCalled();

          claim.error({ status: 500 });

          if (formOpen) {
            expect(component.formClaimedRowId()).toBe('rx-a');
            component.closeForm();
          }
          expect(pharmacySvc.releaseQueueRow).toHaveBeenCalledOnceWith('rx-a');
        });
      }

      it('that lapsed on the server no longer protects an abandoned dispense claim', async () => {
        await render();
        pharmacySvc.claimQueueRow.and.returnValue(of(answer(false)) as never);
        component.claimRow(row({ id: 'rx-a' }) as never);
        const late = new Subject<unknown>();
        pharmacySvc.claimQueueRow.and.returnValue(late as never);
        component.selectPrescription(row({ id: 'rx-a' }) as never);
        pharmacySvc.claimQueueRow.and.returnValue(of(answer(false)) as never);
        component.selectPrescription(row({ id: 'rx-b' }) as never);
        pharmacySvc.releaseQueueRow.calls.reset();

        late.next(answer(false));

        expect(pharmacySvc.releaseQueueRow).toHaveBeenCalledOnceWith('rx-a');
      });
    });

    it("follow-up to #1750 (S1750-5): A, colleague's B dismissed, A again: a new choice that keeps A's claim", async () => {
      await render();
      const a1 = new Subject<unknown>();
      const a2 = new Subject<unknown>();
      pharmacySvc.claimQueueRow.and.returnValues(a1 as never, a2 as never);
      component.selectPrescription(row({ id: 'rx-a' }) as never);
      component.selectPrescription(
        row({ id: 'rx-b', claim: { ...colleagueClaim, prescriptionId: 'rx-b' } }) as never,
      );
      component.cancelClaimAction();
      component.selectPrescription(row({ id: 'rx-a' }) as never);
      expect(pharmacySvc.claimQueueRow).toHaveBeenCalledTimes(2);
      pharmacySvc.releaseQueueRow.calls.reset();

      a1.next({ data: { ...myClaim, renewed: false } });
      a2.next({ data: { ...myClaim, renewed: true } });

      expect(component.showForm()).toBeTrue();
      expect(component.selectedPrescription?.id).toBe('rx-a');
      expect(component.formClaimedRowId()).toBe('rx-a');
      expect(pharmacySvc.releaseQueueRow).not.toHaveBeenCalled();
    });

    describe('review of #1750 (M2): a dialog opened over the queue cancels a pending dispense selection', () => {
      const prepared = row({
        id: 'rx-p',
        readyForCollection: {
          dispenseId: 'd-p',
          readyAt: '2026-10-06T09:00:00',
          quantity: 30,
          unit: 'tablets',
        },
      });
      const held = row({ id: 'rx-c', claim: { ...colleagueClaim, prescriptionId: 'rx-c' } });
      const cases: [string, () => void, () => void][] = [
        [
          'hand-over',
          () => component.openHandOver(prepared as never),
          () => expect(component.readyAction()?.kind).toBe('handOver'),
        ],
        [
          'cancel',
          () => component.openCancelReady(prepared as never),
          () => expect(component.readyAction()?.kind).toBe('cancel'),
        ],
        [
          'take-over',
          () => component.requestTakeOver(held as never),
          () => expect(component.claimAction()?.purpose).toBe('takeOver'),
        ],
        [
          'route confirmation',
          () => component.routeFromQueue(held as never),
          () => expect(component.claimAction()?.purpose).toBe('route'),
        ],
      ];
      for (const [name, open, stillOpen] of cases) {
        it(`${name}: A's late claim is released and only the dialog stays`, async () => {
          await render();
          const claimA = new Subject<unknown>();
          pharmacySvc.claimQueueRow.and.returnValue(claimA as never);
          component.selectPrescription(row({ id: 'rx-a' }) as never);
          open();
          pharmacySvc.releaseQueueRow.calls.reset();

          claimA.next({ data: { ...myClaim, renewed: false } });

          expect(component.showForm()).toBeFalse();
          expect(pharmacySvc.releaseQueueRow).toHaveBeenCalledOnceWith('rx-a');
          stillOpen();
        });
      }
    });

    it('review of #1747: a take-over answered after its confirm was dismissed opens nothing and lets its claim go', async () => {
      await render();
      const answer = new Subject<unknown>();
      pharmacySvc.takeOverQueueRow.and.returnValue(answer as never);
      component.claimAction.set({ rx: row({ id: 'rx-a' }) as never, purpose: 'dispense' });
      component.confirmTakeOver();
      component.cancelClaimAction();
      pharmacySvc.releaseQueueRow.calls.reset();

      answer.next({ data: { ...myClaim, renewed: false } });

      expect(component.showForm()).toBeFalse();
      expect(pharmacySvc.releaseQueueRow).toHaveBeenCalledOnceWith('rx-a');
    });

    it('follow-up to #1750 (S1750-4): a dismissed take-over answering after the same row was reopened leaves its claim to the form', async () => {
      await render();
      const answer = new Subject<unknown>();
      pharmacySvc.takeOverQueueRow.and.returnValue(answer as never);
      component.claimAction.set({ rx: row({ id: 'rx-a' }) as never, purpose: 'dispense' });
      component.confirmTakeOver();
      component.cancelClaimAction();
      // The server completed the take-over: the refreshed queue shows A as the pharmacist's own, and
      // choosing it again renews that claim and opens its form.
      pharmacySvc.claimQueueRow.and.returnValue(
        of({ data: { ...myClaim, renewed: true } }) as never,
      );
      component.selectPrescription(row({ id: 'rx-a' }) as never);
      expect(component.showForm()).toBeTrue();
      pharmacySvc.releaseQueueRow.calls.reset();

      answer.next({ data: { ...myClaim, renewed: false } });

      expect(pharmacySvc.releaseQueueRow).not.toHaveBeenCalled();
      expect(component.formClaimedRowId()).toBe('rx-a');
      component.closeForm();
      expect(pharmacySvc.releaseQueueRow).toHaveBeenCalledOnceWith('rx-a');
    });

    it('review of #1754: a dismissed take-over answering after the reopened row was left releases its claim once', async () => {
      await render();
      const answer = new Subject<unknown>();
      pharmacySvc.takeOverQueueRow.and.returnValue(answer as never);
      component.claimAction.set({ rx: row({ id: 'rx-a' }) as never, purpose: 'dispense' });
      component.confirmTakeOver();
      component.cancelClaimAction();
      // The same row reopened: the claim comes back renewed, so the form does not own it.
      pharmacySvc.claimQueueRow.and.returnValue(
        of({ data: { ...myClaim, renewed: true } }) as never,
      );
      component.selectPrescription(row({ id: 'rx-a' }) as never);
      expect(component.showForm()).toBeTrue();
      pharmacySvc.releaseQueueRow.calls.reset();

      fixture.destroy();
      answer.next({ data: { ...myClaim, renewed: false } });

      expect(pharmacySvc.releaseQueueRow).toHaveBeenCalledOnceWith('rx-a');
    });

    it('review of #1754: an inherited claim settled after the page was left is released once', async () => {
      await render();
      const a1 = new Subject<unknown>();
      const b = new Subject<unknown>();
      const a2 = new Subject<unknown>();
      pharmacySvc.claimQueueRow.and.returnValues(a1 as never, b as never, a2 as never);
      component.selectPrescription(row({ id: 'rx-a' }) as never);
      component.selectPrescription(row({ id: 'rx-b' }) as never);
      component.selectPrescription(row({ id: 'rx-a' }) as never);
      a1.next({ data: { ...myClaim, renewed: false } });
      pharmacySvc.releaseQueueRow.calls.reset();

      fixture.destroy();
      a2.next({ data: { ...myClaim, renewed: true } });

      expect(pharmacySvc.releaseQueueRow).toHaveBeenCalledOnceWith('rx-a');
    });

    it("review of #1747: a split fill recorded after another order's form opened names its order and leaves that form", async () => {
      await openWithLots();
      component.form.quantityDispensed = 130;
      component.form.quantityRequested = 130;
      fixture.detectChanges();
      const first = new Subject<unknown>();
      let call = 0;
      pharmacySvc.createDispense.and.callFake(
        () => (call++ === 0 ? first : of({ data: {} })) as never,
      );
      component.verifyAttested.set(true);
      component.submitDispense();
      (component as unknown as { openForm(rx: unknown): void }).openForm(
        row({ id: 'rx-other', medicationName: 'Paracétamol' }),
      );

      first.next({ data: {} });
      first.complete();
      await new Promise((resolve) => setTimeout(resolve, 0));

      expect(component.showForm()).toBeTrue();
      expect(component.selectedPrescription?.id).toBe('rx-other');
      expect(toast.success).toHaveBeenCalledWith('PHARMACY.ANSWER_FOR_ORDER');
    });

    it('review of #1750 (F5): once the identity ends during a split fill, no further part is sent and nothing is said', async () => {
      await openWithLots();
      component.form.quantityDispensed = 130;
      component.form.quantityRequested = 130;
      fixture.detectChanges();
      const first = new Subject<unknown>();
      pharmacySvc.createDispense.and.returnValue(first as never);
      component.verifyAttested.set(true);
      component.submitDispense();
      expect(pharmacySvc.createDispense).toHaveBeenCalledTimes(1);

      claimIdentityEnded.next();
      first.next({ data: {} });
      first.complete();
      await new Promise((resolve) => setTimeout(resolve, 0));

      expect(pharmacySvc.createDispense).toHaveBeenCalledTimes(1);
      expect(toast.success).not.toHaveBeenCalled();
      expect(toast.error).not.toHaveBeenCalled();
      expect(component.saving()).toBeFalse();
    });

    it('review of #1750: a split part in flight, the page left, then the identity ended: no message and no further part', async () => {
      await openWithLots();
      component.form.quantityDispensed = 130;
      component.form.quantityRequested = 130;
      fixture.detectChanges();
      const first = new Subject<unknown>();
      pharmacySvc.createDispense.and.returnValue(first as never);
      component.verifyAttested.set(true);
      component.submitDispense();
      expect(pharmacySvc.createDispense).toHaveBeenCalledTimes(1);

      fixture.destroy();
      claimIdentityEnded.next();
      await new Promise((resolve) => setTimeout(resolve, 0));

      expect(pharmacySvc.createDispense).toHaveBeenCalledTimes(1);
      expect(toast.success).not.toHaveBeenCalled();
      expect(toast.error).not.toHaveBeenCalled();
    });

    it('review of #1750: an identity change frees the take-over button a dropped take-over held', async () => {
      await render();
      pharmacySvc.takeOverQueueRow.and.returnValue(new Subject<unknown>() as never);
      component.claimAction.set({ rx: row({ id: 'rx-a' }) as never, purpose: 'dispense' });
      component.confirmTakeOver();
      expect(component.claimSaving()).toBeTrue();

      claimIdentityEnded.next();

      expect(component.claimSaving()).toBeFalse();
    });

    it('pre-selects the shortest-dated lot that covers the fill', async () => {
      await openWithLots();

      expect(component.form.stockLotId).toBe('court');
      expect(component.earlierLot()).toBeUndefined();
      expect(exists('fefo-warning')).toBeFalse();
    });

    it('a later-dated lot needs a reason, which is sent with the fill', async () => {
      await openWithLots();
      component.form.stockLotId = 'long';
      component.onLotChange();
      component.verifyAttested.set(true);
      fixture.detectChanges();

      expect(exists('fefo-warning')).toBeTrue();
      expect(component.fefoReasonMissing()).toBeTrue();

      pharmacySvc.createDispense.and.returnValue(of({ data: {} }) as never);
      component.form.fefoOverrideReason = '  lot court réservé aux urgences ';
      expect(component.fefoReasonMissing()).toBeFalse();
      component.submitDispense();

      const body = pharmacySvc.createDispense.calls.mostRecent().args[0];
      expect(body.stockLotId).toBe('long');
      expect(body.fefoOverrideReason).toBe('lot court réservé aux urgences');
    });

    /**
     * QA D1029: 130 tablets with 100 left in the shorter lot. Round 16
     * pre-selected the later lot ("the one that covers the fill") and the whole
     * quantity left it with no reason. The shorter lot is now chosen, emptied
     * first, and the rest comes from the next lot: one fill per lot, in order.
     */
    it('QA D1029: a quantity above the shorter lot empties it first, then takes the rest from the next', async () => {
      await openWithLots();
      component.form.quantityDispensed = 130;
      component.form.quantityRequested = 130;
      fixture.detectChanges();

      expect(component.form.stockLotId).toBe('court');
      expect(component.earlierLot()).toBeUndefined();
      expect(component.fefoSplit().map((p) => [p.lot.id, p.quantity])).toEqual([
        ['court', 100],
        ['long', 30],
      ]);
      expect(exists('fefo-split')).toBeTrue();

      pharmacySvc.createDispense.and.returnValue(of({ data: {} }) as never);
      component.verifyAttested.set(true);
      component.submitDispense();
      // The parts are sent one after the other, each once the previous one is recorded.
      await new Promise((resolve) => setTimeout(resolve, 0));

      const bodies = pharmacySvc.createDispense.calls.allArgs().map((a) => a[0]);
      expect(bodies.map((b) => [b.stockLotId, b.quantityDispensed])).toEqual([
        ['court', 100],
        ['long', 30],
      ]);
      expect(bodies.every((b) => b.fefoOverrideReason === undefined)).toBeTrue();
    });

    it('QA D1029 (review of #978): an order that states no quantity is not split', async () => {
      await openWithLots();
      component.selectedPrescription = { ...component.selectedPrescription!, quantity: undefined };
      component.form.quantityDispensed = 130;
      expect(component.fefoSplit()).toEqual([]);
    });

    it('QA D1029: taking the later lot for a quantity the shorter one cannot cover still needs a reason', async () => {
      await openWithLots();
      component.form.quantityDispensed = 130;
      component.form.stockLotId = 'long';
      component.onLotChange();
      fixture.detectChanges();

      expect(component.earlierLot()?.id).toBe('court');
      expect(component.fefoReasonMissing()).toBeTrue();
      expect(component.fefoSplit()).toEqual([]);
    });
  });

  it('Dispense on a colleague’s row then Cancel keeps the open form and its claim', async () => {
    await render();
    twoRows();
    pharmacySvc.claimQueueRow.and.returnValue(
      of({ data: { ...myClaim, renewed: false } }) as never,
    );
    click('rx-dispense-rx-1');

    click('rx-dispense-rx-2');
    expect(exists('claim-take-over')).toBeTrue();
    click('claim-take-over-cancel');

    expect(pharmacySvc.releaseQueueRow).not.toHaveBeenCalled();
    expect(component.formClaimedRowId()).toBe('rx-1');
    expect(component.showForm()).toBeTrue();
    expect(component.selectedPrescription?.id).toBe('rx-1');
  });

  it('Dispense on a colleague’s row then Take over moves the form and only then releases the old claim', async () => {
    await render();
    twoRows();
    pharmacySvc.claimQueueRow.and.returnValue(
      of({ data: { ...myClaim, renewed: false } }) as never,
    );
    click('rx-dispense-rx-1');
    pharmacySvc.takeOverQueueRow.and.returnValue(
      of({ data: { ...myClaim, prescriptionId: 'rx-2', renewed: false } }) as never,
    );

    click('rx-dispense-rx-2');
    expect(pharmacySvc.releaseQueueRow).not.toHaveBeenCalled();
    click('claim-take-over-confirm');

    expect(pharmacySvc.releaseQueueRow).toHaveBeenCalledOnceWith('rx-1');
    expect(component.formClaimedRowId()).toBe('rx-2');
    expect(component.selectedPrescription?.id).toBe('rx-2');
  });

  // ── polling ──

  describe('polling', () => {
    afterEach(() => jasmine.clock().uninstall());

    async function renderWithClock(): Promise<void> {
      await render();
      jasmine.clock().install();
      // restart the timer under the mocked clock
      (component as unknown as { stopQueuePolling(): void }).stopQueuePolling();
      (component as unknown as { startQueuePolling(): void }).startQueuePolling();
    }

    it('reloads the queue every minute while the tab is visible', async () => {
      await renderWithClock();
      const before = pharmacySvc.getDispenseWorkQueue.calls.count();
      jasmine.clock().tick(60_000);
      expect(pharmacySvc.getDispenseWorkQueue.calls.count()).toBe(before + 1);
    });

    it('does not poll while the tab is hidden, and reloads when it becomes visible', async () => {
      await renderWithClock();
      const visibility = spyOnProperty(document, 'visibilityState', 'get').and.returnValue(
        'hidden',
      );
      const before = pharmacySvc.getDispenseWorkQueue.calls.count();
      jasmine.clock().tick(60_000);
      expect(pharmacySvc.getDispenseWorkQueue.calls.count()).toBe(before);

      visibility.and.returnValue('visible');
      document.dispatchEvent(new Event('visibilitychange'));
      expect(pharmacySvc.getDispenseWorkQueue.calls.count()).toBe(before + 1);
    });

    it('pauses while the form, a take-over confirm or a hand-over dialog is open', async () => {
      await renderWithClock();
      const before = pharmacySvc.getDispenseWorkQueue.calls.count();

      component.showForm.set(true);
      jasmine.clock().tick(60_000);
      component.showForm.set(false);
      component.claimAction.set({ rx: row() as never, purpose: 'takeOver' });
      jasmine.clock().tick(60_000);
      component.claimAction.set(null);
      component.readyAction.set({ kind: 'handOver', rx: row() as never });
      jasmine.clock().tick(60_000);

      expect(pharmacySvc.getDispenseWorkQueue.calls.count()).toBe(before);
    });

    it('stops when the page is left', async () => {
      await renderWithClock();
      fixture.destroy();
      const before = pharmacySvc.getDispenseWorkQueue.calls.count();
      jasmine.clock().tick(180_000);
      document.dispatchEvent(new Event('visibilitychange'));
      expect(pharmacySvc.getDispenseWorkQueue.calls.count()).toBe(before);
    });
  });

  it('names the queue and recent dispense scroll regions by their section headings', async () => {
    await render();
    component.recentDispenses.set([
      { id: 'dispense-fixture', medicationName: 'Fixture drug', status: 'COMPLETED' },
    ] as never);
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    const regions = Array.from(el.querySelectorAll('.table-responsive[role="region"]'));
    expect(regions.length).toBe(2);
    const labels = regions.map((region) => region.getAttribute('aria-labelledby'));
    expect(labels).toEqual(['dispensing-queue-title', 'recent-dispenses-title']);
    for (const id of labels) expect(el.querySelector('#' + id)?.textContent?.trim()).toBeTruthy();
  });
});
