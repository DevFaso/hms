import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, map } from 'rxjs';

import { RestrictedRows } from './patient.service';
import { backgroundRequestOptions } from './ws-transport';
import type { BloodGroupStatus } from '../shared/blood-group-status/blood-group-status';

/**
 * Wire shapes for {@code GET /api/patients/:patientId/storyboard}.
 * The Storyboard banner aggregates allergies, problems, the active
 * encounter, and code status in a single payload so the chart can
 * render without N round-trips on flaky 3G/4G connections.
 */
export interface StoryboardPatientHeader {
  id: string;
  mrn?: string | null;
  firstName?: string | null;
  lastName?: string | null;
  fullName?: string | null;
  dateOfBirth?: string | null;
  ageYears?: number | null;
  gender?: string | null;
  bloodType?: string | null;
  /** QA D3901: the declared group beside the laboratory's confirmed one, with the antibody flag. */
  bloodGroup?: BloodGroupStatus | null;
  /** QA r70 D3220: the latest recorded weight (kg) and when it was taken. */
  latestWeightKg?: number | null;
  latestWeightRecordedAt?: string | null;
  /** QA R116-P5-07: the hospital that weighed the patient, when it is not the one reading. */
  latestWeightHospitalName?: string | null;
}

export type AllergySeverity = 'MILD' | 'MODERATE' | 'SEVERE' | 'LIFE_THREATENING' | 'UNKNOWN';

export interface StoryboardAllergy {
  id: string;
  /** Hospital that recorded the allergy (E9 #56 provenance). */
  hospitalId?: string | null;
  hospitalName?: string | null;
  allergenDisplay: string;
  allergenCode?: string | null;
  severity?: AllergySeverity | null;
  verificationStatus?: string | null;
  reaction?: string | null;
}

export interface StoryboardProblem {
  id: string;
  /** Hospital that recorded the problem (E9 #59 provenance). */
  hospitalId?: string | null;
  hospitalName?: string | null;
  problemDisplay: string;
  problemCode?: string | null;
  icdVersion?: string | null;
  status?: string | null;
  severity?: string | null;
  chronic: boolean;
  onsetDate?: string | null;
}

export interface StoryboardActiveEncounter {
  id: string;
  code?: string | null;
  encounterType?: string | null;
  status?: string | null;
  encounterDate?: string | null;
  departmentName?: string | null;
  staffFullName?: string | null;
  roomAssignment?: string | null;
  chiefComplaint?: string | null;
}

export interface StoryboardDirective {
  id: string;
  directiveType?: string | null;
  status?: string | null;
  effectiveDate?: string | null;
  expirationDate?: string | null;
  description?: string | null;
}

export interface StoryboardCodeStatus {
  status?: string | null;
  directives?: StoryboardDirective[] | null;
}

export interface PatientStoryboard {
  isolationPrecautions?: import('./isolation.service').IsolationPrecautionType[];
  patient: StoryboardPatientHeader;
  allergies: StoryboardAllergy[];
  problems: StoryboardProblem[];
  activeEncounter?: StoryboardActiveEncounter | null;
  /** QA D252: the latest finished visit, sent only when none is open. */
  lastEncounter?: StoryboardActiveEncounter | null;
  codeStatus?: StoryboardCodeStatus | null;
  hasHighSeverityAllergy: boolean;
  hasChronicProblem: boolean;
  /** QA D504 — the patient's sharing opt-out held back other hospitals' allergies. */
  allergiesWithheld?: boolean;
  /** QA D504 — the opt-out held back other hospitals' rows from every clinical list on this read. */
  recordsWithheld?: boolean;
  /** E9 #64 — problems withheld under D3, per recording hospital. */
  restrictedRows?: RestrictedRows[];
  hospitalId?: string | null;
  hospitalName?: string | null;
  generatedAt?: string | null;
}

/**
 * R116-RT1-M1: what the dispense form reads about the patient, for a role that fills orders without
 * reading the chart (the pharmacy verifier): no blood group, problem, visit or directive.
 */
export interface DispensePatientStrip {
  patientId: string;
  dateOfBirth?: string | null;
  ageYears?: number | null;
  gender?: string | null;
  latestWeightKg?: number | null;
  latestWeightRecordedAt?: string | null;
  /** QA R116-P5-07: the hospital the weight was taken at, when not the dispensing one. */
  latestWeightHospitalName?: string | null;
  allergies: Pick<StoryboardAllergy, 'id' | 'allergenDisplay' | 'severity'>[];
  allergiesWithheld: boolean;
}

/** The part of the storyboard the patient-safety header shows. */
export type PatientSafetySummary = Pick<
  PatientStoryboard,
  'patient' | 'allergies' | 'allergiesWithheld' | 'recordsWithheld'
>;

/**
 * Calls {@code GET /api/patients/:patientId/storyboard}. The auth
 * interceptor prepends {@code /api} to relative URLs.
 */
@Injectable({ providedIn: 'root' })
export class StoryboardService {
  private readonly http = inject(HttpClient);

  getStoryboard(patientId: string, hospitalId?: string | null): Observable<PatientStoryboard> {
    let params = new HttpParams();
    if (hospitalId) {
      params = params.set('hospitalId', hospitalId);
    }
    // QA D1524: a side panel's read; a 403 costs the banner, never the chart (background request).
    return this.http.get<PatientStoryboard>(`/patients/${patientId}/storyboard`, {
      params,
      ...backgroundRequestOptions(),
    });
  }

  /** The dispense form's strip, for a prescription on the active hospital's work queue. */
  getDispenseStrip(prescriptionId: string, patientId: string): Observable<PatientSafetySummary> {
    return this.http
      .get<{
        data: DispensePatientStrip;
      }>(
        `/pharmacy/dispense/prescription/${prescriptionId}/patient/${patientId}/strip`,
        backgroundRequestOptions(),
      )
      .pipe(
        map(({ data }) => ({
          patient: {
            id: data.patientId,
            dateOfBirth: data.dateOfBirth,
            ageYears: data.ageYears,
            gender: data.gender,
            latestWeightKg: data.latestWeightKg,
            latestWeightRecordedAt: data.latestWeightRecordedAt,
            latestWeightHospitalName: data.latestWeightHospitalName ?? null,
          },
          allergies: data.allergies,
          allergiesWithheld: data.allergiesWithheld,
        })),
      );
  }
}
