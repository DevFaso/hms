import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';

import { PatientSafetySummary, StoryboardService } from './storyboard.service';

describe('StoryboardService', () => {
  it('R116-RT1-M1: reads the dispense strip from the order and its patient', () => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    const http = TestBed.inject(HttpTestingController);
    let answer: PatientSafetySummary | undefined;
    TestBed.inject(StoryboardService)
      .getDispenseStrip('rx-1', 'p-1')
      .subscribe((s) => (answer = s));
    const allergies = [{ id: 'a-1', allergenDisplay: 'Pénicilline', severity: 'SEVERE' }];
    http.expectOne('/pharmacy/dispense/prescription/rx-1/patient/p-1/strip').flush({
      data: {
        patientId: 'p-1',
        ageYears: 34,
        gender: 'FEMALE',
        latestWeightKg: 61,
        latestWeightHospitalName: 'Clinique Test Nongr-Maasem',
        allergies,
        allergiesWithheld: true,
      },
    });
    expect(answer?.patient.id).toBe('p-1');
    expect(answer?.patient.ageYears).toBe(34);
    expect(answer?.patient.latestWeightKg).toBe(61);
    // Rex review of #1778: a weight taken at another hospital names it on the dispense form too.
    expect(answer?.patient.latestWeightHospitalName).toBe('Clinique Test Nongr-Maasem');
    expect(answer?.allergies.map((a) => a.allergenDisplay)).toEqual(['Pénicilline']);
    expect(answer?.allergiesWithheld).toBeTrue();
    http.verify();
  });
});
