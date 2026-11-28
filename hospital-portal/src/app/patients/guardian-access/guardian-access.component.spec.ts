import { ComponentFixture, TestBed } from '@angular/core/testing';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideHttpClient } from '@angular/common/http';
import { TranslateModule } from '@ngx-translate/core';

import { GuardianAccessComponent, GuardianAccessOverview } from './guardian-access.component';
import { RoleContextService } from '../../core/role-context.service';
import { ToastService } from '../../core/toast.service';

/** QA D4803 (r82): the desk gives a parent access to a minor's record, withdraws it and re-opens sharing. */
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
        holderName: 'Awa Sawadogo',
        holderUsername: 'awa.mere',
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
    ...over,
  });

  function setUp(desk: boolean): void {
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error', 'info']);
    TestBed.configureTestingModule({
      imports: [GuardianAccessComponent, TranslateModule.forRoot()],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: RoleContextService, useValue: { hasAnyActiveRole: () => desk } },
        { provide: ToastService, useValue: toast },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(GuardianAccessComponent);
    fixture.componentRef.setInput('patientId', 'p-1');
    fixture.detectChanges();
  }

  const el = (testid: string): HTMLElement | null =>
    (fixture.nativeElement as HTMLElement).querySelector(`[data-testid="${testid}"]`);

  function fillCheck(): void {
    const c = fixture.componentInstance;
    c.relationship.set('FATHER');
    c.documentType.set('NATIONAL_ID_CARD');
    c.documentReference.set(' B1234567 ');
    c.inPersonChecked.set(true);
    fixture.detectChanges();
  }

  afterEach(() => http.verify());

  it('reads nothing and shows nothing for a role the endpoint refuses', () => {
    setUp(false);
    http.expectNone('/patients/p-1/guardian-access');
    expect(el('guardian-access')).toBeNull();
  });

  it('shows nothing for an adult patient', () => {
    setUp(true);
    http
      .expectOne('/patients/p-1/guardian-access')
      .flush(overview({ minor: false, ageBand: 'ADULT', grants: [] }));
    fixture.detectChanges();
    expect(el('guardian-access')).toBeNull();
  });

  it('lists the grants with the verified mark and the closed sharing, no content', () => {
    setUp(true);
    http.expectOne('/patients/p-1/guardian-access').flush(overview());
    fixture.detectChanges();
    expect(el('guardian-grant-g-1')?.textContent).toContain('Awa Sawadogo');
    expect(el('guardian-verified')).not.toBeNull();
    expect(el('guardian-sharing-closed')).not.toBeNull();
    expect(el('guardian-band')?.textContent).toContain('GUARDIAN_ACCESS.BAND_AGE_15_17');
  });

  it('gives access only once the in-person check is recorded, and sends it trimmed', () => {
    setUp(true);
    http.expectOne('/patients/p-1/guardian-access').flush(overview({ grants: [] }));
    fixture.componentInstance.holderIdentifier.set('papa.issa');
    fixture.detectChanges();
    expect((el('guardian-grant') as HTMLButtonElement).disabled).toBeTrue();

    fillCheck();
    expect((el('guardian-grant') as HTMLButtonElement).disabled).toBeFalse();
    (el('guardian-grant') as HTMLButtonElement).click();
    const req = http.expectOne('/patients/p-1/guardian-access/grants');
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual({
      relationship: 'FATHER',
      documentType: 'NATIONAL_ID_CARD',
      documentReference: 'B1234567',
      inPersonChecked: true,
      holderIdentifier: 'papa.issa',
    });
    req.flush(overview());
    expect(toast.success).toHaveBeenCalled();
    expect(fixture.componentInstance.inPersonChecked()).toBeFalse();
  });

  it('withdraws an access with a reason, and shows the server refusal otherwise', () => {
    setUp(true);
    http.expectOne('/patients/p-1/guardian-access').flush(overview());
    fixture.detectChanges();
    (el('guardian-revoke-g-1') as HTMLButtonElement).click();
    fixture.componentInstance.revokeReason.set('Décision du juge');
    fixture.detectChanges();
    (el('guardian-revoke-confirm') as HTMLButtonElement).click();
    const req = http.expectOne('/patients/p-1/guardian-access/grants/g-1/revoke');
    expect(req.request.body).toEqual({ reason: 'Décision du juge' });
    req.flush({ message: 'Refusé' }, { status: 400, statusText: 'Bad Request' });
    expect(toast.error).toHaveBeenCalled();
  });

  it('re-opens sharing with the parent present, and records a refusal', () => {
    setUp(true);
    http.expectOne('/patients/p-1/guardian-access').flush(overview());
    fillCheck();
    (el('guardian-sharing-reopen') as HTMLButtonElement).click();
    const reopen = http.expectOne('/patients/p-1/guardian-access/sharing/reopen');
    expect(reopen.request.body.relationship).toBe('FATHER');
    reopen.flush(overview({ sharingClosed: false }));
    fixture.detectChanges();
    expect(el('guardian-sharing-open')).not.toBeNull();

    fixture.componentInstance.relationship.set('MOTHER');
    fixture.componentInstance.refusalReason.set('NO_DOCUMENT');
    fixture.detectChanges();
    (el('guardian-refuse') as HTMLButtonElement).click();
    const refusal = http.expectOne('/patients/p-1/guardian-access/refusals');
    expect(refusal.request.body).toEqual({ relationship: 'MOTHER', reason: 'NO_DOCUMENT' });
    refusal.flush(null, { status: 204, statusText: 'No Content' });
    expect(toast.success).toHaveBeenCalledTimes(2);
  });
});
