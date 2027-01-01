import { ComponentFixture, TestBed } from '@angular/core/testing';
import { HttpErrorResponse, provideHttpClient, withXhr } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { ActivatedRoute, provideRouter } from '@angular/router';
import { of, throwError } from 'rxjs';

import { HospitalDetailComponent, localDay } from './hospital-detail';
import { HospitalLifecycleResponse } from '../services/hospital-lifecycle.model';
import { HospitalLifecycleService } from '../services/hospital-lifecycle.service';
import { HospitalResponse, HospitalService } from '../services/hospital.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';
import { PURGE_SCHEDULING_UI } from '../core/purge-scheduling-ui';

const fakeHospital = (): HospitalResponse => ({
  id: 'h-1',
  name: 'Korle Bu',
  code: 'KB',
  address: '',
  city: 'Accra',
  state: '',
  zipCode: '',
  country: 'Ghana',
  province: '',
  region: '',
  sector: '',
  poBox: '',
  phoneNumber: '',
  email: '',
  website: '',
  organizationId: 'org-1',
  organizationName: 'Health Network',
  organizationCode: 'HN',
  active: true,
  lifecycleState: 'ACTIVE',
  createdAt: '2026-01-01T00:00:00Z',
  updatedAt: '2026-05-01T00:00:00Z',
});

const fakeLifecycle = (
  state: HospitalLifecycleResponse['lifecycleState'] = 'ACTIVE',
): HospitalLifecycleResponse => ({
  hospitalId: 'h-1',
  hospitalName: 'Korle Bu',
  hospitalCode: 'KB',
  lifecycleState: state,
  suspendedAt: null,
  suspendedBy: null,
  suspensionReason: null,
  archivedAt: null,
  archivedBy: null,
  purgeScheduledFor: null,
  purgedAt: null,
  updatedAt: '2026-05-01T00:00:00Z',
});

describe('HospitalDetailComponent (MVP-c2-frontend)', () => {
  let hospitalService: jasmine.SpyObj<HospitalService>;
  let lifecycleService: jasmine.SpyObj<HospitalLifecycleService>;
  /**
   * « Schedule purge » is hidden for now (core/purge-scheduling-ui.ts). The specs below keep its
   * dialog under test with the switch on; `undefined` is the app's own value.
   */
  let purgeSchedulingUi: boolean | undefined;
  let fixture: ComponentFixture<HospitalDetailComponent>;

  function setup(): HospitalDetailComponent {
    TestBed.configureTestingModule({
      imports: [HospitalDetailComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: HospitalService, useValue: hospitalService },
        { provide: HospitalLifecycleService, useValue: lifecycleService },
        ...(purgeSchedulingUi === undefined
          ? []
          : [{ provide: PURGE_SCHEDULING_UI, useValue: purgeSchedulingUi }]),
        {
          provide: ActivatedRoute,
          useValue: { snapshot: { paramMap: { get: () => 'h-1' } } },
        },
      ],
    });
    fixture = TestBed.createComponent(HospitalDetailComponent);
    fixture.detectChanges();
    return fixture.componentInstance;
  }

  beforeEach(() => {
    purgeSchedulingUi = true;
    hospitalService = jasmine.createSpyObj<HospitalService>('HospitalService', [
      'list',
      'getById',
      'create',
      'update',
      'delete',
      'onboardingReadiness',
    ]);
    // The page embeds the onboarding checklist (QA r65 D2731); its own spec covers it.
    hospitalService.onboardingReadiness.and.returnValue(
      of({ hospitalId: 'h-1', patientBookable: false, items: [] }),
    );
    lifecycleService = jasmine.createSpyObj<HospitalLifecycleService>('HospitalLifecycleService', [
      'get',
      'suspend',
      'restore',
      'archive',
      'schedulePurge',
      'cancelPurge',
    ]);
  });

  it('loads the hospital and lifecycle on init', () => {
    hospitalService.getById.and.returnValue(of(fakeHospital()));
    lifecycleService.get.and.returnValue(of(fakeLifecycle()));

    const cmp = setup();

    expect(hospitalService.getById).toHaveBeenCalledWith('h-1');
    expect(lifecycleService.get).toHaveBeenCalledWith('h-1');
    expect(cmp.state()).toBe('ACTIVE');
    expect(cmp.canSuspend()).toBeTrue();
    expect(cmp.canRestore()).toBeFalse();
  });

  it('errors out when the hospital fetch fails', () => {
    hospitalService.getById.and.returnValue(throwError(() => new Error('boom')));
    lifecycleService.get.and.returnValue(of(fakeLifecycle()));

    const cmp = setup();
    expect(cmp.errored()).toBeTrue();
  });

  it('canRestore is true for SUSPENDED and ARCHIVED states', () => {
    hospitalService.getById.and.returnValue(of(fakeHospital()));
    lifecycleService.get.and.returnValue(of(fakeLifecycle('SUSPENDED')));

    const cmp = setup();
    expect(cmp.canRestore()).toBeTrue();
    expect(cmp.canArchive()).toBeTrue();
    expect(cmp.canSuspend()).toBeFalse();
  });

  it('submitDialog(suspend) requires reason ≥ 5 chars and posts when valid', () => {
    hospitalService.getById.and.returnValue(of(fakeHospital()));
    lifecycleService.get.and.returnValue(of(fakeLifecycle()));
    lifecycleService.suspend.and.returnValue(of(fakeLifecycle('SUSPENDED')));

    const cmp = setup();
    cmp.openDialog('suspend');
    cmp.patchDialog('reason', 'oops'); // too short
    expect(cmp.isReasonValid(cmp.dialog()!)).toBeFalse();

    cmp.patchDialog('reason', 'non-payment');
    expect(cmp.isReasonValid(cmp.dialog()!)).toBeTrue();
    cmp.patchDialog('mfaCode', '123456');
    cmp.submitDialog();

    // The current code goes along as the step-up (X-Mfa-Token).
    expect(lifecycleService.suspend).toHaveBeenCalledWith(
      'h-1',
      { reason: 'non-payment' },
      '123456',
    );
    expect(cmp.state()).toBe('SUSPENDED');
    expect(cmp.dialog()).toBeNull();
  });

  it('submitDialog(restore) does not need a reason', () => {
    hospitalService.getById.and.returnValue(of(fakeHospital()));
    lifecycleService.get.and.returnValue(of(fakeLifecycle('SUSPENDED')));
    lifecycleService.restore.and.returnValue(of(fakeLifecycle('ACTIVE')));

    const cmp = setup();
    cmp.openDialog('restore');
    expect(cmp.needsReason('restore')).toBeFalse();
    cmp.submitDialog();

    expect(lifecycleService.restore).toHaveBeenCalledWith('h-1');
    expect(cmp.state()).toBe('ACTIVE');
  });

  describe('while « Schedule purge » is hidden (core/purge-scheduling-ui.ts)', () => {
    beforeEach(() => {
      purgeSchedulingUi = undefined;
      hospitalService.getById.and.returnValue(of(fakeHospital()));
    });
    const button = (test: string): HTMLButtonElement | null =>
      (fixture.nativeElement as HTMLElement).querySelector(`[data-test="${test}"]`);

    it('an archived hospital offers Restore and no purge; the dialog cannot be opened either', () => {
      lifecycleService.get.and.returnValue(of(fakeLifecycle('ARCHIVED')));
      const cmp = setup();
      expect(cmp.canSchedulePurge()).toBeFalse();
      expect(button('action-schedule-purge')).toBeNull();
      expect(button('action-restore')).not.toBeNull();
      cmp.openDialog('schedule-purge');
      expect(cmp.dialog()).toBeNull();
      expect(lifecycleService.schedulePurge).not.toHaveBeenCalled();
    });

    it('a purge already scheduled can still be cancelled', () => {
      lifecycleService.get.and.returnValue(of(fakeLifecycle('PENDING_PURGE')));
      lifecycleService.cancelPurge.and.returnValue(of(fakeLifecycle('ARCHIVED')));
      const cmp = setup();
      expect(button('action-cancel-purge')).not.toBeNull();
      cmp.openDialog('cancel-purge');
      cmp.submitDialog();
      expect(lifecycleService.cancelPurge).toHaveBeenCalledWith('h-1');
      expect(cmp.state()).toBe('ARCHIVED');
    });

    it('Suspend and Archive stay for an active hospital', () => {
      lifecycleService.get.and.returnValue(of(fakeLifecycle()));
      setup();
      expect(button('action-suspend')).not.toBeNull();
      expect(button('action-archive')).not.toBeNull();
    });
  });

  it('with the switch on, the server still decides: no purge button when it answers canSchedulePurge false', () => {
    hospitalService.getById.and.returnValue(of(fakeHospital()));
    lifecycleService.get.and.returnValue(
      of({ ...fakeLifecycle('ARCHIVED'), canSchedulePurge: false }),
    );
    expect(setup().canSchedulePurge()).toBeFalse();
  });

  it('a cleared purge date sends no date (the server default), and never throws', () => {
    hospitalService.getById.and.returnValue(of(fakeHospital()));
    lifecycleService.get.and.returnValue(of(fakeLifecycle('ARCHIVED')));
    lifecycleService.schedulePurge.and.returnValue(of(fakeLifecycle('PENDING_PURGE')));

    const cmp = setup();
    cmp.openDialog('schedule-purge');
    cmp.patchDialog('reason', 'GDPR retention expiry');
    cmp.patchDialog('scheduledFor', '');
    cmp.submitDialog();

    expect(lifecycleService.schedulePurge).toHaveBeenCalledWith(
      'h-1',
      { reason: 'GDPR retention expiry', purgeScheduledFor: undefined },
      '',
    );
  });

  it('today is not a purge day the dialog accepts (it starts at midnight, already past); tomorrow is', () => {
    hospitalService.getById.and.returnValue(of(fakeHospital()));
    lifecycleService.get.and.returnValue(of(fakeLifecycle('ARCHIVED')));
    const cmp = setup();
    cmp.openDialog('schedule-purge');
    const state = () => cmp.dialog()!;

    cmp.patchDialog('scheduledFor', localDay(0));
    expect(cmp.isPurgeDateValid(state())).toBeFalse();
    cmp.patchDialog('scheduledFor', localDay(1));
    expect(cmp.isPurgeDateValid(state())).toBeTrue();
    expect(cmp.minPurgeDate).toBe(localDay(1));
  });

  it('submitDialog(schedule-purge) sends the picked day as purgeScheduledFor, the field the backend reads', () => {
    hospitalService.getById.and.returnValue(of(fakeHospital()));
    lifecycleService.get.and.returnValue(of(fakeLifecycle('ARCHIVED')));
    lifecycleService.schedulePurge.and.returnValue(of(fakeLifecycle('PENDING_PURGE')));

    const cmp = setup();
    cmp.openDialog('schedule-purge');
    cmp.patchDialog('reason', 'GDPR retention expiry');
    const picked = localDay(40);
    cmp.patchDialog('scheduledFor', picked);
    cmp.submitDialog();

    const [y, m, d] = picked.split('-').map(Number);
    expect(lifecycleService.schedulePurge).toHaveBeenCalledWith(
      'h-1',
      // Not `scheduledFor`: the backend ignores it and purges after its
      // 30-day default instead of the day the operator picked.
      { reason: 'GDPR retention expiry', purgeScheduledFor: new Date(y, m - 1, d).toISOString() },
      '',
    );
    expect(cmp.state()).toBe('PENDING_PURGE');
    // The backend's own value: a scheduled purge offers "Cancel purge" again.
    expect(cmp.canCancelPurge()).toBeTrue();
    expect(cmp.canSchedulePurge()).toBeFalse();
  });

  it('offers "Cancel purge" for the PENDING_PURGE state the backend sends, labelled in every locale', () => {
    hospitalService.getById.and.returnValue(of(fakeHospital()));
    lifecycleService.get.and.returnValue(of(fakeLifecycle('PENDING_PURGE')));
    lifecycleService.cancelPurge.and.returnValue(of(fakeLifecycle('ARCHIVED')));

    const cmp = setup();

    expect(cmp.canCancelPurge()).toBeTrue();
    cmp.openDialog('cancel-purge');
    cmp.submitDialog();
    expect(lifecycleService.cancelPurge).toHaveBeenCalledWith('h-1');
    expect(cmp.state()).toBe('ARCHIVED');
  });

  it('submitDialog() surfaces an error key on failure and keeps the dialog open', () => {
    hospitalService.getById.and.returnValue(of(fakeHospital()));
    lifecycleService.get.and.returnValue(of(fakeLifecycle()));
    lifecycleService.suspend.and.returnValue(throwError(() => new Error('500')));

    const cmp = setup();
    cmp.openDialog('suspend');
    cmp.patchDialog('reason', 'audit testing');
    cmp.submitDialog();

    expect(cmp.dialog()?.errorKey).toBe('HOSPITAL_LIFECYCLE.ERROR.ACTION_FAILED');
    expect(cmp.dialog()?.busy).toBeFalse();
    // State unchanged.
    expect(cmp.state()).toBe('ACTIVE');
  });

  it('a refused step-up keeps the dialog open with the server reason, for a 401 and a 403', () => {
    hospitalService.getById.and.returnValue(of(fakeHospital()));
    lifecycleService.get.and.returnValue(of(fakeLifecycle()));
    const cmp = setup();
    expect(cmp.needsStepUp('suspend')).toBeTrue();
    expect(cmp.needsStepUp('restore')).toBeFalse();

    lifecycleService.suspend.and.returnValue(
      throwError(
        () =>
          new HttpErrorResponse({
            status: 401,
            error: { message: 'mfa_required: invalid or missing X-Mfa-Token for suspend' },
          }),
      ),
    );
    cmp.openDialog('suspend');
    cmp.patchDialog('reason', 'non-payment');
    cmp.submitDialog();
    expect(cmp.dialog()?.errorKey).toBe('HOSPITAL_LIFECYCLE.ERROR.STEP_UP_FAILED');

    lifecycleService.archive.and.returnValue(
      throwError(
        () =>
          new HttpErrorResponse({
            status: 403,
            error: { reason: 'mfa.stepup.invalid-code', message: 'Wrong code' },
          }),
      ),
    );
    cmp.openDialog('archive');
    cmp.patchDialog('reason', 'closing down');
    cmp.patchDialog('mfaCode', '000000');
    cmp.submitDialog();
    expect(cmp.dialog()?.errorKey).toBe('HOSPITAL_LIFECYCLE.ERROR.STEP_UP_FAILED');
    expect(cmp.dialog()?.busy).toBeFalse();
  });

  it('a 403 on an action that sends no step-up (restore) is an ordinary failure', () => {
    hospitalService.getById.and.returnValue(of(fakeHospital()));
    lifecycleService.get.and.returnValue(of(fakeLifecycle('SUSPENDED')));
    lifecycleService.restore.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 403, error: { message: 'Not verified' } })),
    );
    const cmp = setup();
    cmp.openDialog('restore');
    cmp.submitDialog();
    expect(cmp.dialog()?.errorKey).toBe('HOSPITAL_LIFECYCLE.ERROR.ACTION_FAILED');
  });

  it('stateColor returns a sane fallback for null', () => {
    hospitalService.getById.and.returnValue(of(fakeHospital()));
    lifecycleService.get.and.returnValue(of(fakeLifecycle()));
    const cmp = setup();
    expect(cmp.stateColor(null)).toBe('#566579');
    expect(cmp.stateColor('PURGED')).toBe('#1e293b');
  });
});
