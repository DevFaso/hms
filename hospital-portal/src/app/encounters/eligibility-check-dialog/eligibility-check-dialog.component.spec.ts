import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Subject, of } from 'rxjs';
import { EligibilityCheckDialogComponent } from './eligibility-check-dialog.component';
import { EligibilityResponse, EligibilityService } from '../../services/eligibility.service';
import { ToastService } from '../../core/toast.service';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('EligibilityCheckDialogComponent', () => {
  let fixture: ComponentFixture<EligibilityCheckDialogComponent>;
  let service: jasmine.SpyObj<EligibilityService>;
  let toast: jasmine.SpyObj<ToastService>;

  const result = (over: Partial<EligibilityResponse> = {}): EligibilityResponse => ({
    id: 'c1',
    patientId: 'p1',
    hospitalId: 'h1',
    scheme: 'NHIS_GH',
    checkType: 'PRIOR_AUTH',
    requestedAt: '2026-05-01T08:30:00',
    status: 'ELIGIBLE',
    responseCode: 'APPROVED',
    priorAuthNumber: 'PA-1A2B3C',
    verifiedWithInsurer: false,
    ...over,
  });

  const host = () => fixture.nativeElement as HTMLElement;

  async function open(latest: EligibilityResponse | null, simulated = true): Promise<void> {
    service = jasmine.createSpyObj<EligibilityService>('EligibilityService', [
      'latestForPatient',
      'checkCoverage',
      'requestPriorAuth',
    ]);
    service.latestForPatient.and.returnValue(of(latest));
    toast = jasmine.createSpyObj<ToastService>('ToastService', [
      'success',
      'error',
      'warning',
      'info',
    ]);
    await TestBed.configureTestingModule({
      imports: [EligibilityCheckDialogComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: EligibilityService, useValue: service },
        { provide: ToastService, useValue: toast },
      ],
    }).compileComponents();
    fixture = TestBed.createComponent(EligibilityCheckDialogComponent);
    fixture.componentRef.setInput('patientId', 'p1');
    fixture.componentRef.setInput('hospitalId', 'h1');
    fixture.componentRef.setInput('simulated', simulated);
    fixture.componentRef.setInput('open', true);
    fixture.detectChanges();
  }

  it('labels a saved result as not verified with the insurer, in words and as a note', async () => {
    await open(result());
    const label = host().querySelector('[data-testid="eligibility-not-verified"]');
    expect(label).not.toBeNull();
    expect(label!.getAttribute('role')).toBe('note');
    expect(label!.textContent).toContain('ENCOUNTERS.ELIGIBILITY.NOT_VERIFIED');
    expect(label!.querySelector('.material-symbols-outlined')!.getAttribute('aria-hidden')).toBe(
      'true',
    );
  });

  it('labels a result that does not say who verified it (an older server) the same way', async () => {
    await open(result({ verifiedWithInsurer: undefined }));
    expect(host().querySelector('[data-testid="eligibility-not-verified"]')).not.toBeNull();
  });

  it('does not label a result an insurer verified', async () => {
    await open(result({ verifiedWithInsurer: true }), false);
    expect(host().querySelector('[data-testid="eligibility-not-verified"]')).toBeNull();
    expect(host().querySelector('[data-testid="eligibility-simulated-notice"]')).toBeNull();
  });

  it('says that no insurer is connected before any check is run', async () => {
    await open(null);
    const notice = host().querySelector('[data-testid="eligibility-simulated-notice"]');
    expect(notice).not.toBeNull();
    expect(notice!.getAttribute('role')).toBe('note');
    expect(notice!.textContent).toContain('ENCOUNTERS.ELIGIBILITY.SIMULATED_NOTICE');
  });

  it('reads nothing while it is closed', async () => {
    await open(result());
    service.latestForPatient.calls.reset();
    fixture.componentRef.setInput('open', false);
    fixture.componentRef.setInput('patientId', 'p2');
    fixture.detectChanges();
    expect(service.latestForPatient).not.toHaveBeenCalled();
    expect(fixture.componentInstance.latest()).toBeNull();
  });

  it('empties the result and the fields the moment the patient changes, and drops the earlier patient’s late answer', async () => {
    await open(null);
    const forP1 = new Subject<EligibilityResponse | null>();
    const forP2 = new Subject<EligibilityResponse | null>();
    service.latestForPatient.and.callFake((patientId: string) =>
      (patientId === 'p1' ? forP1 : forP2).asObservable(),
    );
    const dialog = fixture.componentInstance;
    dialog.refreshLatest(); // p1's saved result is on its way
    dialog.latest.set(result());
    dialog.memberId.set('NHIS-P1');
    dialog.serviceCode.set('CT-HEAD');

    fixture.componentRef.setInput('patientId', 'p2');
    fixture.detectChanges();
    expect(dialog.latest()).toBeNull();
    expect(dialog.memberId()).toBe('');
    expect(dialog.serviceCode()).toBe('');
    expect(host().querySelector('.elig-dialog__result')).toBeNull();

    forP1.next(result({ patientId: 'p1' }));
    fixture.detectChanges();
    expect(dialog.latest()).toBeNull();
    expect(host().querySelector('.elig-dialog__result')).toBeNull();

    forP2.next(result({ id: 'c2', patientId: 'p2', priorAuthNumber: 'PA-P2' }));
    fixture.detectChanges();
    expect(dialog.latest()?.id).toBe('c2');
  });

  it('does not show an answer that names another patient', async () => {
    await open(result({ patientId: 'someone-else' }));
    expect(fixture.componentInstance.latest()).toBeNull();
    expect(host().querySelector('.elig-dialog__result')).toBeNull();
  });

  it('drops an older read when the scheme changes before it answers', async () => {
    await open(null);
    const first = new Subject<EligibilityResponse | null>();
    const second = new Subject<EligibilityResponse | null>();
    service.latestForPatient.and.returnValues(first.asObservable(), second.asObservable());
    const dialog = fixture.componentInstance;
    dialog.refreshLatest();
    dialog.onSchemeChange('MUTUELLE_BF');
    second.next(null);
    first.next(result());
    expect(dialog.latest()).toBeNull();
  });

  it('does not show a check’s result once the dialog is on another patient', async () => {
    await open(null);
    const running = new Subject<EligibilityResponse>();
    service.checkCoverage.and.returnValue(running.asObservable());
    const dialog = fixture.componentInstance;
    dialog.memberId.set('NHIS-P1');
    dialog.run();
    expect(dialog.running()).toBeTrue();

    fixture.componentRef.setInput('patientId', 'p2');
    fixture.detectChanges();
    expect(dialog.running()).toBeFalse();
    running.next(result({ checkType: 'COVERAGE', patientId: 'p1' }));
    fixture.detectChanges();
    expect(dialog.latest()).toBeNull();
    expect(toast.info).not.toHaveBeenCalled();
    expect(toast.success).not.toHaveBeenCalled();
  });

  it('a check still finishes, for the same patient, when the scheme is changed while it runs', async () => {
    await open(null);
    const running = new Subject<EligibilityResponse>();
    const savedForNewScheme = new Subject<EligibilityResponse | null>();
    service.checkCoverage.and.returnValue(running.asObservable());
    service.latestForPatient.and.returnValue(savedForNewScheme.asObservable());
    const dialog = fixture.componentInstance;
    dialog.memberId.set('NHIS-P1');
    dialog.run();
    dialog.onSchemeChange('MUTUELLE_BF');

    running.next(result({ id: 'ran', checkType: 'COVERAGE' }));
    expect(dialog.running()).toBeFalse();
    expect(dialog.latest()?.id).toBe('ran');
    // The saved result asked for meanwhile does not replace the one just returned.
    savedForNewScheme.next(result({ id: 'older' }));
    expect(dialog.latest()?.id).toBe('ran');
  });

  it('never announces a simulated answer as active coverage', async () => {
    await open(null);
    service.checkCoverage.and.returnValue(of(result({ checkType: 'COVERAGE' })));
    const dialog = fixture.componentInstance;
    dialog.memberId.set('NHIS-001');
    dialog.run();
    expect(toast.success).not.toHaveBeenCalled();
    expect(toast.info).toHaveBeenCalledOnceWith('ENCOUNTERS.ELIGIBILITY.NOT_VERIFIED_TOAST');
    expect(dialog.running()).toBeFalse();
  });

  it('announces an insurer-verified answer as before', async () => {
    await open(null, false);
    service.checkCoverage.and.returnValue(
      of(result({ checkType: 'COVERAGE', verifiedWithInsurer: true })),
    );
    const dialog = fixture.componentInstance;
    dialog.memberId.set('NHIS-001');
    dialog.run();
    expect(toast.success).toHaveBeenCalledOnceWith('ENCOUNTERS.ELIGIBILITY.COVERAGE_ACTIVE');
    expect(toast.info).not.toHaveBeenCalled();
  });
});
