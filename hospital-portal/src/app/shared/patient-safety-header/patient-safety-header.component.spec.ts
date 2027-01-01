import { ComponentFixture, TestBed } from '@angular/core/testing';
import { HttpErrorResponse } from '@angular/common/http';
import { TranslateService } from '@ngx-translate/core';
import { of, throwError } from 'rxjs';

import { PatientSafetyHeaderComponent } from './patient-safety-header.component';
import { PatientStoryboard, StoryboardService } from '../../services/storyboard.service';
import { TranslateTestingModule } from '../../testing/translate-testing.module';

/** QA r70 D3220: the patient-safety header of every clinical screen. */
describe('PatientSafetyHeaderComponent', () => {
  let fixture: ComponentFixture<PatientSafetyHeaderComponent>;
  let storyboard: jasmine.SpyObj<StoryboardService>;

  function summary(overrides: Partial<PatientStoryboard['patient']> = {}): PatientStoryboard {
    return {
      patient: {
        id: 'p-1',
        fullName: 'Awa Test',
        ageYears: 2,
        gender: 'FEMALE',
        bloodType: 'O+',
        latestWeightKg: 12,
        latestWeightRecordedAt: '2026-11-20T08:00:00',
        ...overrides,
      },
      allergies: [{ id: 'a-1', allergenDisplay: 'Pénicilline', severity: 'SEVERE' }],
      problems: [],
      hasHighSeverityAllergy: true,
      hasChronicProblem: false,
    };
  }

  beforeEach(async () => {
    storyboard = jasmine.createSpyObj<StoryboardService>('StoryboardService', [
      'getStoryboard',
      'getDispenseStrip',
    ]);
    await TestBed.configureTestingModule({
      imports: [PatientSafetyHeaderComponent, TranslateTestingModule.forRoot()],
      providers: [{ provide: StoryboardService, useValue: storyboard }],
    }).compileComponents();
    fixture = TestBed.createComponent(PatientSafetyHeaderComponent);
  });

  function show(patientId: string | null): HTMLElement {
    fixture.componentRef.setInput('patientId', patientId);
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  const text = (el: HTMLElement, id: string) =>
    el.querySelector(`[data-testid="${id}"]`)?.textContent?.trim() ?? null;

  it('shows the blood group, labelled, with the weight and the allergies', () => {
    storyboard.getStoryboard.and.returnValue(of(summary()));
    const el = show('p-1');
    // QA D3901: a group only typed on the chart is shown as declared, never as the laboratory's.
    expect(text(el, 'blood-group-declared')).toBe('O+');
    expect(text(el, 'patient-safety-blood-group')).toContain('BLOOD_GROUP.DECLARED_UNVERIFIED');
    expect(el.querySelector('[data-testid="blood-group-confirmed"]')).toBeNull();
    expect(el.textContent).toContain('PATIENT_SAFETY.BLOOD_GROUP');
    expect(text(el, 'patient-safety-weight')).toContain('PATIENT_SAFETY.WEIGHT_KG');
    expect(text(el, 'patient-safety-allergies')).toContain('Pénicilline');
  });

  it('QA D3901: shows the laboratory group, the typed one that differs, and the antibody alert', () => {
    storyboard.getStoryboard.and.returnValue(
      of(
        summary({
          bloodType: 'A+',
          bloodGroup: {
            declared: 'A+',
            confirmed: 'B+',
            confirmedAt: '2026-11-25T09:30:00',
            confirmedHospitalName: 'Centre Médical Test',
            discrepancy: true,
            alloImmunised: true,
            antibodySpecificities: 'anti-E',
          },
        }),
      ),
    );
    const el = show('p-1');
    expect(text(el, 'blood-group-confirmed')).toBe('B+');
    expect(el.querySelector('[data-testid="blood-group-declared"]')).toBeNull();
    expect(text(el, 'blood-group-discrepancy')).toContain('BLOOD_GROUP.DIFFERS_FROM_DECLARED');
    expect(text(el, 'blood-group-antibody')).toContain('BLOOD_GROUP.ALLO_IMMUNISED');
  });

  describe('R116-RT1-M1: on the dispense form of a role that does not read the chart', () => {
    const forbidden = () => throwError(() => new HttpErrorResponse({ status: 403 }));

    it('reads the strip of the order: weight and allergies, no blood group and no blank name', () => {
      const { patient, allergies } = summary({ fullName: undefined, bloodType: undefined });
      storyboard.getDispenseStrip.and.returnValue(of({ patient, allergies }));
      fixture.componentRef.setInput('dispensePrescriptionId', 'rx-1');
      const el = show('p-1');
      expect(storyboard.getDispenseStrip).toHaveBeenCalledOnceWith('rx-1', 'p-1');
      expect(storyboard.getStoryboard).not.toHaveBeenCalled();
      expect(text(el, 'patient-safety-age')).toContain('PATIENT_SAFETY.AGE_YEARS');
      expect(text(el, 'patient-safety-weight')).toContain('PATIENT_SAFETY.WEIGHT_KG');
      expect(text(el, 'patient-safety-allergies')).toContain('Pénicilline');
      expect(text(el, 'patient-safety-blood-group')).toBeNull();
      expect(text(el, 'patient-safety-name')).toBeNull();
    });

    it('says a refused read is unavailable, where a shared screen hides it', () => {
      storyboard.getDispenseStrip.and.returnValue(forbidden());
      storyboard.getStoryboard.and.returnValue(forbidden());
      fixture.componentRef.setInput('dispensePrescriptionId', 'rx-1');
      const el = show('p-1');
      expect(text(el, 'patient-safety-error')).toContain('PATIENT_SAFETY.UNAVAILABLE');
      fixture.componentRef.setInput('dispensePrescriptionId', null);
      fixture.detectChanges();
      expect(el.querySelector('[data-testid="patient-safety-header"]')).toBeNull();
    });
  });

  it('says when no blood group is recorded, never leaves the slot empty', () => {
    storyboard.getStoryboard.and.returnValue(of(summary({ bloodType: null })));
    const el = show('p-1');
    expect(text(el, 'patient-safety-blood-group')).toBe('PATIENT_SAFETY.NOT_DOCUMENTED');
  });

  it('QA D4950: a severe reaction from another hospital is an alert, not a « missing » slot', () => {
    storyboard.getStoryboard.and.returnValue(
      of(
        summary({
          bloodType: null,
          bloodGroup: {
            declared: null,
            confirmed: null,
            severeTransfusionReaction: true,
            severeTransfusionReactionType: 'ACUTE_HEMOLYTIC',
            severeTransfusionReactionAt: '2026-11-28T10:00:00',
            severeTransfusionReactionHospitalName: 'Hôpital A',
          },
        }),
      ),
    );
    const el = show('p-1');
    expect(text(el, 'blood-group-severe-reaction')).toContain('BLOOD_GROUP.SEVERE_REACTION');
    expect(el.querySelector('.psh-fact-blood')?.classList.contains('psh-fact-missing')).toBeFalse();
  });

  it('keeps the blood group readable when the request action shares a narrow header', () => {
    const translate = TestBed.inject(TranslateService);
    translate.setTranslation(
      'fr',
      {
        PATIENT_SAFETY: { BLOOD_GROUP: 'Groupe sanguin', NOT_DOCUMENTED: 'Non renseigné' },
      },
      true,
    );
    translate.use('fr');
    storyboard.getStoryboard.and.returnValue(
      of(summary({ bloodType: null, fullName: 'Pengdwendé Yaméogo' })),
    );
    const el = show('p-1');
    el.style.width = '260px';
    const fact = el.querySelector('.psh-fact-blood') as HTMLElement;
    const action = document.createElement('span');
    action.textContent = 'Demander du sang';
    action.style.cssText = 'display:inline-block;flex:none;width:130px;white-space:nowrap';
    fact.appendChild(action);
    fixture.detectChanges();

    const value = el.querySelector('[data-testid="patient-safety-blood-group"]') as HTMLElement;
    expect(value.getBoundingClientRect().width).toBeGreaterThan(60);
    expect(action.getBoundingClientRect().right).toBeLessThanOrEqual(
      fact.getBoundingClientRect().right + 1,
    );
    expect(el.querySelector('[data-testid="patient-safety-name"]')?.textContent).toContain(
      'Pengdwendé Yaméogo',
    );
  });

  it('renders nothing for a role the server refuses (the front desk)', () => {
    storyboard.getStoryboard.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 403 })),
    );
    const el = show('p-1');
    expect(el.querySelector('[data-testid="patient-safety-header"]')).toBeNull();
  });

  it('says the header is unavailable on any other failure', () => {
    storyboard.getStoryboard.and.returnValue(
      throwError(() => new HttpErrorResponse({ status: 500 })),
    );
    const el = show('p-1');
    expect(el.querySelector('[data-testid="patient-safety-error"]')).not.toBeNull();
  });

  it('asks nothing without a patient', () => {
    const el = show(null);
    expect(storyboard.getStoryboard).not.toHaveBeenCalled();
    expect(el.querySelector('[data-testid="patient-safety-header"]')).toBeNull();
  });
  it('uses a neutral empty record, but never claims absence when allergies are withheld', () => {
    const data = summary();
    data.allergies = [];
    data.hasHighSeverityAllergy = false;
    storyboard.getStoryboard.and.returnValue(of(data));
    expect(text(show('p-1'), 'patient-safety-allergies')).toContain(
      'PATIENT_SAFETY.NO_KNOWN_ALLERGIES',
    );
    const withheld = { ...data, allergiesWithheld: true };
    storyboard.getStoryboard.and.returnValue(of(withheld));
    const value = text(show('p-2'), 'patient-safety-allergies');
    expect(value).toContain('CHART.ALLERGIES_WITHHELD');
    expect(value).not.toContain('PATIENT_SAFETY.NO_KNOWN_ALLERGIES');
  });
  describe('QA R116-P5-04 / P5-07: across hospitals', () => {
    function withheldSummary(): PatientStoryboard {
      return {
        ...summary({ bloodType: null, latestWeightKg: null, latestWeightRecordedAt: null }),
        allergies: [],
        hasHighSeverityAllergy: false,
        recordsWithheld: true,
      };
    }

    it('says nothing is « none » while other hospitals are withheld', () => {
      storyboard.getStoryboard.and.returnValue(of(withheldSummary()));
      const el = show('p-1');
      expect(text(el, 'patient-safety-allergies')).toContain('CHART.ALLERGIES_WITHHELD');
      expect(el.textContent).not.toContain('PATIENT_SAFETY.NO_KNOWN_ALLERGIES');
      expect(text(el, 'patient-safety-weight')).toBe('PATIENT_SAFETY.NOT_WEIGHED_MAY_BE_ELSEWHERE');
      expect(text(el, 'blood-group-missing')).toBe('BLOOD_GROUP.MISSING_MAY_BE_ELSEWHERE');
    });

    it('still says « none » when nothing is withheld', () => {
      storyboard.getStoryboard.and.returnValue(
        of({ ...withheldSummary(), recordsWithheld: false }),
      );
      const el = show('p-1');
      expect(text(el, 'patient-safety-allergies')).toContain('PATIENT_SAFETY.NO_KNOWN_ALLERGIES');
      expect(text(el, 'patient-safety-weight')).toBe('PATIENT_SAFETY.NOT_WEIGHED');
    });

    it('names the hospital a weight taken elsewhere comes from', () => {
      storyboard.getStoryboard.and.returnValue(
        of(summary({ latestWeightHospitalName: 'Clinique Test Nongr-Maasem' })),
      );
      const el = show('p-1');
      expect(text(el, 'patient-safety-weight-elsewhere')).toBe('PATIENT_SAFETY.WEIGHED_AT');
    });
  });
});
