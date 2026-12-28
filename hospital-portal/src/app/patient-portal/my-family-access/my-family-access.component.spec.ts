import { HttpErrorResponse } from '@angular/common/http';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { of, throwError } from 'rxjs';
import { MyFamilyAccessComponent } from './my-family-access.component';
import {
  PatientPortalService,
  PatientProfileDTO,
  ProxyResponse,
} from '../../services/patient-portal.service';
import { ToastService } from '../../core/toast.service';
import { PortalRights } from '../minor-rights';
import { expectFieldsMarked } from '../../testing/form-refusal-behaviour';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('MyFamilyAccessComponent', () => {
  let component: MyFamilyAccessComponent;
  let fixture: ComponentFixture<MyFamilyAccessComponent>;

  const mockPortalService = {
    getMyProxies: () => of([]),
    getMyEndedProxies: () => of([]),
    getMyProfile: () => of({ id: 'p-1' }),
    getMyProxyAccess: () => of([]),
    grantProxy: () => of({}),
    revokeProxy: () => of({}),
  };

  const mockToast = {
    success: jasmine.createSpy('success'),
    error: jasmine.createSpy('error'),
  };

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [MyFamilyAccessComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        { provide: PatientPortalService, useValue: mockPortalService },
        { provide: ToastService, useValue: mockToast },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(MyFamilyAccessComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  });

  it('should create', () => {
    expect(component).toBeTruthy();
  });

  it('should default to granted tab', () => {
    expect(component.activeTab()).toBe('granted');
  });

  it('should toggle grant form', () => {
    expect(component.showGrantForm()).toBe(false);
    component.showGrantForm.set(true);
    expect(component.showGrantForm()).toBe(true);
  });

  it('should not grant when fields missing', () => {
    component.form = { proxyUsername: '', relationship: '', permissions: 'ALL' };
    component.grantAccess();
    expect(mockToast.error).toHaveBeenCalled();
  });

  it('QA D1464: a typed past end date is refused on its field; nothing is sent', () => {
    const grant = spyOn(mockPortalService, 'grantProxy').and.callThrough();
    component.form = {
      proxyUsername: 'marie',
      relationship: 'PARENT',
      permissions: 'ALL',
    } as typeof component.form;
    component.expiresOn = '2020-01-01';
    component.grantAccess();
    expect(grant).not.toHaveBeenCalled();
    expect(mockToast.error).toHaveBeenCalled();
  });
});

/* ── P1 #9: canonical VIEW_* scopes + drill-in to the proxy data viewer ── */

describe('MyFamilyAccessComponent — proxy scopes and drill-in', () => {
  let fixture: ComponentFixture<MyFamilyAccessComponent>;
  let component: MyFamilyAccessComponent;
  let portal: jasmine.SpyObj<PatientPortalService>;
  let toast: jasmine.SpyObj<ToastService>;

  const received: ProxyResponse = {
    id: 'g-1',
    grantorPatientId: 'p-77',
    grantorName: 'Awa Diallo',
    proxyUserId: 'u-2',
    proxyUsername: 'caregiver.sam',
    proxyDisplayName: 'Sam Kabore',
    relationship: 'CAREGIVER',
    status: 'ACTIVE',
    permissions: 'ALL',
    expiresAt: null,
    revokedAt: null,
    notes: null,
    createdAt: '2026-08-01T10:00:00',
  };

  const grantorView = { ...received, proxyDisplayName: received.proxyUsername };

  beforeEach(async () => {
    portal = jasmine.createSpyObj<PatientPortalService>('PatientPortalService', [
      'getMyProxies',
      'getMyEndedProxies',
      'getMyProfile',
      'getMyProxyAccess',
      'grantProxy',
      'revokeProxy',
    ]);
    portal.getMyProfile.and.returnValue(of({ id: 'p-1' } as PatientProfileDTO));
    portal.getMyProxies.and.returnValue(of([]));
    portal.getMyEndedProxies.and.returnValue(of([]));
    portal.getMyProxyAccess.and.returnValue(of([received]));
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error', 'info']);

    await TestBed.configureTestingModule({
      imports: [MyFamilyAccessComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        { provide: PatientPortalService, useValue: portal },
        { provide: ToastService, useValue: toast },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(MyFamilyAccessComponent);
    component = fixture.componentInstance;
  });

  it('offers only canonical VIEW_* scopes in the permissions picker', () => {
    fixture.detectChanges();
    component.showGrantForm.set(true);
    fixture.detectChanges();

    const values = Array.from(
      fixture.nativeElement.querySelectorAll('select') as NodeListOf<HTMLSelectElement>,
    )
      .flatMap((sel) => Array.from(sel.options))
      .map((o) => o.value)
      .filter((v) => v.includes('APPOINTMENTS') || v.includes('BILLING') || v.includes('RECORDS'));

    expect(values.length).toBeGreaterThan(0);
    values.forEach((v) => expect(v.startsWith('VIEW_')).toBeTrue());
  });

  it('shows the grantor name on received access and the supplied identifier on granted access', () => {
    portal.getMyProxies.and.returnValue(of([{ ...grantorView, id: 'granted' }]));
    fixture.detectChanges();
    const text = fixture.nativeElement.textContent;
    component.switchToReceived();
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain(received.grantorName);
    expect(text).toContain(received.proxyUsername);
    expect(text).not.toContain(received.proxyDisplayName);
  });

  it('grants access with the selected canonical scope', () => {
    fixture.detectChanges();
    portal.grantProxy.and.returnValue(of(received));

    component.form = {
      proxyUsername: 'caregiver.sam',
      relationship: 'CAREGIVER',
      permissions: 'VIEW_APPOINTMENTS',
    };
    component.grantAccess();

    expect(portal.grantProxy).toHaveBeenCalledWith(
      jasmine.objectContaining({ permissions: 'VIEW_APPOINTMENTS' }),
    );
    expect(toast.success).toHaveBeenCalled();
  });

  it('policy 2026-11-20: the tuberculosis scope is sent only when the patient ticks it, and « tout » alone never carries it', () => {
    fixture.detectChanges();
    portal.grantProxy.and.returnValue(of(received));
    component.form = { proxyUsername: 'awa', relationship: 'SPOUSE', permissions: 'ALL' };
    component.grantAccess();
    expect(portal.grantProxy.calls.mostRecent().args[0].permissions).toBe('ALL');

    component.showGrantForm.set(true);
    fixture.detectChanges();
    const box = (fixture.nativeElement as HTMLElement).querySelector<HTMLInputElement>(
      '[data-testid="proxy-tb-scope"]',
    )!;
    box.checked = true;
    box.dispatchEvent(new Event('change'));
    component.form = { proxyUsername: 'awa', relationship: 'SPOUSE', permissions: 'VIEW_RECORDS' };
    component.grantAccess();

    expect(portal.grantProxy.calls.mostRecent().args[0].permissions).toBe(
      'VIEW_RECORDS,VIEW_TUBERCULOSIS',
    );
    // The box is cleared with the form: the next grant does not inherit it.
    expect(component.shareTuberculosis()).toBeFalse();
  });

  it('policy 2026-11-20: a grant with the tuberculosis scope is listed with its base scope and the scope in words', () => {
    expect(component.baseScopes('ALL,VIEW_TUBERCULOSIS')).toBe('ALL');
    expect(component.sharesTuberculosis('ALL,VIEW_TUBERCULOSIS')).toBeTrue();
    expect(component.baseScopes('VIEW_APPOINTMENTS,VIEW_MEDICATIONS,VIEW_LAB_RESULTS')).toBe(
      'VIEW_APPOINTMENTS,VIEW_MEDICATIONS,VIEW_LAB_RESULTS',
    );
    expect(component.sharesTuberculosis('ALL')).toBeFalse();
    expect(component.sharesTuberculosis(null)).toBeFalse();
  });

  // #948 review: the expiry is checked against the server's UTC clock and
  // listed back through serverTime, so the end of the picked day is sent as
  // the reader's 23:59:59 on the UTC clock, not as the wall clock.
  it('sends the expiry as the end of the reader day on the UTC clock', () => {
    fixture.detectChanges();
    portal.grantProxy.and.returnValue(of(received));
    component.form = {
      proxyUsername: 'caregiver.sam',
      relationship: 'CAREGIVER',
      permissions: 'VIEW_APPOINTMENTS',
    };
    component.expiresOn = '2099-10-24';
    component.grantAccess();

    const endOfDay = new Date(2099, 9, 24, 23, 59, 59);
    const sent = portal.grantProxy.calls.mostRecent().args[0];
    expect(sent.expiresAt).toBe(endOfDay.toISOString().slice(0, 19));
    expect(new Date(`${sent.expiresAt}Z`).getTime()).toBe(endOfDay.getTime());
  });

  it('offers today in the reader zone as the earliest expiry', () => {
    const d = new Date();
    const p = (n: number) => String(n).padStart(2, '0');
    expect(component.minExpiry).toBe(`${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`);
  });

  it('links each received grant to its proxy data viewer', () => {
    fixture.detectChanges();
    component.switchToReceived();
    fixture.detectChanges();

    const link = fixture.nativeElement.querySelector(
      '[data-testid="view-data-p-77"]',
    ) as HTMLAnchorElement;
    expect(link).not.toBeNull();
    expect(link.getAttribute('href')).toBe('/my-family-access/p-77');
  });

  it('QA D893: an unknown username says so, in the server message, not a generic failure', () => {
    component.showGrantForm.set(true);
    fixture.detectChanges();
    const message = "Aucun compte ne porte l'identifiant inconnu.xyz.";
    portal.grantProxy.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 404, error: { message } })),
    );
    component.form = {
      proxyUsername: 'inconnu.xyz',
      relationship: 'CAREGIVER',
      permissions: 'ALL',
    };
    component.grantAccess();
    expect(toast.error).toHaveBeenCalledWith(message);
    expect(component.granting()).toBeFalse();
    // r81 D4266: the refusal is said under the identifier too.
    expectFieldsMarked(fixture, { 'family-proxy-username': message });
  });

  it('QA D893: a 404 without a message still names the unknown user', () => {
    fixture.detectChanges();
    portal.grantProxy.and.returnValue(throwError(() => new HttpErrorResponse({ status: 404 })));
    component.form = {
      proxyUsername: 'inconnu.xyz',
      relationship: 'CAREGIVER',
      permissions: 'ALL',
    };
    component.grantAccess();
    expect(toast.error).toHaveBeenCalledWith('PORTAL.FAMILY.USER_NOT_FOUND');
  });

  it('QA D893: a server error keeps the generic failure (no technical text)', () => {
    fixture.detectChanges();
    portal.grantProxy.and.returnValue(
      throwError(
        () => new HttpErrorResponse({ status: 500, error: { message: 'NullPointerException' } }),
      ),
    );
    component.form = { proxyUsername: 'sam', relationship: 'CAREGIVER', permissions: 'ALL' };
    component.grantAccess();
    expect(toast.error).toHaveBeenCalledWith('PORTAL.FAMILY.GRANT_FAILED');
  });

  it('surfaces a toast when revoking fails', () => {
    fixture.detectChanges();
    portal.revokeProxy.and.returnValue(throwError(() => new Error('500')));
    component.revokeAccess('g-1');
    expect(toast.error).toHaveBeenCalled();
  });

  // QA D1197 (round 22): "Révoquer" acted on one click and dropped focus to BODY.
  it('QA D1197: revoking asks for a confirmation; Cancel keeps the access, Confirm revokes', async () => {
    const granted = { ...grantorView, id: 'proxy-9' };
    portal.getMyProxies.and.returnValue(of([granted]));
    portal.revokeProxy.and.returnValue(of(undefined));
    const host = fixture.nativeElement as HTMLElement;
    document.body.appendChild(host);
    try {
      fixture.detectChanges();
      const revoke = host.querySelector<HTMLButtonElement>('[data-testid="revoke-proxy-proxy-9"]')!;
      revoke.focus();
      revoke.click();
      fixture.detectChanges();
      expect(portal.revokeProxy).withContext('one click no longer revokes').not.toHaveBeenCalled();
      const dialog = host.querySelector<HTMLElement>('[data-testid="confirm-dialog"]')!;
      expect(dialog.getAttribute('role')).toBe('dialog');
      expect(dialog.textContent).toContain(received.proxyUsername);
      host.querySelector<HTMLButtonElement>('[data-testid="confirm-dialog-cancel"]')!.click();
      fixture.detectChanges();
      expect(host.querySelector('[data-testid="confirm-dialog"]')).toBeNull();
      expect(document.activeElement).toBe(revoke);
      expect(portal.revokeProxy).not.toHaveBeenCalled();

      revoke.click();
      fixture.detectChanges();
      host.querySelector<HTMLButtonElement>('[data-testid="confirm-dialog-confirm"]')!.click();
      fixture.detectChanges();
      expect(portal.revokeProxy).toHaveBeenCalledOnceWith('proxy-9');
      expect(host.querySelector('[data-testid="confirm-dialog"]')).toBeNull();
    } finally {
      host.remove();
    }
  });

  // ── QA D4269: a minor's own account ──

  function rightsOf(band: PortalRights['band'], revoke: boolean): PortalRights {
    return {
      band,
      grantFamilyAccess: band === 'ADULT',
      revokeFamilyAccess: revoke,
      closeSharing: band === 'ADULT' || band === 'AGE_15_17',
      reopenSharing: band === 'ADULT',
      withdrawContactConsent: band === 'ADULT' || band === 'AGE_15_17',
      giveContactConsent: band === 'ADULT',
    };
  }

  function testId(id: string): HTMLElement | null {
    return (fixture.nativeElement as HTMLElement).querySelector(`[data-testid="${id}"]`);
  }

  it('QA D4269: a child under 13 is offered no grant and no withdrawal, and is told who acts', () => {
    portal.getMyProxies.and.returnValue(of([{ ...grantorView, id: 'g-1' }]));
    portal.getMyProfile.and.returnValue(
      of({ id: 'p-1', portalRights: rightsOf('UNDER_13', false) } as PatientProfileDTO),
    );
    fixture.detectChanges();

    expect(testId('grant-access-toggle')).toBeNull();
    expect(testId('revoke-proxy-g-1')).toBeNull();
    expect(testId('minor-rights-notice')?.textContent).toContain('MINOR_RIGHTS.UNDER_13');
    // The form cannot be opened from code either.
    component.showGrantForm.set(true);
    fixture.detectChanges();
    expect((fixture.nativeElement as HTMLElement).querySelector('.grant-form')).toBeNull();
  });

  it('QA D4269: at 15 to 17 a grant is not offered, a withdrawal is, with the explanation', () => {
    portal.getMyProxies.and.returnValue(of([{ ...grantorView, id: 'g-1' }]));
    portal.getMyProfile.and.returnValue(
      of({ id: 'p-1', portalRights: rightsOf('AGE_15_17', true) } as PatientProfileDTO),
    );
    fixture.detectChanges();

    expect(testId('grant-access-toggle')).toBeNull();
    expect(testId('revoke-proxy-g-1')).not.toBeNull();
    expect(testId('minor-rights-notice')?.textContent).toContain('MINOR_RIGHTS.FAMILY_15_17');
  });

  it("QA D4269: at 15 to 17 a verified parent's access offers no withdrawal; an adult's does", () => {
    portal.getMyProxies.and.returnValue(
      of([
        { ...grantorView, id: 'g-1' },
        { ...grantorView, id: 'g-2', verifiedParentOrGuardian: true },
      ]),
    );
    portal.getMyProfile.and.returnValue(
      of({ id: 'p-1', portalRights: rightsOf('AGE_15_17', true) } as PatientProfileDTO),
    );
    fixture.detectChanges();
    expect(testId('revoke-proxy-g-1')).not.toBeNull();
    expect(testId('revoke-proxy-g-2')).toBeNull();

    component.rights.set(rightsOf('ADULT', true));
    fixture.detectChanges();
    expect(testId('revoke-proxy-g-2')).not.toBeNull();
  });

  it('QA D4269: an adult, and an account whose rights are not known, keep every action and see no notice', () => {
    portal.getMyProxies.and.returnValue(of([{ ...grantorView, id: 'g-1' }]));
    fixture.detectChanges();
    expect(testId('grant-access-toggle')).not.toBeNull();
    expect(testId('revoke-proxy-g-1')).not.toBeNull();
    expect(testId('minor-rights-notice')).toBeNull();

    component.rights.set(rightsOf('ADULT', true));
    fixture.detectChanges();
    expect(testId('grant-access-toggle')).not.toBeNull();
    expect(testId('minor-rights-notice')).toBeNull();
  });
  it('QA D6404/D6503: each access says who gave it and whether the parent was verified; a verified one ends at the desk', () => {
    portal.getMyProxies.and.returnValue(
      of([
        { ...grantorView, id: 'g-1', relationship: 'PARENT' },
        {
          ...grantorView,
          id: 'g-2',
          relationship: 'PARENT',
          verifiedParentOrGuardian: true,
          grantedAtDesk: true,
          relationshipVerifiedAt: '2026-11-25T10:00:00',
        },
        { ...grantorView, id: 'g-3' },
      ]),
    );
    portal.getMyProfile.and.returnValue(
      of({ id: 'p-1', portalRights: rightsOf('AGE_15_17', true) } as PatientProfileDTO),
    );
    fixture.detectChanges();

    expect(testId('proxy-verification-g-1')?.textContent).toContain(
      'PORTAL.FAMILY.MARK_NOT_VERIFIED',
    );
    expect(testId('proxy-verification-g-2')?.textContent).toContain(
      'PORTAL.FAMILY.MARK_VERIFIED_PARENT',
    );
    // A caregiver is never « verified » or « not verified »: the desk checks parents and guardians only.
    expect(testId('proxy-verification-g-3')).toBeNull();
    expect(testId('proxy-origin-g-1')?.textContent).toContain('PORTAL.FAMILY.ORIGIN_PORTAL');
    expect(testId('proxy-origin-g-2')?.textContent).toContain('PORTAL.FAMILY.ORIGIN_DESK');
    // The unverified parent's access is the teen's to withdraw; the verified one is withdrawn at the desk.
    expect(testId('revoke-proxy-g-1')).not.toBeNull();
    expect(testId('revoke-proxy-g-2')).toBeNull();
    expect(testId('withdraw-at-desk-g-2')).not.toBeNull();
  });

  it("QA D6404: the server's own « not revocable by me » hides the withdrawal", () => {
    portal.getMyProxies.and.returnValue(of([{ ...grantorView, id: 'g-1', revocableByMe: false }]));
    fixture.detectChanges();
    expect(testId('revoke-proxy-g-1')).toBeNull();
  });

  it('QA D6405: the accesses that were withdrawn or ended stay listed with their dates', () => {
    portal.getMyEndedProxies.and.returnValue(
      of([
        {
          ...grantorView,
          id: 'g-9',
          relationship: 'PARENT',
          status: 'REVOKED',
          revokedAt: '2026-12-01T09:00:00',
        },
      ]),
    );
    fixture.detectChanges();
    const row = testId('ended-proxy-g-9');
    expect(row).not.toBeNull();
    expect(row?.textContent).toContain('PORTAL.FAMILY.ENDED_REVOKED');
    expect(row?.textContent).toContain(received.proxyUsername);
    expect(row?.textContent).not.toContain(received.proxyDisplayName);
  });
});
