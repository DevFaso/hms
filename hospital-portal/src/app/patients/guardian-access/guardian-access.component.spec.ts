import { ComponentFixture, TestBed } from '@angular/core/testing';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideHttpClient } from '@angular/common/http';

import { GuardianAccessComponent, GuardianAccessOverview } from './guardian-access.component';
import { RoleContextService } from '../../core/role-context.service';
import { ToastService } from '../../core/toast.service';
import { expectEmptySubmitRefusal } from '../../testing/form-refusal-behaviour';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

/**
 * QA D4803 (r82): the desk gives a parent access to a minor's record once the parent read back the code sent to their
 * own account's phone, withdraws it and re-opens sharing (from 15 with the patient agreeing). The desk sees a masked
 * phone, never a name or a username.
 */
describe('GuardianAccessComponent', () => {
  let fixture: ComponentFixture<GuardianAccessComponent>;
  let http: HttpTestingController;
  let toast: jasmine.SpyObj<ToastService>;

  const overview = (over: Partial<GuardianAccessOverview> = {}): GuardianAccessOverview => ({
    patientId: 'p-1',
    minor: true,
    ageBand: 'AGE_15_17',
    sharingClosed: true,
    grants: [
      {
        grantId: 'g-1',
        holderMaskedPhone: '+226*****33',
        relationship: 'PARENT',
        guardianRelationship: 'MOTHER',
        status: 'ACTIVE',
        verifiedParentOrGuardian: true,
        verifiedAt: '2026-11-28T09:00:00',
        grantedAtDesk: true,
        documentType: 'BIRTH_CERTIFICATE',
        documentReferenceEnding: '…0042',
        grantedAt: '2026-11-28T09:00:00',
      },
    ],
    withdrawals: [
      {
        grantId: 'g-0',
        holderMaskedPhone: '+226*****44',
        relationship: 'PARENT',
        revokedAt: '2026-11-01T09:00:00',
        revocationReason: 'Décision du juge des enfants',
      },
    ],
    ...over,
  });

  function setUp(desk: boolean): void {
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error', 'info']);
    TestBed.configureTestingModule({
      imports: [GuardianAccessComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: RoleContextService, useValue: { hasAnyActiveRole: () => desk } },
        { provide: ToastService, useValue: toast },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(GuardianAccessComponent);
    document.body.appendChild(fixture.nativeElement);
    fixture.componentRef.setInput('patientId', 'p-1');
    fixture.detectChanges();
  }

  /** ngModel writes the controls a tick later; the submit guard reads them at click time. */
  const settle = async (): Promise<void> => {
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
  };

  const el = (testid: string): HTMLElement | null =>
    (fixture.nativeElement as HTMLElement).querySelector(`[data-testid="${testid}"]`);

  async function fillCheck(): Promise<void> {
    const c = fixture.componentInstance;
    c.onRelationship('FATHER');
    c.documentType.set('NATIONAL_ID_CARD');
    c.documentReference.set(' B1234567 ');
    c.inPersonChecked.set(true);
    fixture.detectChanges();
  }

  /** The code goes to the parent's own account, and the parent reads it back. */
  async function sendAndConfirmCode(): Promise<void> {
    fixture.componentInstance.onHolder('papa.issa');
    fixture.detectChanges();
    await settle();
    (el('guardian-send-code') as HTMLButtonElement).click();
    const sent = http.expectOne('/patients/p-1/guardian-access/holder-code');
    expect(sent.request.body).toEqual({ holderIdentifier: 'papa.issa', relationship: 'FATHER' });
    sent.flush({
      challengeId: 'ch-1',
      maskedPhone: '+•••••••••33',
      relationship: 'FATHER',
      expiresAt: '2026-11-28T10:05:00',
    });
    fixture.detectChanges();
    expect(el('guardian-code-sent')).not.toBeNull();
    fixture.componentInstance.code.set('123456');
    fixture.detectChanges();
    await settle();
    (el('guardian-confirm-code') as HTMLButtonElement).click();
    const confirm = http.expectOne('/patients/phone-verification/confirm');
    expect(confirm.request.body).toEqual({ challengeId: 'ch-1', code: '123456' });
    confirm.flush({ challengeId: 'ch-1', maskedPhone: '+•••••••••33', verified: true });
    fixture.detectChanges();
  }

  afterEach(() => {
    http.verify();
    (fixture?.nativeElement as HTMLElement | undefined)?.remove();
  });

  it('reads nothing and shows nothing for a role the endpoint refuses', async () => {
    setUp(false);
    http.expectNone('/patients/p-1/guardian-access');
    expect(el('guardian-access')).toBeNull();
  });

  it('shows nothing for an adult patient', async () => {
    setUp(true);
    http
      .expectOne('/patients/p-1/guardian-access')
      .flush(overview({ minor: false, ageBand: 'ADULT', grants: [] }));
    fixture.detectChanges();
    expect(el('guardian-access')).toBeNull();
  });

  it('lists the grants by masked phone, with the verified mark, the withdrawals and the closed sharing', async () => {
    setUp(true);
    http.expectOne('/patients/p-1/guardian-access').flush(overview());
    fixture.detectChanges();
    expect(el('guardian-grant-g-1')?.textContent).toContain('GUARDIAN_ACCESS.HOLDER_PHONE');
    expect(el('guardian-verified')).not.toBeNull();
    expect(el('guardian-withdrawal-g-0')?.textContent).toContain('COMMON.REASON_VALUE');
    expect(el('guardian-sharing-closed')).not.toBeNull();
    expect(el('guardian-band')?.textContent).toContain('GUARDIAN_ACCESS.BAND_AGE_15_17');
  });

  it('at a facility of another organisation, lists who holds an access but offers neither a grant nor the sharing', async () => {
    setUp(true);
    http.expectOne('/patients/p-1/guardian-access').flush(overview({ homeOrganisation: false }));
    fixture.detectChanges();
    expect(el('guardian-home-only')?.textContent).toContain('GUARDIAN_ACCESS.HOME_ONLY');
    expect(el('guardian-grant-g-1')).not.toBeNull();
    expect(el('guardian-grant')).toBeNull();
    expect(el('guardian-send-code')).toBeNull();
  });

  it('at the home facility, the grant form stays', async () => {
    setUp(true);
    http
      .expectOne('/patients/p-1/guardian-access')
      .flush(overview({ homeOrganisation: true, grants: [] }));
    fixture.detectChanges();
    expect(el('guardian-home-only')).toBeNull();
    expect(el('guardian-grant')).not.toBeNull();
  });

  it('gives access only once the check is recorded and the parent read back the code', async () => {
    setUp(true);
    http.expectOne('/patients/p-1/guardian-access').flush(overview({ grants: [] }));
    await fillCheck();
    expect(el('guardian-grant')?.getAttribute('data-submit-blocked'))
      .withContext('no code read back yet')
      .toBe('true');

    await sendAndConfirmCode();
    expect(el('guardian-code-confirmed')).not.toBeNull();
    expect(el('guardian-grant')?.getAttribute('data-submit-blocked')).toBeNull();
    await settle();
    (el('guardian-grant') as HTMLButtonElement).click();
    const req = http.expectOne('/patients/p-1/guardian-access/grants');
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual({
      relationship: 'FATHER',
      documentType: 'NATIONAL_ID_CARD',
      documentReference: 'B1234567',
      inPersonChecked: true,
      holderIdentifier: 'papa.issa',
      phoneVerificationId: 'ch-1',
    });
    req.flush(overview());
    expect(toast.success).toHaveBeenCalled();
    expect(fixture.componentInstance.inPersonChecked()).toBeFalse();
    expect(fixture.componentInstance.codeSent()).toBeNull();
  });

  it('a new holder or relationship needs a new code', async () => {
    setUp(true);
    http.expectOne('/patients/p-1/guardian-access').flush(overview({ grants: [] }));
    await fillCheck();
    await sendAndConfirmCode();
    fixture.componentInstance.onHolder('autre.compte');
    fixture.detectChanges();
    expect(fixture.componentInstance.codeConfirmed()).toBeFalse();
    expect(el('guardian-grant')?.getAttribute('data-submit-blocked')).toBe('true');
  });

  it('withdraws an access with a reason, and shows the server refusal otherwise', async () => {
    setUp(true);
    http.expectOne('/patients/p-1/guardian-access').flush(overview());
    fixture.detectChanges();
    await settle();
    (el('guardian-revoke-g-1') as HTMLButtonElement).click();
    fixture.componentInstance.revokeReason.set('Décision du juge');
    fixture.detectChanges();
    await settle();
    (el('guardian-revoke-confirm') as HTMLButtonElement).click();
    const req = http.expectOne('/patients/p-1/guardian-access/grants/g-1/revoke');
    expect(req.request.body).toEqual({ reason: 'Décision du juge' });
    req.flush({ message: 'Refusé' }, { status: 400, statusText: 'Bad Request' });
    expect(toast.error).toHaveBeenCalled();
  });

  it('re-opens a 15-17-year-old’s sharing only with the patient agreeing, and records a refusal', async () => {
    setUp(true);
    http.expectOne('/patients/p-1/guardian-access').flush(overview());
    await fillCheck();
    expect(el('guardian-sharing-reopen')?.getAttribute('data-submit-blocked'))
      .withContext('the parent alone')
      .toBe('true');
    await settle();
    (el('guardian-sharing-reopen') as HTMLButtonElement).click();
    http.expectNone('/patients/p-1/guardian-access/sharing/reopen');
    fixture.componentInstance.minorCoApproved.set(true);
    fixture.detectChanges();
    await settle();
    (el('guardian-sharing-reopen') as HTMLButtonElement).click();
    const reopen = http.expectOne('/patients/p-1/guardian-access/sharing/reopen');
    expect(reopen.request.body.relationship).toBe('FATHER');
    expect(reopen.request.body.minorCoApproved).toBeTrue();
    reopen.flush(overview({ sharingClosed: false }));
    fixture.detectChanges();
    expect(el('guardian-sharing-open')).not.toBeNull();

    fixture.componentInstance.relationship.set('MOTHER');
    fixture.componentInstance.refusalReason.set('NO_DOCUMENT');
    fixture.detectChanges();
    await settle();
    (el('guardian-refuse') as HTMLButtonElement).click();
    const refusal = http.expectOne('/patients/p-1/guardian-access/refusals');
    expect(refusal.request.body).toEqual({ relationship: 'MOTHER', reason: 'NO_DOCUMENT' });
    refusal.flush(null, { status: 204, statusText: 'No Content' });
    expect(toast.success).toHaveBeenCalledTimes(2);
  });

  it('under 15 the parent re-opens sharing alone', async () => {
    setUp(true);
    http.expectOne('/patients/p-1/guardian-access').flush(overview({ ageBand: 'UNDER_13' }));
    await fillCheck();
    expect(el('guardian-minor-agrees')).toBeNull();
    await settle();
    (el('guardian-sharing-reopen') as HTMLButtonElement).click();
    const reopen = http.expectOne('/patients/p-1/guardian-access/sharing/reopen');
    expect(reopen.request.body.minorCoApproved).toBeNull();
    reopen.flush(overview({ ageBand: 'UNDER_13', sharingClosed: false }));
  });

  it('an empty send-code, grant, refusal or re-opening is refused on its fields, and nothing is sent', async () => {
    setUp(true);
    http.expectOne('/patients/p-1/guardian-access').flush(overview());
    await settle();

    expect(
      expectEmptySubmitRefusal(fixture, { button: '[data-testid="guardian-send-code"]' }),
    ).toEqual(['guardianHolder']);
    await settle();
    expect(expectEmptySubmitRefusal(fixture, { button: '[data-testid="guardian-grant"]' })).toEqual(
      jasmine.arrayContaining(['guardianRelationship', 'guardianDocType', 'guardianDocRef']),
    );
    await settle();
    expect(
      expectEmptySubmitRefusal(fixture, { button: '[data-testid="guardian-sharing-reopen"]' }),
    ).toEqual(
      jasmine.arrayContaining(['guardianRelationship', 'guardianDocType', 'guardianDocRef']),
    );
    await settle();
    expect(
      expectEmptySubmitRefusal(fixture, { button: '[data-testid="guardian-refuse"]' }),
    ).toEqual(['guardianRefusalReason']);
    http.expectNone((r) => r.method === 'POST');
  });

  it('an empty code or withdrawal reason is refused on its field, and nothing is sent', async () => {
    setUp(true);
    http.expectOne('/patients/p-1/guardian-access').flush(overview());
    fixture.componentInstance.onRelationship('FATHER');
    fixture.componentInstance.codeSent.set({
      challengeId: 'ch-1',
      maskedPhone: '+•••33',
      relationship: 'FATHER',
      expiresAt: '2026-11-28T10:05:00',
    });
    fixture.componentInstance.startRevoke('g-1');
    await settle();
    expect(
      expectEmptySubmitRefusal(fixture, { button: '[data-testid="guardian-confirm-code"]' }),
    ).toEqual(['guardianCode']);
    await settle();
    expect(
      expectEmptySubmitRefusal(fixture, { button: '[data-testid="guardian-revoke-confirm"]' }),
    ).toEqual(['guardianRevokeReason']);
    http.expectNone((r) => r.method === 'POST');
  });
});
