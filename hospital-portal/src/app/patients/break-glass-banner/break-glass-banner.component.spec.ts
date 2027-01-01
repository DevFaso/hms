import { ComponentFixture, TestBed } from '@angular/core/testing';
import { of, Subject, throwError } from 'rxjs';

import { BreakGlassBannerComponent } from './break-glass-banner.component';
import { BreakGlassService, BreakGlassSession } from '../../services/break-glass.service';
import { ToastService } from '../../core/toast.service';
import { AuthService } from '../../auth/auth.service';
import { ConfirmService } from '../../shared/confirm-dialog/confirm.service';
import { ActingCapabilitiesService } from '../../core/acting-capabilities.service';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

const liveSession: BreakGlassSession = {
  id: 's1',
  patientId: 'p1',
  userId: 'u1',
  userName: 'dr.alice',
  hospitalId: 'h1',
  hospitalName: 'City Clinic',
  reason: 'Trauma',
  startedAt: '2026-04-30T10:00:00',
  expiresAt: new Date(Date.now() + 60 * 60 * 1000).toISOString(),
  revokedAt: null,
  revokedByUserId: null,
  revokeReason: null,
  auditCount: 0,
  live: true,
};

describe('BreakGlassBannerComponent', () => {
  let fixture: ComponentFixture<BreakGlassBannerComponent>;
  let bgSpy: jasmine.SpyObj<BreakGlassService>;
  let authSpy: jasmine.SpyObj<AuthService>;

  function init(roles: string[] = ['ROLE_DOCTOR']): void {
    bgSpy = jasmine.createSpyObj<BreakGlassService>('BreakGlassService', [
      'declare',
      'revoke',
      'findMyLiveSession',
      'listLiveForPatient',
    ]);
    authSpy = jasmine.createSpyObj<AuthService>('AuthService', ['getRoles']);
    authSpy.getRoles.and.returnValue(roles);

    TestBed.configureTestingModule({
      imports: [BreakGlassBannerComponent, TranslateTestingModule.forRoot()],
      providers: [
        // The hospital's write capabilities are open; these specs test the page's own rules.
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        { provide: BreakGlassService, useValue: bgSpy },
        { provide: AuthService, useValue: authSpy },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', [
            'success',
            'error',
            'info',
          ]),
        },
      ],
    });

    fixture = TestBed.createComponent(BreakGlassBannerComponent);
  }

  function setInputs(patientId: string | null, hospitalId: string | null = 'h1') {
    fixture.componentRef.setInput('patientId', patientId);
    fixture.componentRef.setInput('hospitalId', hospitalId);
    fixture.detectChanges();
  }

  it('hides the banner entirely for non-clinical roles', () => {
    init(['ROLE_PATIENT']);
    bgSpy.findMyLiveSession.and.returnValue(of(null));
    setInputs('p1');
    expect(fixture.nativeElement.querySelector('.bg-banner')).toBeNull();
  });

  it('QA D436: a role the /me endpoint refuses does not call it on chart load', () => {
    for (const role of ['ROLE_LAB_SCIENTIST', 'ROLE_PHARMACIST', 'ROLE_BILLING_SPECIALIST']) {
      TestBed.resetTestingModule();
      init([role]);
      bgSpy.findMyLiveSession.and.returnValue(of(null));
      setInputs('p1');
      expect(bgSpy.findMyLiveSession).not.toHaveBeenCalled();
    }
  });

  it('QA D436: the clinical roles and the front desk still ask for their session', () => {
    for (const role of ['ROLE_DOCTOR', 'ROLE_NURSE', 'ROLE_HOSPITAL_ADMIN', 'ROLE_RECEPTIONIST']) {
      TestBed.resetTestingModule();
      init([role]);
      bgSpy.findMyLiveSession.and.returnValue(of(null));
      setInputs('p1');
      expect(bgSpy.findMyLiveSession).toHaveBeenCalledWith('p1');
    }
  });

  it('keeps an idle declaration accessible in compact mode and highlights a live session', () => {
    init(['ROLE_DOCTOR']);
    fixture.componentRef.setInput('compactWhenIdle', true);
    bgSpy.findMyLiveSession.and.returnValue(of(null));
    setInputs('p1');
    expect(fixture.nativeElement.querySelector('.bg-compact .bg-banner__btn')).toBeTruthy();

    bgSpy.findMyLiveSession.and.returnValue(of(liveSession));
    setInputs('p2');
    expect(fixture.nativeElement.querySelector('.bg-active')).toBeTruthy();
    expect(fixture.nativeElement.querySelector('.bg-compact')).toBeNull();
  });

  it('keeps loading and failed session lookups prominent in compact mode', () => {
    init(['ROLE_DOCTOR']);
    fixture.componentRef.setInput('compactWhenIdle', true);
    const lookup = new Subject<BreakGlassSession | null>();
    bgSpy.findMyLiveSession.and.returnValue(lookup);
    setInputs('p1');
    expect(fixture.nativeElement.querySelector('.bg-banner')).toBeTruthy();
    expect(fixture.nativeElement.querySelector('.bg-compact')).toBeNull();

    lookup.error(new Error('network'));
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.bg-banner')).toBeTruthy();
    expect(fixture.nativeElement.querySelector('.bg-compact')).toBeNull();
  });

  it('refuses padded short reasons and allows ten non-whitespace characters', () => {
    init(['ROLE_DOCTOR']);
    bgSpy.findMyLiveSession.and.returnValue(of(null));
    bgSpy.declare.and.returnValue(of(liveSession));
    setInputs('p1');
    expect(fixture.componentInstance.openDeclare()).toBeTrue();
    fixture.detectChanges();
    const input = fixture.nativeElement.querySelector('#bgReason') as HTMLTextAreaElement;
    const submit = fixture.nativeElement.querySelector(
      '.bg-modal__actions .bg-banner__btn--danger',
    ) as HTMLButtonElement;
    for (const reason of ['ok', '          ', '123456789   ']) {
      input.value = reason;
      input.dispatchEvent(new Event('input'));
      fixture.detectChanges();
      submit.click();
      expect(bgSpy.declare).not.toHaveBeenCalled();
    }
    input.value = '12345 67890';
    input.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    submit.click();
    expect(bgSpy.declare).toHaveBeenCalledOnceWith(
      jasmine.objectContaining({ reason: '12345 67890' }),
    );
  });

  it('r96: with a declaring role but no write capability at the hospital, nothing is offered', () => {
    init(['ROLE_SUPER_ADMIN']);
    spyOn(TestBed.inject(ActingCapabilitiesService), 'canWrite').and.returnValue(false);
    bgSpy.findMyLiveSession.and.returnValue(of(null));
    setInputs('p1');
    expect(fixture.nativeElement.querySelector('.bg-banner')).toBeNull();
    expect(fixture.componentInstance.openDeclare()).toBeFalse();
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.bg-modal')).toBeNull();
    expect(bgSpy.declare).not.toHaveBeenCalled();
  });

  it('r96: the declaration asks for the patient-record capability, the one the server roles turn on', () => {
    init(['ROLE_HOSPITAL_ADMIN']);
    const asked: string[] = [];
    spyOn(TestBed.inject(ActingCapabilitiesService), 'canWrite').and.callFake((group) => {
      asked.push(group);
      return group === 'patientRecordWrite';
    });
    bgSpy.findMyLiveSession.and.returnValue(of(null));
    setInputs('p1');
    expect(fixture.nativeElement.querySelector('.bg-banner')).not.toBeNull();
    expect(asked).toEqual(['patientRecordWrite']);
  });

  it('r96: a clinical capability alone does not offer the declaration', () => {
    init(['ROLE_SUPER_ADMIN']);
    spyOn(TestBed.inject(ActingCapabilitiesService), 'canWrite').and.callFake(
      (group) => group === 'clinicalWrite',
    );
    bgSpy.findMyLiveSession.and.returnValue(of(null));
    setInputs('p1');
    expect(fixture.nativeElement.querySelector('.bg-banner')).toBeNull();
  });

  it('shows the prompt button when clinician has no active session', () => {
    init(['ROLE_DOCTOR']);
    bgSpy.findMyLiveSession.and.returnValue(of(null));
    setInputs('p1');
    expect(fixture.nativeElement.querySelector('.bg-banner')).not.toBeNull();
    // Active class should NOT be set when there is no session
    expect(fixture.nativeElement.querySelector('.bg-active')).toBeNull();
  });

  it('renders an active banner when a live session is loaded', () => {
    init(['ROLE_DOCTOR']);
    bgSpy.findMyLiveSession.and.returnValue(of(liveSession));
    setInputs('p1');
    expect(fixture.nativeElement.querySelector('.bg-active')).not.toBeNull();
  });

  it('falls back gracefully when /me returns an error', () => {
    init(['ROLE_DOCTOR']);
    bgSpy.findMyLiveSession.and.returnValue(throwError(() => new Error('boom')));
    setInputs('p1');
    expect(fixture.nativeElement.querySelector('.bg-active')).toBeNull();
  });

  it('E9 #64 — openDeclare opens the same declaration modal for a clinician with a scope', () => {
    init(['ROLE_DOCTOR']);
    bgSpy.findMyLiveSession.and.returnValue(of(null));
    setInputs('p1');

    expect(fixture.componentInstance.openDeclare()).toBeTrue();
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.bg-modal')).not.toBeNull();
  });

  it('E9 #64 — openDeclare says why when the role cannot declare, and opens nothing', () => {
    init(['ROLE_PATIENT']);
    bgSpy.findMyLiveSession.and.returnValue(of(null));
    setInputs('p1');
    const toast = TestBed.inject(ToastService) as jasmine.SpyObj<ToastService>;

    expect(fixture.componentInstance.openDeclare()).toBeFalse();
    fixture.detectChanges();

    expect(toast.error).toHaveBeenCalledWith('BREAK_GLASS.NOT_ALLOWED');
    expect(fixture.nativeElement.querySelector('.bg-modal')).toBeNull();
  });

  it('E9 #64 — openDeclare asks for a hospital scope before opening', () => {
    init(['ROLE_DOCTOR']);
    bgSpy.findMyLiveSession.and.returnValue(of(null));
    setInputs('p1', null);
    const toast = TestBed.inject(ToastService) as jasmine.SpyObj<ToastService>;

    expect(fixture.componentInstance.openDeclare()).toBeFalse();

    expect(toast.error).toHaveBeenCalledWith('BREAK_GLASS.NEED_HOSPITAL');
  });

  it('QA D532: a zone-less expiry is read as UTC, so the countdown ignores the browser offset', () => {
    init();
    // 90 minutes ahead in UTC, written the way the API used to send it: no zone.
    const naive = new Date(Date.now() + 90 * 60 * 1000).toISOString().slice(0, 19);
    bgSpy.findMyLiveSession.and.returnValue(of({ ...liveSession, expiresAt: naive }));
    setInputs('p1');

    const text = (fixture.nativeElement as HTMLElement).textContent ?? '';
    expect(text).toMatch(/1h (29|30)m/);
  });

  it('QA D532: an expiry with an offset counts down to that instant', () => {
    init();
    const at = new Date(Date.now() + 45 * 60 * 1000);
    const lagos = new Date(at.getTime() + 60 * 60 * 1000).toISOString().slice(0, 19) + '+01:00';
    bgSpy.findMyLiveSession.and.returnValue(of({ ...liveSession, expiresAt: lagos }));
    setInputs('p1');

    const text = (fixture.nativeElement as HTMLElement).textContent ?? '';
    expect(text).toMatch(/(44|45)m/);
    expect(text).not.toMatch(/\dh \d+m/);
  });

  it('does not call the API when patientId is missing', () => {
    init(['ROLE_DOCTOR']);
    bgSpy.findMyLiveSession.and.returnValue(of(null));
    setInputs(null);
    expect(bgSpy.findMyLiveSession).not.toHaveBeenCalled();
  });

  it('QA CX-010: ending the emergency access asks first; a no sends nothing', async () => {
    init(['ROLE_DOCTOR']);
    bgSpy.findMyLiveSession.and.returnValue(of(liveSession));
    setInputs('p1');
    const ask = spyOn(TestBed.inject(ConfirmService), 'ask').and.resolveTo(false);
    const banner = fixture.componentInstance as unknown as { revoke(): Promise<void> };
    await banner.revoke();
    expect(ask).toHaveBeenCalledTimes(1);
    expect(bgSpy.revoke).not.toHaveBeenCalled();
  });
});
