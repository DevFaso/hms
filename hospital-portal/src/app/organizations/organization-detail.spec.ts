import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { ActivatedRoute, provideRouter } from '@angular/router';
import { of, throwError } from 'rxjs';

import { OrganizationDetailComponent } from './organization-detail';
import {
  OrganizationResponse,
  OrganizationService,
  TenantLifecycleResponse,
} from '../services/organization.service';
import { PURGE_SCHEDULING_UI } from '../core/purge-scheduling-ui';
import { ToastService } from '../core/toast.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

const fakeOrg = (): OrganizationResponse => ({
  id: 'o1',
  name: 'Acme Health',
  code: 'ACME',
  description: '',
  type: 'HEALTHCARE_NETWORK',
  active: true,
  createdAt: '2026-01-01T00:00:00Z',
  updatedAt: '2026-01-01T00:00:00Z',
  primaryContactEmail: 'ops@acme.example',
  primaryContactPhone: '',
  defaultTimezone: 'UTC',
  onboardingNotes: '',
  hospitals: [],
});

const fakeLifecycle = (
  overrides: Partial<TenantLifecycleResponse> = {},
): TenantLifecycleResponse => ({
  organizationId: 'o1',
  organizationName: 'Acme Health',
  organizationCode: 'ACME',
  lifecycleState: 'ACTIVE',
  canSuspend: true,
  canRestore: false,
  canArchive: true,
  canSchedulePurge: false,
  canCancelPurge: false,
  ...overrides,
});

describe('OrganizationDetailComponent', () => {
  let orgService: jasmine.SpyObj<OrganizationService>;
  let toast: jasmine.SpyObj<ToastService>;
  /**
   * « Schedule purge » is hidden for now (core/purge-scheduling-ui.ts). The specs below keep its
   * dialog under test with the switch on; `undefined` is the app's own value.
   */
  let purgeSchedulingUi: boolean | undefined;
  let fixture: ComponentFixture<OrganizationDetailComponent>;

  function setup(): OrganizationDetailComponent {
    TestBed.configureTestingModule({
      imports: [OrganizationDetailComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: OrganizationService, useValue: orgService },
        { provide: ToastService, useValue: toast },
        ...(purgeSchedulingUi === undefined
          ? []
          : [{ provide: PURGE_SCHEDULING_UI, useValue: purgeSchedulingUi }]),
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { paramMap: { get: (_: string) => 'o1' } } },
        },
      ],
    });
    fixture = TestBed.createComponent(OrganizationDetailComponent);
    fixture.detectChanges();
    return fixture.componentInstance;
  }

  beforeEach(() => {
    purgeSchedulingUi = true;
    orgService = jasmine.createSpyObj<OrganizationService>('OrganizationService', [
      'getById',
      'getLifecycle',
      'suspend',
      'restoreLifecycle',
      'archive',
      'schedulePurge',
      'cancelPurge',
    ]);
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error']);
  });

  afterEach(() => TestBed.resetTestingModule());

  it('loads org + lifecycle on init', () => {
    orgService.getById.and.returnValue(of(fakeOrg()));
    orgService.getLifecycle.and.returnValue(of(fakeLifecycle()));

    const c = setup();

    expect(c.organization()?.code).toBe('ACME');
    expect(c.lifecycle()?.lifecycleState).toBe('ACTIVE');
    expect(c.loading()).toBeFalse();
  });

  it('D2770: renders existing contact details and linked hospitals', () => {
    orgService.getById.and.returnValue(
      of({
        ...fakeOrg(),
        hospitals: [
          { id: 'h1', name: 'Hospital One', code: 'H1', city: 'Ouagadougou', active: true },
        ],
      }),
    );
    orgService.getLifecycle.and.returnValue(of(fakeLifecycle()));
    setup();
    const fixture = TestBed.createComponent(OrganizationDetailComponent);
    fixture.detectChanges();
    const details = fixture.nativeElement.querySelector('[data-testid="organization-details"]');
    expect(details.textContent).toContain('ops@acme.example');
    expect(details.textContent).toContain('Hospital One');
    expect(details.querySelector('a').getAttribute('href')).toBe('/hospitals/h1');
  });

  it('blocks confirm when reason is required but blank', () => {
    orgService.getById.and.returnValue(of(fakeOrg()));
    orgService.getLifecycle.and.returnValue(of(fakeLifecycle()));

    const c = setup();
    c.openAction('suspend');

    expect(c.canConfirm()).toBeFalse();
  });

  it('blocks confirm when typed-confirm code does not match', () => {
    orgService.getById.and.returnValue(of(fakeOrg()));
    orgService.getLifecycle.and.returnValue(of(fakeLifecycle()));

    const c = setup();
    c.openAction('suspend');
    c.modalReason.set('non-payment');
    c.modalConfirmText.set('WRONG');

    expect(c.canConfirm()).toBeFalse();

    c.modalConfirmText.set('ACME');
    expect(c.canConfirm()).toBeTrue();
  });

  it('dispatches suspend with reason and updates lifecycle on success', () => {
    orgService.getById.and.returnValue(of(fakeOrg()));
    orgService.getLifecycle.and.returnValue(of(fakeLifecycle()));
    orgService.suspend.and.returnValue(
      of(
        fakeLifecycle({
          lifecycleState: 'SUSPENDED',
          canSuspend: false,
          canRestore: true,
          suspensionReason: 'non-payment',
        }),
      ),
    );

    const c = setup();
    c.openAction('suspend');
    c.modalReason.set('non-payment');
    c.modalConfirmText.set('ACME');
    c.confirm();

    expect(orgService.suspend).toHaveBeenCalledWith(
      'o1',
      jasmine.objectContaining({ reason: 'non-payment' }),
      undefined,
    );
    expect(c.lifecycle()?.lifecycleState).toBe('SUSPENDED');
    expect(c.activeAction()).toBeNull();
    expect(toast.success).toHaveBeenCalled();
  });

  it('does not change state and surfaces a toast when the action fails', () => {
    orgService.getById.and.returnValue(of(fakeOrg()));
    orgService.getLifecycle.and.returnValue(of(fakeLifecycle()));
    orgService.suspend.and.returnValue(throwError(() => ({ error: { message: 'denied' } })));

    const c = setup();
    c.openAction('suspend');
    c.modalReason.set('non-payment');
    c.modalConfirmText.set('ACME');
    c.confirm();

    expect(c.lifecycle()?.lifecycleState).toBe('ACTIVE');
    expect(c.submitting()).toBeFalse();
    expect(toast.error).toHaveBeenCalledWith('denied');
  });

  it('allows restore without reason and posts an empty body', () => {
    orgService.getById.and.returnValue(of(fakeOrg()));
    orgService.getLifecycle.and.returnValue(
      of(fakeLifecycle({ lifecycleState: 'SUSPENDED', canSuspend: false, canRestore: true })),
    );
    orgService.restoreLifecycle.and.returnValue(of(fakeLifecycle()));

    const c = setup();
    c.openAction('restore');

    expect(c.canConfirm()).toBeTrue();
    c.confirm();

    expect(orgService.restoreLifecycle).toHaveBeenCalled();
    expect(c.lifecycle()?.lifecycleState).toBe('ACTIVE');
  });

  describe('while « Schedule purge » is hidden (core/purge-scheduling-ui.ts)', () => {
    beforeEach(() => {
      purgeSchedulingUi = undefined;
      orgService.getById.and.returnValue(of(fakeOrg()));
    });
    const button = (test: string): HTMLButtonElement | null =>
      (fixture.nativeElement as HTMLElement).querySelector(`[data-test="${test}"]`);

    it('an archived organisation offers Restore and no purge, even if a server still answers canSchedulePurge', () => {
      orgService.getLifecycle.and.returnValue(
        of(
          fakeLifecycle({
            lifecycleState: 'ARCHIVED',
            canSuspend: false,
            canArchive: false,
            canRestore: true,
            canSchedulePurge: true,
          }),
        ),
      );
      const c = setup();
      expect(button('action-schedule-purge')).toBeNull();
      expect(button('action-restore')).not.toBeNull();
      c.openAction('schedule-purge');
      expect(c.activeAction()).toBeNull();
      expect(orgService.schedulePurge).not.toHaveBeenCalled();
    });

    it('a purge already scheduled can still be cancelled', () => {
      orgService.getLifecycle.and.returnValue(
        of(
          fakeLifecycle({
            lifecycleState: 'PENDING_PURGE',
            canSuspend: false,
            canArchive: false,
            canCancelPurge: true,
          }),
        ),
      );
      orgService.cancelPurge.and.returnValue(
        of(fakeLifecycle({ lifecycleState: 'ARCHIVED', canRestore: true })),
      );
      const c = setup();
      expect(button('action-cancel-purge')).not.toBeNull();
      c.openAction('cancel-purge');
      c.confirm();
      expect(orgService.cancelPurge).toHaveBeenCalled();
      expect(c.lifecycle()?.lifecycleState).toBe('ARCHIVED');
    });
  });

  it('schedule-purge sends an explicit purgeScheduledFor when chosen', () => {
    orgService.getById.and.returnValue(of(fakeOrg()));
    orgService.getLifecycle.and.returnValue(
      of(
        fakeLifecycle({
          lifecycleState: 'ARCHIVED',
          canSuspend: false,
          canArchive: false,
          canSchedulePurge: true,
        }),
      ),
    );
    orgService.schedulePurge.and.returnValue(
      of(
        fakeLifecycle({
          lifecycleState: 'PENDING_PURGE',
          canCancelPurge: true,
          canSuspend: false,
          canArchive: false,
        }),
      ),
    );

    const c = setup();
    c.openAction('schedule-purge');
    c.modalReason.set('retention');
    c.modalConfirmText.set('ACME');
    c.modalPurgeAt.set('2026-07-01T00:00');
    c.confirm();

    expect(orgService.schedulePurge).toHaveBeenCalledWith(
      'o1',
      jasmine.objectContaining({
        reason: 'retention',
        purgeScheduledFor: jasmine.stringMatching(/2026-07-01/),
      }),
      undefined,
    );
    expect(c.lifecycle()?.lifecycleState).toBe('PENDING_PURGE');
  });

  it('forwards the captured MFA token to suspend()', () => {
    orgService.getById.and.returnValue(of(fakeOrg()));
    orgService.getLifecycle.and.returnValue(of(fakeLifecycle()));
    orgService.suspend.and.returnValue(
      of(
        fakeLifecycle({
          lifecycleState: 'SUSPENDED',
          canSuspend: false,
          canRestore: true,
        }),
      ),
    );

    const c = setup();
    c.openAction('suspend');
    c.modalReason.set('non-payment');
    c.modalConfirmText.set('ACME');
    c.modalMfaToken.set('123456');
    c.confirm();

    expect(orgService.suspend).toHaveBeenCalledWith(
      'o1',
      jasmine.objectContaining({ reason: 'non-payment' }),
      '123456',
    );
  });

  it('does not forward an MFA token on the non-destructive restore path', () => {
    orgService.getById.and.returnValue(of(fakeOrg()));
    orgService.getLifecycle.and.returnValue(
      of(fakeLifecycle({ lifecycleState: 'SUSPENDED', canSuspend: false, canRestore: true })),
    );
    orgService.restoreLifecycle.and.returnValue(of(fakeLifecycle()));

    const c = setup();
    c.openAction('restore');
    c.modalMfaToken.set('this-should-not-be-sent');
    c.confirm();

    // restoreLifecycle has no mfaToken parameter — the component must not
    // attempt to attach one on non-destructive transitions.
    expect(orgService.restoreLifecycle).toHaveBeenCalledWith('o1', jasmine.any(Object));
  });
});
