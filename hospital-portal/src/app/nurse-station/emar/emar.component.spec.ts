import { displayDate } from '../../shared/pipes/date-time.pipe';
import { RoleContextService } from '../../core/role-context.service';
import { formatDate } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { Observable, of, Subject, throwError } from 'rxjs';

import { EmarComponent } from './emar.component';
import {
  MarVerificationResponse,
  NurseMedicationTask,
  NurseTaskService,
} from '../../services/nurse-task.service';
import { ToastService } from '../../core/toast.service';
import { mouseClick } from '../../testing/mouse-click';
import { reasonDialog } from '../../shared/reason-dialog/reason-dialog.testing';
import { installFocusRescue, uninstallFocusRescue } from '../../shared/a11y/focus-rescue';
import { expectEmptySubmitRefusal } from '../../testing/form-refusal-behaviour';
import { typeNotANumber, typeNumber } from '../../shared/forms/number-entry.testing';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

describe('EmarComponent (P1 #8 — five-rights barcode-scan loop)', () => {
  let fixture: ComponentFixture<EmarComponent>;
  let component: EmarComponent;
  let nurseSpy: jasmine.SpyObj<NurseTaskService>;
  let toastSpy: jasmine.SpyObj<ToastService>;

  const sampleTask: NurseMedicationTask = {
    id: 'task-1',
    patientId: 'pat-1',
    patientName: 'Alice Patient',
    medication: 'Amoxicillin',
    dose: '500 mg',
    route: 'PO',
    dueTime: '2026-04-30T08:00:00',
    status: 'PENDING',
  };

  beforeEach(async () => {
    nurseSpy = jasmine.createSpyObj<NurseTaskService>('NurseTaskService', [
      'getMedicationMAR',
      'verifyMedication',
      'administerMedication',
      'getAdministrationWitnessCandidates',
    ]);
    nurseSpy.getAdministrationWitnessCandidates.and.returnValue(
      of([{ userId: 'u-witness', displayName: 'Awa Kaboré' }]),
    );
    toastSpy = jasmine.createSpyObj<ToastService>('ToastService', [
      'success',
      'error',
      'info',
      'warning',
    ]);

    await TestBed.configureTestingModule({
      imports: [EmarComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: RoleContextService, useValue: { hasAnyActiveRole: () => true } },
        { provide: NurseTaskService, useValue: nurseSpy },
        { provide: ToastService, useValue: toastSpy },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(EmarComponent);
    component = fixture.componentInstance;
  });

  it('clears refusal state when switching dose', () => {
    component['selectTask'](sampleTask);
    component['givenBeforeError'].set('previous');
    component['earlyDoseError'].set('previous');
    component['givenBeforeAt'].set('2026-12-26T12:00');
    component['selectTask']({ ...sampleTask, id: 'second' });
    expect(component['givenBeforeError']()).toBeNull();
    expect(component['earlyDoseError']()).toBeNull();
    expect(component['givenBeforeAt']()).toBe('');
  });

  it('allows administrative review of a dose without offering or sending clinical verification or administration', () => {
    TestBed.inject(RoleContextService).hasAnyActiveRole = () => false;
    nurseSpy.administerMedication.and.returnValue(of({} as any));
    nurseSpy.getMedicationMAR.and.returnValue(of([sampleTask]));
    fixture.detectChanges();
    const c = component as any;
    c.selectTask(sampleTask);
    fixture.detectChanges();
    expect(root().querySelector('[data-testid="emar-verify"]')).toBeNull();
    expect(root().querySelector('.oversight-note')).toBeTruthy();
    c.verify();
    c.sendAdministration(sampleTask.id, { status: 'HELD', note: 'Administrative caller' });
    expect(nurseSpy.verifyMedication).not.toHaveBeenCalled();
    expect(nurseSpy.administerMedication).not.toHaveBeenCalled();
  });

  function root(): HTMLElement {
    return fixture.nativeElement as HTMLElement;
  }

  it('renders the loading state immediately and the empty state when no doses are due', () => {
    nurseSpy.getMedicationMAR.and.returnValue(of([]));

    fixture.detectChanges();

    expect(root().querySelector('[data-testid="emar-empty"]')).not.toBeNull();
    expect(nurseSpy.getMedicationMAR).toHaveBeenCalledOnceWith({ status: 'PENDING' });
  });

  it('renders the queue when due doses arrive', () => {
    nurseSpy.getMedicationMAR.and.returnValue(of([sampleTask]));

    fixture.detectChanges();

    expect(root().querySelector('[data-testid="emar-queue"]')).not.toBeNull();
    expect(root().querySelector(`[data-testid="emar-task-${sampleTask.id}"]`)).not.toBeNull();
  });

  it("QA D647: shows the due time in the reader's local zone, not the server's UTC clock", () => {
    // The server sends a zone-less UTC wall time; the header clock is local.
    // QA D949: a dose of another day shows its date, so the zone is checked on
    // a time of the reader's today (one minute ago, as UTC wall clock).
    const local = new Date(Date.now() - 60_000);
    const pad = (n: number) => String(n).padStart(2, '0');
    const utcWall = `${local.getUTCFullYear()}-${pad(local.getUTCMonth() + 1)}-${pad(local.getUTCDate())}T${pad(local.getUTCHours())}:${pad(local.getUTCMinutes())}:00`;
    nurseSpy.getMedicationMAR.and.returnValue(of([{ ...sampleTask, dueTime: utcWall }]));

    fixture.detectChanges();

    const text =
      root().querySelector(`[data-testid="emar-task-${sampleTask.id}"]`)?.textContent ?? '';
    expect(text).toContain(formatDate(local, 'shortTime', 'en-US', '+0000'));
  });

  it('QA D949: an overdue dose of another day shows its date, not the time alone', () => {
    nurseSpy.getMedicationMAR.and.returnValue(
      of([{ ...sampleTask, dueTime: '2026-04-30T08:00:00' }]),
    );
    fixture.detectChanges();
    const text =
      root().querySelector(`[data-testid="emar-task-${sampleTask.id}"]`)?.textContent ?? '';
    expect(text).toContain(displayDate('2026-04-30T08:00:00Z', 'en-US'));
  });

  describe('QA D799: the beta-lactam cross-reactivity advisory reaches the nurse', () => {
    const advisory = {
      summary: 'Réaction croisée possible : Ceftriaxone et l’allergie documentée à Pénicilline',
      detail: 'Ceftriaxone est une bêta-lactamine…',
      indicator: 'warning' as const,
      source: { label: 'HMS allergy check' },
      uuid: 'card-1',
    };
    const cefTask: NurseMedicationTask = {
      ...sampleTask,
      id: 'task-cef',
      medication: 'Ceftriaxone',
      dose: '1 g',
      route: 'IV',
      cdsAdvisories: [advisory],
    };

    it('marks the dose in the queue and shows the card before the scan steps', () => {
      nurseSpy.getMedicationMAR.and.returnValue(of([cefTask, sampleTask]));
      fixture.detectChanges();

      expect(root().querySelector('[data-testid="emar-advisory-chip-task-cef"]')).not.toBeNull();
      expect(
        root().querySelector(`[data-testid="emar-advisory-chip-${sampleTask.id}"]`),
      ).toBeNull();

      component['selectTask'](cefTask);
      fixture.detectChanges();
      const banner = root().querySelector('[data-testid="emar-allergy-advisory"]');
      expect(banner).not.toBeNull();
      expect(banner?.textContent).toContain('Ceftriaxone');
      expect(banner?.getAttribute('role')).toBe('alert');
    });

    it('shows no advisory for a dose without one (negative control)', () => {
      nurseSpy.getMedicationMAR.and.returnValue(of([sampleTask]));
      fixture.detectChanges();
      component['selectTask'](sampleTask);
      fixture.detectChanges();
      expect(root().querySelector('[data-testid="emar-allergy-advisory"]')).toBeNull();
    });

    it("repeats the verify answer's advisory next to the green toast, and Record Given stays available", () => {
      nurseSpy.getMedicationMAR.and.returnValue(of([cefTask]));
      nurseSpy.verifyMedication.and.returnValue(
        of({
          marId: cefTask.id,
          outcomes: { PATIENT: true, DRUG: true, DOSE: true, ROUTE: true, TIME: true },
          failedChecks: [],
          failureReasons: {},
          allPassed: true,
          verifiedAt: '2026-10-25T08:01:00',
          cdsAdvisories: [advisory],
        } as MarVerificationResponse),
      );
      fixture.detectChanges();
      component['selectTask'](cefTask);
      component['patientScan'].set('CHW7809');
      component['medicationScan'].set('Ceftriaxone');
      component['doseScan'].set('1 g');
      component['routeScan'].set('IV');
      component['verify']();
      fixture.detectChanges();

      expect(toastSpy.success).toHaveBeenCalled();
      expect(toastSpy.info).toHaveBeenCalledOnceWith(advisory.summary);
      expect(root().querySelector('[data-testid="emar-allergy-advisory"]')).not.toBeNull();
      expect(component['needsOverride']()).toBeFalse();
    });
  });

  /** QA D1584 / D1585: the allergy stop's review state in its three forms, as the server reads it. */
  const stopCard = {
    summary:
      'Allergy alert: Amoxicillin is ordered and the patient has a documented allergy to Penicillin',
    indicator: 'critical' as const,
    source: { label: 'HMS allergy check' },
  };
  const reviewStates = {
    AWAITING_REVIEW: { state: 'AWAITING_REVIEW' as const },
    CONTINUE: {
      state: 'CONTINUE' as const,
      reviewedByName: 'Aminata Ouedraogo',
      reviewedAt: '2026-11-10T09:30:00',
      plan: 'Surveillance 30 min après chaque dose, adrénaline au chevet',
      rationale: 'Éruption cutanée ancienne',
    },
    STOP: {
      state: 'STOP' as const,
      reviewedByName: 'Aminata Ouedraogo',
      reviewedAt: '2026-11-10T09:30:00',
    },
  };
  function expectReviewState(container: Element | null, state: keyof typeof reviewStates): void {
    const box = container?.querySelector('[data-testid="allergy-review-state"]');
    expect(box?.classList).toContain(
      `allergy-review-state--${({ AWAITING_REVIEW: 'awaiting', CONTINUE: 'continue', STOP: 'stop' } as const)[state]}`,
    );
    const title =
      box?.querySelector('[data-testid="allergy-review-state-title"]')?.textContent ?? '';
    const plan = box?.querySelector('[data-testid="allergy-review-state-plan"]');
    const by = box?.querySelector('[data-testid="allergy-review-state-by"]');
    if (state === 'AWAITING_REVIEW') {
      expect(title).toContain('ALLERGY_REVIEW_STATE.TITLE_AWAITING');
      expect(by).toBeNull();
      expect(plan).toBeNull();
    } else if (state === 'CONTINUE') {
      expect(title).toContain('ALLERGY_REVIEW_STATE.TITLE_CONTINUE');
      expect(by).not.toBeNull();
      expect(plan?.textContent).toContain('adrénaline au chevet');
      expect(box?.textContent).toContain('Éruption cutanée ancienne');
    } else {
      expect(title).toContain('ALLERGY_REVIEW_STATE.TITLE_STOP');
      expect(by).not.toBeNull();
      expect(plan).toBeNull();
    }
  }

  for (const state of ['AWAITING_REVIEW', 'CONTINUE', 'STOP'] as const) {
    it(`QA D1584: the eMAR card shows the prescriber review state (${state})`, () => {
      const task: NurseMedicationTask = {
        ...sampleTask,
        id: 'task-amox',
        medication: 'Amoxicillin',
        cdsAdvisories: [stopCard],
        allergyReview: reviewStates[state],
      };
      nurseSpy.getMedicationMAR.and.returnValue(of([task]));
      fixture.detectChanges();
      component['selectTask'](task);
      fixture.detectChanges();
      expectReviewState(root().querySelector('[data-testid="emar-allergy-advisory"]'), state);
    });
  }

  it("QA D1584: the bedside verify's review state replaces the row's", () => {
    const task: NurseMedicationTask = {
      ...sampleTask,
      id: 'task-amox',
      medication: 'Amoxicillin',
      cdsAdvisories: [stopCard],
      allergyReview: reviewStates.AWAITING_REVIEW,
    };
    nurseSpy.getMedicationMAR.and.returnValue(of([task]));
    nurseSpy.verifyMedication.and.returnValue(
      of({
        marId: task.id,
        outcomes: { PATIENT: true, DRUG: true, DOSE: true, ROUTE: true, TIME: true },
        failedChecks: [],
        failureReasons: {},
        allPassed: true,
        verifiedAt: '2026-11-10T10:01:00',
        cdsAdvisories: [stopCard],
        allergyReview: reviewStates.CONTINUE,
      } as MarVerificationResponse),
    );
    fixture.detectChanges();
    component['selectTask'](task);
    component['patientScan'].set('CHW7809');
    component['medicationScan'].set('Amoxicillin');
    component['doseScan'].set(task.dose);
    component['routeScan'].set(task.route);
    component['verify']();
    fixture.detectChanges();
    expectReviewState(root().querySelector('[data-testid="emar-allergy-advisory"]'), 'CONTINUE');
  });

  it('QA D1225: the chosen dose shows the doses already recorded, with their reasons', () => {
    const task = {
      ...sampleTask,
      doseHistory: [
        { id: 'h1', status: 'GIVEN', reason: 'Départ au bloc', givenEarly: true },
        { id: 'h0', status: 'REFUSED', reason: 'Nausées', givenEarly: false },
      ],
    };
    nurseSpy.getMedicationMAR.and.returnValue(of([task]));
    fixture.detectChanges();
    component['selectTask'](task);
    fixture.detectChanges();

    const history = root().querySelector('[data-testid="emar-dose-history"]');
    expect(history).not.toBeNull();
    expect(history?.querySelector('details')?.hasAttribute('open')).toBeTrue();
    expect(root().querySelector('[data-testid="mar-dose-early-h1"]')).not.toBeNull();
    expect(root().querySelector('[data-testid="mar-dose-reason-h1"]')?.textContent).toContain(
      'Départ au bloc',
    );
    expect(root().querySelector('[data-testid="mar-dose-reason-h0"]')?.textContent).toContain(
      'Nausées',
    );
  });

  it('QA D1225: a dose never recorded shows no history (negative control)', () => {
    nurseSpy.getMedicationMAR.and.returnValue(of([sampleTask]));
    fixture.detectChanges();
    component['selectTask'](sampleTask);
    fixture.detectChanges();
    expect(root().querySelector('[data-testid="emar-dose-history"]')).toBeNull();
  });

  it('shows the error state when the MAR fetch fails', () => {
    nurseSpy.getMedicationMAR.and.returnValue(
      throwError(() => new Error('network')) as Observable<NurseMedicationTask[]>,
    );

    fixture.detectChanges();

    expect(root().querySelector('[data-testid="emar-error"]')).not.toBeNull();
  });

  it('calls verifyMedication with all four scan values and toasts success when allPassed', () => {
    nurseSpy.getMedicationMAR.and.returnValue(of([sampleTask]));
    const response: MarVerificationResponse = {
      marId: sampleTask.id,
      outcomes: { PATIENT: true, DRUG: true, DOSE: true, ROUTE: true, TIME: true },
      failedChecks: [],
      failureReasons: {},
      allPassed: true,
      verifiedAt: '2026-04-30T08:01:00',
    };
    nurseSpy.verifyMedication.and.returnValue(of(response));

    fixture.detectChanges();
    component['selectTask'](sampleTask);
    component['patientScan'].set('pat-uuid');
    component['medicationScan'].set('AMOX-500');
    component['doseScan'].set('500 mg');
    component['routeScan'].set('PO');
    component['verify']();

    expect(nurseSpy.verifyMedication).toHaveBeenCalledOnceWith(sampleTask.id, {
      patientScanValue: 'pat-uuid',
      medicationScanValue: 'AMOX-500',
      doseScanValue: '500 mg',
      routeScanValue: 'PO',
    });
    expect(toastSpy.success).toHaveBeenCalled();
  });

  describe('QA D1329 (round 29): the five-rights entries are starred, required and marked one by one', () => {
    function openTask(): void {
      nurseSpy.getMedicationMAR.and.returnValue(of([sampleTask]));
      document.body.appendChild(fixture.nativeElement);
      fixture.detectChanges();
      component['selectTask'](sampleTask);
      fixture.detectChanges();
    }
    afterEach(() => (fixture.nativeElement as HTMLElement).remove());

    it('an empty press marks all four, each starred, and sends nothing', () => {
      openTask();
      const marked = expectEmptySubmitRefusal(fixture, {
        button: '[data-testid="emar-verify"]',
        sent: nurseSpy.verifyMedication,
      });
      expect(marked).toEqual(['emar-patient-scan', 'emar-med-scan', 'emar-dose', 'emar-route']);
    });

    it('with the patient scanned, the refusal names and marks only the three blank entries', () => {
      openTask();
      const patient = root().querySelector<HTMLInputElement>('#emar-patient-scan')!;
      patient.value = 'CHW';
      patient.dispatchEvent(new Event('input'));
      fixture.detectChanges();
      const marked = expectEmptySubmitRefusal(fixture, {
        button: '[data-testid="emar-verify"]',
        notMarked: ['emar-patient-scan'],
        sent: nurseSpy.verifyMedication,
      });
      expect(marked).toEqual(['emar-med-scan', 'emar-dose', 'emar-route']);
    });
  });

  it('QA D1025: choosing a dose prefills neither the dose nor the route the nurse must confirm', () => {
    nurseSpy.getMedicationMAR.and.returnValue(of([sampleTask]));
    fixture.detectChanges();
    component['selectTask'](sampleTask);
    expect(component['doseScan']()).toBe('');
    expect(component['routeScan']()).toBe('');
  });

  it('QA D922: a controlled dose is given only with a witness, sent with the dose', () => {
    const morphine: NurseMedicationTask = {
      ...sampleTask,
      id: 'task-mor',
      controlledSubstance: true,
    };
    nurseSpy.getMedicationMAR.and.returnValue(of([morphine]));
    nurseSpy.administerMedication.and.returnValue(of(morphine));
    fixture.detectChanges();
    component['selectTask'](morphine);
    fixture.detectChanges();
    component['verification'].set({
      marId: morphine.id,
      outcomes: { PATIENT: true, DRUG: true, DOSE: true, ROUTE: true, TIME: true },
      failedChecks: [],
      failureReasons: {},
      allPassed: true,
      verifiedAt: '2026-04-30T08:01:00',
    });
    expect(root().querySelector('[data-testid="witness-picker"]')).not.toBeNull();
    expect(component['canAdminister']()).toBeFalse();
    component['administer']('GIVEN');
    expect(nurseSpy.administerMedication).not.toHaveBeenCalled();

    component['witnessUserId'].set('u-witness');
    // QA R97-28: picked is not witnessed; the dose waits for the witness's own confirmation.
    expect(component['canAdminister']()).toBeFalse();
    expect(component['administerBlockReason']()).toContain('SUBMIT_GUARD.WITNESS_CONFIRM');
    component['administer']('GIVEN');
    expect(nurseSpy.administerMedication).not.toHaveBeenCalled();

    component['witnessConfirmed'].set(true);
    expect(component['canAdminister']()).toBeTrue();
    component['administer']('GIVEN');
    expect(nurseSpy.administerMedication).toHaveBeenCalledOnceWith(morphine.id, {
      status: 'GIVEN',
      witnessUserId: 'u-witness',
    });
  });

  /** Review of #1638: "1e" in a quantity field blocks the dose; it is not sent as nothing stated, nor as zero. */
  it('a quantity that is not a number blocks Record given until it is corrected', () => {
    const morphine: NurseMedicationTask = {
      ...sampleTask,
      id: 'task-mor',
      controlledSubstance: true,
    };
    nurseSpy.getMedicationMAR.and.returnValue(of([morphine]));
    nurseSpy.administerMedication.and.returnValue(of(morphine));
    fixture.detectChanges();
    component['selectTask'](morphine);
    component['verification'].set({
      marId: morphine.id,
      outcomes: { PATIENT: true, DRUG: true, DOSE: true, ROUTE: true, TIME: true },
      failedChecks: [],
      failureReasons: {},
      allPassed: true,
      verifiedAt: '2026-04-30T08:01:00',
    });
    component['witnessUserId'].set('u-witness');
    component['witnessConfirmed'].set(true);
    fixture.detectChanges();
    const drawn = root().querySelector('[data-testid="witness-drawn"]') as HTMLInputElement;
    const give = root().querySelector('[data-testid="emar-administer-given"]') as HTMLButtonElement;

    typeNotANumber(drawn);
    fixture.detectChanges();
    expect(component['canAdminister']()).toBeFalse();
    expect(component['administerBlockReason']()).toContain('SUBMIT_GUARD.WITNESS_QUANTITY');
    give.click();
    fixture.detectChanges();
    expect(nurseSpy.administerMedication).not.toHaveBeenCalled();

    typeNumber(drawn, '1');
    fixture.detectChanges();
    give.click();
    expect(nurseSpy.administerMedication).toHaveBeenCalledOnceWith(morphine.id, {
      status: 'GIVEN',
      witnessUserId: 'u-witness',
      quantityDrawn: 1,
    });
  });

  it('QA r99: more discarded than drawn keeps the Record-given button refusing, with its reason', () => {
    const morphine: NurseMedicationTask = {
      ...sampleTask,
      id: 'task-mor',
      controlledSubstance: true,
    };
    nurseSpy.getMedicationMAR.and.returnValue(of([morphine]));
    fixture.detectChanges();
    component['selectTask'](morphine);
    component['verification'].set({
      marId: morphine.id,
      outcomes: { PATIENT: true, DRUG: true, DOSE: true, ROUTE: true, TIME: true },
      failedChecks: [],
      failureReasons: {},
      allPassed: true,
      verifiedAt: '2026-04-30T08:01:00',
    });
    component['witnessUserId'].set('u-witness');
    component['witnessConfirmed'].set(true);
    component['doseWaste'].set({ quantityDrawn: 1, wasteQuantity: 2, invalid: false });
    expect(component['administerBlockReason']()).toContain('SUBMIT_GUARD.WITNESS_EXCEEDS');
    expect(component['canAdminister']()).toBeFalse();
    component['doseWaste'].set({ quantityDrawn: 2, wasteQuantity: 1, invalid: false });
    expect(component['canAdminister']()).toBeTrue();
    expect(component['administerBlockReason']() ?? '').not.toContain(
      'SUBMIT_GUARD.WITNESS_EXCEEDS',
    );
  });

  it('QA R97-28: the quantity drawn and the quantity discarded go with a controlled dose', () => {
    const morphine: NurseMedicationTask = {
      ...sampleTask,
      id: 'task-mor',
      controlledSubstance: true,
    };
    nurseSpy.getMedicationMAR.and.returnValue(of([morphine]));
    nurseSpy.administerMedication.and.returnValue(of(morphine));
    fixture.detectChanges();
    component['selectTask'](morphine);
    fixture.detectChanges();
    component['verification'].set({
      marId: morphine.id,
      outcomes: { PATIENT: true, DRUG: true, DOSE: true, ROUTE: true, TIME: true },
      failedChecks: [],
      failureReasons: {},
      allPassed: true,
      verifiedAt: '2026-04-30T08:01:00',
    });
    component['witnessUserId'].set('u-witness');
    component['witnessConfirmed'].set(true);
    component['doseWaste'].set({ quantityDrawn: 1, wasteQuantity: 0.5, invalid: false });
    component['administer']('GIVEN');
    expect(nurseSpy.administerMedication).toHaveBeenCalledOnceWith(morphine.id, {
      status: 'GIVEN',
      witnessUserId: 'u-witness',
      quantityDrawn: 1,
      wasteQuantity: 0.5,
    });
  });

  /** CR-03: a warning, and the dose stands. */
  it('warns on the documented exposure the answer carries, after recording the dose', () => {
    nurseSpy.getMedicationMAR.and.returnValue(of([sampleTask]));
    nurseSpy.administerMedication.and.returnValue(
      of({
        ...sampleTask,
        cdsAdvisories: [
          { summary: '3500 mg enregistrés', indicator: 'warning', source: { label: 'x' } },
          { summary: 'pour information', indicator: 'info', source: { label: 'x' } },
        ],
      }),
    );
    fixture.detectChanges();
    component['selectTask'](sampleTask);
    component['verification'].set({
      marId: sampleTask.id,
      outcomes: { PATIENT: true, DRUG: true, DOSE: true, ROUTE: true, TIME: true },
      failedChecks: [],
      failureReasons: {},
      allPassed: true,
      verifiedAt: '2026-04-30T08:01:00',
    });

    component['administer']('GIVEN');

    expect(nurseSpy.administerMedication).toHaveBeenCalled();
    expect(toastSpy.warning).toHaveBeenCalledOnceWith('3500 mg enregistrés');
  });

  it('records GIVEN with the override reason when the five-rights check failed', () => {
    nurseSpy.getMedicationMAR.and.returnValue(of([sampleTask]));
    nurseSpy.administerMedication.and.returnValue(of(sampleTask));

    fixture.detectChanges();
    component['selectTask'](sampleTask);
    component['verification'].set({
      marId: sampleTask.id,
      outcomes: { PATIENT: true, DRUG: false, DOSE: true, ROUTE: true, TIME: true },
      failedChecks: ['DRUG'],
      failureReasons: { DRUG: 'mismatch' },
      allPassed: false,
      verifiedAt: '2026-04-30T08:01:00',
    });
    component['overrideReason'].set('Pharmacy confirmed verbal substitution.');

    component['administer']('GIVEN');

    expect(nurseSpy.administerMedication).toHaveBeenCalledOnceWith(sampleTask.id, {
      status: 'GIVEN',
      overrideReason: 'Pharmacy confirmed verbal substitution.',
    });
  });

  it('QA D1159: "Suspendre" and "Refus du patient" need a reason, sent as the note', () => {
    nurseSpy.getMedicationMAR.and.returnValue(of([sampleTask]));
    nurseSpy.administerMedication.and.returnValue(of(sampleTask));
    fixture.detectChanges();
    component['selectTask'](sampleTask);
    fixture.detectChanges();
    const held = root().querySelector<HTMLButtonElement>('[data-testid="emar-administer-held"]')!;
    held.click();
    fixture.detectChanges();
    expect(nurseSpy.administerMedication).not.toHaveBeenCalled();
    expect(root().querySelector('#emar-hold-reason')?.getAttribute('aria-invalid')).toBe('true');

    const reason = root().querySelector<HTMLTextAreaElement>('#emar-hold-reason')!;
    reason.value = 'Patiente à jeun pour le bloc';
    reason.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    held.click();
    expect(nurseSpy.administerMedication).toHaveBeenCalledOnceWith(sampleTask.id, {
      status: 'HELD',
      note: 'Patiente à jeun pour le bloc',
    });
  });

  it('QA D233: a refused administration shows the server reason', () => {
    nurseSpy.getMedicationMAR.and.returnValue(of([sampleTask]));
    nurseSpy.administerMedication.and.returnValue(
      throwError(
        () =>
          new HttpErrorResponse({
            status: 400,
            error: { message: 'Les cinq vérifications ont échoué : motif de dérogation requis.' },
          }),
      ) as Observable<NurseMedicationTask>,
    );

    fixture.detectChanges();
    component['selectTask'](sampleTask);
    // QA D1159: a refusal is recorded with its reason.
    component['holdRefuseReason'].set('Nausées');
    component['administer']('REFUSED');

    expect(toastSpy.error).toHaveBeenCalledOnceWith(
      'Les cinq vérifications ont échoué : motif de dérogation requis.',
    );
  });

  // QA D1210 (round 23, portal half): the server refuses a dose given before
  // the minimum gap since the last one (nurse.mar.doseTooSoon on the field
  // earlyDoseReason) unless the nurse says why. The eMAR showed the refusal as
  // a toast and offered no way to give the dose early: a dead end.
  const tooSoon = () =>
    throwError(
      () =>
        new HttpErrorResponse({
          status: 400,
          error: {
            message:
              'Dose trop rapprochée : dernière dose le 01/11 10:00, prochaine au plus tôt 13:00 (toutes les 4 h).',
            field: 'earlyDoseReason',
            fieldErrors: {
              earlyDoseReason:
                'Dose trop rapprochée : dernière dose le 01/11 10:00, prochaine au plus tôt 13:00 (toutes les 4 h).',
            },
          },
        }),
    ) as Observable<NurseMedicationTask>;

  // QA D1283 (round 27): the early dose given, the panel closed and the queue
  // reloaded under the loading state; focus fell to the eMAR SECTION. The
  // panel now names the task's queue button as where focus comes back.
  it('QA D1283: after an early dose is given focus returns to the task in the queue', async () => {
    installFocusRescue(document);
    try {
      const settle = async () => {
        await new Promise((resolve) => setTimeout(resolve, 0));
        await new Promise((resolve) => setTimeout(resolve, 0));
      };
      const morphine: NurseMedicationTask = { ...sampleTask, id: 'task-mor' };
      nurseSpy.getMedicationMAR.and.returnValue(of([morphine, sampleTask]));
      nurseSpy.administerMedication.and.returnValues(tooSoon(), of(morphine));
      fixture.detectChanges();
      const queueButton = () =>
        root().querySelector<HTMLButtonElement>('[data-testid="emar-task-task-mor"]');
      queueButton()!.focus();
      queueButton()!.click();
      fixture.detectChanges();
      component['verification'].set({
        marId: morphine.id,
        outcomes: { PATIENT: true, DRUG: true, DOSE: true, ROUTE: true, TIME: true },
        failedChecks: [],
        failureReasons: {},
        allPassed: true,
        verifiedAt: '2026-04-30T08:01:00',
      });
      fixture.detectChanges();
      const give = root().querySelector<HTMLButtonElement>(
        '[data-testid="emar-administer-given"]',
      )!;
      give.focus();
      give.click();
      fixture.detectChanges();
      await settle();
      const dialog = reasonDialog(fixture)!;
      const field = dialog.querySelector<HTMLTextAreaElement>(
        '[data-testid="reason-dialog-reason"]',
      )!;
      field.value = 'Douleur EVA 9/10, avis du médecin de garde';
      field.dispatchEvent(new Event('input'));
      fixture.detectChanges();
      const reload = new Subject<NurseMedicationTask[]>();
      nurseSpy.getMedicationMAR.and.returnValue(reload.asObservable());
      dialog.querySelector<HTMLElement>('[data-testid="reason-dialog-confirm"]')!.click();
      fixture.detectChanges();
      await settle();
      expect(reasonDialog(fixture)).toBeNull();
      expect(document.activeElement).not.toBe(root());
      expect(document.activeElement).not.toBe(document.body);

      reload.next([morphine, sampleTask]);
      reload.complete();
      fixture.detectChanges();
      await settle();
      expect(document.activeElement).toBe(queueButton());
    } finally {
      uninstallFocusRescue();
    }
  });

  it('r82 F2: a reason refused as too short keeps the dialog open, with the typed reason and the error under it', () => {
    const short = 'Indiquez un motif contenant au moins 10 caractères hors espaces.';
    const tooShort = throwError(
      () =>
        new HttpErrorResponse({
          status: 400,
          error: {
            message: short,
            field: 'earlyDoseReason',
            fieldErrors: { earlyDoseReason: short },
          },
        }),
    ) as Observable<NurseMedicationTask>;
    const morphine: NurseMedicationTask = { ...sampleTask, id: 'task-mor' };
    nurseSpy.getMedicationMAR.and.returnValue(of([morphine]));
    nurseSpy.administerMedication.and.returnValues(tooSoon(), tooShort);
    fixture.detectChanges();
    component['selectTask'](morphine);
    component['verification'].set({
      marId: morphine.id,
      outcomes: { PATIENT: true, DRUG: true, DOSE: true, ROUTE: true, TIME: true },
      failedChecks: [],
      failureReasons: {},
      allPassed: true,
      verifiedAt: '2026-04-30T08:01:00',
    });
    fixture.detectChanges();
    root().querySelector<HTMLButtonElement>('[data-testid="emar-administer-given"]')!.click();
    fixture.detectChanges();
    const dialog = reasonDialog(fixture)!;
    const field = dialog.querySelector<HTMLTextAreaElement>(
      '[data-testid="reason-dialog-reason"]',
    )!;
    field.value = 'ok';
    field.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    mouseClick(dialog.querySelector<HTMLElement>('[data-testid="reason-dialog-confirm"]')!);
    fixture.detectChanges();

    const still = reasonDialog(fixture);
    expect(still).withContext('the dialog stays open').toBe(dialog);
    expect(
      still!.querySelector<HTMLTextAreaElement>('[data-testid="reason-dialog-reason"]')!.value,
    ).toBe('ok');
    expect(still!.querySelector('[data-testid="reason-dialog-error"]')?.textContent).toContain(
      short,
    );
    expect(toastSpy.error).not.toHaveBeenCalled();
  });

  it('QA D1210: a dose refused as too soon shows why and is given early with the reason (witness kept)', () => {
    const morphine: NurseMedicationTask = {
      ...sampleTask,
      id: 'task-mor',
      controlledSubstance: true,
    };
    nurseSpy.getMedicationMAR.and.returnValue(of([morphine]));
    nurseSpy.administerMedication.and.returnValues(tooSoon(), of(morphine));
    fixture.detectChanges();
    component['selectTask'](morphine);
    component['verification'].set({
      marId: morphine.id,
      outcomes: { PATIENT: true, DRUG: true, DOSE: true, ROUTE: true, TIME: true },
      failedChecks: [],
      failureReasons: {},
      allPassed: true,
      verifiedAt: '2026-04-30T08:01:00',
    });
    component['witnessUserId'].set('u-witness');
    component['witnessConfirmed'].set(true);
    fixture.detectChanges();
    // The panel's button sits below the test window's fold; the dialog it opens is a fixed overlay.
    root().querySelector<HTMLButtonElement>('[data-testid="emar-administer-given"]')!.click();
    fixture.detectChanges();

    const dialog = reasonDialog(fixture)!;
    expect(dialog).withContext('the reason is asked for').not.toBeNull();
    expect(dialog.querySelector('[data-testid="early-dose-why"]')?.textContent).toContain(
      'prochaine au plus tôt 13:00',
    );
    expect(toastSpy.error).not.toHaveBeenCalled();
    const field = dialog.querySelector<HTMLTextAreaElement>(
      '[data-testid="reason-dialog-reason"]',
    )!;
    mouseClick(field);
    field.value = 'Douleur EVA 9/10, avis du médecin de garde';
    field.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    mouseClick(dialog.querySelector<HTMLElement>('[data-testid="reason-dialog-confirm"]')!);
    fixture.detectChanges();

    expect(nurseSpy.administerMedication).toHaveBeenCalledTimes(2);
    expect(nurseSpy.administerMedication.calls.mostRecent().args).toEqual([
      morphine.id,
      {
        status: 'GIVEN',
        witnessUserId: 'u-witness',
        earlyDoseReason: 'Douleur EVA 9/10, avis du médecin de garde',
      },
    ]);
    expect(reasonDialog(fixture)).toBeNull();
    expect(toastSpy.success).toHaveBeenCalled();
  });

  // QA D1237 (round 25): an order whose frequency the MAR cannot schedule
  // stays open; the row says so, and a later dose is refused on
  // earlyDoseReason (nurse.mar.frequencyUnread) like a dose given too soon.
  it('QA round 30: an as-needed order shows its rule in the queue and the detail', () => {
    const label = 'Si besoin : au moins 6 h entre deux doses';
    const prn: NurseMedicationTask = {
      ...sampleTask,
      id: 'task-prn',
      asNeeded: true,
      prnMinIntervalHours: 6,
      prnLabel: label,
    };
    nurseSpy.getMedicationMAR.and.returnValue(of([prn, sampleTask]));
    fixture.detectChanges();
    expect(
      root().querySelector('[data-testid="emar-prn-chip-task-prn"]')?.textContent?.trim(),
    ).toBe(label);
    expect(root().querySelector(`[data-testid="emar-prn-chip-${sampleTask.id}"]`)).toBeNull();
    component['selectTask'](prn);
    fixture.detectChanges();
    expect(root().querySelector('[data-testid="emar-prn"]')?.textContent?.trim()).toBe(label);
  });

  // QA D3941: a ward order the pharmacy supplied, even in part, stays in the queue;
  // the supply is said on the row as information, never used to filter it.
  it('QA D3941: a partly supplied order stays in the queue and says what was supplied', () => {
    const partly: NurseMedicationTask = {
      ...sampleTask,
      id: 'task-partly',
      supplyStatus: 'PARTIALLY_SUPPLIED',
      quantitySupplied: 3,
      quantityOrdered: 9,
      supplyLabel: 'Pharmacie : fourni 3/9',
    };
    const supplied: NurseMedicationTask = {
      ...sampleTask,
      supplyStatus: 'SUPPLIED',
      quantitySupplied: 9,
      quantityOrdered: 9,
      supplyLabel: 'Pharmacie : fourni 9/9',
    };
    nurseSpy.getMedicationMAR.and.returnValue(of([partly, supplied]));
    fixture.detectChanges();
    const partlyChip = root().querySelector('[data-testid="emar-supply-chip-task-partly"]');
    expect(partlyChip?.textContent?.trim()).toBe('Pharmacie : fourni 3/9');
    expect(partlyChip?.classList).toContain('emar__queue-chip--advisory');
    const suppliedChip = root().querySelector(`[data-testid="emar-supply-chip-${supplied.id}"]`);
    expect(suppliedChip?.textContent?.trim()).toBe('Pharmacie : fourni 9/9');
    expect(suppliedChip?.classList).not.toContain('emar__queue-chip--advisory');
    component['selectTask'](partly);
    fixture.detectChanges();
    expect(root().querySelector('[data-testid="emar-supply"]')?.textContent?.trim()).toBe(
      'Pharmacie : fourni 3/9',
    );
  });

  // Review of #1335: sent to a partner or printed is not supplied; only the partner's dispense is.
  it('QA D3941: an external supply not yet confirmed is marked, a confirmed one is not', () => {
    const pending: NurseMedicationTask = {
      ...sampleTask,
      id: 'task-external-pending',
      supplyStatus: 'EXTERNAL_PENDING',
      supplyLabel: 'Fourniture externe non confirmée (pharmacie partenaire ou ordonnance remise)',
    };
    const confirmed: NurseMedicationTask = {
      ...sampleTask,
      supplyStatus: 'EXTERNAL_SUPPLIED',
      supplyLabel: 'Fourni par une pharmacie partenaire',
    };
    nurseSpy.getMedicationMAR.and.returnValue(of([pending, confirmed]));
    fixture.detectChanges();
    expect(
      root().querySelector('[data-testid="emar-supply-chip-task-external-pending"]')?.classList,
    ).toContain('emar__queue-chip--advisory');
    expect(
      root().querySelector(`[data-testid="emar-supply-chip-${confirmed.id}"]`)?.classList,
    ).not.toContain('emar__queue-chip--advisory');
  });

  it('QA D1237: a frequency the MAR cannot read is shown on the row and its refusal opens the reason dialog', () => {
    const unread: NurseMedicationTask = { ...sampleTask, id: 'task-unread', frequencyUnread: true };
    const unreadRefusal = throwError(
      () =>
        new HttpErrorResponse({
          status: 400,
          error: {
            field: 'earlyDoseReason',
            fieldErrors: {
              earlyDoseReason:
                'La fréquence de cette ordonnance (« toutes les heures ») ne peut pas être lue comme un horaire.',
            },
          },
        }),
    ) as Observable<NurseMedicationTask>;
    nurseSpy.getMedicationMAR.and.returnValue(of([unread, sampleTask]));
    nurseSpy.administerMedication.and.returnValues(unreadRefusal, of(unread));
    fixture.detectChanges();

    const chip = root().querySelector('[data-testid="emar-frequency-unread-chip-task-unread"]');
    expect(chip?.querySelector('[aria-hidden="true"]')?.textContent?.trim()).toBe(
      'EMAR.FREQUENCY_UNREAD_CHIP',
    );
    // The accessible label is the full sentence, read by a screen reader.
    expect(chip?.querySelector('.sr-only')?.textContent?.trim()).toBe(
      'EMAR.FREQUENCY_UNREAD_LABEL',
    );
    expect(root().querySelector(`[data-testid="emar-frequency-unread-chip-${sampleTask.id}"]`))
      .withContext('a readable frequency has no chip')
      .toBeNull();

    component['selectTask'](unread);
    component['verification'].set({
      marId: unread.id,
      outcomes: { PATIENT: true, DRUG: true, DOSE: true, ROUTE: true, TIME: true },
      failedChecks: [],
      failureReasons: {},
      allPassed: true,
      verifiedAt: '2026-04-30T08:01:00',
    });
    fixture.detectChanges();
    expect(
      root().querySelector('[data-testid="emar-frequency-unread"]')?.getAttribute('role'),
    ).toBe('note');
    root().querySelector<HTMLButtonElement>('[data-testid="emar-administer-given"]')!.click();
    fixture.detectChanges();

    const dialog = reasonDialog(fixture)!;
    expect(dialog).withContext('the reason is asked for').not.toBeNull();
    expect(dialog.querySelector('[data-testid="early-dose-why"]')?.textContent).toContain(
      'ne peut pas être lue',
    );
    // QA D1265 (round 26): the dialog is titled for an unreadable frequency,
    // not "Dose before the minimum interval".
    expect(dialog.querySelector('h2')?.textContent?.trim()).toBe(
      'EMAR.FREQUENCY_UNREAD_DIALOG.TITLE',
    );
    expect(dialog.textContent).not.toContain('EMAR.EARLY_DOSE.TITLE');
  });

  // QA D1254 (round 26, regression of D1236): a dose inside its slot window
  // but before the minimum interval is listed (status DUE, earlyDose) and says
  // so in the queue and the detail; Give leads to the early-dose dialog,
  // titled for an early dose.
  it('QA D1254: an early dose is listed, marked early, and Give opens the early-dose dialog', () => {
    const early: NurseMedicationTask = {
      ...sampleTask,
      id: 'task-early',
      status: 'DUE',
      earlyDose: true,
    };
    nurseSpy.getMedicationMAR.and.returnValue(of([early, sampleTask]));
    nurseSpy.administerMedication.and.returnValue(tooSoon());
    fixture.detectChanges();

    const chip = root().querySelector('[data-testid="emar-early-dose-chip-task-early"]');
    expect(chip?.querySelector('.sr-only')?.textContent?.trim()).toBe('EMAR.EARLY_DOSE.CHIP_LABEL');
    expect(
      root().querySelector(`[data-testid="emar-early-dose-chip-${sampleTask.id}"]`),
    ).toBeNull();

    component['selectTask'](early);
    component['verification'].set({
      marId: early.id,
      outcomes: { PATIENT: true, DRUG: true, DOSE: true, ROUTE: true, TIME: true },
      failedChecks: [],
      failureReasons: {},
      allPassed: true,
      verifiedAt: '2026-04-30T08:01:00',
    });
    fixture.detectChanges();
    expect(root().querySelector('[data-testid="emar-early-dose"]')?.getAttribute('role')).toBe(
      'note',
    );
    root().querySelector<HTMLButtonElement>('[data-testid="emar-administer-given"]')!.click();
    fixture.detectChanges();

    const dialog = reasonDialog(fixture)!;
    expect(dialog).withContext('the early-dose reason is asked for').not.toBeNull();
    expect(dialog.querySelector('h2')?.textContent?.trim()).toBe('EMAR.EARLY_DOSE.TITLE');
  });

  it('QA D1210: "Retour" on the early-dose reason records nothing', () => {
    nurseSpy.getMedicationMAR.and.returnValue(of([sampleTask]));
    nurseSpy.administerMedication.and.returnValue(tooSoon());
    fixture.detectChanges();
    component['selectTask'](sampleTask);
    component['holdRefuseReason'].set('');
    component['verification'].set({
      marId: sampleTask.id,
      outcomes: { PATIENT: true, DRUG: true, DOSE: true, ROUTE: true, TIME: true },
      failedChecks: [],
      failureReasons: {},
      allPassed: true,
      verifiedAt: '2026-04-30T08:01:00',
    });
    component['administer']('GIVEN');
    const dialog = reasonDialog(fixture)!;
    mouseClick(dialog.querySelector<HTMLElement>('[data-testid="reason-dialog-cancel"]')!);
    fixture.detectChanges();
    expect(reasonDialog(fixture)).toBeNull();
    expect(nurseSpy.administerMedication).toHaveBeenCalledTimes(1);
  });

  it('does not call administer when GIVEN is requested without verification or override', () => {
    nurseSpy.getMedicationMAR.and.returnValue(of([sampleTask]));

    fixture.detectChanges();
    component['selectTask'](sampleTask);
    // No verification ran, no override reason — administer must be a no-op.
    component['administer']('GIVEN');

    expect(nurseSpy.administerMedication).not.toHaveBeenCalled();
  });

  it('drops a late verify response when the nurse switches to a different task mid-flight', () => {
    const otherTask: NurseMedicationTask = { ...sampleTask, id: 'task-2' };
    nurseSpy.getMedicationMAR.and.returnValue(of([sampleTask, otherTask]));

    // First verify call returns a Subject we can resolve later.
    const verifySubject = new Subject<MarVerificationResponse>();
    nurseSpy.verifyMedication.and.returnValue(verifySubject.asObservable());

    fixture.detectChanges();
    component['selectTask'](sampleTask);
    component['patientScan'].set('pat-uuid');
    component['medicationScan'].set('AMOX-500');
    component['doseScan'].set('500 mg');
    component['routeScan'].set('PO');
    component['verify']();

    // Switch to a different MAR row before the response arrives.
    component['selectTask'](otherTask);

    // Late response for the original task fires.
    verifySubject.next({
      marId: sampleTask.id,
      outcomes: { PATIENT: true, DRUG: true, DOSE: true, ROUTE: true, TIME: true },
      failedChecks: [],
      failureReasons: {},
      allPassed: true,
      verifiedAt: '2026-04-30T08:01:00',
    });

    // The active task is now task-2, so the stale response must be ignored.
    expect(component['verification']()).toBeNull();
  });

  it('clears a prior verification result when any scan/dose/route input changes', () => {
    nurseSpy.getMedicationMAR.and.returnValue(of([sampleTask]));

    fixture.detectChanges();
    component['selectTask'](sampleTask);
    component['verification'].set({
      marId: sampleTask.id,
      outcomes: { PATIENT: true, DRUG: true, DOSE: true, ROUTE: true, TIME: true },
      failedChecks: [],
      failureReasons: {},
      allPassed: true,
      verifiedAt: '2026-04-30T08:01:00',
    });
    component['overrideReason'].set('stale reason');

    component['onDoseInput']('250 mg');

    expect(component['verification']()).toBeNull();
    expect(component['overrideReason']()).toBe('');
  });

  /* ── Pharmacist verification gate (Tier 2 item 33) ─────────────────── */

  /** In scope for the gate, and no pharmacist has verified it. */
  const blockedTask: NurseMedicationTask = {
    ...sampleTask,
    id: 'task-blocked',
    medication: 'Morphine',
    requiresPharmacistVerification: true,
    pharmacistVerified: false,
  };

  const allRightsPassed: MarVerificationResponse = {
    marId: blockedTask.id,
    outcomes: { PATIENT: true, DRUG: true, DOSE: true, ROUTE: true, TIME: true },
    failedChecks: [],
    failureReasons: {},
    allPassed: true,
    verifiedAt: '2026-04-30T08:01:00',
  };

  it('refuses GIVEN while pharmacist verification is outstanding, even with all five rights passed', () => {
    nurseSpy.getMedicationMAR.and.returnValue(of([blockedTask]));
    nurseSpy.administerMedication.and.returnValue(of(blockedTask));

    fixture.detectChanges();
    component['selectTask'](blockedTask);
    component['verification'].set(allRightsPassed);

    component['administer']('GIVEN');

    // The five rights are about this dose at this bedside; this gate is about
    // whether anyone with a pharmacy qualification has read the prescription.
    // Passing the first does not answer the second.
    expect(nurseSpy.administerMedication).not.toHaveBeenCalled();
  });

  it('offers no override for the pharmacist gate — the server refuses GIVEN regardless', () => {
    nurseSpy.getMedicationMAR.and.returnValue(of([blockedTask]));
    nurseSpy.administerMedication.and.returnValue(of(blockedTask));

    fixture.detectChanges();
    component['selectTask'](blockedTask);
    component['verification'].set(allRightsPassed);
    // An override reason is the escape hatch for a FAILED five-rights check.
    // It must not double as one for this gate, or the UI would manufacture a
    // reason for a refusal that is going to happen anyway.
    component['overrideReason'].set('Ward pharmacist unreachable, giving anyway.');

    component['administer']('GIVEN');

    expect(nurseSpy.administerMedication).not.toHaveBeenCalled();
  });

  it('still records HELD and REFUSED — they are facts about the patient, not permissions', () => {
    nurseSpy.getMedicationMAR.and.returnValue(of([blockedTask]));
    nurseSpy.administerMedication.and.returnValue(of(blockedTask));

    fixture.detectChanges();
    component['selectTask'](blockedTask);
    // QA D1159: with its reason, as every hold is recorded.
    component['holdRefuseReason'].set('En attente de la pharmacie');

    component['administer']('HELD');

    expect(nurseSpy.administerMedication).toHaveBeenCalledWith(blockedTask.id, {
      status: 'HELD',
      note: 'En attente de la pharmacie',
    });
  });

  it('states the block before the scan steps, and marks the row in the queue', () => {
    nurseSpy.getMedicationMAR.and.returnValue(of([blockedTask]));

    fixture.detectChanges();

    // Visible in the queue so a nurse planning a round sees it before walking
    // to the bed, not after scanning.
    expect(
      root().querySelector(`[data-testid="emar-pharm-chip-${blockedTask.id}"]`),
    ).not.toBeNull();

    component['selectTask'](blockedTask);
    fixture.detectChanges();

    expect(root().querySelector('[data-testid="emar-pharmacist-blocked"]')).not.toBeNull();
    // No strength conflict: the pharmacy is who unblocks it, and nothing more is said.
    expect(root().querySelector('[data-testid="emar-pharmacist-blocked-strength"]')).toBeNull();
  });

  it('a blocked order that states two strengths says the prescriber must correct it first', () => {
    const conflicting: NurseMedicationTask = {
      ...blockedTask,
      strengthConflict: true,
      strengthInName: '30 mg',
      strengthOfCatalogItem: '10 mg',
    };
    nurseSpy.getMedicationMAR.and.returnValue(of([conflicting]));
    fixture.detectChanges();

    component['selectTask'](conflicting);
    fixture.detectChanges();

    expect(root().querySelector('[data-testid="emar-pharmacist-blocked"]')).not.toBeNull();
    expect(
      root().querySelector('[data-testid="emar-pharmacist-blocked-strength"]')?.textContent,
    ).toContain('EMAR.PHARMACIST_BLOCKED_STRENGTH');
  });

  it('does not block a verified prescription, nor one out of scope for the gate', () => {
    const verified: NurseMedicationTask = { ...blockedTask, pharmacistVerified: true };
    nurseSpy.getMedicationMAR.and.returnValue(of([verified, sampleTask]));
    nurseSpy.administerMedication.and.returnValue(of(verified));

    fixture.detectChanges();
    component['selectTask'](verified);
    component['verification'].set(allRightsPassed);

    component['administer']('GIVEN');

    expect(nurseSpy.administerMedication).toHaveBeenCalledWith(verified.id, { status: 'GIVEN' });
    expect(root().querySelector(`[data-testid="emar-pharm-chip-${verified.id}"]`)).toBeNull();
    // sampleTask carries neither flag — a pre-V139 row must administer as before.
    expect(root().querySelector(`[data-testid="emar-pharm-chip-${sampleTask.id}"]`)).toBeNull();
  });

  it('does not invalidate verification when an input handler is called with the same value', () => {
    nurseSpy.getMedicationMAR.and.returnValue(of([sampleTask]));

    fixture.detectChanges();
    component['selectTask'](sampleTask);
    component['doseScan'].set('500 mg');
    const verified: MarVerificationResponse = {
      marId: sampleTask.id,
      outcomes: { PATIENT: true, DRUG: true, DOSE: true, ROUTE: true, TIME: true },
      failedChecks: [],
      failureReasons: {},
      allPassed: true,
      verifiedAt: '2026-04-30T08:01:00',
    };
    component['verification'].set(verified);

    // Same value → no-op, must not wipe the verification.
    component['onDoseInput']('500 mg');

    expect(component['verification']()).toBe(verified);
  });

  describe('QA d1392: the order is withdrawn while its panel is open', () => {
    const refusal = new HttpErrorResponse({
      status: 409,
      error: { message: 'Cette prescription a été retirée par le prescripteur.' },
    });

    beforeEach(() => {
      nurseSpy.getMedicationMAR.and.returnValue(of([sampleTask]));
      fixture.detectChanges();
      (component as unknown as { selectTask(t: unknown): void }).selectTask(sampleTask);
      nurseSpy.getMedicationMAR.calls.reset();
      nurseSpy.getMedicationMAR.and.returnValue(of([]));
    });

    const noticeAfter = (): string => {
      fixture.detectChanges();
      const el = fixture.nativeElement as HTMLElement;
      return el.querySelector('[data-testid="emar-order-gone"]')?.textContent?.trim() ?? '';
    };

    it('the bedside check closes the panel, says why and reads the queue again', () => {
      nurseSpy.verifyMedication.and.returnValue(throwError(() => refusal));
      const c = component as unknown as {
        patientScan: { set(v: string): void };
        medicationScan: { set(v: string): void };
        doseScan: { set(v: string): void };
        routeScan: { set(v: string): void };
        verify(): void;
        activeTask(): unknown;
      };
      c.patientScan.set('p');
      c.medicationScan.set('m');
      c.doseScan.set('d');
      c.routeScan.set('r');
      c.verify();

      expect(c.activeTask()).toBeNull();
      expect(noticeAfter()).toContain('retirée');
      expect(nurseSpy.getMedicationMAR).toHaveBeenCalledOnceWith({ status: 'PENDING' });
    });

    it('a dose refused the same way records nothing and leaves no panel open', () => {
      nurseSpy.administerMedication.and.returnValue(throwError(() => refusal));
      const c = component as unknown as {
        sendAdministration(id: string, p: { status: string }): void;
        activeTask(): unknown;
      };
      c.sendAdministration(sampleTask.id, { status: 'GIVEN' });

      expect(c.activeTask()).toBeNull();
      expect(toastSpy.success).not.toHaveBeenCalled();
      expect(noticeAfter()).toContain('retirée');
    });

    it('any other refusal keeps the panel, so the nurse can act on it', () => {
      nurseSpy.administerMedication.and.returnValue(
        throwError(
          () => new HttpErrorResponse({ status: 400, error: { message: 'Motif requis' } }),
        ),
      );
      const c = component as unknown as {
        sendAdministration(id: string, p: { status: string }): void;
        activeTask(): unknown;
      };
      c.sendAdministration(sampleTask.id, { status: 'GIVEN' });

      expect(c.activeTask()).not.toBeNull();
      expect(noticeAfter()).toBe('');
      expect(toastSpy.error).toHaveBeenCalledWith('Motif requis');
    });
  });

  it('filters only the dose queue and keeps the selected bedside identity intact', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('en', {
      CARE_DASH: {
        SELECTED_DOSE_HIDDEN: 'Selected {{patient}} · {{medication}} is hidden',
        CLEAR_SEARCH: 'Clear search',
      },
    });
    translate.use('en');
    nurseSpy.getMedicationMAR.and.returnValue(
      of([
        sampleTask,
        { ...sampleTask, id: 'task-2', patientId: 'pat-2', patientName: 'Cdx Other' },
      ]),
    );
    fixture.detectChanges();
    (root().querySelector('[data-testid="emar-task-task-1"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(root().querySelector('[data-testid="emar-selection-hidden"]')).toBeNull();
    component['onScanInput']('patient', 'cdx-wristband');
    const selected = component['activeTask']();
    const search = root().querySelector('.care-search input') as HTMLInputElement;
    search.value = 'Cdx Other';
    search.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    expect(root().querySelector('[data-testid="emar-task-task-1"]')).toBeNull();
    expect(root().querySelector('[data-testid="emar-task-task-2"]')).not.toBeNull();
    const notice = root().querySelector('[data-testid="emar-selection-hidden"]') as HTMLElement;
    expect(notice.getAttribute('role')).toBe('status');
    expect(notice.classList.contains('emar__blocked')).toBeFalse();
    expect(notice.textContent).toContain(sampleTask.patientName);
    expect(notice.textContent).toContain(sampleTask.medication);
    expect(notice.querySelector('button')?.textContent?.trim()).toBe('Clear search');
    expect(root().querySelector('[data-testid="emar-detail"]')?.textContent).toContain(
      sampleTask.patientName,
    );
    (notice.querySelector('button') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(root().querySelector('[data-testid="emar-selection-hidden"]')).toBeNull();
    expect(
      root().querySelector('[data-testid="emar-task-task-1"]')?.getAttribute('aria-pressed'),
    ).toBe('true');
    expect(component['activeTask']()).toBe(selected);
    expect(component['patientScan']()).toBe('cdx-wristband');
    expect(nurseSpy.getMedicationMAR).toHaveBeenCalledTimes(1);
    expect(nurseSpy.verifyMedication).not.toHaveBeenCalled();
    expect(nurseSpy.administerMedication).not.toHaveBeenCalled();
  });

  describe('the order’s name and its catalogue item state two strengths', () => {
    const conflicting: NurseMedicationTask = {
      ...sampleTask,
      id: 'task-strength',
      strengthConflict: true,
      strengthInName: '1000 mg',
      strengthOfCatalogItem: '500 mg',
      strengthInNameToken: '1000 mg',
      strengthOfCatalogItemToken: '500 mg',
    };
    const checked: MarVerificationResponse = {
      marId: conflicting.id,
      outcomes: { PATIENT: true, DRUG: true, DOSE: true, ROUTE: true, TIME: true },
      failedChecks: [],
      failureReasons: {},
      allPassed: true,
      verifiedAt: '2026-04-30T08:01:00',
    };

    /** The bedside check's answer for a dose: it says the conflict the order has, as the server does. */
    function checkOf(task: NurseMedicationTask): MarVerificationResponse {
      return {
        ...checked,
        marId: task.id,
        strengthConflict: !!task.strengthConflict,
        strengthInName: task.strengthInName,
        strengthOfCatalogItem: task.strengthOfCatalogItem,
        strengthInNameToken: task.strengthInNameToken,
        strengthOfCatalogItemToken: task.strengthOfCatalogItemToken,
      };
    }

    function open(task: NurseMedicationTask, verification = checkOf(task)): void {
      nurseSpy.getMedicationMAR.and.returnValue(of([task, sampleTask]));
      nurseSpy.administerMedication.and.returnValue(of(task));
      fixture.detectChanges();
      component['selectTask'](task);
      component['verification'].set(verification);
      fixture.detectChanges();
    }

    function type(testId: string, value: string): void {
      const field = root().querySelector(`[data-testid="${testId}"]`) as HTMLInputElement;
      field.value = value;
      field.dispatchEvent(new Event('input'));
      fixture.detectChanges();
    }

    it('the row is flagged with both strengths, and only that row', () => {
      open(conflicting);

      const flag = root().querySelector('[data-testid="emar-strength-conflict-task-strength"]');
      expect(flag).not.toBeNull();
      expect(root().querySelectorAll('[data-testid^="emar-strength-conflict-"]').length).toBe(1);
    });

    it('the dose panel warns, and a given dose waits for the strength given and the reason', () => {
      open(conflicting);

      expect(root().querySelector('[data-testid="strength-conflict-warning"]')).not.toBeNull();
      expect(component['canAdminister']()).toBeFalse();
      expect(component['administerBlockReason']()).toContain('SUBMIT_GUARD.STRENGTH_GIVEN');
      component['administer']('GIVEN');
      expect(nurseSpy.administerMedication).not.toHaveBeenCalled();

      type('strength-conflict-given', '500 mg');
      expect(component['administerBlockReason']()).toContain('SUBMIT_GUARD.STRENGTH_REASON');
      type('strength-conflict-reason', 'court');
      expect(component['canAdminister']()).toBeFalse();

      type('strength-conflict-reason', 'Seuls des comprimés de 500 mg disponibles');
      expect(component['canAdminister']()).toBeTrue();
      component['administer']('GIVEN');
      expect(nurseSpy.administerMedication).toHaveBeenCalledOnceWith(conflicting.id, {
        status: 'GIVEN',
        strengthGiven: '500 mg',
        strengthConflictReason: 'Seuls des comprimés de 500 mg disponibles',
        strengthSeenInName: '1000 mg',
        strengthSeenOfCatalogItem: '500 mg',
      });
    });

    it('holding the dose is never held up by the conflict', () => {
      open(conflicting);
      component['holdRefuseReason'].set('Dosage à confirmer avec le prescripteur');

      component['administer']('HELD');

      expect(nurseSpy.administerMedication).toHaveBeenCalledOnceWith(conflicting.id, {
        status: 'HELD',
        note: 'Dosage à confirmer avec le prescripteur',
      });
    });

    it('a controlled medicine is asked the same under a stronger warning, then given', () => {
      const controlled = { ...conflicting, controlledSubstance: true };
      open(controlled);
      component['witnessUserId'].set('u-witness');
      component['witnessConfirmed'].set(true);
      fixture.detectChanges();

      expect(root().querySelector('[data-testid="strength-conflict-controlled"]')).not.toBeNull();
      expect(component['canAdminister']()).toBeFalse();
      expect(component['administerBlockReason']()).toContain('SUBMIT_GUARD.STRENGTH_GIVEN');

      type('strength-conflict-given', '10 mg');
      type('strength-conflict-reason', 'Seules des ampoules de 10 mg disponibles');
      expect(component['canAdminister']()).toBeTrue();
      component['administer']('GIVEN');
      expect(nurseSpy.administerMedication).toHaveBeenCalledTimes(1);
      const sent = nurseSpy.administerMedication.calls.mostRecent().args[1];
      expect(sent.strengthGiven).toBe('10 mg');
      expect(sent.strengthConflictReason).toBe('Seules des ampoules de 10 mg disponibles');
      expect(sent.witnessUserId).toBe('u-witness');
    });

    it('a conflict the bedside check answers, on a row listed without one, is asked the same', () => {
      open(
        { ...conflicting, strengthConflict: false, strengthInName: null },
        {
          ...checked,
          strengthConflict: true,
          strengthInName: '1000 mg',
          strengthOfCatalogItem: '500 mg',
        },
      );

      expect(root().querySelector('[data-testid="strength-conflict-warning"]')).not.toBeNull();
      expect(component['canAdminister']()).toBeFalse();
    });

    it('a bedside check that answers no conflict clears the one the list showed', () => {
      // The prescriber corrected the order after the list was read: the check is the later reading.
      open(conflicting, { ...checked, strengthConflict: false });

      expect(root().querySelector('[data-testid="strength-conflict-warning"]')).toBeNull();
      expect(component['canAdminister']()).toBeTrue();
      component['administer']('GIVEN');
      expect(nurseSpy.administerMedication).toHaveBeenCalledOnceWith(conflicting.id, {
        status: 'GIVEN',
      });
    });

    describe('the answer is to the pair the nurse was shown', () => {
      const withPair: NurseMedicationTask = {
        ...conflicting,
        strengthInNameToken: '1000 mg',
        strengthOfCatalogItemToken: '500 mg',
      };
      const checkedWithPair: MarVerificationResponse = {
        ...checkOf(withPair),
        strengthInNameToken: '1000 mg',
        strengthOfCatalogItemToken: '500 mg',
      };

      it('the pair is sent back, and a block being filled in stays whatever is read since', () => {
        open(withPair, checkedWithPair);
        type('strength-conflict-given', '500 mg');

        // Checked again: the order was corrected since. The answer begun is not taken away.
        component['verification'].set({ ...checked, strengthConflict: false });
        fixture.detectChanges();
        expect(root().querySelector('[data-testid="strength-conflict-warning"]')).not.toBeNull();
        type('strength-conflict-reason', 'Seuls des comprimés de 500 mg disponibles');
        component['administer']('GIVEN');

        expect(nurseSpy.administerMedication).toHaveBeenCalledOnceWith(withPair.id, {
          status: 'GIVEN',
          strengthGiven: '500 mg',
          strengthConflictReason: 'Seuls des comprimés de 500 mg disponibles',
          strengthSeenInName: '1000 mg',
          strengthSeenOfCatalogItem: '500 mg',
        });
      });

      it('the order changed since: the answer is dropped, the screen says so and reads the dose again', () => {
        open(withPair, checkedWithPair);
        type('strength-conflict-given', '500 mg');
        type('strength-conflict-reason', 'Seuls des comprimés de 500 mg disponibles');
        nurseSpy.administerMedication.and.returnValue(
          throwError(
            () =>
              new HttpErrorResponse({
                status: 400,
                error: {
                  fieldErrors: { strengthSeenInName: 'La prescription a changé. Relisez.' },
                },
              }),
          ),
        );
        // What the list says of the dose now: the item is another strength.
        nurseSpy.getMedicationMAR.and.returnValue(
          of([
            { ...withPair, strengthOfCatalogItem: '250 mg', strengthOfCatalogItemToken: '250 mg' },
          ]),
        );

        component['administer']('GIVEN');
        fixture.detectChanges();

        expect(component['strengthAnswer']()).toBeNull();
        expect(
          root().querySelector('[data-testid="emar-strength-changed"]')?.textContent,
        ).toContain('La prescription a changé');
        // The dose is still open, with the pair as it is now and two empty fields.
        expect(component['activeTask']()?.id).toBe(withPair.id);
        const given = root().querySelector(
          '[data-testid="strength-conflict-given"]',
        ) as HTMLInputElement;
        expect(given.value).toBe('');
        expect(component['strengthConflict']()?.strengthOfCatalogItemToken).toBe('250 mg');

        nurseSpy.administerMedication.and.returnValue(of(withPair));
        type('strength-conflict-given', '250 mg');
        type('strength-conflict-reason', 'Seuls des comprimés de 250 mg disponibles');
        component['administer']('GIVEN');
        expect(nurseSpy.administerMedication.calls.mostRecent().args[1]).toEqual(
          jasmine.objectContaining({
            strengthSeenInName: '1000 mg',
            strengthSeenOfCatalogItem: '250 mg',
          }),
        );
      });

      for (const reread of ['fails', 'no longer lists the dose'] as const) {
        it(`the order changed since and the read again ${reread}: no older pair is shown, the bedside check is asked again`, () => {
          open(withPair, checkedWithPair);
          type('strength-conflict-given', '500 mg');
          type('strength-conflict-reason', 'Seuls des comprimés de 500 mg disponibles');
          nurseSpy.administerMedication.and.returnValue(
            throwError(
              () =>
                new HttpErrorResponse({
                  status: 400,
                  error: {
                    fieldErrors: {
                      strengthSeenInName: 'Le nom indique 1000 mg, l’article 250 mg.',
                    },
                  },
                }),
            ),
          );
          nurseSpy.getMedicationMAR.and.returnValue(
            reread === 'fails'
              ? throwError(() => new HttpErrorResponse({ status: 503 }))
              : of([sampleTask]),
          );

          component['administer']('GIVEN');
          fixture.detectChanges();

          // The dose stays open with the server's words, and nothing of the pair read before.
          expect(component['activeTask']()?.id).toBe(withPair.id);
          expect(
            root().querySelector('[data-testid="emar-strength-changed"]')?.textContent,
          ).toContain('250 mg');
          expect(root().querySelector('[data-testid="strength-conflict-warning"]')).toBeNull();
          expect(component['verification']()).toBeNull();
          expect(component['strengthAnswer']()).toBeNull();
          expect(root().querySelector('[data-testid="emar-strength-check-again"]')).not.toBeNull();

          // The bedside check made again is the later reading: its pair is shown and answered.
          component['strengthCheckAgain'].set(false);
          component['verification'].set({
            ...checkedWithPair,
            strengthOfCatalogItem: '250 mg',
            strengthOfCatalogItemToken: '250 mg',
          });
          fixture.detectChanges();
          expect(component['strengthConflict']()?.strengthOfCatalogItemToken).toBe('250 mg');
        });
      }

      it('a refusal that comes back after another dose was opened leaves that dose as it is', () => {
        open(withPair, checkedWithPair);
        type('strength-conflict-given', '500 mg');
        type('strength-conflict-reason', 'Seuls des comprimés de 500 mg disponibles');
        const late = new Subject<NurseMedicationTask>();
        nurseSpy.administerMedication.and.returnValue(late.asObservable());
        component['administer']('GIVEN');

        // The nurse opens another dose and begins its answer before the first one's refusal arrives.
        const other: NurseMedicationTask = { ...withPair, id: 'task-other' };
        component['selectTask'](other);
        component['verification'].set({ ...checkedWithPair, marId: other.id });
        fixture.detectChanges();
        type('strength-conflict-given', '250 mg');
        late.error(
          new HttpErrorResponse({
            status: 400,
            error: {
              fieldErrors: {
                strengthSeenInName: 'Refus de la première dose.',
                strengthConflictReason: 'Refus de la première dose.',
              },
            },
          }),
        );
        fixture.detectChanges();

        expect(component['activeTask']()?.id).toBe(other.id);
        expect(component['strengthAnswer']()?.strengthGiven).toBe('250 mg');
        expect(component['strengthChanged']()).toBeNull();
        expect(component['strengthRefusal']()).toBeNull();
        expect(root().querySelector('[data-testid="emar-strength-changed"]')).toBeNull();
        expect(component['verification']()?.marId).toBe(other.id);
      });

      it('the order states no conflict any more: the screen says so and asks nothing', () => {
        open(withPair, checkedWithPair);
        type('strength-conflict-given', '500 mg');
        type('strength-conflict-reason', 'Seuls des comprimés de 500 mg disponibles');
        nurseSpy.administerMedication.and.returnValue(
          throwError(
            () =>
              new HttpErrorResponse({
                status: 400,
                error: { fieldErrors: { strengthSeenInName: 'La prescription a été corrigée.' } },
              }),
          ),
        );
        nurseSpy.getMedicationMAR.and.returnValue(
          of([{ ...sampleTask, id: withPair.id, strengthConflict: false }]),
        );

        component['administer']('GIVEN');
        fixture.detectChanges();

        expect(root().querySelector('[data-testid="strength-conflict-warning"]')).toBeNull();
        expect(
          root().querySelector('[data-testid="emar-strength-changed"]')?.textContent,
        ).toContain('corrigée');
        nurseSpy.administerMedication.and.returnValue(of(withPair));
        component['administer']('GIVEN');
        expect(nurseSpy.administerMedication.calls.mostRecent().args[1]).toEqual({
          status: 'GIVEN',
        });
      });
    });

    it('a new bedside check makes the block again with the answer still shown, never hidden', () => {
      open(conflicting);
      type('strength-conflict-given', '500 mg');
      type('strength-conflict-reason', 'Seuls des comprimés de 500 mg disponibles');

      // Checked again, with another answer and then the first: the block being filled in stays, as
      // it was shown, and so does what was typed.
      component['verification'].set({ ...checked, strengthConflict: false });
      fixture.detectChanges();
      expect(root().querySelector('[data-testid="strength-conflict-warning"]')).not.toBeNull();
      component['verification'].set(checkOf(conflicting));
      fixture.detectChanges();

      const given = root().querySelector(
        '[data-testid="strength-conflict-given"]',
      ) as HTMLInputElement;
      const reason = root().querySelector(
        '[data-testid="strength-conflict-reason"]',
      ) as HTMLTextAreaElement;
      expect(given.value).toBe('500 mg');
      expect(reason.value).toBe('Seuls des comprimés de 500 mg disponibles');
    });

    it('a conflict the server is first to see is asked at once, with its words', () => {
      open(sampleTask, { ...checked, marId: sampleTask.id });
      nurseSpy.administerMedication.and.returnValue(
        throwError(
          () =>
            new HttpErrorResponse({
              status: 400,
              error: {
                fieldErrors: {
                  strengthConflictReason: 'Le nom indique 1000 mg, l’article 500 mg.',
                },
              },
            }),
        ),
      );

      component['administer']('GIVEN');
      fixture.detectChanges();

      expect(
        root().querySelector('[data-testid="strength-conflict-refusal"]')?.textContent,
      ).toContain('1000 mg');
      expect(root().querySelector('[data-testid="strength-conflict-given"]')).not.toBeNull();
      expect(component['canAdminister']()).toBeFalse();
    });

    it('an order without the conflict is given as before, with nothing more asked or sent', () => {
      open(sampleTask, { ...checked, marId: sampleTask.id });

      expect(root().querySelector('[data-testid="strength-conflict-warning"]')).toBeNull();
      expect(component['canAdminister']()).toBeTrue();
      component['administer']('GIVEN');
      expect(nurseSpy.administerMedication).toHaveBeenCalledOnceWith(sampleTask.id, {
        status: 'GIVEN',
      });
    });

    it('what was typed for one dose is not carried to the next', () => {
      open(conflicting);
      type('strength-conflict-given', '500 mg');
      type('strength-conflict-reason', 'Seuls des comprimés de 500 mg disponibles');

      component['selectTask']({ ...conflicting, id: 'task-strength-2' });
      component['verification'].set(checkOf({ ...conflicting, id: 'task-strength-2' }));
      fixture.detectChanges();

      expect(component['strengthAnswer']()).toBeNull();
      expect(component['canAdminister']()).toBeFalse();
    });
  });
});
