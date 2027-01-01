import { ComponentFixture, TestBed } from '@angular/core/testing';
import { of, throwError } from 'rxjs';
import { MyPharmacyInvoicesComponent } from './my-pharmacy-invoices.component';
import {
  PharmacyClaimResponse,
  PharmacyService,
  PharmacyPaymentResponse,
} from '../../services/pharmacy.service';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('MyPharmacyInvoicesComponent', () => {
  let component: MyPharmacyInvoicesComponent;
  let fixture: ComponentFixture<MyPharmacyInvoicesComponent>;
  let pharmacyServiceSpy: jasmine.SpyObj<PharmacyService>;

  const samplePayments: PharmacyPaymentResponse[] = [
    {
      id: 'p1',
      dispenseId: 'd1',
      patientId: 'pat1',
      amount: 1500,
      currency: 'XOF',
      method: 'CASH',
      status: 'COMPLETED',
      reference: 'REF-1',
      paidAt: '2026-04-01T10:00:00Z',
    } as unknown as PharmacyPaymentResponse,
    {
      id: 'p2',
      dispenseId: 'd2',
      patientId: 'pat1',
      amount: 500,
      currency: 'XOF',
      method: 'MOBILE_MONEY',
      status: 'COMPLETED',
      reference: 'REF-2',
      paidAt: '2026-04-02T10:00:00Z',
    } as unknown as PharmacyPaymentResponse,
  ];

  const sampleClaims: PharmacyClaimResponse[] = [
    {
      id: 'c1',
      dispenseId: 'd1',
      patientId: 'pat1',
      hospitalId: 'h1',
      claimStatus: 'SUBMITTED',
      amount: 1200,
      currency: 'XOF',
      coverageReference: 'Mutuelle Test',
      createdAt: '2026-04-03T10:00:00Z',
      updatedAt: '2026-04-03T10:00:00Z',
    },
  ];

  async function build(
    paymentResponseFactory: () => unknown,
    claimResponseFactory: () => unknown = () =>
      of({ success: true, data: { content: [], totalElements: 0, number: 0, size: 50 } }),
  ): Promise<void> {
    pharmacyServiceSpy = jasmine.createSpyObj<PharmacyService>('PharmacyService', [
      'listMyPharmacyPayments',
      'listMyPharmacyClaims',
    ]);
    pharmacyServiceSpy.listMyPharmacyPayments.and.callFake(paymentResponseFactory as never);
    pharmacyServiceSpy.listMyPharmacyClaims.and.callFake(claimResponseFactory as never);

    await TestBed.configureTestingModule({
      imports: [MyPharmacyInvoicesComponent, TranslateTestingModule.forRoot()],
      providers: [{ provide: PharmacyService, useValue: pharmacyServiceSpy }],
    }).compileComponents();

    fixture = TestBed.createComponent(MyPharmacyInvoicesComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  }

  it('loads pharmacy payments from the /me endpoint and totals them', async () => {
    await build(
      () =>
        of({
          success: true,
          data: { content: samplePayments, totalElements: 2, number: 0, size: 50 },
        }),
      () =>
        of({
          success: true,
          data: { content: sampleClaims, totalElements: 1, number: 0, size: 50 },
        }),
    );

    expect(pharmacyServiceSpy.listMyPharmacyPayments).toHaveBeenCalledWith(0, 200); // QA D1347
    expect(pharmacyServiceSpy.listMyPharmacyClaims).toHaveBeenCalledWith(0, 200); // QA D1347
    expect(component.payments().length).toBe(2);
    expect(component.claims().length).toBe(1);
    expect(component.totalPaid()).toBe(2000);
    expect(component.totalClaimed()).toBe(1200);
    expect(component.loading()).toBe(false);
  });

  it('writes each amount as F CFA like the totals, never as a raw XOF code (QA D434)', async () => {
    await build(
      () =>
        of({
          success: true,
          data: { content: samplePayments, totalElements: 2, number: 0, size: 50 },
        }),
      () =>
        of({
          success: true,
          data: { content: sampleClaims, totalElements: 1, number: 0, size: 50 },
        }),
    );
    fixture.detectChanges();

    const amounts = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('.amount'),
    ).map((el) => el.textContent ?? '');
    expect(amounts.length).toBe(3);
    // Review of #1775: the claim names its insurer, not a reference.
    expect((fixture.nativeElement as HTMLElement).textContent).toContain(
      'MY_PHARMACY_INVOICES.INSURER',
    );
    for (const text of amounts) {
      expect(text).toContain('CFA');
      expect(text).not.toContain('XOF');
    }
  });

  it('QA D404: a payment voided with its cancelled dispense is shown as such and not counted', async () => {
    const voided = {
      ...samplePayments[0],
      id: 'p9',
      amount: 200,
      status: 'VOIDED',
    } as unknown as PharmacyPaymentResponse;
    await build(
      () =>
        of({
          success: true,
          data: { content: [...samplePayments, voided], totalElements: 3, number: 0, size: 50 },
        }),
      () => of({ success: true, data: { content: [], totalElements: 0, number: 0, size: 50 } }),
    );

    expect(component.totalPaid()).toBe(2000);
    expect(fixture.nativeElement.querySelectorAll('.voided').length).toBe(1);
  });

  it('QA D5041: a claim shows and totals what the payer still owes after the returns', async () => {
    await build(
      () => of({ success: true, data: { content: [], totalElements: 0, number: 0, size: 50 } }),
      () =>
        of({
          success: true,
          data: {
            content: [{ ...sampleClaims[0], amount: 180, returnedAmount: 60, netAmount: 120 }],
            totalElements: 1,
            number: 0,
            size: 50,
          },
        }),
    );
    fixture.detectChanges();

    expect(component.totalClaimed()).toBe(120);
    const lists = (fixture.nativeElement as HTMLElement).querySelectorAll('.payment-list');
    const shown = lists[lists.length - 1]?.querySelector('.amount');
    expect(shown?.textContent).toContain('120');
    expect(shown?.textContent).not.toContain('180');
  });

  it('QA r127 A-19: a payment names the medicine paid for and the hospital, when the server sends them', async () => {
    await build(() =>
      of({
        success: true,
        data: {
          content: [
            {
              ...samplePayments[0],
              medicationName: 'Paracétamol 500 mg',
              hospitalName: 'Clinique Test',
            },
            samplePayments[1],
          ],
          totalElements: 2,
          number: 0,
          size: 50,
        },
      }),
    );
    fixture.detectChanges();

    const what = (fixture.nativeElement as HTMLElement).querySelectorAll(
      '[data-testid="pharmacy-payment-what"]',
    );
    expect(what.length).toBe(1);
    expect(what[0].textContent).toContain('Paracétamol 500 mg');
    expect(what[0].textContent).toContain('Clinique Test');
  });

  it('renders an empty state when the patient has no payments', async () => {
    await build(() =>
      of({ success: true, data: { content: [], totalElements: 0, number: 0, size: 50 } }),
    );

    expect(component.payments().length).toBe(0);
    expect(component.totalPaid()).toBe(0);
    expect(component.loading()).toBe(false);
  });

  it('clears the loading flag when the API errors', async () => {
    await build(() => throwError(() => new Error('boom')));

    expect(component.loading()).toBe(false);
    expect(component.payments().length).toBe(0);
  });
});
