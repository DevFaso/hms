import { ComponentFixture, TestBed } from '@angular/core/testing';
import { typeKeys } from '../shared/forms/number-entry.testing';
import { of, throwError } from 'rxjs';
import { BillingDeferralsComponent } from './billing-deferrals';
import { BillingDeferralChoiceComponent } from './billing-deferral-choice';
import {
  BillingDeferral,
  BillingDeferralService,
  HospitalBillingPolicy,
} from '../services/billing-deferral.service';
import { ToastService } from '../core/toast.service';
import { ConfirmService } from '../shared/confirm-dialog/confirm.service';
import { expectEmptySubmitRefusal } from '../testing/form-refusal-behaviour';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * Policy rule 6 (provisional, V345): « à facturer » is asked for by one person, approved by another, executed by
 * the pharmacist; an urgency override is reviewed afterwards. Policy rules 1 and 6: the hospital's billing policy.
 */

function deferral(overrides: Partial<BillingDeferral> = {}): BillingDeferral {
  return {
    id: 'd-1',
    prescriptionId: 'rx-1',
    patientId: 'p-1',
    patientName: 'Awa Traoré',
    medicationName: 'Amoxicilline 500 mg',
    kind: 'OUTPATIENT_CREDIT',
    status: 'REQUESTED',
    reason: 'Ne peut pas payer aujourd’hui',
    requestedByName: 'Issa Pharmacien',
    requestedAt: '2026-11-20T09:00:00',
    canDecide: true,
    canReview: false,
    canExecute: false,
    ...overrides,
  };
}

function policy(overrides: Partial<HospitalBillingPolicy> = {}): HospitalBillingPolicy {
  return {
    autoConsultationOnPlannedAdmission: false,
    pharmacistExceptionalRenewal: false,
    taxAttachment: 'UNKNOWN',
    canEditTaxAttachment: true,
    canEdit: true,
    ...overrides,
  };
}

function apiSpy() {
  return jasmine.createSpyObj<BillingDeferralService>('BillingDeferralService', [
    'list',
    'counter',
    'request',
    'approve',
    'reject',
    'cancel',
    'review',
    'policy',
    'updatePolicy',
  ]);
}

function toastSpy() {
  return jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error', 'info']);
}

describe('BillingDeferralsComponent (policy rule 6: the work list)', () => {
  let api: jasmine.SpyObj<BillingDeferralService>;
  let toast: jasmine.SpyObj<ToastService>;
  let confirm: jasmine.SpyObj<ConfirmService>;
  let fixture: ComponentFixture<BillingDeferralsComponent>;

  function render(
    rows: BillingDeferral[],
    p: HospitalBillingPolicy | null = policy(),
  ): HTMLElement {
    api.list.and.returnValue(of({ data: rows }) as never);
    api.policy.and.returnValue(
      p ? (of({ data: p }) as never) : throwError(() => ({ status: 403 })),
    );
    TestBed.configureTestingModule({
      imports: [BillingDeferralsComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: BillingDeferralService, useValue: api },
        { provide: ToastService, useValue: toast },
        { provide: ConfirmService, useValue: confirm },
      ],
    });
    fixture = TestBed.createComponent(BillingDeferralsComponent);
    document.body.appendChild(fixture.nativeElement);
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  function click(host: HTMLElement, testid: string): void {
    host.querySelector<HTMLElement>(`[data-testid="${testid}"]`)!.click();
    fixture.detectChanges();
  }

  /** A control of a form registers in a microtask: wait for it before typing into it or reading it. */
  async function settle(): Promise<void> {
    await fixture.whenStable();
    fixture.detectChanges();
  }

  function type(host: HTMLElement, testid: string, value: string): void {
    const el = host.querySelector<HTMLInputElement | HTMLTextAreaElement>(
      `[data-testid="${testid}"]`,
    )!;
    el.value = value;
    el.dispatchEvent(new Event('input'));
    fixture.detectChanges();
  }

  beforeEach(() => {
    api = apiSpy();
    toast = toastSpy();
    confirm = jasmine.createSpyObj<ConfirmService>('ConfirmService', ['ask']);
    confirm.ask.and.resolveTo(true);
  });

  afterEach(() => fixture?.nativeElement.remove());

  it('shows the provisional rule, the request, and only the steps the server gives this reader', () => {
    const host = render([
      deferral(),
      deferral({ id: 'd-2', canDecide: false }),
      deferral({
        id: 'd-3',
        kind: 'URGENCY_OVERRIDE',
        status: 'EXECUTED',
        canDecide: false,
        canReview: true,
      }),
    ]);
    expect(host.querySelector('app-pharmacy-eyebrow')).not.toBeNull();
    expect(host.querySelector('[data-testid="deferrals-provisional"]')).not.toBeNull();
    expect(host.querySelector('[data-testid="deferral-approve-d-1"]')).not.toBeNull();
    // Whoever asked, or a pharmacist, gets no decision: the row says another person decides.
    expect(host.querySelector('[data-testid="deferral-approve-d-2"]')).toBeNull();
    expect(
      host.querySelector('[data-testid="deferral-d-2"] [data-testid="deferral-not-yours"]'),
    ).not.toBeNull();
    expect(host.querySelector('[data-testid="deferral-review-d-3"]')).not.toBeNull();
    expect(host.querySelector('[data-testid="deferral-cancel-d-3"]')).toBeNull();
  });

  it('QA D2928: a reviewed override reads « reviewed », with who reviewed it and their note; it waits for nobody', () => {
    const host = render([
      deferral({
        id: 'd-open',
        kind: 'URGENCY_OVERRIDE',
        status: 'EXECUTED',
        canDecide: false,
        canReview: false,
      }),
      deferral({
        id: 'd-done',
        kind: 'URGENCY_OVERRIDE',
        status: 'EXECUTED',
        canDecide: false,
        canReview: false,
        reviewedAt: '2026-11-20T10:15:00',
        reviewedByName: 'Mariam Comptable',
        reviewNote: 'Justifiée, facture émise',
      }),
      deferral({ id: 'd-credit', canDecide: false }),
    ]);
    const chip = (id: string) =>
      host.querySelector(`[data-testid="deferral-status-${id}"]`)!.textContent!.trim();
    // The key-label pipe renders the bare value where no translation is loaded.
    expect(chip('d-open')).toBe('TO_REVIEW');
    expect(chip('d-done')).toBe('REVIEWED');
    expect(chip('d-credit')).toBe('REQUESTED');

    const open = host.querySelector('[data-testid="deferral-d-open"]')!;
    const done = host.querySelector('[data-testid="deferral-d-done"]')!;
    expect(open.querySelector('[data-testid="deferral-waiting-review"]')).not.toBeNull();
    expect(open.querySelector('[data-testid="deferral-reviewed-by"]')).toBeNull();
    expect(done.querySelector('[data-testid="deferral-waiting-review"]')).toBeNull();
    expect(done.querySelector('[data-testid="deferral-reviewed-by"]')!.textContent).toContain(
      'Mariam Comptable',
    );
    expect(done.querySelector('[data-testid="deferral-review-note"]')!.textContent).toContain(
      'Justifiée, facture émise',
    );
  });

  it('review of #1244: « sorties, encore dues » lists the executed deferrals that still owe money, with the amount', () => {
    const host = render([deferral()]);
    expect(api.list).toHaveBeenCalledWith([], undefined, false);
    api.list.and.returnValue(
      of({
        data: [
          deferral({
            id: 'd-9',
            status: 'EXECUTED',
            canDecide: false,
            patientMrn: 'CHW0042',
            amountDue: 1000,
            stillDue: 700,
          }),
        ],
      }) as never,
    );
    click(host, 'deferrals-view-due');
    expect(api.list).toHaveBeenCalledWith(['EXECUTED'], undefined, true);
    expect(host.querySelector('[data-testid="deferral-d-9"]')).not.toBeNull();
    expect(host.querySelector('[data-testid="deferral-still-due"]')).not.toBeNull();
    expect(host.querySelector('[data-testid="deferral-d-9"]')!.textContent).toContain('CHW0042');
    // An executed deferral is history: nothing to approve, withdraw or review on it here.
    expect(host.querySelector('[data-testid="deferral-cancel-d-9"]')).toBeNull();

    click(host, 'deferrals-view-work');
    expect(api.list).toHaveBeenCalledWith([], undefined, false);
  });

  it('an empty step marks its required field and sends nothing', () => {
    const host = render([deferral()]);
    click(host, 'deferral-reject-d-1');
    expectEmptySubmitRefusal(fixture, {
      button: '[data-testid="deferral-step-confirm"]',
      sent: api.reject,
    });
    expect(confirm.ask).not.toHaveBeenCalled();
  });

  it('a credit needs the approver’s reason; the limit is optional and whole francs', async () => {
    const host = render([deferral()]);
    api.approve.and.returnValue(of({ data: deferral({ status: 'APPROVED' }) }) as never);
    click(host, 'deferral-approve-d-1');
    await settle();
    expectEmptySubmitRefusal(fixture, {
      button: '[data-testid="deferral-step-confirm"]',
      sent: api.approve,
    });

    type(host, 'deferral-step-note', 'Famille connue, paie en fin de mois');
    type(host, 'deferral-step-limit', '12.5');
    click(host, 'deferral-step-confirm');
    expect(api.approve).not.toHaveBeenCalled();
    expect(toast.error).toHaveBeenCalledWith('PHARMACY_MONEY.DEFERRAL.LIMIT_INVALID');

    type(host, 'deferral-step-limit', '5000');
    click(host, 'deferral-step-confirm');
    expect(api.approve).toHaveBeenCalledOnceWith('d-1', {
      creditLimit: 5000,
      note: 'Famille connue, paie en fin de mois',
    });
    expect(api.list).toHaveBeenCalledTimes(2);
  });

  it('a third-party cover is approved against its voucher number', async () => {
    const host = render([deferral({ kind: 'THIRD_PARTY_COVER', coverReference: 'AMU-42' })]);
    api.approve.and.returnValue(of({ data: deferral({ status: 'APPROVED' }) }) as never);
    click(host, 'deferral-approve-d-1');
    await settle();
    // The number the counter typed is offered; billing confirms or corrects it.
    expect(host.querySelector<HTMLInputElement>('[data-testid="deferral-step-cover"]')!.value).toBe(
      'AMU-42',
    );
    type(host, 'deferral-step-cover', '');
    click(host, 'deferral-step-confirm');
    expect(api.approve).not.toHaveBeenCalled();
    type(host, 'deferral-step-cover', 'AMU-2026-0042');
    click(host, 'deferral-step-confirm');
    expect(api.approve).toHaveBeenCalledOnceWith('d-1', { coverReference: 'AMU-2026-0042' });
  });

  it('a rejection asks first, and a no sends nothing', async () => {
    const host = render([deferral()]);
    api.reject.and.returnValue(of({ data: deferral({ status: 'REJECTED' }) }) as never);
    click(host, 'deferral-reject-d-1');
    await settle();
    type(host, 'deferral-step-note', 'Aucun justificatif');
    confirm.ask.and.resolveTo(false);
    await fixture.componentInstance.submitStep(deferral(), 'reject');
    expect(api.reject).not.toHaveBeenCalled();

    confirm.ask.and.resolveTo(true);
    await fixture.componentInstance.submitStep(deferral(), 'reject');
    expect(api.reject).toHaveBeenCalledOnceWith('d-1', 'Aucun justificatif');
  });

  it('an urgency override is reviewed with a note; the server’s refusal is shown, never a generic failure', async () => {
    const override = deferral({
      id: 'd-3',
      kind: 'URGENCY_OVERRIDE',
      status: 'EXECUTED',
      canDecide: false,
      canReview: true,
    });
    const host = render([override]);
    click(host, 'deferral-review-d-3');
    await settle();
    type(host, 'deferral-step-note', 'Justifiée, facture émise');
    api.review.and.returnValue(
      throwError(() => ({ status: 409, error: { message: 'Vous avez fait cette dérogation' } })),
    );
    await fixture.componentInstance.submitStep(override, 'review');
    expect(api.review).toHaveBeenCalledOnceWith('d-3', 'Justifiée, facture émise');
    expect(toast.error).toHaveBeenCalledWith('Vous avez fait cette dérogation');
  });

  it('the policy: a hospital admin switches the consultation default; the pharmacist renewal stays off', () => {
    const host = render([], policy());
    api.updatePolicy.and.returnValue(
      of({ data: policy({ autoConsultationOnPlannedAdmission: true }) }) as never,
    );
    const renewal = host.querySelector<HTMLInputElement>(
      '[data-testid="policy-pharmacist-renewal"]',
    )!;
    expect(renewal.disabled).toBeTrue();
    expect(renewal.checked).toBeFalse();

    const consultation = host.querySelector<HTMLInputElement>(
      '[data-testid="policy-auto-consultation"]',
    )!;
    expect(consultation.checked).toBeFalse();
    consultation.click();
    fixture.detectChanges();
    expect(api.updatePolicy).toHaveBeenCalledOnceWith({
      autoConsultationOnPlannedAdmission: true,
      policyVersion: undefined,
    });
    expect(fixture.componentInstance.policy()?.autoConsultationOnPlannedAdmission).toBeTrue();
  });

  it('the refund reasons: the hospital switches one on or off; the fixed ones cannot be switched off', () => {
    const host = render(
      [],
      policy({
        medicineRefundReasons: [
          'DISPENSING_ERROR',
          'DEFECTIVE_PRODUCT',
          'RECALLED_BATCH',
          'OVERCHARGE',
        ],
        alwaysAllowedRefundReasons: ['RECALLED_BATCH', 'OVERCHARGE'],
        refundAdminThreshold: 50000,
        policyVersion: 4,
      }),
    );
    api.updatePolicy.and.returnValue(of({ data: policy() }) as never);
    const box = (code: string) =>
      host.querySelector<HTMLInputElement>(`[data-testid="policy-refund-reason-${code}"]`)!;
    expect(box('DISPENSING_ERROR').checked).toBeTrue();
    expect(box('GOODWILL').checked).withContext('off by default').toBeFalse();
    expect(box('RECALLED_BATCH').disabled).toBeTrue();
    expect(box('OVERCHARGE').disabled).toBeTrue();

    box('DEFECTIVE_PRODUCT').click();
    fixture.detectChanges();
    expect(api.updatePolicy).toHaveBeenCalledOnceWith({
      medicineRefundReasons: ['DISPENSING_ERROR', 'RECALLED_BATCH', 'OVERCHARGE'],
      policyVersion: 4,
    });
  });

  it('QA R110: a refund threshold that is not a number is refused as such, once, and not sent', () => {
    const host = render([], policy({ refundAdminThreshold: 50000 }));
    document.body.appendChild(host);
    try {
      const input = host.querySelector<HTMLInputElement>('#refundThreshold')!;
      typeKeys(input, ['5', 'e'], () => fixture.detectChanges());
      expect(input.validity.badInput).toBeTrue();
      fixture.componentInstance.saveRefundThreshold(input.value);
      expect(api.updatePolicy).not.toHaveBeenCalled();
      expect(host.querySelector('#refundThreshold-invalid-msg')?.textContent).toBe(
        'COMMON.NUMBER_INVALID',
      );
      expect(toast.error).toHaveBeenCalledOnceWith('COMMON.NUMBER_INVALID');
    } finally {
      host.remove();
    }
  });

  it('the refund threshold: a whole amount is saved, anything else is refused before it is sent', () => {
    const host = render([], policy({ refundAdminThreshold: 50000 }));
    api.updatePolicy.and.returnValue(
      of({ data: policy({ refundAdminThreshold: 20000 }) }) as never,
    );
    const input = host.querySelector<HTMLInputElement>('#refundThreshold')!;
    expect(input.value).toBe('50000');

    fixture.componentInstance.saveRefundThreshold('-5');
    fixture.componentInstance.saveRefundThreshold('12.5');
    fixture.componentInstance.saveRefundThreshold('');
    expect(api.updatePolicy).not.toHaveBeenCalled();
    expect(toast.error).toHaveBeenCalledTimes(3);

    // A blank threshold is marked on the field and nothing is sent.
    input.value = '';
    expectEmptySubmitRefusal(fixture, {
      button: '[data-testid="policy-refund-threshold-save"]',
      sent: api.updatePolicy,
    });

    fixture.componentInstance.saveRefundThreshold('20000');
    expect(api.updatePolicy).toHaveBeenCalledOnceWith({
      refundAdminThreshold: 20000,
      policyVersion: undefined,
    });
  });

  it('a policy changed by someone else: the screen reads the current one again', () => {
    render([], policy({ refundAdminThreshold: 50000, policyVersion: 4 }));
    api.updatePolicy.and.returnValue(
      throwError(() => ({ status: 409, error: { message: 'Modifiée entre-temps' } })),
    );
    api.policy.and.returnValue(
      of({ data: policy({ refundAdminThreshold: 20000, policyVersion: 5 }) }) as never,
    );
    fixture.componentInstance.saveRefundThreshold('90000');
    expect(api.updatePolicy).toHaveBeenCalledOnceWith({
      refundAdminThreshold: 90000,
      policyVersion: 4,
    });
    expect(toast.error).toHaveBeenCalledWith('Modifiée entre-temps');
    expect(fixture.componentInstance.policy()?.refundAdminThreshold).toBe(20000);
    expect(fixture.componentInstance.policy()?.policyVersion).toBe(5);
  });

  it('a form opened on the defaults says so: the server refuses it once somebody has saved', () => {
    render([], policy({ refundAdminThreshold: 50000, policyVersion: -1 }));
    api.updatePolicy.and.returnValue(of({ data: policy({ policyVersion: 0 }) }) as never);
    fixture.componentInstance.saveRefundThreshold('20000');
    expect(api.updatePolicy).toHaveBeenCalledOnceWith({
      refundAdminThreshold: 20000,
      policyVersion: -1,
    });
  });

  it('the policy is read-only for whoever is not a hospital admin', () => {
    const host = render([], policy({ canEdit: false }));
    expect(
      host.querySelector<HTMLInputElement>('[data-testid="policy-auto-consultation"]')!.disabled,
    ).toBeTrue();
    fixture.componentInstance.setAutoConsultation(true);
    fixture.componentInstance.setRefundReason('GOODWILL', true);
    fixture.componentInstance.saveRefundThreshold('0');
    expect(api.updatePolicy).not.toHaveBeenCalled();
  });

  it('fits 1366, 1024, 768 and 390 px without a sideways scroll', () => {
    const host = render([
      deferral({
        reason: 'Motif-très-long-sans-espace-'.repeat(12),
        medicationName: 'Amoxicilline-acide-clavulanique-'.repeat(6),
      }),
    ]);
    click(host, 'deferral-approve-d-1');
    for (const width of [1366, 1024, 768, 390, 320]) {
      host.style.width = `${width}px`;
      expect(host.scrollWidth)
        .withContext(`${width}px`)
        .toBeLessThanOrEqual(host.clientWidth + 1);
    }
  });
});

describe('BillingDeferralChoiceComponent (policy rule 6: the counter)', () => {
  let api: jasmine.SpyObj<BillingDeferralService>;
  let toast: jasmine.SpyObj<ToastService>;
  let fixture: ComponentFixture<BillingDeferralChoiceComponent>;

  function render(open: BillingDeferral[], onOpenStay = false): HTMLElement {
    api.counter.and.returnValue(of({ data: { onOpenStay, open } }) as never);
    TestBed.configureTestingModule({
      imports: [BillingDeferralChoiceComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: BillingDeferralService, useValue: api },
        { provide: ToastService, useValue: toast },
      ],
    });
    fixture = TestBed.createComponent(BillingDeferralChoiceComponent);
    fixture.componentRef.setInput('prescriptionId', 'rx-1');
    fixture.componentRef.setInput('idPrefix', 'hand-over-deferral');
    document.body.appendChild(fixture.nativeElement);
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  beforeEach(() => {
    api = apiSpy();
    toast = toastSpy();
  });

  afterEach(() => fixture?.nativeElement.remove());

  it('no deferral without an approver: with nothing chosen the fill does not leave, and the option is marked', () => {
    const host = render([]);
    expect(api.counter).toHaveBeenCalledOnceWith('rx-1');
    expect(fixture.componentInstance.choice()).toBeNull();
    expect(toast.error).toHaveBeenCalledWith('PHARMACY_MONEY.DEFERRAL.CHOICE_REQUIRED');
    expect(
      host.querySelector('#hand-over-deferral-mode-urgency')!.getAttribute('aria-invalid'),
    ).toBe('true');
    // The pharmacist has no « à facturer » reason box of their own any more.
    expect(host.querySelector('[data-testid="hand-over-defer-reason"]')).toBeNull();
    expect(host.querySelector('[data-testid="deferral-provisional"]')).not.toBeNull();
  });

  it('an inpatient item goes on the stay: nothing to choose, nothing to approve', () => {
    const host = render([], true);
    expect(host.querySelector('[data-testid="deferral-open-stay"]')).not.toBeNull();
    expect(host.querySelector('[data-testid="deferral-use-urgency"]')).toBeNull();
    expect(fixture.componentInstance.choice()).toEqual({});
  });

  it('a deferral somebody else approved is offered and travels with the fill', () => {
    const host = render([
      deferral({
        status: 'APPROVED',
        canDecide: false,
        canExecute: true,
        decidedByName: 'Mariam Comptable',
      }),
    ]);
    const use = host.querySelector<HTMLInputElement>('[data-testid="deferral-use-approved"]')!;
    expect(use.checked).toBeTrue();
    expect(fixture.componentInstance.choice()).toEqual({ billingDeferralId: 'd-1' });
  });

  it('never the same person: whoever approved it cannot hand the fill over on it', () => {
    const host = render([deferral({ status: 'APPROVED', canDecide: false, canExecute: false })]);
    expect(
      host.querySelector<HTMLInputElement>('[data-testid="deferral-use-approved"]')!.disabled,
    ).toBeTrue();
    expect(host.querySelector('[data-testid="deferral-own-approval"]')).not.toBeNull();
    expect(fixture.componentInstance.choice()).toBeNull();
  });

  it('the pharmacist asks; the request waits for another person and is not a way out', () => {
    const host = render([]);
    api.request.and.returnValue(of({ data: deferral({ canDecide: false }) }) as never);
    const component = fixture.componentInstance;

    component.ask();
    expect(api.request).not.toHaveBeenCalled();
    expect(
      host.querySelector('#hand-over-deferral-request-reason')!.getAttribute('aria-invalid'),
    ).toBe('true');

    component.requestKind = 'THIRD_PARTY_COVER';
    component.requestReason = '  Bon AMU présenté ';
    component.requestCover = ' AMU-42 ';
    api.counter.and.returnValue(
      of({
        data: {
          onOpenStay: false,
          open: [deferral({ canDecide: false, kind: 'THIRD_PARTY_COVER' })],
        },
      }) as never,
    );
    component.ask();
    fixture.detectChanges();
    expect(api.request).toHaveBeenCalledOnceWith({
      prescriptionId: 'rx-1',
      kind: 'THIRD_PARTY_COVER',
      reason: 'Bon AMU présenté',
      coverReference: 'AMU-42',
    });
    expect(host.querySelector('[data-testid="deferral-pending"]')).not.toBeNull();
    expect(component.choice()).toBeNull();
  });

  it('an urgency override needs its reason, and travels as an override', () => {
    const host = render([]);
    const component = fixture.componentInstance;
    host.querySelector<HTMLInputElement>('[data-testid="deferral-use-urgency"]')!.click();
    fixture.detectChanges();
    expect(component.choice()).toBeNull();
    expect(
      host.querySelector('#hand-over-deferral-urgency-reason')!.getAttribute('aria-invalid'),
    ).toBe('true');

    component.urgencyReason = '  Crise d’asthme, caisse fermée ';
    expect(component.choice()).toEqual({ billingUrgencyReason: 'Crise d’asthme, caisse fermée' });
  });

  it('fits 390 px without a sideways scroll', () => {
    const host = render([]);
    host.querySelector<HTMLInputElement>('[data-testid="deferral-use-urgency"]')!.click();
    fixture.detectChanges();
    // 320 as well: CI's fonts are wider than a desktop's, and an untranslated key is one long word.
    for (const width of [768, 390, 320]) {
      host.style.width = `${width}px`;
      expect(host.scrollWidth)
        .withContext(`${width}px`)
        .toBeLessThanOrEqual(host.clientWidth + 1);
    }
  });
});
