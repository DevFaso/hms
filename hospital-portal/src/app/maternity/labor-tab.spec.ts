import { nowLocalDatetime, toServerDateTime } from '../shared/date-utils';
import { enterDateTime } from '../testing/date-time-entry';
import { TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { Subject, of, throwError } from 'rxjs';

import { LaborTabComponent, PARTOGRAPH_LIMITS } from './labor-tab';
import { VITAL_SIGN_LIMITS } from '../shared/vital-sign-limits';
import {
  expectEmptySubmitRefusal,
  expectFieldsMarked,
  fieldErrorsResponse,
} from '../testing/form-refusal-behaviour';
import {
  DeliveryRecordResponse,
  LaborService,
  LaborEpisodeResponse,
  PartographEntryResponse,
} from '../services/labor.service';
import { ActivatedRoute, Router, convertToParamMap, provideRouter } from '@angular/router';
import { ToastService } from '../core/toast.service';
import { RoleContextService } from '../core/role-context.service';
import { PatientService, PatientResponse } from '../services/patient.service';
import { HospitalService } from '../services/hospital.service';
import { AdmissionService, StayLeftInLabour } from '../services/admission.service';
import { PatientStoryboard, StoryboardService } from '../services/storyboard.service';
import en from '../../assets/i18n/en.json';
import fr from '../../assets/i18n/fr.json';
import es from '../../assets/i18n/es.json';
import { ActingCapabilitiesService } from '../core/acting-capabilities.service';
import { TranslateTestingModule } from '../testing/translate-testing.module';

function episode(id: string, status: LaborEpisodeResponse['status']): LaborEpisodeResponse {
  return {
    id,
    patientId: 'p1',
    patientName: 'Awa Traore',
    hospitalId: 'h1',
    registrationId: null,
    maternalHistoryId: null,
    admittedByStaffName: null,
    laborOnsetAt: null,
    admittedAt: '2026-08-20T06:00:00',
    membraneStatus: null,
    membraneRuptureAt: null,
    gestationalAgeWeeks: 38,
    gravida: 2,
    para: 1,
    activePhaseStartAt: null,
    status,
    outcome: null,
    riskNotes: null,
    entryCount: 0,
    deliveryRecorded: false,
  };
}

function entry(
  id: string,
  alerts: PartographEntryResponse['alerts'] = [],
): PartographEntryResponse {
  return {
    id,
    episodeId: 'e1',
    patientId: 'p1',
    observationTime: '2026-08-20T08:00:00',
    documentedAt: '2026-08-20T08:01:00',
    lateEntry: false,
    recordedByStaffName: null,
    fetalHeartRateBpm: 140,
    liquorColour: 'CLEAR',
    mouldingDegree: null,
    cervicalDilationCm: 5,
    descentFifths: 3,
    contractionsPerTenMinutes: 3,
    contractionDurationSeconds: 40,
    oxytocinDropsPerMinute: null,
    drugsGiven: null,
    ivFluids: null,
    pulseBpm: 88,
    systolicBpMmHg: 120,
    diastolicBpMmHg: 80,
    temperatureCelsius: 37.0,
    urineOutputMl: null,
    urineProtein: null,
    urineAcetone: null,
    notes: null,
    alerts,
    hoursSinceActivePhaseStart: 1,
  };
}

describe('LaborTabComponent', () => {
  let component: LaborTabComponent;
  let laborSpy: jasmine.SpyObj<LaborService>;
  let toastSpy: jasmine.SpyObj<ToastService>;
  let patientSpy: jasmine.SpyObj<PatientService>;

  beforeEach(async () => {
    laborSpy = jasmine.createSpyObj('LaborService', [
      'startEpisode',
      'episodes',
      'addEntry',
      'entries',
      'recordDelivery',
      'delivery',
      'activeEpisodes',
    ]);
    laborSpy.episodes.and.returnValue(of([]));
    laborSpy.activeEpisodes.and.returnValue(of([]));
    laborSpy.entries.and.returnValue(of([]));
    toastSpy = jasmine.createSpyObj('ToastService', ['success', 'error', 'info']);
    patientSpy = jasmine.createSpyObj('PatientService', ['search', 'lookup', 'getById']);
    patientSpy.search.and.returnValue(of([]));
    patientSpy.lookup.and.returnValue(of([]));

    await TestBed.configureTestingModule({
      imports: [LaborTabComponent, TranslateTestingModule.forRoot()],
      providers: [
        // The list of women in labour links to the labour board.
        provideRouter([]),
        // The hospital's write capabilities are open; these specs test the page's own rules.
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        { provide: LaborService, useValue: laborSpy },
        { provide: ToastService, useValue: toastSpy },
        { provide: PatientService, useValue: patientSpy },
      ],
    }).compileComponents();

    component = TestBed.createComponent(LaborTabComponent).componentInstance;
  });

  it('r96: without the clinical capability the labour record is read only', () => {
    spyOn(TestBed.inject(ActingCapabilitiesService), 'canWrite').and.returnValue(false);
    laborSpy.episodes.and.returnValue(of([episode('e1', 'ACTIVE')]));
    const fixture = TestBed.createComponent(LaborTabComponent);
    const cmp = fixture.componentInstance;
    cmp.onPatientChange({ id: 'p1' } as PatientResponse);
    fixture.detectChanges();
    const buttons = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('button'),
    ).map((b) => b.textContent ?? '');
    expect(cmp.activeEpisode()).toBeTruthy();
    expect(buttons.some((t) => t.includes('LABOR.NEW_ENTRY'))).toBeFalse();
    expect(buttons.some((t) => t.includes('LABOR.RECORD_DELIVERY'))).toBeFalse();

    cmp.openStartForm();
    cmp.openEntryForm();
    cmp.openDeliveryForm();
    cmp.openTransfer();
    cmp.openArrival();
    expect(cmp.startFormOpen()).toBeFalse();
    expect(cmp.entryFormOpen()).toBeFalse();
    expect(cmp.deliveryFormOpen()).toBeFalse();
    expect(cmp.transferOpen()).toBeFalse();
    expect(cmp.arrivalOpen()).toBeFalse();
    expect(cmp.canTransfer()).toBeFalse();

    cmp.startForm.laborOnsetAt = '2026-11-24T08:00';
    cmp.submitStart();
    cmp.submitEntry();
    cmp.submitDelivery();
    expect(laborSpy.startEpisode).not.toHaveBeenCalled();
    expect(laborSpy.addEntry).not.toHaveBeenCalled();
    expect(laborSpy.recordDelivery).not.toHaveBeenCalled();
  });

  it('r96: with the clinical capability the entry and the delivery are offered and open', () => {
    laborSpy.episodes.and.returnValue(of([episode('e1', 'ACTIVE')]));
    const fixture = TestBed.createComponent(LaborTabComponent);
    const cmp = fixture.componentInstance;
    cmp.onPatientChange({ id: 'p1' } as PatientResponse);
    fixture.detectChanges();
    const buttons = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('button'),
    ).map((b) => b.textContent ?? '');
    expect(buttons.some((t) => t.includes('LABOR.NEW_ENTRY'))).toBeTrue();
    expect(buttons.some((t) => t.includes('LABOR.RECORD_DELIVERY'))).toBeTrue();
    cmp.openEntryForm();
    cmp.openDeliveryForm();
    expect(cmp.entryFormOpen()).toBeTrue();
    expect(cmp.deliveryFormOpen()).toBeTrue();
  });

  it('should create', () => {
    expect(component).toBeTruthy();
  });

  it('uses the latest recorded liquor colour even with unordered and incomplete entries', () => {
    const c = TestBed.createComponent(LaborTabComponent).componentInstance;
    c.episodes.set([episode('e1', 'ACTIVE')]);
    c.entries.set([
      { ...entry('a'), observationTime: '2025-01-01T08:00', liquorColour: 'CLEAR' },
      { ...entry('b'), observationTime: '2025-01-01T10:00', liquorColour: null },
      { ...entry('c'), observationTime: '2025-01-01T09:00', liquorColour: 'BLOOD_STAINED' },
    ]);
    expect(c.recentLiquor()).toBe('BLOOD_STAINED');
  });

  it('omits the previous episode colour until the active episode has its own observation', () => {
    component.episodes.set([episode('e1', 'ACTIVE')]);
    const previous = entry('old');
    component.entries.set([previous]);
    expect(component.recentLiquor()).toBe('CLEAR');
    component.episodes.set([episode('e2', 'ACTIVE'), episode('e1', 'DELIVERED')]);
    expect(component.recentLiquor()).toBeUndefined();
    component.entries.set([
      previous,
      {
        ...entry('new'),
        episodeId: 'e2',
        observationTime: '2026-08-20T07:00:00',
        liquorColour: 'BLOOD_STAINED',
      },
    ]);
    expect(component.recentLiquor()).toBe('BLOOD_STAINED');
    component.episodes.set([]);
    expect(component.recentLiquor()).toBeUndefined();
  });

  it('suppresses stale colour after a failed entries read until a successful retry', () => {
    laborSpy.episodes.and.returnValue(of([episode('e1', 'ACTIVE')]));
    const retry = new Subject<PartographEntryResponse[]>();
    laborSpy.entries.and.returnValues(
      of([entry('old')]),
      throwError(() => ({ status: 500 })),
      retry,
    );
    component.onPatientChange({ id: 'p1' } as PatientResponse);
    expect(component.recentLiquor()).toBe('CLEAR');
    component.rereadRecord();
    expect(component.entries().length).toBe(1);
    expect(component.recentLiquor()).toBeUndefined();
    component.rereadRecord();
    expect(component.recentLiquor()).toBeUndefined();
    retry.next([{ ...entry('new'), liquorColour: 'BLOOD_STAINED' }]);
    expect(component.recentLiquor()).toBe('BLOOD_STAINED');
  });

  it('D3312: the wide partograph has a named keyboard-scrollable region and a scroll cue', () => {
    const fixture = TestBed.createComponent(LaborTabComponent);
    fixture.componentInstance.patient.set({ id: 'p1' } as PatientResponse);
    fixture.componentInstance.entries.set([entry('pe1')]);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('[role="region"][tabindex="0"]')?.getAttribute('aria-label')).toBe(
      'LABOR.PARTOGRAPH',
    );
    expect(host.textContent).toContain('LABOR.PARTOGRAPH_SCROLL_HINT');
  });

  it('QA D6101: an open labour record shows its partograph before the first observation', () => {
    const fixture = TestBed.createComponent(LaborTabComponent);
    fixture.componentInstance.patient.set({ id: 'p1' } as PatientResponse);
    fixture.componentInstance.episodes.set([episode('e1', 'ACTIVE')]);
    fixture.componentInstance.entries.set([]);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    const section = host.querySelector('[data-testid="labor-partograph"]');
    expect(section).withContext('the partograph section').not.toBeNull();
    expect(section?.querySelector('app-partograph-chart svg')).not.toBeNull();
    expect(section?.querySelector('[data-testid="partograph-empty"]')).not.toBeNull();
    // No observation yet: no table of rows under it.
    expect(host.querySelector('[role="region"][tabindex="0"]')).toBeNull();
  });

  it('D3868: the tab lists the women in labour at this hospital, and one opens her labour record', () => {
    TestBed.inject(RoleContextService).activeHospitalId = 'h1';
    laborSpy.activeEpisodes.and.returnValue(of([{ ...episode('e1', 'ACTIVE'), entryCount: 4 }]));
    laborSpy.episodes.and.returnValue(of([episode('e1', 'ACTIVE')]));
    patientSpy.getById.and.returnValue(
      of({ id: 'p1', firstName: 'Awa', lastName: 'Traore' } as PatientResponse),
    );
    const fixture = TestBed.createComponent(LaborTabComponent);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;

    expect(laborSpy.activeEpisodes).toHaveBeenCalled();
    const rows = host.querySelectorAll('[data-testid="labor-ward-row"]');
    expect(rows.length).toBe(1);
    expect(rows[0].textContent).toContain('Awa Traore');
    expect(rows[0].textContent).toContain('LABOR.WARD_ENTRIES');

    (host.querySelector('[data-testid="labor-ward-open"]') as HTMLButtonElement).click();
    fixture.detectChanges();

    expect(patientSpy.getById).toHaveBeenCalledWith('p1');
    expect(fixture.componentInstance.patient()?.id).toBe('p1');
    expect(laborSpy.episodes).toHaveBeenCalledWith('p1');
    expect(host.querySelector('[data-testid="labor-ward"]')).toBeNull();
  });

  it('flags a ward episode whose latest partograph observation is overdue', () => {
    const component = TestBed.createComponent(LaborTabComponent).componentInstance;
    const old = {
      ...episode('e1', 'ACTIVE'),
      entryCount: 4,
      latestObservationAt: '2020-01-01T00:00:00',
    };
    expect(component.wardLabourNeedsReview(old)).toBeTrue();
    expect(component.wardLabourNeedsReview({ ...old, latestObservationAt: null })).toBeFalse();
    expect(
      component.wardLabourNeedsReview({ ...old, latestObservationAt: '2099-01-01T00:00:00' }),
    ).toBeFalse();
  });

  it('D3868: an empty labour ward says so; with no hospital in scope no list is asked for', () => {
    TestBed.inject(RoleContextService).activeHospitalId = 'h1';
    const fixture = TestBed.createComponent(LaborTabComponent);
    fixture.detectChanges();
    expect(
      (fixture.nativeElement as HTMLElement).querySelector('[data-testid="labor-ward-empty"]'),
    ).not.toBeNull();

    laborSpy.activeEpisodes.calls.reset();
    TestBed.inject(RoleContextService).activeHospitalId = null;
    const unscoped = TestBed.createComponent(LaborTabComponent);
    unscoped.detectChanges();
    expect(laborSpy.activeEpisodes).not.toHaveBeenCalled();
    expect(
      (unscoped.nativeElement as HTMLElement).querySelector('[data-testid="labor-ward"]'),
    ).toBeNull();
  });

  it('D65: with no patient picked, shows the labour hint, not the referrals one', () => {
    const fixture = TestBed.createComponent(LaborTabComponent);
    fixture.detectChanges();
    const text = (fixture.nativeElement as HTMLElement).textContent ?? '';
    expect(text).toContain('LABOR.PICK_PATIENT_HINT');
    expect(text).not.toContain('MATERNITY.PICK_PATIENT_HINT');
  });

  it('picking a patient loads episodes and entries of the active episode', () => {
    laborSpy.episodes.and.returnValue(of([episode('e1', 'ACTIVE')]));
    laborSpy.entries.and.returnValue(of([entry('pe1')]));

    component.onPatientChange({ id: 'p1' } as PatientResponse);

    expect(laborSpy.episodes).toHaveBeenCalledWith('p1');
    expect(laborSpy.entries).toHaveBeenCalledWith('p1', 'e1');
    expect(component.activeEpisode()?.id).toBe('e1');
    expect(component.entries().length).toBe(1);
  });

  it("D1631: another hospital's active labour is shown read only, named, with no record button", () => {
    TestBed.inject(RoleContextService).activeHospitalId = 'hA';
    laborSpy.episodes.and.returnValue(
      of([{ ...episode('eB', 'ACTIVE'), hospitalId: 'hB', hospitalName: 'Hôpital B' }]),
    );
    const fixture = TestBed.createComponent(LaborTabComponent);
    fixture.componentInstance.onPatientChange({ id: 'p1' } as PatientResponse);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;

    expect(fixture.componentInstance.activeEpisodeForeign()).toBeTrue();
    expect(host.querySelector('[data-testid="labor-foreign-episode"]')).not.toBeNull();
    const buttons = Array.from(host.querySelectorAll('button')).map((b) => b.textContent ?? '');
    expect(buttons.some((t) => t.includes('LABOR.NEW_ENTRY'))).toBeFalse();
    expect(buttons.some((t) => t.includes('LABOR.RECORD_DELIVERY'))).toBeFalse();
    expect(buttons.some((t) => t.includes('LABOR.START_EPISODE'))).toBeFalse();
    // Its partograph is still read.
    expect(laborSpy.entries).toHaveBeenCalledWith('p1', 'eB');
  });

  it("D1631: the own hospital's active labour keeps its record buttons", () => {
    TestBed.inject(RoleContextService).activeHospitalId = 'h1';
    laborSpy.episodes.and.returnValue(of([episode('e1', 'ACTIVE')]));
    const fixture = TestBed.createComponent(LaborTabComponent);
    fixture.componentInstance.onPatientChange({ id: 'p1' } as PatientResponse);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;

    expect(fixture.componentInstance.activeEpisodeForeign()).toBeFalse();
    expect(host.querySelector('[data-testid="labor-foreign-episode"]')).toBeNull();
    const buttons = Array.from(host.querySelectorAll('button')).map((b) => b.textContent ?? '');
    expect(buttons.some((t) => t.includes('LABOR.NEW_ENTRY'))).toBeTrue();
  });

  it('startEpisode posts and reloads on success', () => {
    component.patient.set({ id: 'p1' } as PatientResponse);
    laborSpy.startEpisode.and.returnValue(of(episode('e2', 'ACTIVE')));
    laborSpy.episodes.and.returnValue(of([episode('e2', 'ACTIVE')]));

    component.openStartForm();
    component.startForm.laborOnsetAt = '2026-10-19T06:00';
    component.submitStart();

    expect(laborSpy.startEpisode).toHaveBeenCalledWith('p1', jasmine.any(Object));
    expect(toastSpy.success).toHaveBeenCalled();
    expect(component.startFormOpen()).toBeFalse();
  });

  it('D295: an episode is not started without an onset time', () => {
    component.patient.set({ id: 'p1' } as PatientResponse);

    component.openStartForm();
    component.submitStart();

    expect(laborSpy.startEpisode).not.toHaveBeenCalled();
    expect(component.startFormOpen()).toBeTrue();
  });

  it('D214: a refused start shows the server reason and sends the override', () => {
    component.patient.set({ id: 'p1' } as PatientResponse);
    laborSpy.startEpisode.and.returnValue(
      throwError(() => ({ status: 400, error: { message: 'Naissance récente : motif requis' } })),
    );

    component.openStartForm();
    component.startForm.laborOnsetAt = '2026-10-19T06:00';
    component.startForm.recentDeliveryOverrideReason = 'Second jumeau';
    component.submitStart();

    expect(laborSpy.startEpisode).toHaveBeenCalledWith(
      'p1',
      jasmine.objectContaining({ recentDeliveryOverrideReason: 'Second jumeau' }),
    );
    expect(toastSpy.error).toHaveBeenCalledWith('Naissance récente : motif requis');
    expect(component.startFormOpen()).toBeTrue();
  });

  it('submitEntry rejects an all-empty form', () => {
    component.patient.set({ id: 'p1' } as PatientResponse);
    component.episodes.set([episode('e1', 'ACTIVE')]);
    component.entryForm = {};

    component.submitEntry();

    expect(toastSpy.error).toHaveBeenCalled();
    expect(laborSpy.addEntry).not.toHaveBeenCalled();
  });

  it('submitEntry surfaces URGENT alerts as error toasts', () => {
    component.patient.set({ id: 'p1' } as PatientResponse);
    component.episodes.set([episode('e1', 'ACTIVE')]);
    component.entryForm = { fetalHeartRateBpm: 90 };
    laborSpy.addEntry.and.returnValue(
      of(
        entry('pe2', [
          {
            type: 'FETAL_HEART_RATE',
            severity: 'URGENT',
            code: 'labor-fetal-bradycardia',
            message: 'FHR 90 below 110',
            triggeredBy: 'fetalHeartRateBpm',
            createdAt: '2026-08-20T08:00:00',
          },
        ]),
      ),
    );
    laborSpy.episodes.and.returnValue(of([episode('e1', 'ACTIVE')]));

    component.submitEntry();

    expect(toastSpy.success).toHaveBeenCalled(); // entry saved
    expect(toastSpy.error).toHaveBeenCalledWith('FHR 90 below 110');
    expect(component.entryFormOpen()).toBeFalse();
  });

  it('submitDelivery requires a delivery mode', () => {
    component.patient.set({ id: 'p1' } as PatientResponse);
    component.episodes.set([episode('e1', 'ACTIVE')]);
    component.deliveryForm = {};

    component.submitDelivery();

    expect(toastSpy.error).toHaveBeenCalled();
    expect(laborSpy.recordDelivery).not.toHaveBeenCalled();
  });

  it('QA D745/D746: a delivery dated in the future shows the field reason', () => {
    component.patient.set({ id: 'p1' } as PatientResponse);
    component.episodes.set([episode('e1', 'ACTIVE')]);
    laborSpy.recordDelivery.and.returnValue(
      throwError(() => ({
        status: 400,
        error: {
          message: 'La demande contient des erreurs de validation',
          fieldErrors: { birthDateTime: 'Cette heure ne peut pas être dans le futur.' },
        },
      })),
    );
    component.openDeliveryForm();
    component.deliveryForm.deliveryMode = 'SPONTANEOUS_VAGINAL';
    component.submitDelivery();

    expect(toastSpy.error).toHaveBeenCalledWith('Cette heure ne peut pas être dans le futur.');
  });

  it('QA r46: born before arrival is offered only on a continued episode and needs its reason', () => {
    component.patient.set({ id: 'p1' } as PatientResponse);
    component.episodes.set([episode('e1', 'ACTIVE')]);
    expect(component.bornBeforeArrivalOffered()).toBeFalse();

    component.episodes.set([{ ...episode('e1', 'ACTIVE'), transferredFromEpisodeId: 'eB' }]);
    expect(component.bornBeforeArrivalOffered()).toBeTrue();
    component.openDeliveryForm();
    component.deliveryForm.deliveryMode = 'SPONTANEOUS_VAGINAL';
    component.deliveryForm.bornBeforeArrival = true;
    component.submitDelivery();
    expect(laborSpy.recordDelivery).not.toHaveBeenCalled();
    expect(toastSpy.error).toHaveBeenCalled();

    laborSpy.recordDelivery.and.returnValue(throwError(() => ({ status: 400, error: {} })));
    component.deliveryForm.bornBeforeArrivalReason = 'Née pendant le trajet';
    component.submitDelivery();
    expect(laborSpy.recordDelivery).toHaveBeenCalledWith(
      'p1',
      'e1',
      jasmine.objectContaining({
        bornBeforeArrival: true,
        bornBeforeArrivalReason: 'Née pendant le trajet',
      }),
    );
  });

  it('Rex on #1140: an admission entry here never blocks a birth declared before arrival', () => {
    component.patient.set({ id: 'p1' } as PatientResponse);
    component.episodes.set([{ ...episode('e1', 'ACTIVE'), transferredFromEpisodeId: 'eB' }]);
    component.entries.set([{ observationTime: '2026-11-13T23:00:00' } as PartographEntryResponse]);
    laborSpy.recordDelivery.and.returnValue(throwError(() => ({ status: 400, error: {} })));
    component.openDeliveryForm();
    component.deliveryForm.deliveryMode = 'SPONTANEOUS_VAGINAL';
    component.deliveryForm.birthDateTime = '2026-11-13T00:30';

    component.submitDelivery();
    expect(laborSpy.recordDelivery).not.toHaveBeenCalled();

    component.deliveryForm.bornBeforeArrival = true;
    component.deliveryForm.bornBeforeArrivalReason = 'Née pendant le trajet';
    component.submitDelivery();
    expect(laborSpy.recordDelivery).toHaveBeenCalled();
  });

  it('Rex on #1140: an observation here before the birth refuses the declaration', () => {
    component.patient.set({ id: 'p1' } as PatientResponse);
    component.episodes.set([{ ...episode('e1', 'ACTIVE'), transferredFromEpisodeId: 'eB' }]);
    component.entries.set([{ observationTime: '2026-11-12T00:00:00' } as PartographEntryResponse]);
    component.openDeliveryForm();
    component.deliveryForm.deliveryMode = 'SPONTANEOUS_VAGINAL';
    component.deliveryForm.birthDateTime = '2026-11-13T12:00';
    component.deliveryForm.bornBeforeArrival = true;
    component.deliveryForm.bornBeforeArrivalReason = 'Née pendant le trajet';

    component.submitDelivery();

    expect(laborSpy.recordDelivery).not.toHaveBeenCalled();
    expect(toastSpy.error).toHaveBeenCalled();
  });

  it('submitDelivery posts and closes the form', () => {
    component.patient.set({ id: 'p1' } as PatientResponse);
    component.episodes.set([episode('e1', 'ACTIVE')]);
    laborSpy.recordDelivery.and.returnValue(
      of({
        id: 'd1',
        episodeId: 'e1',
        patientId: 'p1',
        deliveredByStaffName: null,
        birthDateTime: '2026-08-20T09:00:00',
        deliveryMode: 'SPONTANEOUS_VAGINAL',
        liveBirth: true,
        numberOfInfants: 1,
        infantSex: 'FEMALE',
        birthWeightGrams: 3200,
        gestationalAgeWeeksAtBirth: 38,
        apgarOneMinute: 8,
        apgarFiveMinute: 9,
        placentaDeliveredAt: null,
        placentaComplete: true,
        uterotonicGiven: true,
        estimatedBloodLossMl: 250,
        perinealTear: 'NONE',
        notes: null,
        alerts: [],
      }),
    );
    laborSpy.episodes.and.returnValue(of([episode('e1', 'DELIVERED')]));

    component.openDeliveryForm();
    // Mirror real usage: the mode is chosen after the form opens (opening
    // resets the form to its live-birth defaults).
    component.deliveryForm.deliveryMode = 'SPONTANEOUS_VAGINAL';
    // #941 review: "now" on the workstation's wall clock goes out as UTC.
    component.deliveryForm.birthDateTime = nowLocalDatetime(new Date(Date.UTC(2026, 9, 24, 9, 0)));
    component.submitDelivery();

    expect(laborSpy.recordDelivery).toHaveBeenCalledWith('p1', 'e1', jasmine.any(Object));
    expect(laborSpy.recordDelivery.calls.mostRecent().args[2].birthDateTime).toBe(
      '2026-10-24T09:00:00',
    );
    expect(component.deliveryFormOpen()).toBeFalse();
    expect(toastSpy.success).toHaveBeenCalled();
  });

  it('QA R101-06: the birth date and time typed in the pair go out exactly as the native datetime-local input sent them', async () => {
    const fixture = TestBed.createComponent(LaborTabComponent);
    const cmp = fixture.componentInstance;
    cmp.patient.set({ id: 'p1' } as PatientResponse);
    cmp.episodes.set([episode('e1', 'ACTIVE')]);
    laborSpy.recordDelivery.and.returnValue(of({ id: 'd1', alerts: [] }) as never);
    laborSpy.episodes.and.returnValue(of([episode('e1', 'DELIVERED')]));
    cmp.openDeliveryForm();
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    cmp.deliveryForm.deliveryMode = 'SPONTANEOUS_VAGINAL';
    await enterDateTime(fixture, 'dl-time', '2026-10-24T09:00');
    expect(cmp.deliveryForm.birthDateTime).toBe('2026-10-24T09:00');
    cmp.submitDelivery();
    const viaFields = laborSpy.recordDelivery.calls.mostRecent().args[2];
    expect(viaFields.birthDateTime).toBe(toServerDateTime('2026-10-24T09:00'));
    // The same delivery with the model set as the native input set it: the same bytes.
    cmp.openDeliveryForm();
    cmp.deliveryForm.deliveryMode = 'SPONTANEOUS_VAGINAL';
    cmp.deliveryForm.birthDateTime = '2026-10-24T09:00';
    cmp.submitDelivery();
    expect(laborSpy.recordDelivery.calls.mostRecent().args[2]).toEqual(viaFields);
  });

  it('load failure surfaces the load-error toast', () => {
    laborSpy.episodes.and.returnValue(throwError(() => new Error('boom')));

    component.onPatientChange({ id: 'p1' } as PatientResponse);

    expect(toastSpy.error).toHaveBeenCalled();
  });
  /* ── Round 13 browser walk (QA D806, D808, D809, D811) ── */

  function useFrench(): void {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', {
      FIELD_LIMITS: {
        RANGE: '{{field}} : la valeur doit être comprise entre {{min}} et {{max}}.',
        MIN: '{{field}} : la valeur doit être supérieure ou égale à {{min}}.',
        FIELD_REASON: '{{field}} : {{reason}}',
      },
      LABOR: {
        DILATION: 'Dilatation (cm)',
        APGAR_ONE: 'APGAR à 1 min',
        BIRTH_BEFORE_LAST_ENTRY: 'Heure de naissance : avant le partogramme.',
        PLACENTA_BEFORE_BIRTH: 'Délivrance du placenta : avant la naissance.',
        ACTIVE_EPISODE: 'Travail en cours',
        STATUS_ACTIVE: 'En travail',
      },
      MATERNITY: {
        GRAVIDA: 'Gestité',
        PARA: 'Parité (P)',
        PARA_ABOVE_GRAVIDA: 'P ne peut pas dépasser G.',
      },
    });
    translate.use('fr');
  }

  function activeEpisodeWith(entries: PartographEntryResponse[]): void {
    component.patient.set({ id: 'p1' } as PatientResponse);
    component.episodes.set([episode('e1', 'ACTIVE')]);
    component.entries.set(entries);
  }

  it('QA D808: a dilation of 15 is refused before sending, naming the field', () => {
    useFrench();
    activeEpisodeWith([]);
    component.entryForm = { cervicalDilationCm: 15 };

    component.submitEntry();

    expect(laborSpy.addEntry).not.toHaveBeenCalled();
    expect(toastSpy.error).toHaveBeenCalledWith(
      'Dilatation (cm) : la valeur doit être comprise entre 0 et 10.',
    );
  });

  it('QA D808: an APGAR of 15 is refused before sending, naming the field', () => {
    useFrench();
    activeEpisodeWith([]);
    component.openDeliveryForm();
    component.deliveryForm.deliveryMode = 'SPONTANEOUS_VAGINAL';
    component.deliveryForm.apgarOneMinute = 15;

    component.submitDelivery();

    expect(laborSpy.recordDelivery).not.toHaveBeenCalled();
    expect(toastSpy.error).toHaveBeenCalledWith(
      'APGAR à 1 min : la valeur doit être comprise entre 0 et 10.',
    );
  });

  it('QA D808: a bare server constraint reason is shown after the field label', () => {
    useFrench();
    activeEpisodeWith([]);
    laborSpy.addEntry.and.returnValue(
      throwError(() => ({
        status: 400,
        error: {
          error: 'Validation Failed',
          message: 'La demande contient des erreurs de validation',
          fieldErrors: { cervicalDilationCm: 'doit être inférieur ou égal à 10' },
        },
      })),
    );
    component.entryForm = { cervicalDilationCm: 9 };

    component.submitEntry();

    expect(toastSpy.error).toHaveBeenCalledWith(
      'Dilatation (cm) : doit être inférieur ou égal à 10',
    );
  });

  it('QA D806: a birth earlier than a charted partograph entry is refused before sending', () => {
    useFrench();
    const charted = { ...entry('pe1'), observationTime: '2026-10-25T18:42:00' };
    activeEpisodeWith([charted]);
    component.openDeliveryForm();
    component.deliveryForm.deliveryMode = 'SPONTANEOUS_VAGINAL';
    // 18:23 UTC on the workstation's wall clock, before the 18:42 UTC entry.
    component.deliveryForm.birthDateTime = nowLocalDatetime(
      new Date(Date.UTC(2026, 9, 25, 18, 23)),
    );

    component.submitDelivery();

    expect(laborSpy.recordDelivery).not.toHaveBeenCalled();
    expect(toastSpy.error).toHaveBeenCalledWith('Heure de naissance : avant le partogramme.');
  });

  it('QA D806: a placenta delivered before the birth is refused before sending', () => {
    useFrench();
    activeEpisodeWith([{ ...entry('pe1'), observationTime: '2026-10-25T18:00:00' }]);
    component.openDeliveryForm();
    component.deliveryForm.deliveryMode = 'SPONTANEOUS_VAGINAL';
    component.deliveryForm.birthDateTime = nowLocalDatetime(
      new Date(Date.UTC(2026, 9, 25, 18, 23)),
    );
    component.deliveryForm.placentaDeliveredAt = nowLocalDatetime(
      new Date(Date.UTC(2026, 9, 25, 15, 43)),
    );

    component.submitDelivery();

    expect(laborSpy.recordDelivery).not.toHaveBeenCalled();
    expect(toastSpy.error).toHaveBeenCalledWith('Délivrance du placenta : avant la naissance.');
  });

  it('QA D806: times in order (birth after the last entry, placenta after the birth) are sent', () => {
    activeEpisodeWith([{ ...entry('pe1'), observationTime: '2026-10-25T18:00:00' }]);
    laborSpy.recordDelivery.and.returnValue(throwError(() => ({ status: 500 })));
    component.openDeliveryForm();
    component.deliveryForm.deliveryMode = 'SPONTANEOUS_VAGINAL';
    component.deliveryForm.birthDateTime = nowLocalDatetime(
      new Date(Date.UTC(2026, 9, 25, 18, 23)),
    );
    component.deliveryForm.placentaDeliveredAt = nowLocalDatetime(
      new Date(Date.UTC(2026, 9, 25, 18, 35)),
    );

    component.submitDelivery();

    expect(laborSpy.recordDelivery).toHaveBeenCalled();
  });

  it('QA D806: the server refusal on the birth field is shown as sent (it names the field)', () => {
    activeEpisodeWith([]);
    laborSpy.recordDelivery.and.returnValue(
      throwError(() => ({
        status: 400,
        error: {
          error: 'Bad Request',
          message: "L'heure de naissance ne peut pas précéder une observation du partogramme.",
          fieldErrors: {
            birthDateTime:
              "L'heure de naissance ne peut pas précéder une observation du partogramme.",
          },
        },
      })),
    );
    component.openDeliveryForm();
    component.deliveryForm.deliveryMode = 'SPONTANEOUS_VAGINAL';

    component.submitDelivery();

    expect(toastSpy.error).toHaveBeenCalledWith(
      "L'heure de naissance ne peut pas précéder une observation du partogramme.",
    );
  });

  it('QA D809: an admission typed G1 P3 is refused before sending', () => {
    useFrench();
    component.patient.set({ id: 'p1' } as PatientResponse);
    component.openStartForm();
    component.startForm.laborOnsetAt = '2026-10-19T06:00';
    component.startForm.gravida = 1;
    component.startForm.para = 3;

    component.submitStart();

    expect(laborSpy.startEpisode).not.toHaveBeenCalled();
    expect(toastSpy.error).toHaveBeenCalledWith('P ne peut pas dépasser G.');
  });

  it('QA D809: a negative parity is refused before sending, naming the field', () => {
    useFrench();
    component.patient.set({ id: 'p1' } as PatientResponse);
    component.openStartForm();
    component.startForm.laborOnsetAt = '2026-10-19T06:00';
    component.startForm.para = -1;

    component.submitStart();

    expect(laborSpy.startEpisode).not.toHaveBeenCalled();
    expect(toastSpy.error).toHaveBeenCalledWith(
      'Parité (P) : la valeur doit être supérieure ou égale à 0.',
    );
  });

  it('Review of #958: an admission typed G0 is refused before sending (a woman in labour is pregnant)', () => {
    useFrench();
    component.patient.set({ id: 'p1' } as PatientResponse);
    component.openStartForm();
    component.startForm.laborOnsetAt = '2026-10-19T06:00';
    component.startForm.gravida = 0;
    component.startForm.para = 0;

    component.submitStart();

    expect(laborSpy.startEpisode).not.toHaveBeenCalled();
    expect(toastSpy.error).toHaveBeenCalledWith(
      'Gestité : la valeur doit être supérieure ou égale à 1.',
    );
  });

  it('QA D811: the active labour shows its status once, and a missing temperature as a bare dash', () => {
    useFrench();
    laborSpy.episodes.and.returnValue(of([episode('e1', 'ACTIVE')]));
    laborSpy.entries.and.returnValue(of([{ ...entry('pe1'), temperatureCelsius: null }]));
    const fixture = TestBed.createComponent(LaborTabComponent);
    fixture.componentInstance.onPatientChange({ id: 'p1' } as PatientResponse);
    fixture.detectChanges();

    const text = (fixture.nativeElement as HTMLElement).textContent ?? '';
    expect(text).toContain('Travail en cours');
    expect(text).not.toContain('En travail');
    expect(text).not.toContain('—°C');
    expect(text).not.toContain('— °C');
  });
  /* ── Round 13 re-test (QA D827) ── */

  for (const [lang, bundle, expected] of [
    ['fr', fr, 'Pertes sanguines : 250 ml'],
    ['es', es, 'Pérdida de sangre: 250 ml'],
  ] as const) {
    it(`QA D827 (${lang}): the delivery summary names the blood-loss unit once`, () => {
      const translate = TestBed.inject(TranslateService);
      translate.setTranslation(lang, bundle);
      translate.use(lang);
      const delivered = { ...episode('e1', 'DELIVERED'), deliveryRecorded: true };
      laborSpy.episodes.and.returnValue(of([delivered]));
      laborSpy.delivery.and.returnValue(
        of({
          id: 'd1',
          episodeId: 'e1',
          patientId: 'p1',
          deliveredByStaffName: null,
          birthDateTime: '2026-10-25T10:00:00',
          deliveryMode: 'SPONTANEOUS_VAGINAL',
          liveBirth: true,
          numberOfInfants: 1,
          infantSex: null,
          birthWeightGrams: null,
          gestationalAgeWeeksAtBirth: null,
          apgarOneMinute: null,
          apgarFiveMinute: null,
          placentaDeliveredAt: null,
          placentaComplete: null,
          uterotonicGiven: null,
          estimatedBloodLossMl: 250,
          perinealTear: null,
          notes: null,
          alerts: [],
        }),
      );
      const fixture = TestBed.createComponent(LaborTabComponent);
      fixture.componentInstance.onPatientChange({ id: 'p1' } as PatientResponse);
      fixture.detectChanges();

      const text = ((fixture.nativeElement as HTMLElement).textContent ?? '').replace(/\s+/g, ' ');
      expect(text).toContain(expected);
      expect(text).not.toContain('(ml)');
    });
  }
  /* ── Round 18 (QA D1068): what the midwife typed is read back ── */

  it('QA D1068: the delivery summary shows the placenta, the uterotonic and the notes', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr);
    translate.use('fr');
    const delivered = { ...episode('e1', 'DELIVERED'), deliveryRecorded: true };
    laborSpy.episodes.and.returnValue(of([delivered]));
    laborSpy.delivery.and.returnValue(
      of({
        id: 'd1',
        episodeId: 'e1',
        patientId: 'p1',
        deliveredByStaffName: null,
        birthDateTime: '2026-10-30T17:12:00',
        deliveryMode: 'SPONTANEOUS_VAGINAL',
        liveBirth: true,
        numberOfInfants: 1,
        infantSex: null,
        birthWeightGrams: null,
        gestationalAgeWeeksAtBirth: null,
        apgarOneMinute: null,
        apgarFiveMinute: null,
        placentaDeliveredAt: '2026-10-30T17:20:00',
        placentaComplete: true,
        uterotonicGiven: true,
        estimatedBloodLossMl: null,
        perinealTear: null,
        notes: 'Déchirure suturée, mère stable',
        alerts: [],
      }),
    );
    const fixture = TestBed.createComponent(LaborTabComponent);
    fixture.componentInstance.onPatientChange({ id: 'p1' } as PatientResponse);
    fixture.detectChanges();

    const el = fixture.nativeElement as HTMLElement;
    const stage = (
      el.querySelector('[data-testid="delivery-third-stage"]')?.textContent ?? ''
    ).replace(/\s+/g, ' ');
    expect(stage).toContain('Placenta complet : Oui');
    expect(stage).toContain('Utérotonique administré (GATPA) : Oui');
    expect(el.querySelector('[data-testid="delivery-notes"]')?.textContent).toContain(
      'Déchirure suturée, mère stable',
    );
  });

  it('QA D3220: the delivered card shows her blood group and allergies', () => {
    const getStoryboard = spyOn(TestBed.inject(StoryboardService), 'getStoryboard').and.returnValue(
      of({
        patient: { id: 'p1', fullName: 'Awa Traore', bloodType: 'O-' },
        allergies: [{ id: 'a1', allergenDisplay: 'Pénicilline', severity: 'SEVERE' }],
        problems: [],
        hasHighSeverityAllergy: true,
        hasChronicProblem: false,
      } as PatientStoryboard),
    );
    laborSpy.episodes.and.returnValue(
      of([{ ...episode('e1', 'DELIVERED'), deliveryRecorded: true }]),
    );
    laborSpy.delivery.and.returnValue(
      of({
        id: 'd1',
        episodeId: 'e1',
        patientId: 'p1',
        deliveredByStaffName: null,
        birthDateTime: '2026-10-30T17:12:00',
        deliveryMode: 'SPONTANEOUS_VAGINAL',
        liveBirth: true,
        numberOfInfants: 1,
        infantSex: null,
        birthWeightGrams: null,
        gestationalAgeWeeksAtBirth: null,
        apgarOneMinute: null,
        apgarFiveMinute: null,
        placentaDeliveredAt: null,
        placentaComplete: null,
        uterotonicGiven: null,
        estimatedBloodLossMl: null,
        perinealTear: null,
        notes: null,
        alerts: [],
      } as unknown as DeliveryRecordResponse),
    );
    const fixture = TestBed.createComponent(LaborTabComponent);
    fixture.componentInstance.onPatientChange({ id: 'p1' } as PatientResponse);
    fixture.detectChanges();

    const el = fixture.nativeElement as HTMLElement;
    expect(el.textContent).toContain('LABOR.DELIVERY_SUMMARY');
    expect(el.querySelector('[data-testid="labor-safety-header"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="patient-safety-blood-group"]')?.textContent).toContain(
      'O-',
    );
    expect(el.querySelector('[data-testid="patient-safety-allergies"]')?.textContent).toContain(
      'Pénicilline',
    );
    expect(getStoryboard).toHaveBeenCalledWith('p1', undefined);
  });

  it('QA D1068: the partograph lists the drugs and notes of each observation, and the risk notes', () => {
    useFrench();
    laborSpy.episodes.and.returnValue(
      of([{ ...episode('e1', 'ACTIVE'), riskNotes: 'Antécédent de césarienne' }]),
    );
    laborSpy.entries.and.returnValue(
      of([{ ...entry('pe1'), drugsGiven: 'Ocytocine 5 UI', notes: 'Poche des eaux rompue' }]),
    );
    const fixture = TestBed.createComponent(LaborTabComponent);
    fixture.componentInstance.onPatientChange({ id: 'p1' } as PatientResponse);
    fixture.detectChanges();

    const el = fixture.nativeElement as HTMLElement;
    const cell = el.querySelector('[data-testid="partograph-entry-notes"]')?.textContent ?? '';
    expect(cell).toContain('Ocytocine 5 UI');
    expect(cell).toContain('Poche des eaux rompue');
    expect(el.querySelector('[data-testid="labor-risk-notes"]')?.textContent).toContain(
      'Antécédent de césarienne',
    );
  });
  it('QA r127 A-15: a row with no vital sign shows one dash, a row with one shows its figures', () => {
    useFrench();
    laborSpy.episodes.and.returnValue(of([episode('e1', 'ACTIVE')]));
    laborSpy.entries.and.returnValue(
      of([
        {
          ...entry('pe1'),
          systolicBpMmHg: null,
          diastolicBpMmHg: null,
          pulseBpm: null,
          temperatureCelsius: null,
        },
        {
          ...entry('pe2'),
          systolicBpMmHg: 118,
          diastolicBpMmHg: 76,
          pulseBpm: null,
          temperatureCelsius: null,
        },
      ]),
    );
    const fixture = TestBed.createComponent(LaborTabComponent);
    fixture.componentInstance.onPatientChange({ id: 'p1' } as PatientResponse);
    fixture.detectChanges();

    const cells = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll(
        '[data-testid="partograph-entry-vitals"]',
      ),
    ).map((cell) => (cell.textContent ?? '').replace(/\s+/g, ' ').trim());
    expect(cells.length).toBe(2);
    expect(cells).toContain('—');
    expect(cells.some((cell) => cell.includes('118/76'))).toBeTrue();
    expect(cells.some((cell) => cell.includes('—/—'))).toBeFalse();
  });
  it('QA R105-05: two progress alerts read as one chip and two sentences, with no tooltip', () => {
    useFrench();
    laborSpy.episodes.and.returnValue(of([episode('e1', 'ACTIVE')]));
    laborSpy.entries.and.returnValue(
      of([
        entry('pe1', [
          {
            type: 'LABOR_PROGRESS',
            severity: 'CAUTION',
            code: 'labor-alert-line',
            message: 'Dilatation 5 cm : ligne d’alerte franchie',
            triggeredBy: 'cervicalDilationCm',
            createdAt: '2026-08-20T08:01:00',
          },
          {
            type: 'LABOR_PROGRESS',
            severity: 'URGENT',
            code: 'labor-action-line',
            message: 'Dilatation 5 cm : ligne d’action franchie',
            triggeredBy: 'cervicalDilationCm',
            createdAt: '2026-08-20T08:01:00',
          },
        ]),
      ]),
    );
    const fixture = TestBed.createComponent(LaborTabComponent);
    fixture.componentInstance.onPatientChange({ id: 'p1' } as PatientResponse);
    fixture.detectChanges();

    const cell = (fixture.nativeElement as HTMLElement).querySelector(
      '[data-testid="partograph-entry-alerts"]',
    )!;
    const chips = cell.querySelectorAll('[data-testid="partograph-alert-chip"]');
    expect(chips.length).toBe(1);
    expect(chips[0].classList).toContain('risk-high');
    const sentences = Array.from(
      cell.querySelectorAll('[data-testid="partograph-alert-sentence"]'),
      (p) => p.textContent?.trim(),
    );
    expect(sentences).toEqual([
      'Dilatation 5 cm : ligne d’action franchie',
      'Dilatation 5 cm : ligne d’alerte franchie',
    ]);
    expect(cell.querySelector('[title]')).toBeNull();
  });
});

describe('LaborTabComponent recent-delivery override (rendered, QA D1339 / D1340)', () => {
  let laborSpy: jasmine.SpyObj<LaborService>;
  let attached: HTMLElement | null = null;

  /** A zone-less UTC wall time `days` ago, as the API sends it. */
  function serverWallDaysAgo(days: number): string {
    return new Date(Date.now() - days * 24 * 60 * 60 * 1000).toISOString().slice(0, 19);
  }

  function delivered(id: string, daysAgo: number): LaborEpisodeResponse {
    return {
      ...episode(id, 'DELIVERED'),
      admittedAt: serverWallDaysAgo(daysAgo),
      deliveryRecorded: true,
    };
  }

  beforeEach(async () => {
    laborSpy = jasmine.createSpyObj('LaborService', [
      'startEpisode',
      'episodes',
      'addEntry',
      'entries',
      'recordDelivery',
      'delivery',
    ]);
    laborSpy.entries.and.returnValue(of([]));
    laborSpy.delivery.and.returnValue(throwError(() => ({ status: 404 })));
    const patientSpy = jasmine.createSpyObj('PatientService', ['search', 'lookup']);
    patientSpy.search.and.returnValue(of([]));
    patientSpy.lookup.and.returnValue(of([]));
    await TestBed.configureTestingModule({
      imports: [LaborTabComponent, TranslateTestingModule.forRoot()],
      providers: [
        // The hospital's write capabilities are open; these specs test the page's own rules.
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        { provide: LaborService, useValue: laborSpy },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error', 'info']),
        },
        { provide: PatientService, useValue: patientSpy },
      ],
    }).compileComponents();
  });

  afterEach(() => {
    attached?.remove();
    attached = null;
  });

  function render(episodes: LaborEpisodeResponse[]) {
    laborSpy.episodes.and.returnValue(of(episodes));
    const fixture = TestBed.createComponent(LaborTabComponent);
    attached = fixture.nativeElement as HTMLElement;
    document.body.appendChild(attached);
    fixture.componentInstance.onPatientChange({ id: 'p1' } as PatientResponse);
    fixture.detectChanges();
    return fixture;
  }

  function openStart(episodes: LaborEpisodeResponse[]) {
    const fixture = render(episodes);
    fixture.componentInstance.openStartForm();
    fixture.componentInstance.startForm.laborOnsetAt = nowLocalDatetime();
    fixture.detectChanges();
    return fixture;
  }

  it('after a birth in the last 20 weeks the override is starred, required and marked when blank', async () => {
    const fixture = openStart([delivered('e0', 1)]);
    await fixture.whenStable();
    fixture.detectChanges();
    const marked = expectEmptySubmitRefusal(fixture, {
      button: '[data-testid="labor-start-submit"]',
      sent: laborSpy.startEpisode,
    });
    expect(marked).toContain('labor-override');
  });

  it('with no recent birth the override is optional (negative control)', async () => {
    const fixture = openStart([delivered('e0', 200)]);
    await fixture.whenStable();
    fixture.detectChanges();
    const override = (fixture.nativeElement as HTMLElement).querySelector('#labor-override');
    expect(override?.hasAttribute('required')).toBeFalse();
    expect(fixture.componentInstance.startOverrideRequired()).toBeFalse();
  });

  it('the server naming the override under fieldErrors marks it with its reason', async () => {
    laborSpy.startEpisode.and.returnValue(
      throwError(() =>
        fieldErrorsResponse({ recentDeliveryOverrideReason: 'Motif requis après une naissance' }),
      ),
    );
    const fixture = openStart([]);
    await fixture.whenStable();
    fixture.componentInstance.submitStart();
    fixture.detectChanges();
    expect(laborSpy.startEpisode).toHaveBeenCalled();
    expectFieldsMarked(fixture, { 'labor-override': 'Motif requis après une naissance' });
  });

  it('the delivery form asks for the override when another birth is recent', async () => {
    const fixture = render([episode('e1', 'ACTIVE'), delivered('e0', 30)]);
    fixture.componentInstance.openDeliveryForm();
    fixture.componentInstance.deliveryForm.deliveryMode = 'SPONTANEOUS_VAGINAL';
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    const marked = expectEmptySubmitRefusal(fixture, {
      button: '[data-testid="labor-delivery-submit"]',
      sent: laborSpy.recordDelivery,
    });
    expect(marked).toContain('dl-override');
  });

  it('QA D1446: the server refusing the time marks the time field, as on the delivery form', async () => {
    laborSpy.addEntry.and.returnValue(
      throwError(() =>
        fieldErrorsResponse({ observationTime: 'Cette heure ne peut pas être dans le futur.' }),
      ),
    );
    const fixture = render([episode('e1', 'ACTIVE')]);
    fixture.componentInstance.entryFormOpen.set(true);
    fixture.componentInstance.entryForm = { fetalHeartRateBpm: 140 };
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.componentInstance.submitEntry();
    fixture.detectChanges();
    expectFieldsMarked(fixture, { 'pe-time': 'Cette heure ne peut pas être dans le futur.' });
  });

  it('QA D1424: 70/120 is refused on the diastolic and never sent; 120/70 and a pressure alone are', async () => {
    laborSpy.addEntry.and.returnValue(of({ alerts: [] }) as never);
    const fixture = render([episode('e1', 'ACTIVE')]);
    const cmp = fixture.componentInstance;
    cmp.entryFormOpen.set(true);
    cmp.entryForm = { systolicBpMmHg: 70, diastolicBpMmHg: 120 };
    fixture.detectChanges();
    await fixture.whenStable();
    cmp.submitEntry();
    fixture.detectChanges();
    expect(laborSpy.addEntry).not.toHaveBeenCalled();
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('#pe-dia')?.getAttribute('aria-invalid')).toBe('true');

    cmp.entryForm = { systolicBpMmHg: 120, diastolicBpMmHg: 70 };
    cmp.submitEntry();
    expect(laborSpy.addEntry).toHaveBeenCalledTimes(1);

    cmp.entryFormOpen.set(true);
    cmp.entryForm = { systolicBpMmHg: 170 };
    cmp.submitEntry();
    expect(laborSpy.addEntry).toHaveBeenCalledTimes(2);
  });

  it('QA D1424: the partograph vitals carry the bounds of every other vitals form', () => {
    for (const [field, limit] of [
      ['pulseBpm', VITAL_SIGN_LIMITS.heartRateBpm],
      ['systolicBpMmHg', VITAL_SIGN_LIMITS.systolicBpMmHg],
      ['diastolicBpMmHg', VITAL_SIGN_LIMITS.diastolicBpMmHg],
    ] as const) {
      const row = PARTOGRAPH_LIMITS.find((l) => l.field === field);
      expect(row?.min).withContext(field).toBe(limit.min);
      expect(row?.max).withContext(field).toBe(limit.max);
    }
  });

  it('QA D1340: the delivery card shows the birth time without seconds', () => {
    laborSpy.delivery.and.returnValue(
      of({
        id: 'd1',
        episodeId: 'e0',
        patientId: 'p1',
        deliveredByStaffName: null,
        birthDateTime: '2026-11-02T15:00:00',
        deliveryMode: 'SPONTANEOUS_VAGINAL',
        liveBirth: true,
        numberOfInfants: 1,
        infantSex: null,
        birthWeightGrams: null,
        gestationalAgeWeeksAtBirth: null,
        apgarOneMinute: null,
        apgarFiveMinute: null,
        placentaDeliveredAt: null,
        placentaComplete: null,
        uterotonicGiven: null,
        estimatedBloodLossMl: null,
        perinealTear: null,
        notes: null,
        alerts: [],
      }),
    );
    const fixture = render([delivered('e0', 200)]);
    const text = ((fixture.nativeElement as HTMLElement).textContent ?? '').replace(/\s+/g, ' ');
    // The time reads in the runner's locale ("15:00" in FR, "3:00 PM" in CI's EN).
    expect(text).toMatch(/2026, \d{1,2}:\d{2}/);
    expect(text).not.toMatch(/\d{1,2}:\d{2}:\d{2}/);
  });
});

describe('LaborTabComponent labour transfer (provisional rule, 2026-11-12)', () => {
  let laborSpy: jasmine.SpyObj<LaborService>;
  let hospitalSpy: jasmine.SpyObj<HospitalService>;
  let attached: HTMLElement | null = null;

  beforeEach(async () => {
    laborSpy = jasmine.createSpyObj('LaborService', [
      'startEpisode',
      'episodes',
      'addEntry',
      'entries',
      'recordDelivery',
      'delivery',
      'transfer',
      'arrivalWithoutHandover',
      'activeEpisodes',
    ]);
    laborSpy.activeEpisodes.and.returnValue(of([]));
    laborSpy.entries.and.returnValue(of([]));
    laborSpy.delivery.and.returnValue(throwError(() => ({ status: 404 })));
    hospitalSpy = jasmine.createSpyObj('HospitalService', ['directory']);
    hospitalSpy.directory.and.returnValue(
      of([
        { id: 'h1', name: 'Hôpital B', city: null },
        { id: 'hA', name: 'Hôpital A', city: null },
      ]),
    );
    const patientSpy = jasmine.createSpyObj('PatientService', ['search', 'lookup']);
    patientSpy.search.and.returnValue(of([]));
    patientSpy.lookup.and.returnValue(of([]));
    await TestBed.configureTestingModule({
      imports: [LaborTabComponent, TranslateTestingModule.forRoot()],
      providers: [
        // The hospital's write capabilities are open; these specs test the page's own rules.
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        { provide: LaborService, useValue: laborSpy },
        { provide: HospitalService, useValue: hospitalSpy },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj('ToastService', ['success', 'error', 'info']),
        },
        { provide: PatientService, useValue: patientSpy },
      ],
    }).compileComponents();
  });

  afterEach(() => {
    attached?.remove();
    attached = null;
  });

  function render(hospital: string, roles: string[], episodes: LaborEpisodeResponse[]) {
    const roleContext = TestBed.inject(RoleContextService);
    roleContext.setRoles(roles);
    roleContext.activeHospitalId = hospital;
    laborSpy.episodes.and.returnValue(of(episodes));
    const fixture = TestBed.createComponent(LaborTabComponent);
    attached = fixture.nativeElement as HTMLElement;
    document.body.appendChild(attached);
    fixture.componentInstance.onPatientChange({ id: 'p1' } as PatientResponse);
    fixture.detectChanges();
    return fixture;
  }

  function buttons(fixture: { nativeElement: unknown }): string[] {
    return Array.from((fixture.nativeElement as HTMLElement).querySelectorAll('button')).map(
      (b) => b.textContent ?? '',
    );
  }

  const atB = (): LaborEpisodeResponse => ({
    ...episode('eB', 'ACTIVE'),
    hospitalId: 'hB',
    hospitalName: 'Hôpital B',
  });

  it("offers 'Transférer' on the hospital's own active labour to a midwife, and sends the reason", async () => {
    laborSpy.transfer.and.returnValue(of({ ...episode('eA', 'ACTIVE'), hospitalId: 'hA' }));
    const fixture = render('h1', ['ROLE_MIDWIFE'], [episode('e1', 'ACTIVE')]);
    const cmp = fixture.componentInstance;
    expect(cmp.canTransfer()).toBeTrue();
    expect(buttons(fixture).some((t) => t.includes('LABOR.TRANSFER.ACTION'))).toBeTrue();

    cmp.openTransfer();
    fixture.detectChanges();
    // The hospital the requests are pinned to is not a destination.
    expect(cmp.destinations().map((h) => h.id)).toEqual(['hA']);
    cmp.transferForm = { destinationHospitalId: 'hA', reason: '  Bloc opératoire  ' };
    cmp.submitTransfer();
    expect(laborSpy.transfer).toHaveBeenCalledWith('p1', 'e1', {
      destinationHospitalId: 'hA',
      reason: 'Bloc opératoire',
    });
  });

  it('the transfer dialog refuses an empty submit on its marked fields, nothing sent', async () => {
    const fixture = render('h1', ['ROLE_DOCTOR'], [episode('e1', 'ACTIVE')]);
    fixture.componentInstance.openTransfer();
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    const marked = expectEmptySubmitRefusal(fixture, {
      button: '[data-testid="labor-transfer-submit"]',
      sent: laborSpy.transfer,
    });
    expect(marked).toEqual(jasmine.arrayContaining(['lt-destination', 'lt-reason']));
  });

  it('the server naming the destination marks it with its reason', async () => {
    laborSpy.transfer.and.returnValue(
      throwError(() =>
        fieldErrorsResponse({
          destinationHospitalId: 'Elle n’est pas inscrite dans cet hôpital.',
        }),
      ),
    );
    const fixture = render('h1', ['ROLE_MIDWIFE'], [episode('e1', 'ACTIVE')]);
    const cmp = fixture.componentInstance;
    cmp.openTransfer();
    cmp.transferForm = { destinationHospitalId: 'hA', reason: 'Bloc' };
    fixture.detectChanges();
    await fixture.whenStable();
    cmp.submitTransfer();
    fixture.detectChanges();
    expectFieldsMarked(fixture, {
      'lt-destination': 'Elle n’est pas inscrite dans cet hôpital.',
    });
  });

  it("a nurse is not offered 'Transférer' nor the arrival", () => {
    const own = render('h1', ['ROLE_NURSE'], [episode('e1', 'ACTIVE')]);
    expect(own.componentInstance.canTransfer()).toBeFalse();
    expect(buttons(own).some((t) => t.includes('LABOR.TRANSFER.ACTION'))).toBeFalse();
    own.destroy();
    attached?.remove();
    const foreign = render('hA', ['ROLE_NURSE'], [atB()]);
    expect(foreign.componentInstance.canRecordArrival()).toBeFalse();
    expect(buttons(foreign).some((t) => t.includes('LABOR.ARRIVAL.ACTION'))).toBeFalse();
  });

  it("offers 'Arrivée sans transmission' on another hospital's active labour, never 'Transférer'", () => {
    laborSpy.arrivalWithoutHandover.and.returnValue(
      of({ ...episode('eA', 'ACTIVE'), hospitalId: 'hA', transferredFromEpisodeId: 'eB' }),
    );
    const fixture = render('hA', ['ROLE_DOCTOR'], [atB()]);
    const cmp = fixture.componentInstance;
    expect(cmp.canRecordArrival()).toBeTrue();
    expect(cmp.canTransfer()).toBeFalse();
    const labels = buttons(fixture);
    expect(labels.some((t) => t.includes('LABOR.ARRIVAL.ACTION'))).toBeTrue();
    expect(labels.some((t) => t.includes('LABOR.TRANSFER.ACTION'))).toBeFalse();

    cmp.openArrival();
    cmp.arrivalReason = 'Arrivée par ses propres moyens';
    cmp.submitArrival();
    expect(laborSpy.arrivalWithoutHandover).toHaveBeenCalledWith('p1', 'eB', {
      reason: 'Arrivée par ses propres moyens',
    });
  });

  it('the arrival dialog refuses an empty reason on its field, nothing sent', async () => {
    const fixture = render('hA', ['ROLE_MIDWIFE'], [atB()]);
    fixture.componentInstance.openArrival();
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    const marked = expectEmptySubmitRefusal(fixture, {
      button: '[data-testid="labor-arrival-submit"]',
      sent: laborSpy.arrivalWithoutHandover,
    });
    expect(marked).toContain('la-reason');
  });

  it("after a transfer, A's episode names where it continues from and shows B's partograph read only", () => {
    laborSpy.entries.and.callFake((_patient: string, episodeId: string) =>
      of(episodeId === 'eB' ? [{ ...entry('peB'), episodeId: 'eB' }] : []),
    );
    const continued: LaborEpisodeResponse = {
      ...episode('eA', 'ACTIVE'),
      hospitalId: 'hA',
      admittedAt: '2026-08-20T09:00:00',
      transferredFromEpisodeId: 'eB',
      transferredFromHospitalName: 'Hôpital B',
      incomingTransferReason: 'Plateau technique',
      incomingTransferredAt: '2026-08-20T09:00:00',
    };
    const closed: LaborEpisodeResponse = {
      ...atB(),
      status: 'TRANSFERRED_OUT',
      transferHospitalName: 'Hôpital A',
    };
    const fixture = render('hA', ['ROLE_MIDWIFE'], [continued, closed]);
    const host = fixture.nativeElement as HTMLElement;
    expect(laborSpy.entries).toHaveBeenCalledWith('p1', 'eB');
    expect(fixture.componentInstance.previousEntries().length).toBe(1);
    expect(
      host.querySelector('[data-testid="incoming-transfer-time"]')?.textContent?.trim(),
    ).toBeTruthy();
    expect(host.querySelector('[data-testid="labor-continues"]')?.textContent).toContain(
      'Plateau technique',
    );
    expect(host.querySelector('[data-testid="labor-previous-partograph"]')).not.toBeNull();
    // A records on its own episode.
    expect(buttons(fixture).some((t) => t.includes('LABOR.NEW_ENTRY'))).toBeTrue();
  });

  it('B, once it no longer sees an active labour, shows where she went and why', () => {
    const fixture = render(
      'hB',
      ['ROLE_MIDWIFE'],
      [
        {
          ...atB(),
          status: 'TRANSFERRED_OUT',
          transferHospitalName: 'Hôpital A',
          transferReason: 'Bloc opératoire',
          transferredAt: '2026-08-20T09:00:00',
        },
      ],
    );
    const section = (fixture.nativeElement as HTMLElement).querySelector(
      '[data-testid="labor-transferred-out"]',
    );
    expect(section?.textContent).toContain('Bloc opératoire');
    expect(section?.textContent).toContain('LABOR.TRANSFER.CLOSED_TRANSFERRED');
  });

  it('Rex on #1134: only whoever may record the arrival is told about it', () => {
    const hint = (f: { nativeElement: unknown }) =>
      (f.nativeElement as HTMLElement).textContent ?? '';
    const nurse = render('hA', ['ROLE_NURSE'], [atB()]);
    expect(hint(nurse)).toContain('LABOR.FOREIGN.HINT');
    expect(hint(nurse)).not.toContain('LABOR.FOREIGN.HINT_ARRIVAL');
    nurse.destroy();
    attached?.remove();
    const midwife = render('hA', ['ROLE_MIDWIFE'], [atB()]);
    expect(hint(midwife)).toContain('LABOR.FOREIGN.HINT_ARRIVAL');
  });

  it('keeps both foreign episode hints applicable after local admission', () => {
    for (const { LABOR } of [en, fr, es]) {
      for (const hint of [LABOR.FOREIGN.HINT, LABOR.FOREIGN.HINT_ARRIVAL]) {
        expect(hint).not.toMatch(/admit her here|admettre ici|(?:ingresar|admitir)la aquí/i);
      }
    }
  });

  it('every new transfer text reads in French and Spanish', () => {
    const labor = (fr as unknown as { LABOR: Record<string, Record<string, string>> }).LABOR;
    const laborEs = (es as unknown as { LABOR: Record<string, Record<string, string>> }).LABOR;
    expect(labor['TRANSFER']['ACTION']).toBe('Transférer');
    expect(labor['ARRIVAL']['ACTION']).toBe('Arrivée sans transmission');
    expect(laborEs['ARRIVAL']['ACTION']).toBe('Llegada sin traspaso');
    expect(Object.keys(labor['TRANSFER']).sort()).toEqual(Object.keys(laborEs['TRANSFER']).sort());
  });
});

/* ── QA D1592: a recorded live birth registers each baby as a patient ── */
describe('LaborTabComponent newborns (QA D1592)', () => {
  let laborSpy: jasmine.SpyObj<LaborService>;
  let toastSpy: jasmine.SpyObj<ToastService>;

  const record = (newborns: DeliveryRecordResponse['newborns']): DeliveryRecordResponse => ({
    id: 'd1',
    episodeId: 'e1',
    patientId: 'p1',
    deliveredByStaffName: null,
    birthDateTime: '2026-11-12T03:40:00',
    deliveryMode: 'SPONTANEOUS_VAGINAL',
    liveBirth: true,
    numberOfInfants: newborns?.length ?? 0,
    infantSex: 'FEMALE',
    birthWeightGrams: 3150,
    gestationalAgeWeeksAtBirth: 39,
    apgarOneMinute: 8,
    apgarFiveMinute: 9,
    placentaDeliveredAt: null,
    placentaComplete: null,
    uterotonicGiven: null,
    estimatedBloodLossMl: null,
    perinealTear: null,
    notes: null,
    alerts: [],
    newborns,
  });

  beforeEach(async () => {
    laborSpy = jasmine.createSpyObj('LaborService', [
      'startEpisode',
      'episodes',
      'addEntry',
      'entries',
      'recordDelivery',
      'delivery',
    ]);
    laborSpy.entries.and.returnValue(of([]));
    toastSpy = jasmine.createSpyObj('ToastService', ['success', 'error', 'info']);
    const patientSpy = jasmine.createSpyObj('PatientService', ['search', 'lookup']);
    patientSpy.search.and.returnValue(of([]));
    patientSpy.lookup.and.returnValue(of([]));
    await TestBed.configureTestingModule({
      imports: [LaborTabComponent, TranslateTestingModule.forRoot()],
      providers: [
        // The hospital's write capabilities are open; these specs test the page's own rules.
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        provideRouter([]),
        { provide: LaborService, useValue: laborSpy },
        { provide: ToastService, useValue: toastSpy },
        { provide: PatientService, useValue: patientSpy },
      ],
    }).compileComponents();
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', fr);
    translate.use('fr');
  });

  it('the delivery summary lists each baby with its MRN and a link to its chart', () => {
    laborSpy.episodes.and.returnValue(
      of([{ ...episode('e1', 'DELIVERED'), deliveryRecorded: true }]),
    );
    laborSpy.delivery.and.returnValue(
      of(
        record([
          {
            patientId: 'b1',
            displayName: 'Bébé 1 Traore',
            mrn: 'MRN-001',
            birthOrder: 1,
            needsReview: false,
          },
          {
            patientId: 'b2',
            displayName: 'Bébé 2 Traore',
            mrn: 'MRN-002',
            birthOrder: 2,
            needsReview: true,
            reviewReason: 'LIVE_BIRTH_COUNT_LOWERED',
          },
        ]),
      ),
    );
    const fixture = TestBed.createComponent(LaborTabComponent);
    fixture.componentInstance.onPatientChange({ id: 'p1' } as PatientResponse);
    fixture.detectChanges();

    const el = fixture.nativeElement as HTMLElement;
    const links = Array.from(
      el.querySelectorAll<HTMLAnchorElement>('[data-testid="delivery-newborn-link"]'),
    );
    expect(links.map((a) => a.textContent?.trim())).toEqual(['Bébé 1 Traore', 'Bébé 2 Traore']);
    expect(links[0].getAttribute('href')).toBe('/patients/b1');
    const text = (el.querySelector('[data-testid="delivery-newborns"]')?.textContent ?? '').replace(
      /\s+/g,
      ' ',
    );
    expect(text).toContain('N° de dossier MRN-001');
    expect(text).toContain('À vérifier : moins de naissances vivantes sont désormais enregistrées');
    expect(text).toContain('Le nom est provisoire');
  });

  it('a stillbirth shows no newborn list', () => {
    laborSpy.episodes.and.returnValue(
      of([{ ...episode('e1', 'DELIVERED'), deliveryRecorded: true }]),
    );
    laborSpy.delivery.and.returnValue(of({ ...record([]), liveBirth: false }));
    const fixture = TestBed.createComponent(LaborTabComponent);
    fixture.componentInstance.onPatientChange({ id: 'p1' } as PatientResponse);
    fixture.detectChanges();

    expect(
      (fixture.nativeElement as HTMLElement).querySelector('[data-testid="delivery-newborns"]'),
    ).toBeNull();
  });

  it('QA D1714: each baby has its own outcome, so mixed twins are sent per baby', () => {
    const fixture = TestBed.createComponent(LaborTabComponent);
    const component = fixture.componentInstance;
    component.deliveryForm = { numberOfInfants: 2 };
    component.setBabyOutcome(2, 'STILLBORN');

    expect(component.babyOrders()).toEqual([1, 2]);
    expect(component.deliveryBabies()).toEqual([
      { birthOrder: 1, outcome: 'LIVE' },
      { birthOrder: 2, outcome: 'STILLBORN' },
    ]);
    component.deliveryForm = { numberOfInfants: 1 };
    expect(component.deliveryBabies()).toEqual([{ birthOrder: 1, outcome: 'LIVE' }]);
  });

  it('QA D1803: each baby outcome select has a full row of its own, so its label is never cut', () => {
    const fixture = TestBed.createComponent(LaborTabComponent);
    const component = fixture.componentInstance;
    component.patient.set({ id: 'p1' } as PatientResponse);
    component.episodes.set([episode('e1', 'ACTIVE')]);
    fixture.detectChanges();
    component.openDeliveryForm();
    component.deliveryForm.numberOfInfants = 2;
    fixture.detectChanges();
    const page = fixture.nativeElement as HTMLElement;

    const fields = Array.from(page.querySelectorAll('.baby-outcome-field')) as HTMLElement[];
    expect(fields.length).toBe(2);
    fields.forEach((field) => {
      expect(getComputedStyle(field).gridColumnStart).toBe('1');
      expect(getComputedStyle(field).gridColumnEnd).toBe('-1');
      const select = field.querySelector('select') as HTMLSelectElement;
      expect(select.getBoundingClientRect().width).toBeGreaterThanOrEqual(
        field.getBoundingClientRect().width - 1,
      );
    });
  });

  it('QA D1714: the delivery summary shows each baby and the fetal-death event', () => {
    laborSpy.episodes.and.returnValue(
      of([{ ...episode('e1', 'DELIVERED'), deliveryRecorded: true }]),
    );
    laborSpy.delivery.and.returnValue(
      of({
        ...record([]),
        numberOfInfants: 2,
        babies: [
          { birthOrder: 1, outcome: 'LIVE' },
          { birthOrder: 2, outcome: 'STILLBORN', fetalDeathEventId: 'fd1' },
        ],
      }),
    );
    const fixture = TestBed.createComponent(LaborTabComponent);
    fixture.componentInstance.onPatientChange({ id: 'p1' } as PatientResponse);
    fixture.detectChanges();
    const page = fixture.nativeElement as HTMLElement;

    const outcomes = (
      page.querySelector('[data-testid="delivery-baby-outcomes"]')?.textContent ?? ''
    ).replace(/\s+/g, ' ');
    expect(outcomes).toContain('Bébé 1 : Né(e) vivant(e)');
    expect(outcomes).toContain('Bébé 2 : Mort-né(e) (sans signe de vie)');
    expect(page.querySelector('[data-testid="delivery-fetal-death-event"]')).not.toBeNull();
  });
  it('review of #1674: a birth day without its time is refused, by the Save button and by submitDelivery, so the server never records the birth at « now »', async () => {
    laborSpy.episodes.and.returnValue(of([episode('e1', 'ACTIVE')]));
    const fixture = TestBed.createComponent(LaborTabComponent);
    const cmp = fixture.componentInstance;
    cmp.onPatientChange({ id: 'p1' } as PatientResponse);
    fixture.detectChanges();
    cmp.openDeliveryForm();
    cmp.deliveryForm.deliveryMode = 'SPONTANEOUS_VAGINAL';
    const settle = async (): Promise<void> => {
      for (let i = 0; i < 4; i++) {
        fixture.detectChanges();
        await fixture.whenStable();
      }
    };
    await settle();
    const el = fixture.nativeElement as HTMLElement;
    const day = el.querySelector<HTMLInputElement>('#dl-time')!;
    const time = el.querySelector<HTMLInputElement>('#dl-time-time')!;
    day.value = '14/12/2026';
    day.dispatchEvent(new Event('input'));
    await settle();
    expect(cmp.deliveryForm.birthDateTime ?? '').toBe('');

    el.querySelector<HTMLButtonElement>('[data-testid="labor-delivery-submit"]')!.click();
    expect(laborSpy.recordDelivery).not.toHaveBeenCalled();
    expect(document.activeElement).toBe(time);
    // Round 2: the empty time says what is missing, and a screen reader is told.
    await settle();
    expect(time.getAttribute('aria-invalid')).toBe('true');
    const said = () =>
      document.getElementById(time.getAttribute('aria-describedby') ?? '')?.textContent ?? null;
    expect(said()).toBe(TestBed.inject(TranslateService).instant('TIME_FIELD.MISSING'));

    cmp.submitDelivery();
    expect(laborSpy.recordDelivery).not.toHaveBeenCalled();

    // The message goes once the pair is completed.
    time.value = '09:30';
    time.dispatchEvent(new Event('input'));
    await settle();
    expect(time.getAttribute('aria-invalid')).toBeNull();
    expect(said()).toBeNull();
  });
});

describe('LaborTabComponent: the stay left open by a labour transfer (re-test of R117-I-01, F2)', () => {
  let laborSpy: jasmine.SpyObj<LaborService>;
  let admissionSpy: jasmine.SpyObj<AdmissionService>;
  let toastSpy: jasmine.SpyObj<ToastService>;
  let patientSpy: jasmine.SpyObj<PatientService>;
  let attached: HTMLElement | null = null;

  const left: StayLeftInLabour = {
    admissionId: 'a1',
    patientId: 'p1',
    destinationHospitalName: 'Hôpital B',
    leftAt: '2026-08-20T09:00:00',
    handedOver: true,
    bedHeld: false,
  };
  const transferredOut = (): LaborEpisodeResponse => ({
    ...episode('e1', 'TRANSFERRED_OUT'),
    transferHospitalName: 'Hôpital B',
    transferredAt: '2026-08-20T09:00:00',
  });
  const activeAtB = (): LaborEpisodeResponse => ({
    ...episode('eB', 'ACTIVE'),
    hospitalId: 'hB',
    hospitalName: 'Hôpital B',
    transferredFromEpisodeId: 'e1',
  });

  beforeEach(async () => {
    laborSpy = jasmine.createSpyObj('LaborService', [
      'episodes',
      'entries',
      'delivery',
      'transfer',
      'arrivalWithoutHandover',
      'startEpisode',
      'addEntry',
      'recordDelivery',
      'activeEpisodes',
    ]);
    laborSpy.activeEpisodes.and.returnValue(of([]));
    laborSpy.entries.and.returnValue(of([]));
    laborSpy.delivery.and.returnValue(throwError(() => ({ status: 404 })));
    admissionSpy = jasmine.createSpyObj('AdmissionService', [
      'leftInLabour',
      'getCurrentByPatient',
    ]);
    admissionSpy.getCurrentByPatient.and.returnValue(of(null));
    toastSpy = jasmine.createSpyObj('ToastService', ['success', 'error', 'info', 'warning']);
    const hospitalSpy = jasmine.createSpyObj('HospitalService', ['directory']);
    hospitalSpy.directory.and.returnValue(of([{ id: 'hB', name: 'Hôpital B', city: null }]));
    patientSpy = jasmine.createSpyObj('PatientService', ['search', 'lookup', 'getById']);
    patientSpy.search.and.returnValue(of([]));
    patientSpy.lookup.and.returnValue(of([]));
    await TestBed.configureTestingModule({
      imports: [LaborTabComponent, TranslateTestingModule.forRoot()],
      providers: [
        provideRouter([]),
        {
          provide: ActingCapabilitiesService,
          useValue: { canWrite: () => true, refresh: () => undefined },
        },
        { provide: LaborService, useValue: laborSpy },
        { provide: AdmissionService, useValue: admissionSpy },
        { provide: HospitalService, useValue: hospitalSpy },
        { provide: ToastService, useValue: toastSpy },
        { provide: PatientService, useValue: patientSpy },
      ],
    }).compileComponents();
  });

  afterEach(() => {
    attached?.remove();
    attached = null;
  });

  function render(episodes: LaborEpisodeResponse[]) {
    const roleContext = TestBed.inject(RoleContextService);
    roleContext.setRoles(['ROLE_MIDWIFE']);
    roleContext.activeHospitalId = 'h1';
    laborSpy.episodes.and.returnValue(of(episodes));
    const fixture = TestBed.createComponent(LaborTabComponent);
    attached = fixture.nativeElement as HTMLElement;
    document.body.appendChild(attached);
    fixture.componentInstance.onPatientChange({ id: 'p1' } as PatientResponse);
    fixture.detectChanges();
    return fixture;
  }
  const shown = (testId: string): HTMLElement | null =>
    attached!.querySelector(`[data-testid="${testId}"]`);

  it('says the stay here is still open while her labour goes on at the receiving hospital, with where to close it', () => {
    admissionSpy.leftInLabour.and.returnValue(of([left]));
    render([activeAtB(), transferredOut()]);

    expect(admissionSpy.leftInLabour).toHaveBeenCalledOnceWith('p1');
    // The case the re-test met: an episode is active (the other hospital's), so the old sentence had no place.
    expect(shown('labor-transferred-out')).toBeNull();
    const banner = shown('labor-stay-still-open')!;
    expect(banner.textContent).toContain('LABOR.TRANSFER.STAY_OPEN_TITLE');
    expect(banner.textContent).toContain('LABOR.TRANSFER.STAY_OPEN_TRANSFERRED');
    // Review of #1800: admitted without a bed, so no bed is spoken of.
    expect(shown('labor-stay-still-open-action')!.textContent!.trim()).toBe(
      'LABOR.TRANSFER.STAY_OPEN_ACTION',
    );
    expect(shown('labor-stay-still-open-link')!.getAttribute('href')).toBe('/admissions');
  });

  it('review of #1800: the bed is named only when the stay holds one', () => {
    admissionSpy.leftInLabour.and.returnValue(of([{ ...left, bedHeld: true }]));
    render([activeAtB(), transferredOut()]);
    expect(shown('labor-stay-still-open-action')!.textContent!.trim()).toBe(
      'LABOR.TRANSFER.STAY_OPEN_ACTION_BED',
    );
  });

  it('an arrival without a handover is worded as such', () => {
    admissionSpy.leftInLabour.and.returnValue(of([{ ...left, handedOver: false }]));
    render([activeAtB(), { ...transferredOut(), status: 'LEFT_WITHOUT_HANDOVER' }]);
    expect(shown('labor-stay-still-open')!.textContent).toContain('LABOR.TRANSFER.STAY_OPEN_LEFT');
  });

  it('says nothing of a stay when none is open here, and keeps the conditional sentence only while that is not known', () => {
    admissionSpy.leftInLabour.and.returnValue(of([]));
    render([transferredOut()]);
    expect(shown('labor-transferred-out')).not.toBeNull();
    expect(shown('labor-stay-still-open')).toBeNull();
    expect(shown('labor-stay-maybe-open')).toBeNull();

    attached?.remove();
    admissionSpy.leftInLabour.and.returnValue(throwError(() => ({ status: 500 })));
    render([transferredOut()]);
    expect(shown('labor-stay-still-open')).toBeNull();
    expect(shown('labor-stay-maybe-open')!.textContent).toContain('LABOR.TRANSFER.STAY_TO_CLOSE');
  });

  it('review of #1800: an arrival without handover brings her back, and the notice of her earlier departure goes', () => {
    // A → B, with A's stay open: A is told. She then arrives back at A without a handover from B.
    admissionSpy.leftInLabour.and.returnValue(of([left]));
    laborSpy.arrivalWithoutHandover.and.returnValue(of({ ...episode('eA2', 'ACTIVE') }));
    const fixture = render([activeAtB(), transferredOut()]);
    expect(shown('labor-stay-still-open')).not.toBeNull();

    admissionSpy.leftInLabour.and.returnValue(of([]));
    laborSpy.episodes.and.returnValue(
      of([
        { ...episode('eA2', 'ACTIVE'), transferredFromEpisodeId: 'eB' },
        { ...activeAtB(), status: 'LEFT_WITHOUT_HANDOVER' },
        transferredOut(),
      ]),
    );
    const cmp = fixture.componentInstance;
    cmp.arrivalReason = 'Revenue par ses propres moyens';
    cmp.submitArrival();
    fixture.detectChanges();

    expect(laborSpy.arrivalWithoutHandover).toHaveBeenCalled();
    expect(admissionSpy.leftInLabour).toHaveBeenCalledTimes(2);
    expect(shown('labor-stay-still-open')).toBeNull();
  });

  it('review of #1800: a labour started here re-reads the notice', () => {
    admissionSpy.leftInLabour.and.returnValue(of([]));
    laborSpy.startEpisode.and.returnValue(of(episode('e9', 'ACTIVE')));
    const fixture = render([]);
    const cmp = fixture.componentInstance;
    cmp.startForm = { laborOnsetAt: '2026-08-20T06:00' };
    cmp.submitStart();
    fixture.detectChanges();

    expect(laborSpy.startEpisode).toHaveBeenCalled();
    expect(admissionSpy.leftInLabour).toHaveBeenCalledTimes(2);
  });

  it('review of #1800: a late answer to an older read never overwrites a newer one', () => {
    const older = new Subject<StayLeftInLabour[]>();
    const newer = new Subject<StayLeftInLabour[]>();
    admissionSpy.leftInLabour.and.returnValues(older, newer);
    laborSpy.arrivalWithoutHandover.and.returnValue(of({ ...episode('eA2', 'ACTIVE') }));
    const fixture = render([activeAtB(), transferredOut()]);
    const cmp = fixture.componentInstance;
    cmp.arrivalReason = 'Revenue par ses propres moyens';
    cmp.submitArrival();

    // The read after the arrival answers first: she is back, nothing to close.
    newer.next([]);
    // The read made when the record opened answers late, with the departure that stood then.
    older.next([left]);
    fixture.detectChanges();

    expect(cmp.stayLeftOpen()).toBeNull();
    expect(shown('labor-stay-still-open')).toBeNull();
  });

  // Review of #1800 (Medium): the save's callback asked again for the patient it was for, which took the
  // request counter from the read made for the patient now on screen; that read's answer was then dropped.
  for (const save of ['transfer', 'arrival', 'labour start'] as const) {
    it(`a ${save} saved for patient A that ends after the clinician opened patient B leaves B's notice, and B's record, alone`, () => {
      const saved = new Subject<LaborEpisodeResponse>();
      laborSpy.transfer.and.returnValue(saved);
      laborSpy.arrivalWithoutHandover.and.returnValue(saved);
      laborSpy.startEpisode.and.returnValue(saved);
      const forA = new Subject<StayLeftInLabour[]>();
      const forB = new Subject<StayLeftInLabour[]>();
      admissionSpy.leftInLabour.and.callFake((patientId?: string) =>
        patientId === 'p2' ? forB : forA,
      );
      const fixture = render(
        save === 'labour start'
          ? []
          : save === 'arrival'
            ? [activeAtB()]
            : [episode('e1', 'ACTIVE')],
      );
      const cmp = fixture.componentInstance;
      forA.next([]);
      if (save === 'transfer') {
        cmp.transferForm = { destinationHospitalId: 'hB', reason: 'Bloc opératoire' };
        cmp.submitTransfer();
      } else if (save === 'arrival') {
        cmp.arrivalReason = 'Venue par ses propres moyens';
        cmp.submitArrival();
      } else {
        cmp.startForm = { laborOnsetAt: '2026-08-20T06:00' };
        cmp.submitStart();
      }
      const sent = {
        transfer: laborSpy.transfer,
        arrival: laborSpy.arrivalWithoutHandover,
        'labour start': laborSpy.startEpisode,
      }[save];
      expect(sent).toHaveBeenCalledTimes(1);

      // The clinician opens patient B while A's save is still on its way: B's own record and read.
      const episodesOfB = [
        { ...activeAtB(), id: 'eB2', patientId: 'p2' },
        { ...transferredOut(), id: 'e2', patientId: 'p2' },
      ];
      laborSpy.episodes.and.returnValue(of(episodesOfB));
      cmp.onPatientChange({ id: 'p2' } as PatientResponse);
      const readsBefore = admissionSpy.leftInLabour.calls.count();
      const episodeReadsBefore = laborSpy.episodes.calls.count();

      // A's save ends now. A's episodes, were they read again, would be these.
      laborSpy.episodes.and.returnValue(of([episode('eA-after', 'ACTIVE')]));
      saved.next(episode('eA-after', 'ACTIVE'));
      saved.complete();
      // B's read, asked for when B opened, answers: her stay here is still open.
      forB.next([{ ...left, admissionId: 'a2', patientId: 'p2' }]);
      fixture.detectChanges();

      expect(cmp.stayLeftOpen()?.admissionId).toBe('a2');
      expect(shown('labor-stay-still-open')).not.toBeNull();
      // Nothing was asked for A once B was on screen, and A's episodes are not shown under B.
      expect(admissionSpy.leftInLabour.calls.count()).toBe(readsBefore);
      expect(laborSpy.episodes.calls.count()).toBe(episodeReadsBefore);
      expect(cmp.episodes().map((e) => e.id)).toEqual(['eB2', 'e2']);
      expect(cmp.saving()).toBeFalse();
    });
  }

  it('a record read for patient A that answers after the clinician opened patient B is not shown under B', () => {
    const episodesOfA = new Subject<LaborEpisodeResponse[]>();
    admissionSpy.leftInLabour.and.returnValue(of([]));
    const fixture = render([]);
    const cmp = fixture.componentInstance;
    laborSpy.episodes.and.returnValue(episodesOfA);
    cmp.onPatientChange({ id: 'pA' } as PatientResponse);
    laborSpy.episodes.and.returnValue(of([{ ...episode('eB2', 'ACTIVE'), patientId: 'p2' }]));
    cmp.onPatientChange({ id: 'p2' } as PatientResponse);

    episodesOfA.next([episode('eA', 'ACTIVE')]);
    fixture.detectChanges();

    expect(cmp.episodes().map((e) => e.id)).toEqual(['eB2']);
  });

  // Review of #1802: a save or a read for patient A never touches what the clinician sees or types for B.
  const urgent = {
    type: 'FETAL_HEART_RATE',
    severity: 'URGENT',
    code: 'labor-fetal-bradycardia',
    message: 'ALERT OF PATIENT A',
    triggeredBy: 'fetalHeartRateBpm',
    createdAt: '2026-08-20T08:00:00',
  };
  const savePaths: {
    name: string;
    spy: 'startEpisode' | 'addEntry' | 'recordDelivery' | 'transfer' | 'arrivalWithoutHandover';
    episodes: () => LaborEpisodeResponse[];
    send: (cmp: LaborTabComponent) => void;
    answer: () => unknown;
    /** True when the answer asks something of the clinician now (an urgent alert, a pending newborn). */
    actionNeeded?: boolean;
  }[] = [
    {
      name: 'labour start',
      spy: 'startEpisode',
      episodes: () => [],
      send: (cmp) => {
        cmp.openStartForm();
        cmp.startForm = { laborOnsetAt: '2026-08-20T06:00' };
        cmp.submitStart();
      },
      answer: () => episode('eA-after', 'ACTIVE'),
    },
    {
      name: 'partograph entry',
      spy: 'addEntry',
      episodes: () => [episode('e1', 'ACTIVE')],
      send: (cmp) => {
        cmp.openEntryForm();
        cmp.entryForm = { fetalHeartRateBpm: 90, notes: 'OBSERVATION OF PATIENT A' };
        cmp.submitEntry();
      },
      answer: () => ({ id: 'peA', alerts: [urgent] }),
      actionNeeded: true,
    },
    {
      name: 'partograph entry with a caution only',
      spy: 'addEntry',
      episodes: () => [episode('e1', 'ACTIVE')],
      send: (cmp) => {
        cmp.openEntryForm();
        cmp.entryForm = { fetalHeartRateBpm: 150, notes: 'OBSERVATION OF PATIENT A' };
        cmp.submitEntry();
      },
      answer: () => ({ id: 'peA', alerts: [{ ...urgent, severity: 'CAUTION' }] }),
    },
    {
      name: 'delivery',
      spy: 'recordDelivery',
      episodes: () => [episode('e1', 'ACTIVE')],
      send: (cmp) => {
        cmp.openDeliveryForm();
        cmp.deliveryForm.deliveryMode = 'SPONTANEOUS_VAGINAL';
        cmp.submitDelivery();
      },
      answer: () => ({
        id: 'dA',
        newbornRegistrationPending: true,
        newborns: [{ patientId: 'n1', displayName: 'NEWBORN OF PATIENT A', mrn: 'MRN-A' }],
        alerts: [],
      }),
      actionNeeded: true,
    },
    {
      name: 'delivery with an urgent alert',
      spy: 'recordDelivery',
      episodes: () => [episode('e1', 'ACTIVE')],
      send: (cmp) => {
        cmp.openDeliveryForm();
        cmp.deliveryForm.deliveryMode = 'SPONTANEOUS_VAGINAL';
        cmp.submitDelivery();
      },
      answer: () => ({
        id: 'dA',
        newborns: [{ patientId: 'n1', displayName: 'NEWBORN OF PATIENT A', mrn: 'MRN-A' }],
        alerts: [urgent],
      }),
      actionNeeded: true,
    },
    {
      name: 'transfer',
      spy: 'transfer',
      episodes: () => [episode('e1', 'ACTIVE')],
      send: (cmp) => {
        cmp.openTransfer();
        cmp.transferForm = { destinationHospitalId: 'hB', reason: 'REASON OF PATIENT A' };
        cmp.submitTransfer();
      },
      answer: () => episode('eA-after', 'ACTIVE'),
    },
    {
      name: 'arrival without handover',
      spy: 'arrivalWithoutHandover',
      episodes: () => [activeAtB()],
      send: (cmp) => {
        cmp.openArrival();
        cmp.arrivalReason = 'REASON OF PATIENT A';
        cmp.submitArrival();
      },
      answer: () => episode('eA-after', 'ACTIVE'),
    },
  ];
  const refusalOfA = {
    status: 400,
    error: {
      error: 'Validation Failed',
      message: 'REFUSAL OF PATIENT A',
      fieldErrors: {
        notes: 'REFUSAL OF PATIENT A',
        reason: 'REFUSAL OF PATIENT A',
        laborOnsetAt: 'REFUSAL OF PATIENT A',
        birthDateTime: 'REFUSAL OF PATIENT A',
        fetalHeartRateBpm: 'REFUSAL OF PATIENT A',
      },
    },
  };

  for (const path of savePaths) {
    for (const outcome of ['saved', 'failed'] as const) {
      it(`review of #1802: a ${path.name} for patient A that ends (${outcome}) after patient B was opened touches nothing of B and names nothing of A`, () => {
        const pending = new Subject<never>();
        laborSpy[path.spy].and.returnValue(pending as never);
        admissionSpy.leftInLabour.and.returnValue(of([]));
        const fixture = render(path.episodes());
        const cmp = fixture.componentInstance;
        path.send(cmp);
        expect(laborSpy[path.spy]).toHaveBeenCalledTimes(1);
        expect(cmp.saving()).toBeTrue();

        // Patient B is opened while A's save is on its way: nothing of A's forms is left for her.
        const episodesOfB = [{ ...episode('eB1', 'ACTIVE'), patientId: 'p2' }];
        laborSpy.episodes.and.returnValue(of(episodesOfB));
        cmp.onPatientChange({ id: 'p2' } as PatientResponse);
        expect(cmp.saving()).toBeFalse();
        expect(cmp.entryForm).toEqual({});
        expect(cmp.startForm).toEqual({});
        expect(cmp.transferForm).toEqual({});
        expect(cmp.arrivalReason).toBe('');
        expect(cmp.deliveryForm).toEqual({ numberOfInfants: 1 });
        expect([
          cmp.entryFormOpen(),
          cmp.startFormOpen(),
          cmp.deliveryFormOpen(),
          cmp.transferOpen(),
          cmp.arrivalOpen(),
        ]).toEqual([false, false, false, false, false]);

        // The clinician types for B, and sends B's own entry, still on its way when A's save ends.
        cmp.openEntryForm();
        cmp.entryForm = { fetalHeartRateBpm: 140, notes: 'draft of B' };
        cmp.openTransfer();
        cmp.transferForm = { destinationHospitalId: 'hB', reason: 'draft of B' };
        cmp.openDeliveryForm();
        cmp.deliveryForm = { numberOfInfants: 2 };
        fixture.detectChanges();
        laborSpy.addEntry.and.returnValue(new Subject<never>() as never);
        cmp.submitEntry();
        expect(cmp.saving()).toBeTrue();
        const readsBefore = laborSpy.episodes.calls.count();
        toastSpy.success.calls.reset();
        toastSpy.error.calls.reset();
        toastSpy.info.calls.reset();
        toastSpy.warning.calls.reset();

        if (outcome === 'saved') {
          pending.next(path.answer() as never);
          pending.complete();
        } else {
          pending.error(refusalOfA);
        }
        fixture.detectChanges();

        // One sentence, with nothing of A in it: no alert, no newborn, no refusal text.
        const said = [
          ...toastSpy.success.calls.allArgs(),
          ...toastSpy.error.calls.allArgs(),
          ...toastSpy.info.calls.allArgs(),
          ...toastSpy.warning.calls.allArgs(),
        ].flat();
        // An answer that asks for something now (an urgent alert, a newborn whose registration is pending)
        // is a warning to open that record again, never the same notice as an uneventful save.
        const level =
          outcome === 'failed'
            ? toastSpy.error
            : path.actionNeeded
              ? toastSpy.warning
              : toastSpy.info;
        const sentence =
          outcome === 'failed'
            ? 'MATERNITY.LATE_SAVE_FAILED'
            : path.actionNeeded
              ? 'MATERNITY.LATE_SAVE_ACTION_NEEDED'
              : 'MATERNITY.LATE_SAVE_DONE';
        expect(said).toEqual([sentence]);
        expect(level).toHaveBeenCalledOnceWith(sentence);
        // B's drafts, forms, record and her own save in flight are as they were.
        expect(cmp.entryForm).toEqual({ fetalHeartRateBpm: 140, notes: 'draft of B' });
        expect(cmp.transferForm).toEqual({ destinationHospitalId: 'hB', reason: 'draft of B' });
        expect(cmp.deliveryForm).toEqual({ numberOfInfants: 2 });
        expect([cmp.entryFormOpen(), cmp.transferOpen(), cmp.deliveryFormOpen()]).toEqual([
          true,
          true,
          true,
        ]);
        expect(cmp.saving()).toBeTrue();
        expect(cmp.episodes().map((e) => e.id)).toEqual(['eB1']);
        expect(laborSpy.episodes.calls.count()).toBe(readsBefore);
        // No field of B's forms carries A's refusal.
        expect(attached!.querySelectorAll('[aria-invalid="true"]').length).toBe(0);
        expect(attached!.textContent).not.toContain('OF PATIENT A');
      });
    }
  }

  it('review of #1802: the same patient opened again while her save was on its way keeps her new draft, and her record is read again', () => {
    const pending = new Subject<never>();
    laborSpy.addEntry.and.returnValue(pending as never);
    admissionSpy.leftInLabour.and.returnValue(of([]));
    const fixture = render([episode('e1', 'ACTIVE')]);
    const cmp = fixture.componentInstance;
    cmp.entryForm = { fetalHeartRateBpm: 90 };
    cmp.submitEntry();
    cmp.onPatientChange({ id: 'p2' } as PatientResponse);
    cmp.onPatientChange({ id: 'p1' } as PatientResponse);
    cmp.openEntryForm();
    cmp.entryForm = { notes: 'typed after coming back' };
    const readsBefore = laborSpy.episodes.calls.count();

    pending.next({ id: 'peA', alerts: [urgent] } as never);

    expect(cmp.entryForm).toEqual({ notes: 'typed after coming back' });
    expect(cmp.entryFormOpen()).toBeTrue();
    expect(toastSpy.error).not.toHaveBeenCalled();
    expect(toastSpy.info).not.toHaveBeenCalled();
    expect(toastSpy.warning).toHaveBeenCalledOnceWith('MATERNITY.LATE_SAVE_ACTION_NEEDED');
    expect(laborSpy.episodes.calls.count()).toBe(readsBefore + 1);
  });

  for (const outcome of ['saved', 'failed'] as const) {
    it(`review of #1802: a delivery that ends (${outcome}) after the tab was left names no newborn, alert or refusal on the next screen`, () => {
      const pending = new Subject<never>();
      laborSpy.recordDelivery.and.returnValue(pending as never);
      admissionSpy.leftInLabour.and.returnValue(of([]));
      const fixture = render([episode('e1', 'ACTIVE')]);
      const cmp = fixture.componentInstance;
      cmp.openDeliveryForm();
      cmp.deliveryForm.deliveryMode = 'SPONTANEOUS_VAGINAL';
      cmp.submitDelivery();
      expect(laborSpy.recordDelivery).toHaveBeenCalledTimes(1);
      const readsBefore = laborSpy.episodes.calls.count();
      toastSpy.success.calls.reset();
      toastSpy.error.calls.reset();

      fixture.destroy();
      if (outcome === 'saved') {
        pending.next({
          id: 'dA',
          newbornRegistrationPending: true,
          newborns: [{ patientId: 'n1', displayName: 'NEWBORN OF PATIENT A', mrn: 'MRN-A' }],
          alerts: [urgent],
        } as never);
      } else {
        pending.error(refusalOfA);
      }

      const said = [
        ...toastSpy.success.calls.allArgs(),
        ...toastSpy.error.calls.allArgs(),
        ...toastSpy.info.calls.allArgs(),
        ...toastSpy.warning.calls.allArgs(),
      ].flat();
      expect(said).toEqual([
        outcome === 'saved' ? 'MATERNITY.LATE_SAVE_ACTION_NEEDED' : 'MATERNITY.LATE_SAVE_FAILED',
      ]);
      // Nothing is read again for a screen that is gone.
      expect(laborSpy.episodes.calls.count()).toBe(readsBefore);
    });
  }

  it('review of #1802: a read from the first opening of a patient that answers after she was opened again is ignored (A → B → A)', () => {
    admissionSpy.leftInLabour.and.returnValue(of([]));
    const fixture = render([]);
    const cmp = fixture.componentInstance;
    const firstEpisodes = new Subject<LaborEpisodeResponse[]>();
    const firstEntries = new Subject<never>();
    // First opening of A: its episodes read stays on its way.
    laborSpy.episodes.and.returnValue(firstEpisodes);
    cmp.onPatientChange({ id: 'pA' } as PatientResponse);
    laborSpy.episodes.and.returnValue(of([]));
    cmp.onPatientChange({ id: 'p2' } as PatientResponse);
    // A opened again: her record as it is now, read and shown.
    laborSpy.episodes.and.returnValue(of([{ ...episode('eA-new', 'ACTIVE'), patientId: 'pA' }]));
    laborSpy.entries.and.returnValue(of([{ id: 'entry-new' }] as never[]));
    cmp.onPatientChange({ id: 'pA' } as PatientResponse);
    expect(cmp.episodes().map((e) => e.id)).toEqual(['eA-new']);
    const entryReads = laborSpy.entries.calls.count();

    // The first opening's read answers now, with what stood then.
    laborSpy.entries.and.returnValue(firstEntries as never);
    firstEpisodes.next([{ ...episode('eA-old', 'ACTIVE'), patientId: 'pA' }]);
    firstEpisodes.complete();
    fixture.detectChanges();

    expect(cmp.episodes().map((e) => e.id)).toEqual(['eA-new']);
    expect(cmp.entries().map((e) => e.id)).toEqual(['entry-new']);
    // And it starts no read of its own (the old episode's partograph).
    expect(laborSpy.entries.calls.count()).toBe(entryReads);
    expect(toastSpy.error).not.toHaveBeenCalled();
  });

  it('review of #1802: a partograph read that follows from an earlier read of the record never replaces what a later read showed', () => {
    admissionSpy.leftInLabour.and.returnValue(of([]));
    const oldEntries = new Subject<never>();
    laborSpy.entries.and.returnValue(oldEntries as never);
    const fixture = render([episode('e1', 'ACTIVE')]);
    const cmp = fixture.componentInstance;
    // The record is read again (as after a save): the later read answers first.
    laborSpy.entries.and.returnValue(of([{ id: 'entry-new' }] as never[]));
    cmp.onPatientChange({ id: 'p2' } as PatientResponse);
    cmp.onPatientChange({ id: 'p1' } as PatientResponse);
    expect(cmp.entries().map((e) => e.id)).toEqual(['entry-new']);

    oldEntries.next([{ id: 'entry-old' }] as never);
    oldEntries.error({ status: 500 });

    expect(cmp.entries().map((e) => e.id)).toEqual(['entry-new']);
    expect(toastSpy.error).not.toHaveBeenCalled();
  });

  for (const ending of ['answers', 'fails'] as const) {
    it(`review of #1802: a woman opened from the list whose lookup ${ending} after another patient was picked changes nothing of that patient`, () => {
      admissionSpy.leftInLabour.and.returnValue(of([]));
      const lookup = new Subject<PatientResponse>();
      patientSpy.getById.and.returnValue(lookup);
      const fixture = render([]);
      const cmp = fixture.componentInstance;
      cmp.onPatientChange(null);
      // A is opened from the list; before her lookup returns, B is picked and a draft typed for B.
      cmp.openFromWard({ ...episode('eA', 'ACTIVE'), patientId: 'pA' });
      expect(cmp.openingWardPatientId()).toBe('pA');
      cmp.onPatientChange({ id: 'pB' } as PatientResponse);
      cmp.openStartForm();
      cmp.startForm = { gravida: 2 };
      const reads = laborSpy.episodes.calls.count();

      if (ending === 'answers') lookup.next({ id: 'pA' } as PatientResponse);
      else lookup.error({ status: 500 });

      expect(cmp.patient()?.id).toBe('pB');
      expect(cmp.startFormOpen()).toBeTrue();
      expect(cmp.startForm).toEqual({ gravida: 2 });
      expect(laborSpy.episodes.calls.count()).toBe(reads);
      expect(toastSpy.error).not.toHaveBeenCalled();
      // The list is free again: the next woman can be opened from it.
      expect(cmp.openingWardPatientId()).toBeNull();
    });
  }

  it('review of #1802: a woman opened from the list whose lookup answers after the tab was left opens nothing', () => {
    admissionSpy.leftInLabour.and.returnValue(of([]));
    const lookup = new Subject<PatientResponse>();
    patientSpy.getById.and.returnValue(lookup);
    const fixture = render([]);
    const cmp = fixture.componentInstance;
    cmp.onPatientChange(null);
    cmp.openFromWard({ ...episode('eA', 'ACTIVE'), patientId: 'pA' });
    const reads = laborSpy.episodes.calls.count();
    fixture.destroy();

    lookup.next({ id: 'pA' } as PatientResponse);

    expect(cmp.patient()).toBeNull();
    expect(laborSpy.episodes.calls.count()).toBe(reads);
  });

  it('opening a woman from the list still opens her record when nothing else was picked', () => {
    admissionSpy.leftInLabour.and.returnValue(of([]));
    patientSpy.getById.and.returnValue(of({ id: 'pA' } as PatientResponse));
    const fixture = render([]);
    const cmp = fixture.componentInstance;
    cmp.onPatientChange(null);

    cmp.openFromWard({ ...episode('eA', 'ACTIVE'), patientId: 'pA' });

    expect(cmp.patient()?.id).toBe('pA');
    expect(cmp.openingWardPatientId()).toBeNull();
  });

  describe('opened from the labour board (?patientId=…)', () => {
    const WOMAN = '11111111-2222-3333-4444-555555555555';

    function openedWith(patientId: string) {
      TestBed.overrideProvider(ActivatedRoute, {
        useValue: { snapshot: { queryParamMap: convertToParamMap({ tab: 'labor', patientId }) } },
      });
      const navigate = spyOn(TestBed.inject(Router), 'navigate').and.resolveTo(true);
      admissionSpy.leftInLabour.and.returnValue(of([]));
      laborSpy.episodes.and.returnValue(of([{ ...episode('eA', 'ACTIVE'), patientId: WOMAN }]));
      patientSpy.getById.and.returnValue(of({ id: WOMAN } as PatientResponse));
      const fixture = TestBed.createComponent(LaborTabComponent);
      fixture.detectChanges();
      return { cmp: fixture.componentInstance, navigate };
    }

    it('opens her labour as if she had been picked from the list, and uses the link once', () => {
      const { cmp, navigate } = openedWith(WOMAN);

      expect(patientSpy.getById).toHaveBeenCalledOnceWith(WOMAN);
      expect(cmp.patient()?.id).toBe(WOMAN);
      expect(cmp.episodes().map((e) => e.id)).toEqual(['eA']);
      // The link leaves the address: coming back to the tab shows the list, not her record again.
      expect(navigate.calls.mostRecent().args[1]).toEqual(
        jasmine.objectContaining({
          queryParams: { tab: null, patientId: null },
          queryParamsHandling: 'merge',
          replaceUrl: true,
        }),
      );
    });

    it('looks nobody up for a value that is not an identifier', () => {
      const { cmp } = openedWith('../patients');

      expect(patientSpy.getById).not.toHaveBeenCalled();
      expect(cmp.patient()).toBeNull();
    });
  });

  it('debt of #1802: a partograph that could not be read again is said to be out of date, with a way to read it again', () => {
    admissionSpy.leftInLabour.and.returnValue(of([]));
    laborSpy.entries.and.returnValue(of([{ id: 'entry-1' }] as never[]));
    const fixture = render([episode('e1', 'ACTIVE')]);
    const cmp = fixture.componentInstance;
    expect(shown('labor-record-read-failed')).toBeNull();

    // The record is read again (as after a save) and the partograph read fails: the earlier one stays.
    laborSpy.entries.and.returnValue(throwError(() => ({ status: 500 })));
    cmp.rereadRecord();
    fixture.detectChanges();

    expect(cmp.entries().map((e) => e.id)).toEqual(['entry-1']);
    const notice = shown('labor-record-read-failed')!;
    expect(notice.textContent).toContain('LABOR.RECORD_READ_FAILED');

    laborSpy.entries.and.returnValue(of([{ id: 'entry-1' }, { id: 'entry-2' }] as never[]));
    notice.querySelector('button')!.click();
    fixture.detectChanges();

    expect(cmp.entries().map((e) => e.id)).toEqual(['entry-1', 'entry-2']);
    expect(shown('labor-record-read-failed')).toBeNull();
  });

  it('the transfer itself answers that the stay she leaves stays open', () => {
    admissionSpy.leftInLabour.and.returnValue(of([]));
    laborSpy.transfer.and.returnValue(of({ ...episode('eB', 'ACTIVE'), hospitalId: 'hB' }));
    const fixture = render([episode('e1', 'ACTIVE')]);
    expect(shown('labor-stay-still-open')).toBeNull();

    admissionSpy.leftInLabour.and.returnValue(of([left]));
    laborSpy.episodes.and.returnValue(of([activeAtB(), transferredOut()]));
    const cmp = fixture.componentInstance;
    cmp.transferForm = { destinationHospitalId: 'hB', reason: 'Bloc opératoire' };
    cmp.submitTransfer();
    fixture.detectChanges();

    expect(toastSpy.info).toHaveBeenCalledOnceWith('LABOR.TRANSFER.STAY_OPEN_TOAST');
    expect(shown('labor-stay-still-open')).not.toBeNull();
  });

  // Review of #1809: a save belongs to the form it was sent from. Dismissing that form and opening it
  // again for the same patient starts another draft: the earlier answer closes and empties nothing of it.
  const resetToasts = () => {
    toastSpy.success.calls.reset();
    toastSpy.error.calls.reset();
    toastSpy.info.calls.reset();
    toastSpy.warning.calls.reset();
  };

  it('fifth review of #1809: an entry saved after Escape, the form opened again and ONE field changed, empties and closes the form: opened once more it holds nothing of the entry saved, and Save posts no second one', () => {
    const pending = new Subject<never>();
    laborSpy.addEntry.and.returnValue(pending as never);
    admissionSpy.leftInLabour.and.returnValue(of([]));
    const fixture = render([episode('e1', 'ACTIVE')]);
    const cmp = fixture.componentInstance;
    cmp.openEntryForm();
    cmp.entryForm = { fetalHeartRateBpm: 140, cervicalDilationCm: 6, notes: 'first entry' };
    cmp.submitEntry();
    fixture.detectChanges();
    expect(laborSpy.addEntry).toHaveBeenCalledTimes(1);
    expect(cmp.saving()).toBeTrue();

    // Escape, as the keyboard sends it to the dialog.
    attached!
      .querySelector('.modal-backdrop')!
      .dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
    fixture.detectChanges();
    expect(cmp.entryFormOpen()).toBeFalse();
    // The request is still on its way: it holds the buttons until its answer.
    expect(cmp.saving()).toBeTrue();

    // The form again: it still holds the entry being saved. One field of it is changed.
    cmp.openEntryForm();
    expect(cmp.entryForm).toEqual({
      fetalHeartRateBpm: 140,
      cervicalDilationCm: 6,
      notes: 'first entry',
    });
    cmp.entryForm.fetalHeartRateBpm = 142;
    fixture.detectChanges();
    const readsBefore = laborSpy.episodes.calls.count();
    resetToasts();

    pending.next({ id: 'pe1', alerts: [] } as never);
    pending.complete();
    fixture.detectChanges();

    // As it always was: the entry is saved, its form emptied and closed.
    expect(cmp.entryFormOpen()).toBeFalse();
    expect(cmp.entryForm).toEqual({});
    expect(toastSpy.success).toHaveBeenCalledWith('LABOR.ENTRY_SAVED');
    expect(toastSpy.warning).not.toHaveBeenCalled();
    expect(laborSpy.episodes.calls.count()).toBe(readsBefore + 1);
    expect(cmp.saving()).toBeFalse();

    // Closed, opened once more: nothing of the entry saved is offered, and Save posts nothing.
    cmp.closeEntryForm();
    cmp.openEntryForm();
    fixture.detectChanges();
    expect(cmp.entryForm).toEqual({});
    const save = [
      ...attached!.querySelectorAll<HTMLButtonElement>('.modal-actions .btn-primary'),
    ].find((button) => button.textContent?.includes('LABOR.SAVE_ENTRY'))!;
    save.click();
    fixture.detectChanges();
    expect(laborSpy.addEntry).toHaveBeenCalledTimes(1);
  });

  it('review of #1809: Save, Escape, reopen, Save again posts the partograph entry once: the form dismissed does not free its Save button', () => {
    const pending = new Subject<never>();
    laborSpy.addEntry.and.returnValue(pending as never);
    admissionSpy.leftInLabour.and.returnValue(of([]));
    const fixture = render([episode('e1', 'ACTIVE')]);
    const cmp = fixture.componentInstance;
    const save = () =>
      [...attached!.querySelectorAll<HTMLButtonElement>('.modal-actions .btn-primary')].find(
        (button) => button.textContent?.includes('LABOR.SAVE_ENTRY'),
      )!;
    cmp.openEntryForm();
    cmp.entryForm = { fetalHeartRateBpm: 140, notes: 'one entry' };
    fixture.detectChanges();
    save().click();
    fixture.detectChanges();
    expect(laborSpy.addEntry).toHaveBeenCalledTimes(1);

    // The network is slow. Escape, then the form again: what was typed is still in it.
    attached!
      .querySelector('.modal-backdrop')!
      .dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
    fixture.detectChanges();
    cmp.openEntryForm();
    fixture.detectChanges();
    expect(cmp.entryForm).toEqual({ fetalHeartRateBpm: 140, notes: 'one entry' });

    expect(cmp.saving()).toBeTrue();
    expect(save().disabled).toBeTrue();
    save().click();
    fixture.detectChanges();
    expect(laborSpy.addEntry).toHaveBeenCalledTimes(1);

    // The first answer frees it, and ends as it always did: the form, opened again on the entry
    // being saved and left as it was, is emptied and closed (fourth review of #1809).
    pending.next({ id: 'pe1', alerts: [] } as never);
    pending.complete();
    fixture.detectChanges();
    expect(cmp.saving()).toBeFalse();
    expect(cmp.entryFormOpen()).toBeFalse();
    expect(cmp.entryForm).toEqual({});
    expect(toastSpy.success).toHaveBeenCalledWith('LABOR.ENTRY_SAVED');
    // Opened once more it is empty: Save sends nothing.
    cmp.openEntryForm();
    fixture.detectChanges();
    expect(save().disabled).toBeFalse();
    save().click();
    fixture.detectChanges();
    expect(laborSpy.addEntry).toHaveBeenCalledTimes(1);
  });

  it('third review of #1809: an entry saved after Escape is not offered again when « Nouvelle entrée » is opened: Save sends no second entry', () => {
    const pending = new Subject<never>();
    laborSpy.addEntry.and.returnValue(pending as never);
    admissionSpy.leftInLabour.and.returnValue(of([]));
    const fixture = render([episode('e1', 'ACTIVE')]);
    const cmp = fixture.componentInstance;
    cmp.openEntryForm();
    cmp.entryForm = { fetalHeartRateBpm: 90, notes: 'one entry' };
    cmp.submitEntry();
    fixture.detectChanges();
    attached!
      .querySelector('.modal-backdrop')!
      .dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
    fixture.detectChanges();

    // The save succeeds while the form is closed.
    pending.next({ id: 'pe1', alerts: [urgent] } as never);
    pending.complete();
    fixture.detectChanges();
    expect(cmp.saving()).toBeFalse();

    cmp.openEntryForm();
    fixture.detectChanges();
    expect(cmp.entryForm).toEqual({});
    const save = [
      ...attached!.querySelectorAll<HTMLButtonElement>('.modal-actions .btn-primary'),
    ].find((button) => button.textContent?.includes('LABOR.SAVE_ENTRY'))!;
    save.click();
    fixture.detectChanges();
    expect(laborSpy.addEntry).toHaveBeenCalledTimes(1);
  });

  const forms: Record<
    (typeof savePaths)[number]['spy'],
    {
      close: (cmp: LaborTabComponent) => void;
      open: (cmp: LaborTabComponent) => void;
      isOpen: (cmp: LaborTabComponent) => boolean;
    }
  > = {
    startEpisode: {
      close: (cmp) => cmp.cancelStart(),
      open: (cmp) => cmp.openStartForm(),
      isOpen: (cmp) => cmp.startFormOpen(),
    },
    addEntry: {
      close: (cmp) => cmp.closeEntryForm(),
      open: (cmp) => cmp.openEntryForm(),
      isOpen: (cmp) => cmp.entryFormOpen(),
    },
    recordDelivery: {
      close: (cmp) => cmp.cancelDelivery(),
      open: (cmp) => cmp.openDeliveryForm(),
      isOpen: (cmp) => cmp.deliveryFormOpen(),
    },
    transfer: {
      close: (cmp) => cmp.cancelTransfer(),
      open: (cmp) => cmp.openTransfer(),
      isOpen: (cmp) => cmp.transferOpen(),
    },
    arrivalWithoutHandover: {
      close: (cmp) => cmp.cancelArrival(),
      open: (cmp) => cmp.openArrival(),
      isOpen: (cmp) => cmp.arrivalOpen(),
    },
  };

  for (const path of savePaths) {
    for (const outcome of ['saved', 'failed'] as const) {
      it(`fourth review of #1809: a ${path.name} that ends (${outcome}) after its form was dismissed and opened again for the same patient, untouched, ends as it always did`, () => {
        const pending = new Subject<never>();
        laborSpy[path.spy].and.returnValue(pending as never);
        admissionSpy.leftInLabour.and.returnValue(of([]));
        const fixture = render(path.episodes());
        const cmp = fixture.componentInstance;
        path.send(cmp);
        expect(laborSpy[path.spy]).toHaveBeenCalledTimes(1);
        expect(cmp.saving()).toBeTrue();

        const form = forms[path.spy];
        form.close(cmp);
        expect(cmp.saving()).toBeTrue(); // held until the answer of its request (review of #1809)
        form.open(cmp);
        fixture.detectChanges();
        const readsBefore = laborSpy.episodes.calls.count();
        resetToasts();

        if (outcome === 'saved') {
          pending.next(path.answer() as never);
          pending.complete();
        } else {
          pending.error(refusalOfA);
        }
        fixture.detectChanges();

        // Saved: the dialog of that same form closes, with its own words. Failed: its error is shown,
        // and the form opened again stays open.
        expect(form.isOpen(cmp)).toBe(outcome === 'failed');
        const said = [
          ...toastSpy.success.calls.allArgs(),
          ...toastSpy.error.calls.allArgs(),
          ...toastSpy.info.calls.allArgs(),
          ...toastSpy.warning.calls.allArgs(),
        ].flat();
        expect(said.filter((text) => String(text).startsWith('MATERNITY.LATE_SAVE'))).toEqual([]);
        if (outcome === 'failed') {
          expect(toastSpy.error).toHaveBeenCalledTimes(1);
          expect(toastSpy.success).not.toHaveBeenCalled();
        } else {
          expect(toastSpy.success).toHaveBeenCalled();
          // The record is the same patient's: it is read again, as the save always did.
          expect(laborSpy.episodes.calls.count()).toBeGreaterThan(readsBefore);
        }
        // The answer of the request, and nothing before it, freed the buttons.
        expect(cmp.saving()).toBeFalse();
      });
    }
  }

  it('review of #1809: an entry saved after the tab was left and opened again on the same patient is read by the tab now open', () => {
    const pending = new Subject<never>();
    laborSpy.addEntry.and.returnValue(pending as never);
    admissionSpy.leftInLabour.and.returnValue(of([]));
    const first = render([episode('e1', 'ACTIVE')]);
    first.componentInstance.openEntryForm();
    first.componentInstance.entryForm = { fetalHeartRateBpm: 140 };
    first.componentInstance.submitEntry();
    first.destroy();
    const second = render([episode('e1', 'ACTIVE')]);
    const other = TestBed.createComponent(LaborTabComponent);
    other.componentInstance.onPatientChange({ id: 'p2' } as PatientResponse);
    const reads = () => laborSpy.episodes.calls.allArgs().flat();
    const before = reads();

    pending.next({ id: 'pe1', alerts: [] } as never);

    // Read again for the patient the entry was for, by the tab that shows her; not by another patient's.
    expect(reads()).toEqual([...before, 'p1']);
    expect(second.componentInstance.entryFormOpen()).toBeFalse();
    other.destroy();
  });

  // Second review of #1809: back on the ward list before a save is answered, the list was read as it
  // was BEFORE the save. The save that succeeds reads it again.
  for (const path of savePaths) {
    it(`second review of #1809: a ${path.name} that succeeds after the ward list was come back to reads the list again`, () => {
      const pending = new Subject<never>();
      laborSpy[path.spy].and.returnValue(pending as never);
      admissionSpy.leftInLabour.and.returnValue(of([]));
      const fixture = render(path.episodes());
      const cmp = fixture.componentInstance;
      path.send(cmp);
      expect(laborSpy[path.spy]).toHaveBeenCalledTimes(1);

      // Back to the list, which loads before the save is answered.
      cmp.onPatientChange(null);
      const listReads = laborSpy.activeEpisodes.calls.count();
      laborSpy.activeEpisodes.and.returnValue(of([{ ...episode('e-after', 'ACTIVE') }]));
      pending.next(path.answer() as never);
      pending.complete();

      expect(laborSpy.activeEpisodes.calls.count()).toBe(listReads + 1);
      expect(cmp.ward().map((row) => row.id)).toEqual(['e-after']);
    });
  }

  it('second review of #1809: a labour saved in a tab since left is read by the tab that shows the ward list now', () => {
    const pending = new Subject<never>();
    laborSpy.startEpisode.and.returnValue(pending as never);
    admissionSpy.leftInLabour.and.returnValue(of([]));
    const first = render([]);
    first.componentInstance.openStartForm();
    first.componentInstance.startForm = { laborOnsetAt: '2026-08-20T06:00' };
    first.componentInstance.submitStart();
    first.destroy();
    const onList = TestBed.createComponent(LaborTabComponent);
    onList.detectChanges();
    const listReads = laborSpy.activeEpisodes.calls.count();

    pending.next(episode('e-after', 'ACTIVE') as never);

    expect(laborSpy.activeEpisodes.calls.count()).toBe(listReads + 1);
    onList.destroy();
  });
});
