import { TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { of, Subject, throwError } from 'rxjs';

import { PostpartumTabComponent } from './postpartum-tab';
import { expectFieldsMarked, fieldErrorsResponse } from '../testing/form-refusal-behaviour';
import {
  NewbornAssessmentRequest,
  NewbornAssessmentResponse,
  PostpartumObservationResponse,
  PostpartumSchedule,
  PostpartumService,
} from '../services/postpartum.service';
import { DeliveryRecordResponse, LaborService } from '../services/labor.service';
import {
  ProInstrumentView,
  ProResponse,
  ProScreeningService,
} from '../services/pro-screening.service';
import { AuthService } from '../auth/auth.service';
import { RoleContextService } from '../core/role-context.service';
import { roleContextStub } from '../testing/role-context.stub';
import { enterDateTime } from '../testing/date-time-entry';
import { toServerDateTime } from '../shared/date-utils';
import { ToastService } from '../core/toast.service';
import { PatientService, PatientResponse } from '../services/patient.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

/**
 * Covers the mental-health screening card (Tier 2 item 47). The instrument
 * fixture is a made-up two-item form — never EPDS wording, which is
 * licensed text that reaches the app as data from a validated source.
 */
const instrument: ProInstrumentView = {
  code: 'EPDS',
  name: 'Test instrument',
  language: 'en',
  availableLanguages: ['en', 'fr'],
  maxScore: 6,
  criticalItemNo: 2,
  items: [
    {
      itemNo: 1,
      prompt: 'First question',
      options: [
        { optionNo: 0, label: 'Never' },
        { optionNo: 3, label: 'Often' },
      ],
    },
    {
      itemNo: 2,
      prompt: 'Second question',
      options: [
        { optionNo: 0, label: 'No' },
        { optionNo: 3, label: 'Yes' },
      ],
    },
  ],
};

function response(id: string, over: Partial<ProResponse> = {}): ProResponse {
  return {
    id,
    instrumentCode: 'EPDS',
    instrumentName: 'Test instrument',
    patientId: 'p1',
    source: 'STAFF_ADMINISTERED',
    language: 'en',
    administeredAt: '2026-09-01T10:00:00',
    answers: { 1: 0, 2: 0 },
    totalScore: 0,
    maxScore: 6,
    answeredItems: 2,
    totalItems: 2,
    complete: true,
    screenPositive: false,
    criticalItemPositive: false,
    escalationLevel: 0,
    ...over,
  };
}

function schedule(over: Partial<PostpartumSchedule['screening']> = {}): PostpartumSchedule {
  return {
    screening: {
      instrumentCode: 'EPDS',
      instrumentAvailable: true,
      due: true,
      escalationOpen: false,
      ...over,
    },
  } as PostpartumSchedule;
}

describe('PostpartumTabComponent — screening', () => {
  let component: PostpartumTabComponent;
  let postpartumSpy: jasmine.SpyObj<PostpartumService>;
  let screeningSpy: jasmine.SpyObj<ProScreeningService>;
  let toastSpy: jasmine.SpyObj<ToastService>;

  beforeEach(async () => {
    postpartumSpy = jasmine.createSpyObj('PostpartumService', [
      'schedule',
      'recentObservations',
      'recentNewbornAssessments',
      'createObservation',
      'createNewbornAssessment',
    ]);
    postpartumSpy.schedule.and.returnValue(of(schedule()));
    postpartumSpy.recentObservations.and.returnValue(of([]));
    postpartumSpy.recentNewbornAssessments.and.returnValue(of([]));

    const laborSpy = jasmine.createSpyObj('LaborService', ['episodes', 'delivery']);
    laborSpy.episodes.and.returnValue(of([]));

    screeningSpy = jasmine.createSpyObj('ProScreeningService', [
      'instruments',
      'instrument',
      'record',
      'history',
      'acknowledge',
    ]);
    screeningSpy.history.and.returnValue(of([]));
    screeningSpy.instrument.and.returnValue(of(instrument));
    screeningSpy.instruments.and.returnValue(
      of([{ code: 'EPDS', name: 'EPDS', languages: ['en'] }]),
    );

    toastSpy = jasmine.createSpyObj('ToastService', ['success', 'error', 'info', 'warning']);
    const patientSpy = jasmine.createSpyObj('PatientService', ['search', 'lookup']);
    patientSpy.search.and.returnValue(of([]));
    patientSpy.lookup.and.returnValue(of([]));
    const authSpy = jasmine.createSpyObj('AuthService', ['getUserProfile', 'getHospitalId']);
    authSpy.getHospitalId.and.returnValue('h1');
    authSpy.getUserProfile.and.returnValue({ staffId: 's1' });

    await TestBed.configureTestingModule({
      imports: [PostpartumTabComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: PostpartumService, useValue: postpartumSpy },
        { provide: LaborService, useValue: laborSpy },
        { provide: ProScreeningService, useValue: screeningSpy },
        { provide: ToastService, useValue: toastSpy },
        { provide: PatientService, useValue: patientSpy },
        { provide: AuthService, useValue: authSpy },
        {
          provide: RoleContextService,
          useValue: roleContextStub({
            superAdmin: true,
            hospitalId: 'h1',
            roles: ['ROLE_SUPER_ADMIN'],
          }),
        },
      ],
    }).compileComponents();

    component = TestBed.createComponent(PostpartumTabComponent).componentInstance;
  });

  it('D121: a schedule without a phase never renders POSTPARTUM.PHASE_null', () => {
    expect(component.phaseLabelKey({ phase: null } as unknown as PostpartumSchedule)).toBe(
      'POSTPARTUM.PHASE_UNKNOWN',
    );
    expect(
      component.phaseLabelKey({ phase: 'SHIFT_BASELINE' } as unknown as PostpartumSchedule),
    ).toBe('POSTPARTUM.PHASE_SHIFT_BASELINE');
  });

  it('D65: with no patient picked, shows the postpartum hint, not the referrals one', () => {
    const fixture = TestBed.createComponent(PostpartumTabComponent);
    fixture.detectChanges();
    const text = (fixture.nativeElement as HTMLElement).textContent ?? '';
    expect(text).toContain('POSTPARTUM.PICK_PATIENT_HINT');
    expect(text).not.toContain('MATERNITY.PICK_PATIENT_HINT');
  });

  it('combines the saved observation and its alerts in one urgent toast', () => {
    postpartumSpy.createObservation.and.returnValue(
      of({
        alerts: [
          { severity: 'URGENT', message: 'first' },
          { severity: 'WARNING', message: 'second' },
        ],
      } as unknown as PostpartumObservationResponse),
    );
    component.onPatientPicked({ id: 'p1' } as PatientResponse);
    component.openObservation();
    component.observationForm.pulseBpm = 88;
    component.submitObservation();
    expect(toastSpy.error).toHaveBeenCalledOnceWith(
      'POSTPARTUM.OBSERVATION_SAVED • first • second',
    );
    expect(toastSpy.success).not.toHaveBeenCalled();
    expect(toastSpy.info).not.toHaveBeenCalled();
    expect(toastSpy.warning).not.toHaveBeenCalled();
  });

  it('D86: the first postpartum observation carries the selected hospital instead of the primary', () => {
    TestBed.inject(RoleContextService).scopeToHospital('h2');
    postpartumSpy.createObservation.and.returnValue(
      of({ alerts: [] } as unknown as PostpartumObservationResponse),
    );
    component.onPatientPicked({ id: 'p1' } as PatientResponse);
    component.openObservation();
    // QA D1151: an observation records something (an empty one is refused).
    component.observationForm.pulseBpm = 88;
    component.submitObservation();
    const body = postpartumSpy.createObservation.calls.mostRecent().args[1];
    expect(body.hospitalId).toBe('h2');
  });

  it('QA D1592: twins name the baby the assessment is for; a single birth asks nothing', () => {
    const fixture = TestBed.createComponent(PostpartumTabComponent);
    const cmp = fixture.componentInstance;
    cmp.onPatientPicked({ id: 'p1' } as PatientResponse);
    const baby = (id: string, order: number) => ({
      patientId: id,
      displayName: `Bébé ${order} Traore`,
      mrn: null,
      birthOrder: order,
      needsReview: false,
    });
    cmp.deliveries.set([
      { id: 'd1', newborns: [baby('b1', 1), baby('b2', 2)] } as unknown as DeliveryRecordResponse,
    ]);
    cmp.openAssessment();
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    const options = Array.from(host.querySelectorAll('#nb-baby option')).map((o) =>
      o.textContent?.trim(),
    );
    expect(options).toEqual(['POSTPARTUM.NEWBORN_BABY_CHOOSE', 'Bébé 1 Traore', 'Bébé 2 Traore']);

    cmp.closeAssessment();
    cmp.deliveries.set([
      { id: 'd1', newborns: [baby('b1', 1)] } as unknown as DeliveryRecordResponse,
    ]);
    cmp.openAssessment();
    fixture.detectChanges();
    expect(host.querySelector('#nb-baby')).toBeNull();
  });

  it('QA D1151: an empty observation and an empty newborn assessment are refused, the missing finding marked', () => {
    const fixture = TestBed.createComponent(PostpartumTabComponent);
    const cmp = fixture.componentInstance;
    cmp.onPatientPicked({ id: 'p1' } as PatientResponse);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;

    cmp.openObservation();
    fixture.detectChanges();
    cmp.submitObservation();
    expect(postpartumSpy.createObservation).not.toHaveBeenCalled();
    expect(host.querySelector('#obs-temp')?.getAttribute('aria-invalid')).toBe('true');
    cmp.closeObservation();

    cmp.openAssessment();
    fixture.detectChanges();
    cmp.submitAssessment();
    expect(postpartumSpy.createNewbornAssessment).not.toHaveBeenCalled();
    expect(host.querySelector('#nb-apgar1')?.getAttribute('aria-invalid')).toBe('true');

    // One finding is enough.
    postpartumSpy.createNewbornAssessment.and.returnValue(of({ alerts: [] }) as never);
    cmp.assessmentForm.apgarOneMinute = 8;
    cmp.submitAssessment();
    expect(postpartumSpy.createNewbornAssessment).toHaveBeenCalled();
  });

  it('QA R101-06: the newborn assessment time typed in the pair goes out exactly as the native datetime-local input sent it', async () => {
    const fixture = TestBed.createComponent(PostpartumTabComponent);
    const cmp = fixture.componentInstance;
    cmp.onPatientPicked({ id: 'p1' } as PatientResponse);
    postpartumSpy.createNewbornAssessment.and.returnValue(of({ alerts: [] }) as never);
    cmp.openAssessment();
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    await enterDateTime(fixture, 'nb-time', '2026-10-30T18:10');
    expect(cmp.assessmentForm.assessmentTime).toBe('2026-10-30T18:10');
    cmp.assessmentForm.apgarOneMinute = 8;
    cmp.submitAssessment();
    const calls = postpartumSpy.createNewbornAssessment.calls;
    const viaFields = calls.mostRecent().args[1] as { assessmentTime: string };
    expect(viaFields.assessmentTime).toBe(toServerDateTime('2026-10-30T18:10'));
    // The same assessment with the model set as the native input set it: the same bytes.
    cmp.openAssessment();
    cmp.assessmentForm.assessmentTime = '2026-10-30T18:10';
    cmp.assessmentForm.apgarOneMinute = 8;
    cmp.submitAssessment();
    expect(calls.mostRecent().args[1]).toEqual(viaFields);
  });

  it('QA D1424: the newborn form refuses only what cannot exist; a high value saves, and asks to remeasure', () => {
    const fixture = TestBed.createComponent(PostpartumTabComponent);
    const cmp = fixture.componentInstance;
    cmp.onPatientPicked({ id: 'p1' } as PatientResponse);
    cmp.openAssessment();
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    for (const [field, value, id] of [
      ['heartRateBpm', -1, '#nb-hr'],
      ['respirationsPerMin', -1, '#nb-resp'],
      ['oxygenSaturationPercent', 150, '#nb-spo2'],
      ['oxygenSaturationPercent', -1, '#nb-spo2'],
    ] as const) {
      cmp.assessmentForm = { apgarOneMinute: 8, [field]: value };
      cmp.submitAssessment();
      expect(postpartumSpy.createNewbornAssessment).withContext(field).not.toHaveBeenCalled();
      expect(host.querySelector(id)?.getAttribute('aria-invalid')).withContext(id).toBe('true');
    }
    postpartumSpy.createNewbornAssessment.and.returnValue(of({ alerts: [] }) as never);
    cmp.assessmentForm = { heartRateBpm: 1000, respirationsPerMin: 200, temperatureCelsius: 44.1 };
    expect(cmp.newbornValueToCheck('heartRateBpm')).toBeTrue();
    expect(cmp.newbornValueToCheck('respiratoryRateBpm')).toBeTrue();
    expect(cmp.newbornValueToCheck('temperatureCelsius')).toBeTrue();
    fixture.componentRef.changeDetectorRef.markForCheck();
    fixture.detectChanges();
    expect(host.querySelector('[data-testid="nb-hr-check"]')).not.toBeNull();
    expect(host.querySelector('[data-testid="nb-resp-check"]')).not.toBeNull();
    expect(host.querySelector('[data-testid="nb-temp-check"]')).not.toBeNull();
    cmp.submitAssessment();
    expect(postpartumSpy.createNewbornAssessment).toHaveBeenCalledTimes(1);
    cmp.openAssessment();
    cmp.assessmentForm = { heartRateBpm: 300, respirationsPerMin: 80, temperatureCelsius: 44 };
    expect(cmp.newbornValueToCheck('heartRateBpm')).toBeFalse();
    expect(cmp.newbornValueToCheck('respiratoryRateBpm')).toBeFalse();
    expect(cmp.newbornValueToCheck('temperatureCelsius')).toBeFalse();
  });

  it('CR-05: a blank danger sign is not sent and is no finding; present or absent alone saves', () => {
    const fixture = TestBed.createComponent(PostpartumTabComponent);
    const cmp = fixture.componentInstance;
    cmp.onPatientPicked({ id: 'p1' } as PatientResponse);
    cmp.openAssessment();
    fixture.detectChanges();
    postpartumSpy.createNewbornAssessment.and.returnValue(of({ alerts: [] }) as never);
    cmp.submitAssessment();
    expect(postpartumSpy.createNewbornAssessment).not.toHaveBeenCalled();
    for (const field of [
      'poorFeeding',
      'convulsions',
      'severeChestIndrawing',
      'absentSpontaneousMovement',
    ] as const) {
      for (const observation of ['PRESENT', 'ABSENT'] as const) {
        postpartumSpy.createNewbornAssessment.calls.reset();
        cmp.openAssessment();
        cmp.assessmentForm = { [field]: observation };
        cmp.submitAssessment();
        expect(postpartumSpy.createNewbornAssessment).withContext(field).toHaveBeenCalledTimes(1);
        const body = postpartumSpy.createNewbornAssessment.calls.mostRecent().args[1];
        expect((body as NewbornAssessmentRequest)[field]).toBe(observation);
      }
    }
  });

  it('CR-05, CR-06: the form offers each sign as not assessed by default, says what it leaves out, and that an alert ticks nothing', async () => {
    const fixture = TestBed.createComponent(PostpartumTabComponent);
    const cmp = fixture.componentInstance;
    cmp.onPatientPicked({ id: 'p1' } as PatientResponse);
    cmp.openAssessment();
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    for (const id of [
      '#nb-danger-feeding',
      '#nb-danger-convulsions',
      '#nb-danger-indrawing',
      '#nb-danger-movement',
    ]) {
      const select = host.querySelector(id) as HTMLSelectElement;
      expect(select).withContext(id).not.toBeNull();
      expect(select.options.length).toBe(3);
      expect(select.selectedOptions[0].textContent).toContain('POSTPARTUM.DANGER_NOT_ASSESSED');
    }
    expect(host.querySelector('[data-testid="newborn-danger-hint"]')?.textContent).toContain(
      'POSTPARTUM.DANGER_SIGNS_HINT',
    );
    expect(host.querySelector('[data-testid="newborn-interventions-hint"]')).not.toBeNull();
    expect(cmp.assessmentForm.convulsions).toBeUndefined();
  });

  it('CR-04: an urgent temperature reads as its sentence too, at the WHO band and beyond it', () => {
    const cmp = TestBed.createComponent(PostpartumTabComponent).componentInstance;
    const read = (code: string) =>
      cmp.newbornAlertsToRead({
        id: 'a',
        patientId: 'p',
        alerts: [{ type: 'THERMOREGULATION', severity: 'URGENT', code, message: code }],
      } as NewbornAssessmentResponse).length;
    expect(read('newborn-temperature-who-danger')).toBe(1);
    expect(read('newborn-temperature-critical')).toBe(1);
    // QA D2581 (r65): a critical heart rate is read too, no longer hover-only.
    expect(read('newborn-heart-rate')).toBe(1);
  });

  it('CR-05: the chart shows each sign as recorded, and a row nobody looked at never reads as absent', () => {
    postpartumSpy.recentNewbornAssessments.and.returnValue(
      of([
        {
          id: 'a1',
          patientId: 'p1',
          convulsions: 'PRESENT',
          poorFeeding: 'ABSENT',
          severeChestIndrawing: 'NOT_ASSESSED',
          absentSpontaneousMovement: 'NOT_ASSESSED',
          alerts: [
            {
              type: 'DANGER_SIGN',
              severity: 'URGENT',
              code: 'newborn-danger-convulsions',
              message: 'Convulsions',
            },
          ],
        } as NewbornAssessmentResponse,
        {
          id: 'a2',
          patientId: 'p1',
          poorFeeding: 'NOT_ASSESSED',
          convulsions: 'NOT_ASSESSED',
          severeChestIndrawing: 'NOT_ASSESSED',
          absentSpontaneousMovement: 'NOT_ASSESSED',
        } as NewbornAssessmentResponse,
      ]),
    );
    const fixture = TestBed.createComponent(PostpartumTabComponent);
    const cmp = fixture.componentInstance;
    cmp.onPatientPicked({ id: 'p1' } as PatientResponse);
    fixture.detectChanges();
    cmp.setSection('newborn');
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    const rows = Array.from(el.querySelectorAll('[data-testid="newborn-danger-sign"]'));
    expect(rows.length).toBe(4);
    const shown = rows.map((row) => row.textContent ?? '');
    expect(shown[0]).toContain('POSTPARTUM.DANGER_POOR_FEEDING');
    expect(shown[0]).toContain('POSTPARTUM.DANGER_ABSENT');
    expect(shown[1]).toContain('POSTPARTUM.DANGER_PRESENT');
    expect(rows[1].classList.contains('risk-high')).toBeTrue();
    expect(shown[2]).toContain('POSTPARTUM.DANGER_NOT_ASSESSED');
    expect(el.querySelectorAll('[data-testid="newborn-danger-none"]').length).toBe(1);
    expect(el.querySelector('[data-testid="newborn-alert-sentence"]')?.textContent).toContain(
      'Convulsions',
    );
  });

  it('QA D1424: a glucose with no unit is refused on the unit field; with its unit it is sent as entered', () => {
    const fixture = TestBed.createComponent(PostpartumTabComponent);
    const cmp = fixture.componentInstance;
    cmp.onPatientPicked({ id: 'p1' } as PatientResponse);
    cmp.openAssessment();
    fixture.detectChanges();
    cmp.assessmentForm = { glucoseValue: 5.6 };
    cmp.submitAssessment();
    expect(postpartumSpy.createNewbornAssessment).not.toHaveBeenCalled();
    expect(
      (fixture.nativeElement as HTMLElement)
        .querySelector('#nb-glucose-unit')
        ?.getAttribute('aria-invalid'),
    ).toBe('true');
    postpartumSpy.createNewbornAssessment.and.returnValue(of({ alerts: [] }) as never);
    cmp.assessmentForm = { glucoseValue: 5.6, glucoseUnit: 'MMOL_L' };
    cmp.submitAssessment();
    const body = postpartumSpy.createNewbornAssessment.calls.mostRecent().args[1];
    expect(body.glucoseValue).toBe(5.6);
    expect(body.glucoseUnit).toBe('MMOL_L');
    expect(cmp.newbornValueToCheck('glucose')).toBeFalse();
    cmp.assessmentForm = { glucoseValue: 50, glucoseUnit: 'MMOL_L' };
    expect(cmp.newbornValueToCheck('glucose')).toBeTrue();
    cmp.assessmentForm = { glucoseValue: 50, glucoseUnit: 'MG_DL' };
    expect(cmp.newbornValueToCheck('glucose')).toBeFalse();
  });

  it('QA D1482: a value below what other forms accept asks to remeasure, a blank one does not', () => {
    const cmp = TestBed.createComponent(PostpartumTabComponent).componentInstance;
    cmp.assessmentForm = { temperatureCelsius: 10, heartRateBpm: 5, respirationsPerMin: 2 };
    expect(cmp.newbornValueToCheck('temperatureCelsius')).toBeTrue();
    expect(cmp.newbornValueToCheck('heartRateBpm')).toBeTrue();
    expect(cmp.newbornValueToCheck('respiratoryRateBpm')).toBeTrue();
    cmp.assessmentForm = { glucoseValue: 5, glucoseUnit: 'MG_DL' };
    expect(cmp.newbornValueToCheck('glucose')).toBeTrue();
    cmp.assessmentForm = { temperatureCelsius: 25, heartRateBpm: 20 };
    expect(cmp.newbornValueToCheck('temperatureCelsius')).toBeFalse();
    expect(cmp.newbornValueToCheck('heartRateBpm')).toBeFalse();
    cmp.assessmentForm = {};
    expect(cmp.newbornValueToCheck('temperatureCelsius')).toBeFalse();
    expect(cmp.newbornValueToCheck('glucose')).toBeFalse();
  });

  it('QA D1424: the chart reads a request to remeasure and a range notice as sentences', () => {
    const cmp = TestBed.createComponent(PostpartumTabComponent).componentInstance;
    const read = cmp.newbornAlertsToRead({
      alerts: [
        { code: 'newborn-check-heart-rate', severity: 'CAUTION', message: 'a' },
        { code: 'newborn-reference-heart-rate', severity: 'INFO', message: 'b' },
        { code: 'newborn-heart-rate', severity: 'URGENT', message: 'c' },
      ],
    } as never);
    // QA D2581 (r65): every alert is read, most severe first.
    expect(read.map((alert) => alert.message)).toEqual(['c', 'a', 'b']);
  });

  it('QA D2581: the row matches the alerts (critical messages read, no contradicting notice, no green chip)', () => {
    const cmp = TestBed.createComponent(PostpartumTabComponent).componentInstance;
    const assessment = {
      alerts: [
        {
          type: 'THERMOREGULATION',
          code: 'newborn-temperature-critical',
          severity: 'URGENT',
          message: 't',
        },
        { type: 'CARDIOVASCULAR', code: 'newborn-heart-rate', severity: 'URGENT', message: 'hr' },
        {
          type: 'CARDIOVASCULAR',
          code: 'newborn-reference-heart-rate',
          severity: 'INFO',
          message: 'not urgent',
        },
        {
          type: 'RESPIRATORY',
          code: 'newborn-respiratory-rate',
          severity: 'URGENT',
          message: 'rr',
        },
        { type: 'RESPIRATORY', code: 'newborn-oxygen', severity: 'URGENT', message: 'oxygen' },
        {
          type: 'RESPIRATORY',
          code: 'newborn-reference-rr',
          severity: 'INFO',
          message: 'not urgent',
        },
        { type: 'FEEDING', code: 'newborn-reference-x', severity: 'INFO', message: 'range' },
      ],
    } as never;
    const read = cmp.newbornAlertsToRead(assessment).map((alert) => alert.message);
    expect(read).toEqual(['t', 'hr', 'rr', 'oxygen', 'range']);
    const chips = cmp.newbornAlertChips(assessment);
    expect(chips.map((chip) => chip.type)).toEqual([
      'THERMOREGULATION',
      'CARDIOVASCULAR',
      'RESPIRATORY',
    ]);
    expect(chips.every((chip) => chip.severity === 'URGENT')).toBeTrue();
    const urgent = { severity: 'URGENT', code: 'x', type: 'RESPIRATORY', message: '' } as never;
    const info = { severity: 'INFO', code: 'x', type: 'FEEDING', message: '' } as never;
    expect(cmp.newbornSentenceClass(urgent)).toContain('risk-high');
    expect(cmp.newbornSentenceClass(info)).toBe('');
  });

  it('QA D1424: a post-partum 70/120 is refused on the diastolic', () => {
    const fixture = TestBed.createComponent(PostpartumTabComponent);
    const cmp = fixture.componentInstance;
    cmp.onPatientPicked({ id: 'p1' } as PatientResponse);
    cmp.openObservation();
    fixture.detectChanges();
    cmp.observationForm.systolicBpMmHg = 70;
    cmp.observationForm.diastolicBpMmHg = 120;
    cmp.submitObservation();
    expect(postpartumSpy.createObservation).not.toHaveBeenCalled();
    expect(
      (fixture.nativeElement as HTMLElement)
        .querySelector('#obs-dia')
        ?.getAttribute('aria-invalid'),
    ).toBe('true');
  });

  it('QA D1446: the server refusing the time marks the time field on both forms', () => {
    const refusal = (field: string) =>
      throwError(() =>
        fieldErrorsResponse({ [field]: 'Cette heure ne peut pas être dans le futur.' }),
      );
    postpartumSpy.createObservation.and.returnValue(refusal('observationTime') as never);
    postpartumSpy.createNewbornAssessment.and.returnValue(refusal('assessmentTime') as never);
    const fixture = TestBed.createComponent(PostpartumTabComponent);
    const cmp = fixture.componentInstance;
    cmp.onPatientPicked({ id: 'p1' } as PatientResponse);
    cmp.openObservation();
    fixture.detectChanges();
    cmp.observationForm.temperatureCelsius = 37;
    cmp.submitObservation();
    fixture.detectChanges();
    expectFieldsMarked(fixture, { 'obs-time': 'Cette heure ne peut pas être dans le futur.' });
    cmp.closeObservation();

    cmp.openAssessment();
    fixture.detectChanges();
    cmp.assessmentForm.apgarOneMinute = 8;
    cmp.submitAssessment();
    fixture.detectChanges();
    expectFieldsMarked(fixture, { 'nb-time': 'Cette heure ne peut pas être dans le futur.' });
  });

  it('picking a patient loads the screening history for the plan instrument', () => {
    screeningSpy.history.and.returnValue(of([response('r1')]));
    component.onPatientPicked({ id: 'p1' } as PatientResponse);
    expect(screeningSpy.history).toHaveBeenCalledWith('p1', 'EPDS', 20);
    expect(component.screenings().length).toBe(1);
    expect(component.screeningsError()).toBeFalse();
  });

  it('a failed history load is an error, not an empty list', () => {
    screeningSpy.history.and.returnValue(throwError(() => new Error('boom')));
    component.onPatientPicked({ id: 'p1' } as PatientResponse);
    expect(component.screeningsError()).toBeTrue();
    expect(component.screeningsLoading()).toBeFalse();
  });

  it('disables administering until the validated text is loaded', () => {
    postpartumSpy.schedule.and.returnValue(of(schedule({ instrumentAvailable: false })));
    component.onPatientPicked({ id: 'p1' } as PatientResponse);
    expect(component.screeningAvailable()).toBeFalse();
    // An older schedule without the hook must not lock the button forever:
    // the instrument list (EPDS loaded here) decides.
    component.schedule.set({} as PostpartumSchedule);
    expect(component.screeningAvailable()).toBeTrue();
  });

  it('QA D539: the disabled screening button looks disabled', () => {
    postpartumSpy.schedule.and.returnValue(of(schedule({ instrumentAvailable: false })));
    const fixture = TestBed.createComponent(PostpartumTabComponent);
    fixture.componentInstance.onPatientPicked({ id: 'p1' } as PatientResponse);
    fixture.detectChanges();
    const button = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll<HTMLButtonElement>(
        '.screening-card button.btn-primary',
      ),
    )[0];
    expect(button).toBeDefined();
    expect(button.disabled).toBeTrue();
    expect(getComputedStyle(button).opacity).toBe('0.5');
    expect(getComputedStyle(button).cursor).toBe('not-allowed');
  });

  it('QA D323: with no plan and no EPDS text on the server, the button is off', () => {
    screeningSpy.instruments.and.returnValue(of([]));
    const fresh = TestBed.createComponent(PostpartumTabComponent).componentInstance;
    expect(fresh.schedule()).toBeNull();
    expect(fresh.screeningAvailable()).toBeFalse();
    fresh.schedule.set({} as PostpartumSchedule);
    expect(fresh.screeningAvailable()).toBeFalse();
  });

  it('QA D323: an instrument list that fails to load does not offer the screening', () => {
    screeningSpy.instruments.and.returnValue(throwError(() => new Error('down')));
    const fresh = TestBed.createComponent(PostpartumTabComponent).componentInstance;
    expect(fresh.screeningAvailable()).toBeFalse();
  });

  it('opening the modal loads the instrument and keeps the language the server chose', () => {
    screeningSpy.instrument.and.returnValue(of({ ...instrument, language: 'en' }));
    component.onPatientPicked({ id: 'p1' } as PatientResponse);
    component.openScreening();
    expect(screeningSpy.instrument).toHaveBeenCalledWith('EPDS', undefined);
    expect(component.showScreeningModal()).toBeTrue();
    expect(component.screeningInstrument()?.code).toBe('EPDS');
    expect(component.screeningLanguage).toBe('en');
  });

  it('answers survive a language switch', () => {
    component.onPatientPicked({ id: 'p1' } as PatientResponse);
    component.openScreening();
    component.screeningAnswers.set({ 1: 3 });
    screeningSpy.instrument.and.returnValue(of({ ...instrument, language: 'fr' }));
    component.changeScreeningLanguage('fr');
    expect(screeningSpy.instrument).toHaveBeenCalledWith('EPDS', 'fr');
    expect(component.screeningAnswers()).toEqual({ 1: 3 });
    expect(component.screeningLanguage).toBe('fr');
  });

  it('a failed instrument load is an error state, not an empty modal', () => {
    screeningSpy.instrument.and.returnValue(throwError(() => new Error('boom')));
    component.onPatientPicked({ id: 'p1' } as PatientResponse);
    component.openScreening();
    expect(component.screeningInstrumentError()).toBeTrue();
    expect(component.screeningInstrumentLoading()).toBeFalse();
    expect(component.screeningInstrument()).toBeNull();
    // The pipeline survives the failure: the next request still goes out.
    screeningSpy.instrument.and.returnValue(of(instrument));
    component.changeScreeningLanguage('fr');
    expect(component.screeningInstrumentError()).toBeFalse();
    expect(component.screeningInstrument()?.code).toBe('EPDS');
  });

  it('a slow earlier language never lands on top of the one asked for last', () => {
    const slowEnglish = new Subject<ProInstrumentView>();
    screeningSpy.instrument.and.returnValue(slowEnglish);
    component.onPatientPicked({ id: 'p1' } as PatientResponse);
    component.openScreening();
    screeningSpy.instrument.and.returnValue(of({ ...instrument, language: 'fr' }));
    component.changeScreeningLanguage('fr');
    expect(component.screeningLanguage).toBe('fr');

    slowEnglish.next({ ...instrument, language: 'en' });
    slowEnglish.complete();
    expect(component.screeningLanguage).toBe('fr');
    expect(component.screeningInstrument()?.language).toBe('fr');
  });

  it('a failed schedule for the previous patient does not blank the next one', () => {
    const slowFailure = new Subject<PostpartumSchedule>();
    postpartumSpy.schedule.and.returnValue(slowFailure);
    component.onPatientPicked({ id: 'p1' } as PatientResponse);
    postpartumSpy.schedule.and.returnValue(of(schedule()));
    component.onPatientPicked({ id: 'p2' } as PatientResponse);
    expect(component.schedule()).not.toBeNull();

    slowFailure.error(new Error('boom'));
    expect(component.schedule()).not.toBeNull();
  });

  it('refuses an incomplete screening and names the missing items', () => {
    component.onPatientPicked({ id: 'p1' } as PatientResponse);
    component.openScreening();
    component.screeningAnswers.set({ 1: 0 });
    component.submitScreening();
    expect(screeningSpy.record).not.toHaveBeenCalled();
    expect(toastSpy.warning).toHaveBeenCalled();
    expect(component.showScreeningModal()).toBeTrue();
  });

  it('records a complete screening, prepends it and refreshes the cadence hook', () => {
    screeningSpy.record.and.returnValue(of(response('r2')));
    component.onPatientPicked({ id: 'p1' } as PatientResponse);
    postpartumSpy.schedule.calls.reset();
    component.openScreening();
    component.screeningAnswers.set({ 1: 0, 2: 0 });
    component.screeningNotes = '  read aloud  ';
    component.submitScreening();

    expect(screeningSpy.record).toHaveBeenCalledWith(
      'p1',
      jasmine.objectContaining({
        instrumentCode: 'EPDS',
        language: 'en',
        answers: { 1: 0, 2: 0 },
        notes: 'read aloud',
      }),
    );
    expect(component.screenings().map((r) => r.id)).toEqual(['r2']);
    expect(component.showScreeningModal()).toBeFalse();
    expect(postpartumSpy.schedule).toHaveBeenCalledWith('p1');
    expect(toastSpy.success).toHaveBeenCalled();
  });

  it('sends the screening time as the UTC the history reads back (#948 review)', () => {
    screeningSpy.record.and.returnValue(of(response('r4')));
    component.onPatientPicked({ id: 'p1' } as PatientResponse);
    component.openScreening();
    component.screeningAnswers.set({ 1: 0, 2: 0 });
    component.screeningAdministeredAt = '2026-09-01T10:00';
    component.submitScreening();

    const [, sent] = screeningSpy.record.calls.mostRecent().args;
    expect(sent.administeredAt).toBe(new Date(2026, 8, 1, 10, 0).toISOString().slice(0, 19));
  });

  it('grades the saved toast by severity: safety item beats screen positive', () => {
    component.onPatientPicked({ id: 'p1' } as PatientResponse);
    component.openScreening();
    component.screeningAnswers.set({ 1: 3, 2: 3 });

    screeningSpy.record.and.returnValue(of(response('r3', { screenPositive: true })));
    component.submitScreening();
    expect(toastSpy.warning).toHaveBeenCalledTimes(1);
    expect(toastSpy.error).not.toHaveBeenCalled();

    component.openScreening();
    component.screeningAnswers.set({ 1: 3, 2: 3 });
    screeningSpy.record.and.returnValue(
      of(response('r4', { screenPositive: true, criticalItemPositive: true, escalationLevel: 1 })),
    );
    component.submitScreening();
    expect(toastSpy.error).toHaveBeenCalledTimes(1);
    expect(toastSpy.warning).toHaveBeenCalledTimes(1);
  });

  it('only an unacknowledged safety-item answer needs acknowledgement', () => {
    expect(component.needsAcknowledgement(response('a'))).toBeFalse();
    expect(
      component.needsAcknowledgement(response('b', { criticalItemPositive: true })),
    ).toBeTrue();
    expect(
      component.needsAcknowledgement(
        response('c', { criticalItemPositive: true, acknowledgedAt: '2026-09-01T11:00:00' }),
      ),
    ).toBeFalse();
  });

  it('acknowledging replaces the row and refreshes the schedule', () => {
    const open = response('r5', { criticalItemPositive: true, escalationLevel: 2 });
    screeningSpy.history.and.returnValue(of([open]));
    component.onPatientPicked({ id: 'p1' } as PatientResponse);
    postpartumSpy.schedule.calls.reset();
    screeningSpy.acknowledge.and.returnValue(
      of({ ...open, acknowledgedAt: '2026-09-01T11:00:00', acknowledgedByDisplay: 'Midwife A' }),
    );

    component.openAcknowledge(open);
    component.ackNote = 'Called the mother';
    component.submitAcknowledge();

    expect(screeningSpy.acknowledge).toHaveBeenCalledWith('p1', 'r5', 'Called the mother');
    expect(component.screenings()[0].acknowledgedAt).toBe('2026-09-01T11:00:00');
    expect(component.showAckModal()).toBeFalse();
    expect(postpartumSpy.schedule).toHaveBeenCalledWith('p1');
    expect(toastSpy.success).toHaveBeenCalled();
  });

  it('a refused acknowledgement re-fetches the list, since the row is stale', () => {
    const open = response('r6', { criticalItemPositive: true });
    screeningSpy.history.and.returnValue(of([open]));
    component.onPatientPicked({ id: 'p1' } as PatientResponse);
    screeningSpy.history.calls.reset();
    screeningSpy.acknowledge.and.returnValue(throwError(() => new Error('already acknowledged')));

    component.openAcknowledge(open);
    component.submitAcknowledge();

    expect(toastSpy.error).toHaveBeenCalled();
    expect(component.ackSaving()).toBeFalse();
    expect(screeningSpy.history).toHaveBeenCalledWith('p1', 'EPDS', 20);
  });

  it('drops screening results that arrive after the patient changed', () => {
    const inFlight = new Subject<ProResponse[]>();
    screeningSpy.history.and.returnValue(inFlight.asObservable());
    component.onPatientPicked({ id: 'p1' } as PatientResponse);
    screeningSpy.history.and.returnValue(of([]));
    component.onPatientPicked({ id: 'p2' } as PatientResponse);
    inFlight.next([response('stale')]);
    expect(component.screenings()).toEqual([]);
  });

  it('resolves maternal and newborn alerts through their own vocabularies', () => {
    // Two `alert.type` renders, two enums, two tabs. The maternal observations
    // carry PostpartumAlertType (HEMORRHAGE, INFECTION, …); the newborn
    // assessments carry NewbornAlertType (APGAR, THERMOREGULATION, …), which
    // shares not one constant with it. Piping both through the maternal domain
    // — as the first cut of this tranche did — left every newborn alert in
    // Title-Cased English while the enum gate called the domain fully covered.
    const translate = TestBed.inject(TranslateService);
    translate.setFallbackLang('fr');
    translate.use('fr');
    translate.setTranslation('fr', {
      PORTAL: {
        ENUM: {
          POSTPARTUM_ALERT_TYPE: { HEMORRHAGE: 'maternel-hemorragie' },
          NEWBORN_ALERT_TYPE: { APGAR: 'nouveau-ne-apgar' },
        },
      },
    });
    const fixture = TestBed.createComponent(PostpartumTabComponent);
    const component = fixture.componentInstance;
    component.patient.set({ id: 'p-1', firstName: 'Awa' } as PatientResponse);
    component.observations.set([
      {
        id: 'obs-1',
        alerts: [{ type: 'HEMORRHAGE', severity: 'URGENT', message: 'saignement' }],
      } as unknown as PostpartumObservationResponse,
    ]);
    component.assessments.set([
      {
        id: 'asm-1',
        alerts: [{ type: 'APGAR', severity: 'URGENT', message: 'apgar bas' }],
      } as unknown as NewbornAssessmentResponse,
    ]);

    const textNow = () => (fixture.nativeElement as HTMLElement).textContent ?? '';

    component.section.set('mother');
    fixture.detectChanges();
    expect(textNow()).toContain('maternel-hemorragie');

    component.section.set('newborn');
    fixture.detectChanges();
    expect(textNow()).toContain('nouveau-ne-apgar');
    // Title-Cased English is what an unkeyed value falls through to, and is
    // what the maternal domain would have produced for APGAR.
    expect(textNow()).not.toContain('Apgar ');
  });
  /* ── Round 13 browser walk (QA D807, D808) ── */

  it('QA D807: the delivery picker shows the translated mode, never the raw code', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', { LABOR: { MODE_SPONTANEOUS_VAGINAL: 'Voie basse spontanée' } });
    translate.use('fr');

    const label = component.deliveryLabel({
      id: 'd1',
      birthDateTime: '2026-10-25T18:23:00',
      deliveryMode: 'SPONTANEOUS_VAGINAL',
    } as never);

    expect(label).toContain('Voie basse spontanée');
    expect(label).not.toContain('SPONTANEOUS_VAGINAL');
  });

  it('QA D808: a newborn APGAR of 15 is refused before sending, naming the field', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', {
      FIELD_LIMITS: { RANGE: '{{field}} : entre {{min}} et {{max}}.' },
      POSTPARTUM: { APGAR_ONE: 'APGAR à 1 min' },
    });
    translate.use('fr');
    component.onPatientPicked({ id: 'p1' } as PatientResponse);
    component.openAssessment();
    component.assessmentForm.apgarOneMinute = 15;

    component.submitAssessment();

    expect(postpartumSpy.createNewbornAssessment).not.toHaveBeenCalled();
    expect(toastSpy.error).toHaveBeenCalledWith('APGAR à 1 min : entre 0 et 10.');
  });

  it('QA D808 (sibling): a pain score of 15 is refused before sending, naming the field', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', {
      FIELD_LIMITS: { RANGE: '{{field}} : entre {{min}} et {{max}}.' },
      POSTPARTUM: { PAIN: 'Douleur' },
    });
    translate.use('fr');
    component.onPatientPicked({ id: 'p1' } as PatientResponse);
    component.openObservation();
    component.observationForm.painScore = 15;

    component.submitObservation();

    expect(postpartumSpy.createObservation).not.toHaveBeenCalled();
    expect(toastSpy.error).toHaveBeenCalledWith('Douleur : entre 0 et 10.');
  });
  it('QA D1068: the observation and newborn tables read back what was typed', () => {
    postpartumSpy.recentObservations.and.returnValue(
      of([
        {
          id: 'o1',
          patientId: 'p1',
          observationTime: '2026-10-30T18:00:00',
          uterotonicGiven: true,
          psychosocialNotes: 'Mère anxieuse, soutien familial présent',
        } as PostpartumObservationResponse,
      ]),
    );
    postpartumSpy.recentNewbornAssessments.and.returnValue(
      of([
        {
          id: 'a1',
          patientId: 'p1',
          assessmentTime: '2026-10-30T18:10:00',
          examGeneralAppearance: 'Rose, tonique',
          examNotes: 'Fontanelle normale',
          followUpNotes: 'Revoir à J3',
        } as NewbornAssessmentResponse,
      ]),
    );
    const fixture = TestBed.createComponent(PostpartumTabComponent);
    fixture.componentInstance.onPatientPicked({ id: 'p1' } as PatientResponse);
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    const obs = el.querySelector('[data-testid="postpartum-observation-notes"]')?.textContent ?? '';
    expect(obs).toContain('Mère anxieuse, soutien familial présent');
    expect(obs).toContain('POSTPARTUM.UTEROTONIC');

    fixture.componentInstance.setSection('newborn');
    fixture.detectChanges();
    const nb = el.querySelector('[data-testid="newborn-assessment-notes"]')?.textContent ?? '';
    expect(nb).toContain('Rose, tonique');
    expect(nb).toContain('Fontanelle normale');
    expect(nb).toContain('Revoir à J3');
  });

  describe('review of #1802: an answer that comes late touches nothing of the patient on screen', () => {
    const urgent = [{ severity: 'URGENT', message: 'Pression artérielle très élevée' }];
    const refused = { status: 400, error: { message: 'Refusé pour la patiente A' } };
    interface Save {
      name: string;
      /** Sends the save for the patient on screen and returns the subject its answer comes on. */
      send: (cmp: PostpartumTabComponent) => Subject<unknown>;
      busy: (cmp: PostpartumTabComponent) => boolean;
      open: (cmp: PostpartumTabComponent) => boolean;
      /** Opens the same form again, as for the next patient, with something typed. */
      reopen: (cmp: PostpartumTabComponent) => void;
      answer: unknown;
      actionNeeded: boolean;
    }
    const saves: Save[] = [
      {
        name: 'observation with an urgent alert',
        send: (cmp) => {
          const pending = new Subject<unknown>();
          postpartumSpy.createObservation.and.returnValue(pending as never);
          cmp.openObservation();
          cmp.observationForm.pulseBpm = 88;
          cmp.submitObservation();
          return pending;
        },
        busy: (cmp) => cmp.observationSaving(),
        open: (cmp) => cmp.showObservationModal(),
        reopen: (cmp) => {
          cmp.openObservation();
          cmp.observationForm.pulseBpm = 70;
        },
        answer: { id: 'oA', alerts: urgent, schedule: schedule() },
        actionNeeded: true,
      },
      {
        name: 'newborn assessment without alert',
        send: (cmp) => {
          const pending = new Subject<unknown>();
          postpartumSpy.createNewbornAssessment.and.returnValue(pending as never);
          cmp.openAssessment();
          cmp.assessmentForm.apgarOneMinute = 8;
          cmp.submitAssessment();
          return pending;
        },
        busy: (cmp) => cmp.assessmentSaving(),
        open: (cmp) => cmp.showAssessmentModal(),
        reopen: (cmp) => {
          cmp.openAssessment();
          cmp.assessmentForm.apgarOneMinute = 9;
        },
        answer: { id: 'nA', alerts: [] },
        actionNeeded: false,
      },
      {
        name: 'screening with a safety item answered yes',
        send: (cmp) => {
          const pending = new Subject<unknown>();
          screeningSpy.record.and.returnValue(pending as never);
          cmp.openScreening();
          cmp.screeningAnswers.set({ 1: 0, 2: 3 });
          cmp.submitScreening();
          return pending;
        },
        busy: (cmp) => cmp.screeningSaving(),
        open: (cmp) => cmp.showScreeningModal(),
        reopen: (cmp) => {
          cmp.openScreening();
          cmp.screeningAnswers.set({ 1: 1 });
        },
        answer: response('rA', { criticalItemPositive: true }),
        actionNeeded: true,
      },
      {
        name: 'acknowledgement',
        send: (cmp) => {
          const pending = new Subject<unknown>();
          screeningSpy.acknowledge.and.returnValue(pending as never);
          cmp.openAcknowledge(response('rA', { criticalItemPositive: true }));
          cmp.ackNote = 'Appelée';
          cmp.submitAcknowledge();
          return pending;
        },
        busy: (cmp) => cmp.ackSaving(),
        open: (cmp) => cmp.showAckModal(),
        reopen: (cmp) => cmp.openAcknowledge(response('rB', { criticalItemPositive: true })),
        answer: response('rA', {
          criticalItemPositive: true,
          acknowledgedAt: '2026-09-01T11:00:00',
        }),
        actionNeeded: false,
      },
    ];

    function resetToasts(): void {
      toastSpy.success.calls.reset();
      toastSpy.error.calls.reset();
      toastSpy.info.calls.reset();
      toastSpy.warning.calls.reset();
    }
    function expectOnly(level: 'info' | 'warning' | 'error', key: string): void {
      for (const other of ['success', 'info', 'warning', 'error'] as const) {
        if (other === level) expect(toastSpy[other]).toHaveBeenCalledOnceWith(key);
        else expect(toastSpy[other]).not.toHaveBeenCalled();
      }
    }

    for (const save of saves) {
      for (const ending of ['saved', 'failed'] as const) {
        it(`a ${save.name} for patient A that ends (${ending}) after patient B was picked closes, lists and names nothing under B`, () => {
          const cmp = component;
          cmp.onPatientPicked({ id: 'pA' } as PatientResponse);
          const pending = save.send(cmp);
          expect(save.busy(cmp)).toBeTrue();

          // B is picked: A's form is not left open under B, and B's buttons are free.
          cmp.onPatientPicked({ id: 'pB' } as PatientResponse);
          expect(save.open(cmp)).toBeFalse();
          expect(save.busy(cmp)).toBeFalse();
          save.reopen(cmp);
          const before = {
            observations: cmp.observations(),
            assessments: cmp.assessments(),
            screenings: cmp.screenings(),
            schedule: cmp.schedule(),
          };
          const scheduleReads = postpartumSpy.schedule.calls.count();
          resetToasts();

          if (ending === 'saved') pending.next(save.answer);
          else pending.error(refused);

          // B's form stays open, nothing of A is listed, read again or named under B.
          expect(save.open(cmp)).toBeTrue();
          expect(cmp.observations()).toBe(before.observations);
          expect(cmp.assessments()).toBe(before.assessments);
          expect(cmp.screenings()).toBe(before.screenings);
          expect(cmp.schedule()).toBe(before.schedule);
          expect(postpartumSpy.schedule.calls.count()).toBe(scheduleReads);
          if (ending === 'failed') expectOnly('error', 'MATERNITY.LATE_SAVE_FAILED');
          else if (save.actionNeeded) expectOnly('warning', 'MATERNITY.LATE_SAVE_ACTION_NEEDED');
          else expectOnly('info', 'MATERNITY.LATE_SAVE_DONE');
        });
      }

      it(`a ${save.name} that ends in place still closes its form and releases its button`, () => {
        const cmp = component;
        cmp.onPatientPicked({ id: 'pA' } as PatientResponse);
        const pending = save.send(cmp);

        pending.next(save.answer);

        expect(save.open(cmp)).toBeFalse();
        expect(save.busy(cmp)).toBeFalse();
        expect(toastSpy.info).not.toHaveBeenCalledWith('MATERNITY.LATE_SAVE_DONE');
        expect(toastSpy.warning).not.toHaveBeenCalledWith('MATERNITY.LATE_SAVE_ACTION_NEEDED');
      });
    }

    it('an observation that ends after the tab was left names no alert on the next screen', () => {
      const fixture = TestBed.createComponent(PostpartumTabComponent);
      const cmp = fixture.componentInstance;
      cmp.onPatientPicked({ id: 'pA' } as PatientResponse);
      const pending = saves[0].send(cmp);
      resetToasts();
      fixture.destroy();

      pending.next(saves[0].answer);

      expect(cmp.observations()).toEqual([]);
      expectOnly('warning', 'MATERNITY.LATE_SAVE_ACTION_NEEDED');
    });

    it('a save for A that ends after A was picked again leaves her new draft and reads her record again', () => {
      const cmp = component;
      cmp.onPatientPicked({ id: 'pA' } as PatientResponse);
      const pending = saves[0].send(cmp);
      cmp.onPatientPicked({ id: 'pB' } as PatientResponse);
      cmp.onPatientPicked({ id: 'pA' } as PatientResponse);
      saves[0].reopen(cmp);
      const reads = postpartumSpy.recentObservations.calls.count();

      pending.next(saves[0].answer);

      expect(cmp.showObservationModal()).toBeTrue();
      expect(cmp.observationForm.pulseBpm).toBe(70);
      // What was read at her second opening may predate the save.
      expect(postpartumSpy.recentObservations.calls.count()).toBe(reads + 1);
    });

    interface Read {
      name: string;
      spy: () => jasmine.Spy;
      shown: (cmp: PostpartumTabComponent) => unknown;
      old: unknown;
      fresh: unknown;
      failed?: (cmp: PostpartumTabComponent) => boolean;
    }
    const reads: Read[] = [
      {
        name: 'observations',
        spy: () => postpartumSpy.recentObservations,
        shown: (cmp) => cmp.observations(),
        old: [{ id: 'old' }],
        fresh: [{ id: 'fresh' }],
        failed: (cmp) => cmp.observationsError(),
      },
      {
        name: 'newborn assessments',
        spy: () => postpartumSpy.recentNewbornAssessments,
        shown: (cmp) => cmp.assessments(),
        old: [{ id: 'old' }],
        fresh: [{ id: 'fresh' }],
        failed: (cmp) => cmp.assessmentsError(),
      },
      {
        name: 'screenings',
        spy: () => screeningSpy.history,
        shown: (cmp) => cmp.screenings(),
        old: [response('old')],
        fresh: [response('fresh')],
        failed: (cmp) => cmp.screeningsError(),
      },
      {
        name: 'schedule',
        spy: () => postpartumSpy.schedule,
        shown: (cmp) => cmp.schedule(),
        old: schedule({ due: true }),
        fresh: schedule({ due: false }),
      },
    ];
    for (const read of reads) {
      for (const ending of ['answers', 'fails'] as const) {
        it(`the ${read.name} read from the first opening of a patient that ${ending} after she was opened again is ignored (A → B → A)`, () => {
          const cmp = component;
          const first = new Subject<unknown>();
          read.spy().and.returnValue(first);
          cmp.onPatientPicked({ id: 'pA' } as PatientResponse);
          read.spy().and.returnValue(of([]));
          if (read.name === 'schedule') read.spy().and.returnValue(of(schedule()));
          cmp.onPatientPicked({ id: 'pB' } as PatientResponse);
          read.spy().and.returnValue(of(read.fresh));
          cmp.onPatientPicked({ id: 'pA' } as PatientResponse);
          expect(read.shown(cmp)).toEqual(read.fresh);

          if (ending === 'answers') first.next(read.old);
          else first.error({ status: 500 });

          expect(read.shown(cmp)).toEqual(read.fresh);
          if (read.failed) expect(read.failed(cmp)).toBeFalse();
        });
      }
    }

    it('a delivery read for the first opening of a mother is not added twice to the selector when she is opened again', () => {
      const labor = TestBed.inject(LaborService) as jasmine.SpyObj<LaborService>;
      const firstEpisodes = new Subject<unknown>();
      labor.episodes.and.returnValue(firstEpisodes as never);
      labor.delivery.and.returnValue(of({ id: 'd1' } as DeliveryRecordResponse));
      const cmp = component;
      cmp.onPatientPicked({ id: 'pA' } as PatientResponse);
      labor.episodes.and.returnValue(of([]));
      cmp.onPatientPicked({ id: 'pB' } as PatientResponse);
      labor.episodes.and.returnValue(of([{ id: 'e1', deliveryRecorded: true }] as never[]));
      cmp.onPatientPicked({ id: 'pA' } as PatientResponse);
      expect(cmp.deliveries().map((d) => d.id)).toEqual(['d1']);

      firstEpisodes.next([{ id: 'e1', deliveryRecorded: true }]);

      expect(cmp.deliveries().map((d) => d.id)).toEqual(['d1']);
    });

    it('the instrument asked for last is the one shown, whichever answers last', () => {
      const cmp = component;
      const slow = new Subject<ProInstrumentView>();
      screeningSpy.instrument.and.returnValue(slow);
      cmp.onPatientPicked({ id: 'pA' } as PatientResponse);
      cmp.openScreening();
      screeningSpy.instrument.and.returnValue(of({ ...instrument, language: 'fr' }));
      cmp.changeScreeningLanguage('fr');
      expect(cmp.screeningInstrument()?.language).toBe('fr');

      slow.next({ ...instrument, language: 'en' });

      expect(cmp.screeningInstrument()?.language).toBe('fr');
      expect(cmp.screeningLanguage).toBe('fr');
    });
  });
});
