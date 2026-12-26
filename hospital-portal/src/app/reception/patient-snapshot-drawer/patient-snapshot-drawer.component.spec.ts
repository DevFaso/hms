import { ComponentFixture, TestBed } from '@angular/core/testing';
import { PatientSnapshotDrawerComponent } from './patient-snapshot-drawer.component';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { ReceptionService } from '../reception.service';
import { ToastService } from '../../core/toast.service';
import { Observable, of } from 'rxjs';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('PatientSnapshotDrawerComponent', () => {
  let component: PatientSnapshotDrawerComponent;
  let fixture: ComponentFixture<PatientSnapshotDrawerComponent>;

  const mockSnapshot = {
    fullName: 'John Doe',
    mrn: 'MRN001',
    dob: '1990-01-01',
    phone: '555-0100',
    email: 'john@example.com',
    address: '123 Main St',
    alerts: {
      incompleteDemographics: false,
      missingInsurance: false,
      expiredInsurance: false,
      noPrimaryInsurance: false,
      outstandingBalance: false,
    },
    insurance: {
      insuranceId: 'ins-1',
      primaryPayer: 'Acme Insurance',
      policyNumber: 'POL-123',
      expiresOn: '2027-12-31',
      expired: false,
      hasActiveCoverage: true,
      verifiedAt: null,
      verifiedBy: null,
    },
    billing: {
      openInvoiceCount: 0,
      totalBalanceDue: 0,
    },
  };

  const mockReceptionService: {
    getPatientSnapshot: () => Observable<unknown>;
    attestEligibility: () => Observable<unknown>;
    declareSelfPay: jasmine.Spy;
    withdrawSelfPay: jasmine.Spy;
  } = {
    getPatientSnapshot: () => of(mockSnapshot),
    attestEligibility: () => of({}),
    declareSelfPay: jasmine.createSpy('declareSelfPay').and.returnValue(of(undefined)),
    withdrawSelfPay: jasmine.createSpy('withdrawSelfPay').and.returnValue(of(undefined)),
  };

  function open(snapshot: unknown): HTMLElement {
    mockReceptionService.getPatientSnapshot = () => of(snapshot);
    component.patientId = 'p1';
    component.ngOnChanges({
      patientId: {
        currentValue: 'p1',
        previousValue: null,
        firstChange: true,
        isFirstChange: () => true,
      },
    });
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  it('QA R97-01: an uninsured patient can be declared self-pay, and the desk lists are told', () => {
    const el = open({
      ...mockSnapshot,
      alerts: { ...mockSnapshot.alerts, missingInsurance: true },
      insurance: { hasActiveCoverage: false, expired: false, selfPay: false },
    });
    const changed = jasmine.createSpy('selfPayChanged');
    component.selfPayChanged.subscribe(changed);
    expect(el.querySelector('[data-testid="snapshot-self-pay"]')).toBeNull();

    el.querySelector<HTMLButtonElement>('[data-testid="snapshot-self-pay-declare"]')!.click();

    expect(mockReceptionService.declareSelfPay).toHaveBeenCalledWith('p1');
    expect(changed).toHaveBeenCalled();
    mockReceptionService.getPatientSnapshot = () => of(mockSnapshot);
  });

  it('QA R97-01: a self-pay patient is shown as such, with no insurance alert, and it can be withdrawn', () => {
    const el = open({
      ...mockSnapshot,
      insurance: {
        hasActiveCoverage: false,
        expired: false,
        selfPay: true,
        selfPayDeclaredAt: '2026-12-12T09:00:00',
      },
    });
    expect(el.querySelector('[data-testid="snapshot-self-pay"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="snapshot-self-pay-declare"]')).toBeNull();
    expect(el.querySelector('.alert-chips')).toBeNull();

    el.querySelector<HTMLButtonElement>('[data-testid="snapshot-self-pay-withdraw"]')!.click();

    expect(mockReceptionService.withdrawSelfPay).toHaveBeenCalledWith('p1');
    mockReceptionService.getPatientSnapshot = () => of(mockSnapshot);
  });

  it('QA R97-01: a patient with a coverage in force is offered no self-pay declaration', () => {
    const el = open(mockSnapshot);
    expect(el.querySelector('[data-testid="snapshot-self-pay-declare"]')).toBeNull();
    expect(el.querySelector('[data-testid="snapshot-self-pay"]')).toBeNull();
  });

  const mockToastService = {
    success: jasmine.createSpy('success'),
    error: jasmine.createSpy('error'),
  };

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [PatientSnapshotDrawerComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideHttpClient(withXhr()),
        provideHttpClientTesting(),
        { provide: ReceptionService, useValue: mockReceptionService },
        { provide: ToastService, useValue: mockToastService },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(PatientSnapshotDrawerComponent);
    component = fixture.componentInstance;
  });

  it('should create', () => {
    expect(component).toBeTruthy();
  });

  it('should load snapshot when patientId changes', () => {
    component.patientId = 'p1';
    component.ngOnChanges({
      patientId: {
        currentValue: 'p1',
        previousValue: null,
        firstChange: true,
        isFirstChange: () => true,
      },
    });
    expect(component.snapshot()).toBeTruthy();
    expect(component.snapshot()?.fullName).toBe('John Doe');
  });

  it('should emit panelClosed', () => {
    spyOn(component.panelClosed, 'emit');
    component.panelClosed.emit();
    expect(component.panelClosed.emit).toHaveBeenCalled();
  });

  it('should open attest modal', () => {
    component.openAttestModal();
    expect(component.showAttestModal()).toBe(true);
    expect(component.attestNotes()).toBe('');
  });

  it('QA D3985 (r77): an unpaid pharmacy credit « à facturer » shows in the balance and as an alert', () => {
    mockReceptionService.getPatientSnapshot = () =>
      of({
        ...mockSnapshot,
        alerts: { ...mockSnapshot.alerts, outstandingBalance: true, pharmacyCreditDue: true },
        billing: {
          openInvoiceCount: 0,
          totalBalanceDue: 1500,
          invoiceBalanceDue: 0,
          pharmacyCreditCount: 1,
          pharmacyCreditDue: 1500,
        },
      });
    component.patientId = 'p1';
    component.ngOnChanges({
      patientId: {
        currentValue: 'p1',
        previousValue: null,
        firstChange: true,
        isFirstChange: () => true,
      },
    });
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelector('[data-testid="snapshot-pharmacy-credit-chip"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="snapshot-pharmacy-credit"]')).not.toBeNull();
    mockReceptionService.getPatientSnapshot = () => of(mockSnapshot);
  });

  /** QA D1038 / D986: a non-primary policy is never labelled the primary payer. */
  for (const hasPrimary of [true, false]) {
    it(`labels the payer as ${hasPrimary ? 'primary' : 'an insurer'} when hasPrimary=${hasPrimary}`, () => {
      mockReceptionService.getPatientSnapshot = () =>
        of({
          ...mockSnapshot,
          alerts: { ...mockSnapshot.alerts, noPrimaryInsurance: !hasPrimary },
          insurance: { ...mockSnapshot.insurance, hasPrimary },
        });
      component.patientId = 'p1';
      component.ngOnChanges({
        patientId: {
          currentValue: 'p1',
          previousValue: null,
          firstChange: true,
          isFirstChange: () => true,
        },
      });
      fixture.detectChanges();
      const labels = Array.from(
        (fixture.nativeElement as HTMLElement).querySelectorAll('.field-label'),
      ).map((e) => e.textContent?.trim());
      expect(labels).toContain(
        hasPrimary ? 'RECEPTION.PRIMARY_PAYER' : 'RECEPTION.INSURANCE_PROVIDER',
      );
      expect(labels).not.toContain(
        hasPrimary ? 'RECEPTION.INSURANCE_PROVIDER' : 'RECEPTION.PRIMARY_PAYER',
      );
    });
  }

  /** QA D3150 (r70a): « Assurance vérifiée » names the verifier by name, never by login. */
  for (const name of ['Awa Ouedraogo', null]) {
    it(`shows the verification ${name ? 'with the name' : 'without a name'}, never the login`, () => {
      mockReceptionService.getPatientSnapshot = () =>
        of({
          ...mockSnapshot,
          insurance: {
            ...mockSnapshot.insurance,
            verifiedAt: '2026-11-22T02:52:30',
            verifiedBy: 'test.receptionist.t2.r67',
            verifiedByName: name,
          },
        });
      component.patientId = 'p1';
      component.ngOnChanges({
        patientId: {
          currentValue: 'p1',
          previousValue: null,
          firstChange: true,
          isFirstChange: () => true,
        },
      });
      fixture.detectChanges();
      const host = fixture.nativeElement as HTMLElement;
      const chip = host.querySelector('[data-testid="snapshot-insurance-verified"]')!.textContent!;
      expect(chip).not.toContain('test.receptionist.t2.r67');
      if (name) expect(chip).toContain(name);
      const labels = Array.from(host.querySelectorAll('.field-label')).map((e) =>
        e.textContent?.trim(),
      );
      expect(labels).toContain('RECEPTION.INSURANCE_VERIFIED');
    });
  }

  // QA D1125 (D1004 class, round 20): opened from the person_search icon or the
  // patient name, the drawer kept focus on its opener, had no role, ignored
  // Escape and let Tab walk into the queue behind it.
  it('is a labelled modal: focus moves in, Escape closes it, focus goes back to the opener', () => {
    const opener = document.createElement('button');
    opener.textContent = 'Aperçu';
    document.body.appendChild(opener);
    opener.focus();
    // Created after the click, as the reception cockpit's @if does.
    fixture = TestBed.createComponent(PatientSnapshotDrawerComponent);
    component = fixture.componentInstance;
    document.body.appendChild(fixture.nativeElement);
    const closed = jasmine.createSpy('panelClosed');
    component.panelClosed.subscribe(closed);
    component.patientId = 'p1';
    fixture.detectChanges();

    const active = document.activeElement as HTMLElement;
    const dialog = active.closest<HTMLElement>('[role="dialog"]');
    expect(dialog).withContext('focus moved into the drawer').not.toBeNull();
    expect(dialog!.getAttribute('aria-modal')).toBe('true');
    const title = document.getElementById(dialog!.getAttribute('aria-labelledby') ?? '');
    expect(title?.textContent?.trim()).toBe('RECEPTION.PATIENT_SNAPSHOT');

    active.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
    expect(closed).toHaveBeenCalledTimes(1);
    fixture.destroy();
    expect(document.activeElement).withContext('focus back on the opener').toBe(opener);
    opener.remove();
  });
});
