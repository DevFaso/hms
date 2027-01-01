import { ComponentFixture, TestBed } from '@angular/core/testing';
import { of, throwError } from 'rxjs';

import { PharmacyClaimsComponent } from './pharmacy-claims';
import { PharmacyClaimResponse, PharmacyService } from '../services/pharmacy.service';
import { ToastService } from '../core/toast.service';
import { answerReasonDialog, reasonDialog } from '../shared/reason-dialog/reason-dialog.testing';
import { TranslateTestingModule } from '../testing/translate-testing.module';

describe('PharmacyClaimsComponent', () => {
  let fixture: ComponentFixture<PharmacyClaimsComponent>;
  let pharmacy: jasmine.SpyObj<PharmacyService>;

  function claim(overrides: Partial<PharmacyClaimResponse> = {}): PharmacyClaimResponse {
    return {
      id: 'c-1',
      dispenseId: 'd-1',
      patientId: '3f2a9c1b-1111-4000-8000-000000000000',
      hospitalId: 'h-1',
      claimStatus: 'DRAFT',
      amount: 1500,
      currency: 'XOF',
      createdAt: '2026-10-27T09:00:00',
      updatedAt: '2026-10-27T09:00:00',
      ...overrides,
    };
  }

  async function render(rows: PharmacyClaimResponse[]): Promise<HTMLElement> {
    pharmacy = jasmine.createSpyObj<PharmacyService>('PharmacyService', [
      'listClaimsByHospital',
      'submitClaim',
      'rejectClaim',
      'acceptClaim',
      'clearClaimCredit',
      'exportClaimsCsv',
      'exportClaimsFhir',
    ]);
    pharmacy.listClaimsByHospital.and.returnValue(of({ data: { content: rows } }) as never);
    await TestBed.configureTestingModule({
      imports: [PharmacyClaimsComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: PharmacyService, useValue: pharmacy },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error', 'info']),
        },
      ],
    }).compileComponents();
    fixture = TestBed.createComponent(PharmacyClaimsComponent);
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  it('QA r117: claims that could not be read are not « no claim »; « Réessayer » reads them again', async () => {
    const el = await render([]);
    const shown = (id: string) => el.querySelector(`[data-testid="${id}"]`);
    expect(shown('claims-empty')).not.toBeNull();

    pharmacy.listClaimsByHospital.and.returnValue(throwError(() => ({ status: 504 })) as never);
    fixture.componentInstance.load();
    fixture.detectChanges();
    expect(shown('claims-load-failed')).not.toBeNull();
    expect(shown('claims-empty')).toBeNull();

    pharmacy.listClaimsByHospital.and.returnValue(of({ data: { content: [] } }) as never);
    shown('claims-load-failed')!.querySelector('button')!.click();
    fixture.detectChanges();
    expect(shown('claims-load-failed')).toBeNull();
    expect(shown('claims-empty')).not.toBeNull();
  });

  it('R116-P1-02: sending a claim asks first; cancelling sends nothing', async () => {
    const el = await render([claim({ patientName: 'Awa Test' })]);
    pharmacy.submitClaim.and.returnValue(of({ data: claim() }) as never);
    const press = (id: string) => {
      (el.querySelector(`[data-testid="${id}"]`) as HTMLButtonElement).click();
      fixture.detectChanges();
    };

    press('claim-submit-c-1');
    expect(pharmacy.submitClaim).not.toHaveBeenCalled();
    press('confirm-dialog-cancel');
    expect(el.querySelector('[data-testid="confirm-dialog"]')).toBeNull();
    expect(pharmacy.submitClaim).not.toHaveBeenCalled();

    press('claim-submit-c-1');
    press('confirm-dialog-confirm');
    expect(pharmacy.submitClaim).toHaveBeenCalledOnceWith('c-1');
    expect(el.querySelector('[data-testid="confirm-dialog"]')).toBeNull();
  });

  it('QA D992 class: names the patient, never a slice of the patient id', async () => {
    const el = await render([claim({ patientName: 'Awa Test' })]);
    const text = el.querySelector('tbody')?.textContent ?? '';
    expect(text).toContain('Awa Test');
    expect(text).not.toContain('3f2a9c1b');
  });

  it('QA D992 class: a claim whose patient has no name says so', async () => {
    const el = await render([claim({ patientName: null })]);
    const text = el.querySelector('tbody')?.textContent ?? '';
    expect(text).toContain('PHARMACY_CLAIMS.PATIENT_UNNAMED');
    expect(text).not.toContain('3f2a9c1b');
  });

  it('a rejected claim shows the reason recorded with the rejection', async () => {
    const el = await render([
      claim({ id: 'c-7', claimStatus: 'REJECTED', rejectionReason: 'Droits non ouverts' }),
    ]);
    const reason = el.querySelector('[data-testid="claim-rejection-reason-c-7"]');
    expect(reason?.textContent).toContain('PHARMACY_CLAIMS.REJECTION_REASON');
    expect(reason?.textContent).not.toContain('REJECTION_REASON_MISSING');
  });

  it('a rejected claim with no reason on file says so, and other claims show no reason line', async () => {
    const el = await render([
      claim({ id: 'c-8', claimStatus: 'REJECTED' }),
      claim({ id: 'c-9', claimStatus: 'SUBMITTED' }),
    ]);
    expect(el.querySelector('[data-testid="claim-rejection-reason-c-8"]')?.textContent).toContain(
      'PHARMACY_CLAIMS.REJECTION_REASON_MISSING',
    );
    expect(el.querySelector('[data-testid="claim-rejection-reason-c-9"]')).toBeNull();
  });

  // QA D1201 (round 22): the reject reason is asked in the shared dialog, not window.prompt.
  it('QA D1201: rejecting a claim asks the reason in the page; blank sends nothing', async () => {
    await render([claim({ claimStatus: 'SUBMITTED' })]);
    pharmacy.rejectClaim.and.returnValue(of({ data: claim() }) as never);
    fixture.componentInstance.reject(claim());
    expect(reasonDialog(fixture)).not.toBeNull();
    answerReasonDialog(fixture, ' ');
    expect(pharmacy.rejectClaim).not.toHaveBeenCalled();
    answerReasonDialog(fixture, 'Ordonnance illisible');
    expect(pharmacy.rejectClaim).toHaveBeenCalledWith('c-1', 'Ordonnance illisible');
    expect(reasonDialog(fixture)).toBeNull();
  });

  // QA D2925 (r66): the payer's answer is the money desks'; the pharmacy creates and sends.
  it('QA D2925: the pharmacy sees no accept, reject or pay, and is told who answers', async () => {
    const el = await render([
      claim({ id: 'c-sub', claimStatus: 'SUBMITTED', canRecordPayerDecision: false }),
      claim({ id: 'c-acc', claimStatus: 'ACCEPTED', canRecordPayerDecision: false }),
      claim({ id: 'c-draft', claimStatus: 'DRAFT', canRecordPayerDecision: false }),
    ]);
    for (const step of ['accept', 'reject', 'pay', 'confirm']) {
      expect(el.querySelector(`[data-testid^="claim-${step}-"]`)).toBeNull();
    }
    expect(el.querySelector('[data-testid="claim-waiting-c-sub"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="claim-waiting-c-acc"]')).not.toBeNull();
    // A draft is still the pharmacy's to send.
    expect(el.querySelector('[data-testid="claim-waiting-c-draft"]')).toBeNull();
    expect(el.querySelector('tbody')!.textContent).toContain('PHARMACY_CLAIMS.SUBMIT');
  });

  it('QA D2925: a money desk records the payer’s answer, and confirms an acceptance nobody stands behind', async () => {
    const el = await render([
      claim({ id: 'c-sub', claimStatus: 'SUBMITTED', canRecordPayerDecision: true }),
      claim({
        id: 'c-stuck',
        claimStatus: 'ACCEPTED',
        canRecordPayerDecision: true,
        acceptanceUnconfirmed: true,
      }),
      claim({
        id: 'c-acc',
        claimStatus: 'ACCEPTED',
        canRecordPayerDecision: true,
        canRecordPayment: true,
      }),
      claim({ id: 'c-till', claimStatus: 'ACCEPTED', canRecordPayerDecision: true }),
    ]);
    expect(el.querySelector('[data-testid="claim-accept-c-sub"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="claim-reject-c-sub"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="claim-pay-c-acc"]')).not.toBeNull();
    // Owner's decision of 2026-11-26: a billing desk decides for the payer but never records its payment.
    expect(el.querySelector('[data-testid="claim-pay-c-till"]')).toBeNull();
    expect(el.querySelector('[data-testid="claim-confirm-c-acc"]')).toBeNull();
    expect(el.querySelector('[data-testid="claim-unconfirmed-c-stuck"]')).not.toBeNull();
    expect(el.querySelector('[data-testid^="claim-waiting-"]')).toBeNull();

    pharmacy.acceptClaim.and.returnValue(of({ data: claim() }) as never);
    el.querySelector<HTMLButtonElement>('[data-testid="claim-confirm-c-stuck"]')!.click();
    expect(pharmacy.acceptClaim).toHaveBeenCalledWith('c-stuck');
  });

  it('QA D5041 (review of #1482): a paid claim a return reduced shows what is owed back, and a money desk settles it', async () => {
    const el = await render([
      claim({
        id: 'c-paid',
        claimStatus: 'PAID',
        amount: 180,
        returnedAmount: 60,
        netAmount: 120,
        creditDue: 60,
        canRecordPayerDecision: true,
        canRecordPayment: true,
      }),
      claim({
        id: 'c-till',
        claimStatus: 'PAID',
        creditDue: 60,
        canRecordPayerDecision: true,
      }),
      claim({ id: 'c-pharm', claimStatus: 'PAID', creditDue: 30, canRecordPayerDecision: false }),
      claim({ id: 'c-clear', claimStatus: 'PAID', canRecordPayerDecision: true }),
    ]);
    expect(el.querySelector('[data-testid="claim-credit-due-c-paid"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="claim-credit-clear-c-pharm"]')).toBeNull();
    expect(el.querySelector('[data-testid="claim-credit-clear-c-till"]')).toBeNull();
    expect(el.querySelector('[data-testid="claim-credit-clear-c-clear"]')).toBeNull();

    pharmacy.clearClaimCredit.and.returnValue(of({ data: claim() }) as never);
    el.querySelector<HTMLButtonElement>('[data-testid="claim-credit-clear-c-paid"]')!.click();
    expect(pharmacy.clearClaimCredit).toHaveBeenCalledWith('c-paid');
  });

  it('keeps status chips, rendered rows and the mobile select in sync', async () => {
    const el = await render([
      claim({ patientName: 'Draft fixture' }),
      claim({ id: 'c-2', patientName: 'Paid fixture', claimStatus: 'PAID' }),
    ]);
    const buttons = Array.from(el.querySelectorAll<HTMLButtonElement>('.claim-status-tabs button'));
    const paid = buttons.find((b) => b.textContent?.includes('PHARMACY_CLAIMS.STATUS.PAID'))!;
    paid.click();
    fixture.detectChanges();
    await fixture.whenStable();
    expect(el.querySelector('tbody')?.textContent).toContain('Paid fixture');
    expect(el.querySelector('tbody')?.textContent).not.toContain('Draft fixture');
    expect(paid.getAttribute('aria-pressed')).toBe('true');
    const select = el.querySelector<HTMLSelectElement>('select[name="filter"]')!;
    expect(select.value).toBe('PAID');
    select.value = 'DRAFT';
    select.dispatchEvent(new Event('change'));
    fixture.detectChanges();
    expect(paid.getAttribute('aria-pressed')).toBe('false');
    expect(el.querySelector('tbody')?.textContent).toContain('Draft fixture');
    expect(el.querySelector('tbody')?.textContent).not.toContain('Paid fixture');
  });

  it('distinguishes no claims yet from a filter with no matches', async () => {
    const el = await render([]);
    expect(el.querySelector('.claims-empty')?.textContent).toContain(
      'PHARMACY_WORKSPACE.CLAIMS_NONE_HINT',
    );
    fixture.componentInstance.filter.set('PAID');
    fixture.detectChanges();
    expect(el.querySelector('.claims-empty')?.textContent).toContain(
      'PHARMACY_WORKSPACE.CLAIMS_EMPTY_HINT',
    );
  });

  it('QA D4757 (r82): the export follows the status shown, and an empty selection says so', async () => {
    await render([claim({ claimStatus: 'PAID' })]);
    pharmacy.exportClaimsCsv.and.returnValue(of(new Blob(['x'])) as never);
    pharmacy.exportClaimsFhir.and.returnValue(of(new Blob(['x'])) as never);
    spyOn(URL, 'createObjectURL').and.returnValue('blob:x');
    spyOn(HTMLAnchorElement.prototype, 'click');
    const c = fixture.componentInstance;
    c.exportCsv();
    expect(pharmacy.exportClaimsCsv).toHaveBeenCalledWith([
      'DRAFT',
      'SUBMITTED',
      'ACCEPTED',
      'REJECTED',
      'PAID',
    ]);
    c.filter.set('SUBMITTED');
    c.exportFhir();
    expect(pharmacy.exportClaimsFhir).not.toHaveBeenCalled();
    const toast = TestBed.inject(ToastService) as jasmine.SpyObj<ToastService>;
    expect(toast.info).toHaveBeenCalledWith('R82_PHARMACY_LANE.CLAIMS.EXPORT_UNAVAILABLE_EMPTY');
  });
});
