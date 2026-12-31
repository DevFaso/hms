import { ComponentFixture, TestBed } from '@angular/core/testing';
import { TranslateService } from '@ngx-translate/core';
import { HttpErrorResponse } from '@angular/common/http';
import { Observable, Subject, of, throwError } from 'rxjs';

import { StoryboardBannerComponent } from './storyboard-banner.component';
import { PatientStoryboard, StoryboardService } from '../../services/storyboard.service';
import { PatientChartChanges } from '../../interceptors/patient-chart-change.interceptor';
import { TranslateTestingModule } from '../../testing/translate-testing.module';
import { ActingCapabilitiesService } from '../../core/acting-capabilities.service';
import { IsolationPrecautionResponse, IsolationService } from '../../services/isolation.service';
import { ToastService } from '../../core/toast.service';
import { answerReasonDialog } from '../../shared/reason-dialog/reason-dialog.testing';

describe('StoryboardBannerComponent', () => {
  let fixture: ComponentFixture<StoryboardBannerComponent>;
  let storyboardSpy: jasmine.SpyObj<StoryboardService>;

  beforeEach(async () => {
    storyboardSpy = jasmine.createSpyObj<StoryboardService>('StoryboardService', ['getStoryboard']);

    await TestBed.configureTestingModule({
      imports: [StoryboardBannerComponent, TranslateTestingModule.forRoot()],
      providers: [
        { provide: StoryboardService, useValue: storyboardSpy },
        // QA r126 A-04: the isolation line carries the lift action.
        { provide: ActingCapabilitiesService, useValue: { canWrite: () => true } },
        {
          provide: IsolationService,
          useValue: jasmine.createSpyObj<IsolationService>('IsolationService', [
            'getActiveForPatient',
            'discontinuePrecaution',
          ]),
        },
        {
          provide: ToastService,
          useValue: jasmine.createSpyObj<ToastService>('ToastService', ['success', 'error']),
        },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(StoryboardBannerComponent);
  });

  function setPatient(id: string | null | undefined, hospitalId?: string | null): void {
    fixture.componentRef.setInput('patientId', id);
    if (hospitalId !== undefined) {
      fixture.componentRef.setInput('hospitalId', hospitalId);
    }
    fixture.detectChanges();
  }

  function bannerEl(): HTMLElement | null {
    return fixture.nativeElement.querySelector('[data-testid="storyboard-banner"]');
  }

  describe('after a chart write (QA D957)', () => {
    it('re-reads the banner when an allergy or a problem of this patient is saved', () => {
      storyboardSpy.getStoryboard.and.returnValues(
        of({ ...populatedSummary(), allergies: [] }),
        of(populatedSummary()),
      );
      setPatient('p-123');
      TestBed.inject(PatientChartChanges).notify('p-123');
      fixture.detectChanges();
      expect(storyboardSpy.getStoryboard).toHaveBeenCalledTimes(2);
      expect(
        fixture.nativeElement.querySelector('[data-testid="storyboard-allergies"]'),
      ).not.toBeNull();
    });

    it('ignores a write on another patient', () => {
      storyboardSpy.getStoryboard.and.returnValue(of(populatedSummary()));
      setPatient('p-123');
      TestBed.inject(PatientChartChanges).notify('p-999');
      expect(storyboardSpy.getStoryboard).toHaveBeenCalledTimes(1);
    });
  });

  it('hides the banner entirely when patientId is missing', () => {
    setPatient(null);
    expect(bannerEl()).toBeNull();
    expect(storyboardSpy.getStoryboard).not.toHaveBeenCalled();
  });

  it('shows active isolation only while the selected record carries it', () => {
    storyboardSpy.getStoryboard.and.returnValue(
      of({ ...populatedSummary(), isolationPrecautions: ['CONTACT'] }),
    );
    setPatient('example-a');
    expect(
      fixture.nativeElement.querySelector('[data-testid="storyboard-isolation"]'),
    ).not.toBeNull();
    storyboardSpy.getStoryboard.and.returnValue(of(populatedSummary()));
    setPatient('example-b');
    expect(fixture.nativeElement.querySelector('[data-testid="storyboard-isolation"]')).toBeNull();
  });

  it('QA r127 A-12: two precautions are listed with the comma against the first word', () => {
    storyboardSpy.getStoryboard.and.returnValue(
      of({ ...populatedSummary(), isolationPrecautions: ['CONTACT', 'DROPLET'] }),
    );
    setPatient('example-a');
    const list = (fixture.nativeElement as HTMLElement).querySelector(
      '[data-testid="storyboard-isolation-list"]',
    );
    const text = (list?.textContent ?? '').replace(/\s+/g, ' ').trim();
    expect(text).toMatch(/^\S.*\S, \S.*\S$/);
    expect(text).not.toContain(' ,');
  });

  it('QA r126 A-04: a precaution lifted from the banner re-reads what is in force', () => {
    const isolation = TestBed.inject(IsolationService) as jasmine.SpyObj<IsolationService>;
    isolation.getActiveForPatient.and.returnValue(
      of([
        { id: 'iso-1', precautionType: 'DROPLET', reason: 'r', active: true, endableHere: true },
      ] as unknown as IsolationPrecautionResponse[]),
    );
    isolation.discontinuePrecaution.and.returnValue(of({} as IsolationPrecautionResponse));
    storyboardSpy.getStoryboard.and.returnValues(
      of({ ...populatedSummary(), isolationPrecautions: ['DROPLET'] }),
      of(populatedSummary()),
    );
    setPatient('p-123');
    const host = fixture.nativeElement as HTMLElement;
    (host.querySelector('[data-testid="isolation-lift-open"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    answerReasonDialog(fixture, 'Patient sorti');
    fixture.detectChanges();

    expect(isolation.discontinuePrecaution).toHaveBeenCalledWith('iso-1', {
      discontinuationReason: 'Patient sorti',
    });
    expect(storyboardSpy.getStoryboard).toHaveBeenCalledTimes(2);
    expect(host.querySelector('[data-testid="storyboard-isolation"]')).toBeNull();
  });

  it('renders the four sections when the service returns data', () => {
    storyboardSpy.getStoryboard.and.returnValue(of(populatedSummary()));

    setPatient('p-123');

    expect(storyboardSpy.getStoryboard).toHaveBeenCalledOnceWith('p-123', undefined);
    expect(bannerEl()?.dataset['state']).toBe('ready');
    expect(
      fixture.nativeElement.querySelector('[data-testid="storyboard-allergies"]'),
    ).not.toBeNull();
    expect(
      fixture.nativeElement.querySelector('[data-testid="storyboard-problems"]'),
    ).not.toBeNull();
    expect(
      fixture.nativeElement.querySelector('[data-testid="storyboard-encounter"]'),
    ).not.toBeNull();
    expect(
      fixture.nativeElement.querySelector('[data-testid="storyboard-code-status"]'),
    ).not.toBeNull();
  });

  it('QA D1148 — the code status and a DNR directive read in French, never the raw code', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation('fr', {
      PORTAL: {
        ENUM: {
          CODE_STATUS: { DO_NOT_RESUSCITATE: 'Ne pas réanimer (DNR)' },
          ADVANCE_DIRECTIVE_TYPE: { DO_NOT_RESUSCITATE: 'Ne pas réanimer (DNR)' },
        },
      },
    });
    translate.use('fr');
    storyboardSpy.getStoryboard.and.returnValue(
      of({
        ...populatedSummary(),
        codeStatus: {
          status: 'DO_NOT_RESUSCITATE',
          directives: [
            { id: 'd-1', directiveType: 'DO_NOT_RESUSCITATE', status: 'ACTIVE' } as never,
          ],
        },
      }),
    );
    setPatient('p-123');
    const text =
      fixture.nativeElement.querySelector('[data-testid="storyboard-code-status"]')?.textContent ??
      '';
    expect(text).toContain('Ne pas réanimer (DNR)');
    expect(text).not.toContain('DO_NOT_RESUSCITATE');
  });

  it('never describes withheld empty allergies as an absence of recorded allergies', () => {
    storyboardSpy.getStoryboard.and.returnValue(
      of({ ...populatedSummary(), allergies: [], allergiesWithheld: true }),
    );
    setPatient('p-123');
    const text: string = fixture.nativeElement.textContent;
    expect(text).toContain('CHART.ALLERGIES_WITHHELD');
    expect(text).not.toContain('STORYBOARD.NO_KNOWN_ALLERGIES');
  });

  it('QA D504 — says when the opt-out held other hospitals’ allergies back', () => {
    storyboardSpy.getStoryboard.and.returnValue(
      of({ ...populatedSummary(), allergiesWithheld: true }),
    );
    setPatient('p-123');
    const allergies: HTMLElement = fixture.nativeElement.querySelector(
      '[data-testid="storyboard-allergies"]',
    );
    expect(allergies.querySelector('[role="note"]')?.textContent).toContain(
      'CHART.ALLERGIES_WITHHELD',
    );
  });

  it('QA D504 — says when the opt-out narrowed every list, not only allergies', () => {
    storyboardSpy.getStoryboard.and.returnValue(
      of({ ...populatedSummary(), recordsWithheld: true }),
    );
    setPatient('p-123');
    expect(
      fixture.nativeElement.querySelector('[data-testid="storyboard-records-withheld"]')
        ?.textContent,
    ).toContain('CHART.RECORDS_WITHHELD');
  });

  it('QA D504 — no records notice when nothing is withheld', () => {
    storyboardSpy.getStoryboard.and.returnValue(of(populatedSummary()));
    setPatient('p-123');
    expect(
      fixture.nativeElement.querySelector('[data-testid="storyboard-records-withheld"]'),
    ).toBeNull();
  });

  it('QA D504 — no notice when nothing is withheld', () => {
    storyboardSpy.getStoryboard.and.returnValue(of(populatedSummary()));
    setPatient('p-123');
    expect(
      fixture.nativeElement.querySelector('[data-testid="storyboard-allergies"] [role="note"]'),
    ).toBeNull();
  });

  it('forwards the hospital scope when supplied', () => {
    storyboardSpy.getStoryboard.and.returnValue(of(emptySummary()));
    setPatient('p-1', 'h-99');
    expect(storyboardSpy.getStoryboard).toHaveBeenCalledOnceWith('p-1', 'h-99');
  });

  it('shows the empty state when no clinical data and no code status are present', () => {
    storyboardSpy.getStoryboard.and.returnValue(of(emptySummary()));
    setPatient('p-empty');
    expect(bannerEl()?.dataset['state']).toBe('empty');
    expect(fixture.nativeElement.querySelector('[data-testid="storyboard-empty"]')).not.toBeNull();
  });

  // QA R116-P5-04: at hospital B, with the patient's other hospitals withheld, the banner said « Aucune donnée
  // clinique » and « Aucune allergie connue »: a severe allergy may be recorded at hospital A.
  for (const flag of ['allergiesWithheld', 'recordsWithheld'] as const) {
    it(`QA R116-P5-04 — with ${flag}, an empty banner says the list may be incomplete, never « nothing »`, () => {
      storyboardSpy.getStoryboard.and.returnValue(of({ ...emptySummary(), [flag]: true }));
      setPatient('p-empty');
      const el: HTMLElement = fixture.nativeElement;
      expect(bannerEl()?.dataset['state']).toBe('empty');
      expect(el.querySelector('[data-testid="storyboard-empty-withheld"]')?.textContent).toContain(
        'STORYBOARD.EMPTY_HERE_WITHHELD',
      );
      expect(el.querySelector('[data-testid="storyboard-empty"]')).toBeNull();
      expect(el.textContent).not.toMatch(/STORYBOARD\.EMPTY(?!_)/);
    });

    it(`QA R116-P5-04 — with ${flag}, no allergy here is never « no known allergies »`, () => {
      storyboardSpy.getStoryboard.and.returnValue(
        of({ ...populatedSummary(), allergies: [], [flag]: true }),
      );
      setPatient('p-123');
      const text: string = fixture.nativeElement.textContent;
      expect(text).not.toContain('STORYBOARD.NO_KNOWN_ALLERGIES');
      expect(text).toContain('CHART.ALLERGIES_WITHHELD');
      expect(
        fixture.nativeElement.querySelector('[data-testid="blood-group-missing"]')?.textContent ??
          '',
      ).not.toContain('PATIENT_SAFETY.NOT_DOCUMENTED');
    });
  }

  // QA D4950 (r82): at hospital B the patient had no group, no allergy and no visit, and the banner said « nothing
  // on record » for a patient with a severe haemolytic reaction recorded at hospital A.
  for (const [flag, testid] of [
    ['severeTransfusionReaction', 'blood-group-severe-reaction'],
    ['alloImmunised', 'blood-group-antibody'],
    ['rhdPositiveExposed', 'blood-group-rhd-exposed'],
  ] as const) {
    it(`QA D4950 — a ${flag} flag from another hospital is shown, never the empty state`, () => {
      const summary = emptySummary();
      summary.patient = {
        ...summary.patient!,
        bloodGroup: {
          declared: null,
          confirmed: null,
          [flag]: true,
          severeTransfusionReactionType: 'ACUTE_HEMOLYTIC',
          severeTransfusionReactionAt: '2026-11-28T10:00:00',
          severeTransfusionReactionHospitalName: 'Hôpital A',
        },
      };
      storyboardSpy.getStoryboard.and.returnValue(of(summary));
      setPatient('p-flag', 'h-b');
      expect(bannerEl()?.dataset['state']).toBe('ready');
      expect(fixture.nativeElement.querySelector('[data-testid="storyboard-empty"]')).toBeNull();
      expect(fixture.nativeElement.querySelector(`[data-testid="${testid}"]`)).not.toBeNull();
    });
  }

  it('shows the error state without throwing when the service fails', () => {
    storyboardSpy.getStoryboard.and.returnValue(
      throwError(() => new Error('network')) as Observable<PatientStoryboard>,
    );
    setPatient('p-err');
    expect(bannerEl()?.dataset['state']).toBe('error');
    expect(fixture.nativeElement.querySelector('[data-testid="storyboard-error"]')).not.toBeNull();
  });

  it('QA D3864 — a restricted chart points to break-the-glass, never to reloading', () => {
    storyboardSpy.getStoryboard.and.returnValue(
      throwError(
        () =>
          new HttpErrorResponse({
            status: 403,
            error: { code: 'CHART_RESTRICTED', message: 'restricted' },
          }),
      ) as Observable<PatientStoryboard>,
    );
    setPatient('p-restricted');
    expect(bannerEl()?.dataset['state']).toBe('restricted');
    const notice = fixture.nativeElement.querySelector('[data-testid="storyboard-restricted"]');
    expect(notice?.textContent).toContain('STORYBOARD.RESTRICTED');
    expect(fixture.nativeElement.querySelector('[data-testid="storyboard-error"]')).toBeNull();
  });

  it('QA D3864 — any other 403 is still the error state', () => {
    storyboardSpy.getStoryboard.and.returnValue(
      throwError(
        () => new HttpErrorResponse({ status: 403, error: { code: 'OTHER' } }),
      ) as Observable<PatientStoryboard>,
    );
    setPatient('p-forbidden');
    expect(bannerEl()?.dataset['state']).toBe('error');
  });

  it('E9 #64 — a chart with only restricted rows is not empty, and the open action reaches the host', () => {
    const summary = emptySummary();
    summary.restrictedRows = [
      { hospitalId: 'h-2', hospitalName: 'CHU Yalgado', departmentName: 'Psychiatrie', count: 2 },
    ];
    storyboardSpy.getStoryboard.and.returnValue(of(summary));
    const emitted = jasmine.createSpy('openRestricted');
    fixture.componentInstance.openRestricted.subscribe(emitted);

    setPatient('p-restricted');

    expect(bannerEl()?.dataset['state']).toBe('ready');
    const block = fixture.nativeElement.querySelector('[data-testid="restricted-rows"]');
    expect(block).not.toBeNull();
    (block.querySelector('[data-testid="restricted-open"]') as HTMLButtonElement).click();
    expect(emitted).toHaveBeenCalledTimes(1);
  });

  it('E9 #64 — re-reads the storyboard when the access epoch changes', () => {
    storyboardSpy.getStoryboard.and.returnValue(of(emptySummary()));
    setPatient('p-1');
    expect(storyboardSpy.getStoryboard).toHaveBeenCalledTimes(1);

    fixture.componentRef.setInput('refreshToken', 1);
    fixture.detectChanges();

    expect(storyboardSpy.getStoryboard).toHaveBeenCalledTimes(2);
  });

  it('cancels the previous request when patientId changes mid-flight (clinical-safety)', () => {
    const firstStream = new Subject<PatientStoryboard>();
    storyboardSpy.getStoryboard.and.returnValue(firstStream.asObservable());
    setPatient('p-slow');
    expect(firstStream.observed).toBeTrue();

    const secondSummary = populatedSummary('p-fast');
    storyboardSpy.getStoryboard.and.returnValue(of(secondSummary));
    setPatient('p-fast');

    firstStream.next(populatedSummary('p-slow'));
    firstStream.complete();
    fixture.detectChanges();

    expect(firstStream.observed).toBeFalse();
    expect(bannerEl()?.dataset['state']).toBe('ready');
    // The fixture varies only fullName, which the banner no longer renders, so
    // read what it holds: the fast answer, not the slow one that arrived last.
    const held = (
      fixture.componentInstance as unknown as { summary: () => PatientStoryboard | null }
    ).summary();
    expect(held?.patient.fullName).toBe('p-fast');
  });
});

function populatedSummary(name = 'Aïssata Diallo'): PatientStoryboard {
  return {
    patient: {
      id: 'p-1',
      mrn: 'MRN-1001',
      firstName: 'Aïssata',
      lastName: 'Diallo',
      fullName: name,
      ageYears: 28,
      gender: 'F',
      bloodType: 'O+',
      dateOfBirth: '1997-04-30',
    },
    allergies: [
      {
        id: 'a-1',
        allergenDisplay: 'Penicillin',
        severity: 'LIFE_THREATENING',
        reaction: 'anaphylaxis',
      },
    ],
    problems: [
      {
        id: 'pr-1',
        problemDisplay: 'Sickle cell disease',
        chronic: true,
      },
    ],
    activeEncounter: {
      id: 'e-1',
      encounterType: 'INPATIENT',
      status: 'IN_PROGRESS',
      staffFullName: 'Dr Compaoré',
      departmentName: 'Internal Medicine',
    },
    codeStatus: {
      status: 'FULL_CODE',
      directives: [],
    },
    hasHighSeverityAllergy: true,
    hasChronicProblem: true,
  };
}

function emptySummary(): PatientStoryboard {
  return {
    patient: {
      id: 'p-blank',
      firstName: 'Empty',
      lastName: 'Patient',
      fullName: 'Empty Patient',
    },
    allergies: [],
    problems: [],
    activeEncounter: null,
    codeStatus: null,
    hasHighSeverityAllergy: false,
    hasChronicProblem: false,
  };
}
