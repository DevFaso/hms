import { ComponentFixture, TestBed } from '@angular/core/testing';
import { typeKeys } from '../shared/forms/number-entry.testing';
import { Observable, of, throwError } from 'rxjs';
import { PharmacyCheckoutComponent } from './pharmacy-checkout';
import { PharmacyService } from '../services/pharmacy.service';
import { AuthService } from '../auth/auth.service';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { ToastService } from '../core/toast.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

type DispenseResult =
  ReturnType<PharmacyService['getDispense']> extends Observable<infer T> ? T : never;

describe('PharmacyCheckoutComponent (QA D264)', () => {
  let svc: jasmine.SpyObj<PharmacyService>;
  let fixture: ComponentFixture<PharmacyCheckoutComponent>;

  function create(
    chargeAmount: number | null,
    paid: boolean | null = false,
  ): PharmacyCheckoutComponent {
    svc = jasmine.createSpyObj<PharmacyService>('PharmacyService', [
      'getDispense',
      'createPayment',
      'listStores',
      'listDispensesByPharmacy',
      'listPaymentsByPharmacy',
    ]);
    // QA D4186: the receipt history loads with the pharmacy.
    svc.listPaymentsByPharmacy.and.returnValue(
      of({ data: { content: [], totalPages: 0 } }) as never,
    );
    svc.listStores.and.returnValue(of({ content: [{ id: 'ph-1', name: 'Main' }] }) as never);
    svc.listDispensesByPharmacy.and.returnValue(
      of({
        data: {
          content: [
            { id: 'd-1', status: 'COMPLETED', medicationName: 'Paracétamol' },
            { id: 'd-2', status: 'CANCELLED', medicationName: 'Paracétamol' },
            // QA D843: dispense e9a33ec4 was paid 3 600 F CFA cash and still listed.
            {
              id: 'e9a33ec4',
              status: 'COMPLETED',
              medicationName: 'Artéméther-Luméfantrine',
              paid: true,
            },
          ],
        },
      }) as never,
    );
    svc.getDispense.and.returnValue(
      of({
        data: { id: 'd-1', patientId: 'p-1', quantityDispensed: 9, chargeAmount, paid },
      } as unknown as DispenseResult),
    );
    TestBed.configureTestingModule({
      imports: [PharmacyCheckoutComponent, TranslateTestingModule.forRoot()],
      providers: [
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        { provide: PharmacyService, useValue: svc },
        { provide: AuthService, useValue: { getHospitalId: () => 'h-1', getUserId: () => 'u-1' } },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error']),
        },
      ],
    });
    fixture = TestBed.createComponent(PharmacyCheckoutComponent);
    const c = fixture.componentInstance;
    c.ngOnInit();
    c.pickDispense('d-1');
    return c;
  }

  it('review of #1822: a pharmacy directory that could not be read is not « nothing to collect »; « Réessayer » reads it again', () => {
    create(3600);
    svc.listStores.and.returnValue(throwError(() => ({ status: 504 })) as never);
    svc.listDispensesByPharmacy.calls.reset();
    const failing = TestBed.createComponent(PharmacyCheckoutComponent);
    failing.detectChanges();
    const el = failing.nativeElement as HTMLElement;
    const shown = (id: string) => el.querySelector(`[data-testid="${id}"]`);
    expect(svc.listDispensesByPharmacy).not.toHaveBeenCalled();
    expect(shown('checkout-pharmacies-load-failed')).not.toBeNull();
    expect(shown('dispenses-empty')).toBeNull();

    svc.listStores.and.returnValue(of({ content: [{ id: 'ph-1', name: 'Main' }] }) as never);
    svc.listDispensesByPharmacy.and.returnValue(of({ data: { content: [] } }) as never);
    shown('checkout-pharmacies-load-failed')!.querySelector('button')!.click();
    failing.detectChanges();
    expect(shown('checkout-pharmacies-load-failed')).toBeNull();
    expect(svc.listDispensesByPharmacy).toHaveBeenCalled();
    // Now the lookup answered, and with nothing: the till may say so.
    expect(shown('dispenses-empty')).not.toBeNull();
  });

  it('QA r117: fills that could not be read are not « nothing to collect »; « Réessayer » reads them again', () => {
    const c = create(3600);
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    const shown = (id: string) => el.querySelector(`[data-testid="${id}"]`);
    expect(shown('dispenses-load-failed')).toBeNull();

    svc.listDispensesByPharmacy.and.returnValue(throwError(() => ({ status: 504 })) as never);
    c.loadDispenses();
    fixture.detectChanges();
    expect(c.dispenses()).toEqual([]);
    expect(shown('dispenses-load-failed')).not.toBeNull();
    expect(shown('dispenses-empty')).toBeNull();

    svc.listDispensesByPharmacy.and.returnValue(of({ data: { content: [] } }) as never);
    shown('dispenses-load-failed')!.querySelector('button')!.click();
    fixture.detectChanges();
    expect(shown('dispenses-load-failed')).toBeNull();
    expect(shown('dispenses-empty')).not.toBeNull();
  });

  it('refuses payment when the hospital denies money writes', () => {
    const c = create(3600, false);
    spyOn(TestBed.inject(ActingCapabilitiesService), 'canWrite').and.returnValue(false);
    fixture.detectChanges();
    // The page's own start clears the selection: pick the fill again, as the reader does.
    c.pickDispense('d-1');
    fixture.detectChanges();
    c.submit();
    expect(svc.createPayment).not.toHaveBeenCalled();
    expect(c.dispense()).not.toBeNull();
    expect(fixture.nativeElement.querySelector('#amount')).toBeNull();
    // r96 (R96-N7): one sentence says why the payment is not offered.
    expect(fixture.nativeElement.querySelector('[data-testid="read-only-notice"]')).not.toBeNull();
  });

  it('r96: a cashier with the money capability sees the payment form and no read-only sentence', () => {
    const c = create(3600, false);
    fixture.detectChanges();
    c.pickDispense('d-1');
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('#amount')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('[data-testid="read-only-notice"]')).toBeNull();
  });

  it('PR 11 (QA D2430): every press for one dispense carries the same key', () => {
    const c = create(3600, false);
    svc.createPayment.and.returnValue(of({ data: { id: 'pay-1' } }) as never);
    c.submit();
    const first = svc.createPayment.calls.mostRecent().args[0].clientRequestId;
    expect(first).toEqual(jasmine.any(String));
    c.loadDispense(); // the same dispense loaded again keeps its key
    c.submit();
    expect(svc.createPayment.calls.mostRecent().args[0].clientRequestId).toBe(first);
  });

  it('QA R110-02: a priced fill shows its amount as text; nothing can be typed over the amount due', () => {
    const c = create(3600, false);
    fixture.detectChanges();
    c.pickDispense('d-1');
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    const amount = host.querySelector('#amount') as HTMLElement;
    expect(amount.tagName).toBe('OUTPUT');
    expect(amount.getAttribute('aria-labelledby')).toBe('amount-label');
    expect(host.querySelector('#amount-label')?.textContent?.trim()).toBe(
      'PHARMACY_CHECKOUT.AMOUNT_XOF',
    );
    expect(host.querySelector('input[type="number"]')).toBeNull();
    expect(c.hasCharge()).toBeTrue();
  });

  it('QA R110-02: an unpriced fill\'s amount typed "1" then "e" stays refused; nothing is recorded', async () => {
    const c = create(null, false);
    fixture.detectChanges();
    c.pickDispense('d-1');
    fixture.detectChanges();
    await fixture.whenStable();
    const host = fixture.nativeElement as HTMLElement;
    document.body.appendChild(host);
    try {
      const amount = host.querySelector<HTMLInputElement>('#amount')!;
      typeKeys(amount, ['1', 'e'], () => fixture.detectChanges());
      expect(amount.validity.badInput).toBeTrue();
      svc.createPayment.and.returnValue(of({ data: { id: 'pay-1' } }) as never);
      c.submit();
      fixture.detectChanges();
      expect(svc.createPayment).not.toHaveBeenCalled();
      expect(amount.validity.badInput).toBeTrue();
      expect(c.amount).toBeNull();
      expect(host.querySelector('#amount-invalid-msg')?.textContent).toBe('COMMON.NUMBER_INVALID');
    } finally {
      host.remove();
    }
  });

  it('#1728 review: a refused unpriced amount leaves no "not a number" message beside a priced fill', async () => {
    const c = create(null, false);
    fixture.detectChanges();
    c.pickDispense('d-1');
    fixture.detectChanges();
    await fixture.whenStable();
    const host = fixture.nativeElement as HTMLElement;
    document.body.appendChild(host);
    try {
      const amount = host.querySelector<HTMLInputElement>('#amount')!;
      typeKeys(amount, ['1', 'e'], () => fixture.detectChanges());
      amount.dispatchEvent(new FocusEvent('focusout'));
      c.submit();
      fixture.detectChanges();
      const row = amount.closest('.form-row')!;
      expect(row.querySelector('#amount-invalid-msg')?.textContent).toBe('COMMON.NUMBER_INVALID');

      // The same fill loaded again, priced now: the payment row stays, the typed field goes.
      svc.getDispense.and.returnValue(
        of({
          data: { id: 'd-1', patientId: 'p-1', quantityDispensed: 9, chargeAmount: 3600 },
        } as unknown as DispenseResult),
      );
      c.loadDispense();
      fixture.detectChanges();

      expect(host.contains(row)).toBeTrue();
      expect(host.querySelector('#amount')?.tagName).toBe('OUTPUT');
      expect(host.querySelector('#amount-invalid-msg')).toBeNull();
      expect(host.querySelector('[data-refusal="number-invalid"]')).toBeNull();
      expect(host.textContent).not.toContain('COMMON.NUMBER_INVALID');
    } finally {
      host.remove();
    }
  });

  it('takes the amount from the dispense charge and fixes it', () => {
    const c = create(2250);
    expect(c.amount).toBe(2250);
    expect(c.hasCharge()).toBeTrue();
  });

  it('leaves the amount empty when the medication has no price', () => {
    const c = create(null);
    expect(c.amount).toBeNull();
    expect(c.hasCharge()).toBeFalse();
  });

  it('QA D416: lists the pharmacy fills to pick from, without the cancelled ones', () => {
    const c = create(2250);
    expect(svc.listDispensesByPharmacy).toHaveBeenCalledWith('ph-1', 0, 200); // QA D1347: every page
    expect(c.dispenses().map((d) => d.id)).toEqual(['d-1']);
    expect(svc.getDispense).toHaveBeenCalledWith('d-1');
  });

  it('QA D843: leaves a paid fill out of the list', () => {
    const c = create(3600);
    expect(c.dispenses().map((d) => d.id)).not.toContain('e9a33ec4');
  });

  it('QA D843: a paid fill opened anyway says so and takes no second payment', () => {
    const c = create(3600, true);
    expect(c.isPaid()).toBeTrue();
    c.submit();
    expect(svc.createPayment).not.toHaveBeenCalled();
  });

  it('QA r121 S-1: a fill that failed to load is not « not found »; only the 404 is', () => {
    const c = create(3600, false);
    const toast = TestBed.inject(ToastService) as jasmine.SpyObj<ToastService>;
    for (const status of [0, 500, 504]) {
      toast.error.calls.reset();
      svc.getDispense.and.returnValue(throwError(() => ({ status })) as never);
      c.pickDispense('d-1');
      expect(toast.error)
        .withContext(`${status}`)
        .toHaveBeenCalledOnceWith('COMMON.RECORD_LOAD_FAILED');
    }
    toast.error.calls.reset();
    svc.getDispense.and.returnValue(throwError(() => ({ status: 404 })) as never);
    c.pickDispense('d-1');
    expect(toast.error).toHaveBeenCalledOnceWith('PHARMACY.CHECKOUT_DISPENSE_NOT_FOUND');
  });

  it('QA D843: an unpaid priced fill is still paid normally', () => {
    const c = create(3600, false);
    svc.createPayment.and.returnValue(of({ data: { id: 'pay-1' } }) as never);
    c.submit();
    expect(svc.createPayment).toHaveBeenCalledWith(
      jasmine.objectContaining({ dispenseId: 'd-1', amount: 3600 }),
    );
  });

  it('QA D1033: a mobile-money payment needs the typed reference, and sends it as typed', () => {
    const c = create(3600, false);
    svc.createPayment.and.returnValue(of({ data: { id: 'pay-1' } }) as never);
    c.paymentMethod = 'MOBILE_MONEY';
    c.referenceNumber = '   ';
    c.submit();
    expect(svc.createPayment).not.toHaveBeenCalled();

    c.referenceNumber = ' OM-R17-662001 ';
    // Billing plan PR 9: the operator is required too.
    c.submit();
    expect(svc.createPayment).not.toHaveBeenCalled();
    c.mobileMoneyOperator = 'ORANGE_MONEY';
    c.submit();
    expect(svc.createPayment).toHaveBeenCalledWith(
      jasmine.objectContaining({
        paymentMethod: 'MOBILE_MONEY',
        referenceNumber: 'OM-R17-662001',
        mobileMoneyOperator: 'ORANGE_MONEY',
      }),
    );
  });

  it('QA D1306: a blank Mobile Money reference marks the field, in the same press as the amount', () => {
    const c = create(null, false);
    // The first render runs ngOnInit again, which reloads the pharmacy and clears the pick.
    fixture.detectChanges();
    c.pickDispense('d-1');
    c.paymentMethod = 'MOBILE_MONEY';
    c.referenceNumber = '';
    fixture.detectChanges();
    c.submit();
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    expect(svc.createPayment).not.toHaveBeenCalled();
    expect(host.querySelector('#ref')!.getAttribute('aria-invalid')).toBe('true');
    expect(host.querySelector('#amount')!.getAttribute('aria-invalid')).toBe('true');
    expect(host.querySelector('#ref-invalid-msg')!.textContent).toBe(
      'PHARMACY_CHECKOUT.REFERENCE_REQUIRED',
    );
  });

  it('QA D1032: the receipt shows the server receipt number, never a slice of the payment id', () => {
    const c = create(3600, false);
    const fixture = TestBed.createComponent(PharmacyCheckoutComponent);
    const view = fixture.componentInstance;
    view.receipt.set({
      id: '38d0fcfe-16aa-4b33-8f43-37e1658a240d',
      receiptNumber: 'CHW75C64-PH-2026-000012',
      dispenseId: 'd-1',
      patientId: 'p-1',
      hospitalId: 'h-1',
      paymentMethod: 'CASH',
      amount: 3600,
    } as never);
    fixture.detectChanges();
    const text = (fixture.nativeElement as HTMLElement).querySelector('.receipt-meta')?.textContent;
    expect(text).toContain('CHW75C64-PH-2026-000012');
    expect(text).not.toContain('38D0FCFE16');
    expect(c).toBeTruthy();
  });

  it('QA D2310: the receipt prints quantity, unit price, record number, cashier and the pharmacy', () => {
    create(375, false);
    const fixture = TestBed.createComponent(PharmacyCheckoutComponent);
    const view = fixture.componentInstance;
    view.receipt.set({
      id: 'pay-1',
      receiptNumber: 'CHWF2396-PH-2026-000003',
      dispenseId: 'd-1',
      patientId: 'p-1',
      hospitalId: 'h-1',
      paymentMethod: 'CASH',
      amount: 75,
      currency: 'XOF',
      receipt: {
        medicationName: 'Paracétamol 500 mg',
        quantity: 15,
        unit: 'comprimé',
        unitPrice: 25,
        lineTotal: 375,
        insurerShare: 300,
        patientMrn: 'CHW-000123',
        cashierName: 'Awa Traoré',
        pharmacyName: 'Pharmacie du CHU',
        pharmacyAddress: 'Avenue Kwame Nkrumah, Ouagadougou',
        pharmacyPhone: '+22625300000',
      },
    } as never);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    const text = (testId: string): string =>
      host.querySelector(`[data-testid="${testId}"]`)?.textContent?.replace(/\s+/g, ' ').trim() ??
      '';

    expect(text('receipt-quantity')).toContain('15');
    // R117-D-12: not a substitution: no « given in place of » line; a substituted fill names the product replaced.
    expect(host.querySelector('[data-testid="receipt-substituted-for"]')).toBeNull();
    view.receipt.update((r) => ({
      ...r!,
      receipt: { ...r!.receipt, substitutedFor: 'Paracétamol 500 mg gélule' },
    }));
    fixture.detectChanges();
    expect(text('receipt-substituted-for')).toContain('Paracétamol 500 mg gélule');
    expect(text('receipt-unit-price')).toContain('25');
    expect(text('receipt-line-total')).toContain('375');
    expect(text('receipt-insurer-share')).toContain('300');
    expect(text('receipt-mrn')).toBe('CHW-000123');
    expect(text('receipt-cashier')).toBe('Awa Traoré');
    expect(text('receipt-pharmacy')).toContain('Pharmacie du CHU');
    expect(text('receipt-pharmacy')).toContain('Avenue Kwame Nkrumah, Ouagadougou');
    // What the patient paid stays the total of the receipt.
    expect(host.querySelector('.total-row .amount')?.textContent).toContain('75');
  });

  it('QA D5040: a top-up receipt shows the earlier payment as already paid, never as the insurer share', () => {
    create(260, false);
    const fixture = TestBed.createComponent(PharmacyCheckoutComponent);
    fixture.componentInstance.receipt.set({
      id: 'pay-3',
      receiptNumber: 'TWP-PH-2026-000033',
      dispenseId: 'd-1',
      patientId: 'p-1',
      hospitalId: 'h-1',
      paymentMethod: 'CASH',
      amount: 195,
      currency: 'XOF',
      receipt: { medicationName: 'Amoxicilline', lineTotal: 260, previouslyPaid: 65 },
    } as never);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    const text = (testId: string): string =>
      host.querySelector(`[data-testid="${testId}"]`)?.textContent?.replace(/\s+/g, ' ').trim() ??
      '';

    expect(text('receipt-line-total')).toContain('260');
    expect(text('receipt-previously-paid')).toContain('65');
    expect(host.querySelector('[data-testid="receipt-insurer-share"]')).toBeNull();
    expect(host.querySelector('.total-row .amount')?.textContent).toContain('195');
  });

  it('QA D2310: a receipt the server sent no lines for prints no empty line', () => {
    create(375, false);
    const fixture = TestBed.createComponent(PharmacyCheckoutComponent);
    fixture.componentInstance.receipt.set({
      id: 'pay-2',
      receiptNumber: 'CHWF2396-PH-2026-000004',
      dispenseId: 'd-1',
      patientId: 'p-1',
      hospitalId: 'h-1',
      paymentMethod: 'CASH',
      amount: 375,
    } as never);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    for (const testId of [
      'receipt-unit-price',
      'receipt-line-total',
      'receipt-insurer-share',
      'receipt-mrn',
      'receipt-cashier',
    ]) {
      expect(host.querySelector(`[data-testid="${testId}"]`))
        .withContext(testId)
        .toBeNull();
    }
  });

  it('QA D1058: the fill picker names the patient before the medicine', () => {
    create(3600, false);
    const fixture = TestBed.createComponent(PharmacyCheckoutComponent);
    const view = fixture.componentInstance;
    fixture.detectChanges();
    view.dispenses.set([
      {
        id: 'd-9',
        medicationName: 'Paracétamol',
        patientName: 'Salif Kaboré',
        quantityDispensed: 9,
      },
    ] as never);
    fixture.detectChanges();
    const option = (fixture.nativeElement as HTMLElement).querySelector(
      '#dispenseId option[value="d-9"]',
    );
    expect(option?.textContent).toContain('Salif Kaboré');
    expect(option?.textContent?.indexOf('Salif')).toBeLessThan(
      option?.textContent?.indexOf('Paracétamol') ?? 0,
    );
  });

  it('QA D4753 (r82): an insured fill is listed and pre-filled with the patient share only', () => {
    create(3600, false);
    const fixture = TestBed.createComponent(PharmacyCheckoutComponent);
    const view = fixture.componentInstance;
    fixture.detectChanges();
    view.dispenses.set([
      {
        id: 'd-ins',
        medicationName: 'Métronidazole',
        patientName: 'Adama Traoré',
        quantityDispensed: 10,
        chargeAmount: 300,
        insurerShareAmount: 225,
        patientShareAmount: 75,
      },
    ] as never);
    fixture.detectChanges();
    const option = (fixture.nativeElement as HTMLElement).querySelector(
      '#dispenseId option[value="d-ins"]',
    );
    expect(option?.textContent).toContain('R82_PHARMACY.CHECKOUT.PATIENT_SHARE_OPTION');
    svc.getDispense.and.returnValue(
      of({
        data: {
          id: 'd-ins',
          chargeAmount: 300,
          insurerShareAmount: 225,
          patientShareAmount: 75,
          paid: false,
        },
      } as unknown as DispenseResult),
    );
    view.pickDispense('d-ins');
    expect(view.amount).toBe(75);
  });

  describe('review of #1408: a paid fill whose patient owes more is a top-up', () => {
    const topUpFill = {
      id: 'd-top',
      patientId: 'p-1',
      medicationName: 'Métronidazole',
      patientName: 'Adama Traoré',
      quantityDispensed: 10,
      chargeAmount: 300,
      paid: true,
      patientDueAmount: 225,
    };

    function openTopUp(): {
      view: PharmacyCheckoutComponent;
      el: HTMLElement;
      f: ComponentFixture<PharmacyCheckoutComponent>;
    } {
      create(3600, false);
      svc.listDispensesByPharmacy.and.returnValue(
        of({
          data: {
            content: [
              topUpFill,
              // Paid whole: nothing more owed, so it stays out.
              { id: 'd-done', status: 'COMPLETED', paid: true, patientDueAmount: null },
            ],
          },
        }) as never,
      );
      svc.getDispense.and.returnValue(of({ data: topUpFill } as unknown as DispenseResult));
      const f = TestBed.createComponent(PharmacyCheckoutComponent);
      const view = f.componentInstance;
      f.detectChanges();
      view.pickDispense('d-top');
      f.detectChanges();
      return { view, el: f.nativeElement as HTMLElement, f };
    }

    it('is listed as a top-up, and a fill paid whole is not', () => {
      const { view, el } = openTopUp();
      expect(view.dispenses().map((d) => d.id)).toEqual(['d-top']);
      expect(el.querySelector('#dispenseId option[value="d-top"]')?.textContent).toContain(
        'R82_PHARMACY.CHECKOUT.TOP_UP_OPTION',
      );
    });

    it('pre-fills exactly what is due, read-only, and takes the payment', () => {
      const { view, el } = openTopUp();
      expect(view.isTopUp()).toBeTrue();
      expect(view.isPaid()).toBeFalse();
      expect(view.amount).toBe(225);
      // QA R110-02: the fixed amount is text, not a box that ignores what is typed into it.
      expect(el.querySelector('#amount')?.tagName).toBe('OUTPUT');
      expect(el.querySelector('input[type="number"]')).toBeNull();
      expect(el.querySelector('[data-testid="checkout-top-up"]')?.textContent).toContain(
        'R82_PHARMACY.CHECKOUT.TOP_UP_TITLE',
      );
      expect(el.querySelector('[data-testid="checkout-already-paid"]')).toBeNull();
      svc.createPayment.and.returnValue(of({ data: { id: 'pay-top' } }) as never);
      view.submit();
      expect(svc.createPayment).toHaveBeenCalledTimes(1);
      expect(svc.createPayment.calls.mostRecent().args[0].amount).toBe(225);
    });

    it('lets the cashier take a mobile-money top-up as usual', () => {
      const { view } = openTopUp();
      view.paymentMethod = 'MOBILE_MONEY';
      view.mobileMoneyOperator = 'ORANGE_MONEY';
      view.referenceNumber = 'OM-123456';
      svc.createPayment.and.returnValue(of({ data: { id: 'pay-top' } }) as never);
      view.submit();
      const sent = svc.createPayment.calls.mostRecent().args[0];
      expect(sent.paymentMethod).toBe('MOBILE_MONEY');
      expect(sent.mobileMoneyOperator).toBe('ORANGE_MONEY');
      expect(sent.amount).toBe(225);
    });

    for (const width of [390, 1440]) {
      it(`fits the top-up form at ${width} px`, () => {
        const { el, f } = openTopUp();
        el.style.display = 'block';
        el.style.width = `${width}px`;
        document.body.appendChild(el);
        f.detectChanges();
        const hint = el.querySelector('[data-testid="checkout-top-up"]') as HTMLElement;
        const amount = el.querySelector('#amount') as HTMLElement;
        // The rows this change adds (the top-up notice, the fixed amount) stay inside the page. The page's other
        // rows are not measured here: in this test the labels are raw keys, wider than any real text.
        expect(hint.getBoundingClientRect().right).toBeLessThanOrEqual(
          el.getBoundingClientRect().right + 0.5,
        );
        expect(amount.getBoundingClientRect().right).toBeLessThanOrEqual(
          el.getBoundingClientRect().right + 0.5,
        );
        el.remove();
      });
    }
  });

  it('exposes the current lookup/payment step and hides steps on the receipt', () => {
    const c = create(2250);
    fixture.detectChanges();
    c.pickDispense('d-1');
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    expect(el.querySelectorAll('.workspace-steps [aria-current="step"]').length).toBe(1);
    expect(
      el.querySelector('.workspace-steps li:nth-child(2)')?.classList.contains('current'),
    ).toBeTrue();
    expect(el.querySelector('.workspace-steps li:nth-child(2)')?.getAttribute('aria-current')).toBe(
      'step',
    );
    c.reset();
    fixture.detectChanges();
    expect(el.querySelector('.workspace-steps li:first-child')?.getAttribute('aria-current')).toBe(
      'step',
    );
    c.pickDispense('d-1');
    svc.createPayment.and.returnValue(
      of({
        data: { id: 'pay-fixture', amount: 2250, currency: 'XOF', paymentMethod: 'CASH' },
      }) as never,
    );
    c.submit();
    fixture.detectChanges();
    expect(el.querySelector('.workspace-steps')).toBeNull();
    expect(el.querySelector('.receipt')).not.toBeNull();
  });
});
