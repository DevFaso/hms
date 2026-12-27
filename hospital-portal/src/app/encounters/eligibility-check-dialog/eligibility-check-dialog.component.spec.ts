import { ComponentFixture, TestBed } from '@angular/core/testing';
import { of } from 'rxjs';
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
