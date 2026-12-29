import { SensitivityCategory, SensitivityTag } from '../shared/sensitivity/sensitivity-category';
import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, catchError, forkJoin, map, of } from 'rxjs';

import { birthDateQuery, emailQuery, isCompactDate } from '../shared/patient-query';
import { compactBody } from '../shared/identifier-body';
import type { NationalUniqueIdChange } from '../patients/national-unique-id';
import type {
  NationalHealthCodeChange,
  NationalHealthCodeWarning,
} from '../patients/national-health-code';
import type { NotificationDeliveryStatus } from '../shared/delivery-warnings';
import type { BloodGroupStatus } from '../shared/blood-group-status/blood-group-status';
import type { ServerRowAction } from '../shared/server-actions';

/** QA r70 D3206: a patient's pending portal activation code (server clock, no zone). */
export interface PortalActivationCode {
  assignmentId: string;
  confirmationCode: string;
  expiresAt?: string | null;
}

/** QA D4712: what became of the latest activation SMS (the provider's delivery receipts). */
export interface PortalActivationSmsStatus {
  invitationConfirmed?: boolean;
  /** ACCEPTED, MESSAGE_WAITING, DELIVERED_TO_NETWORK, DELIVERY_UNCERTAIN, DELIVERED_TO_TERMINAL, DELIVERY_IMPOSSIBLE, NO_RECEIPT. */
  state: string;
  acceptedAt?: string | null;
  /** Masked by the server (+226*****56); never the full number. */
  recipient?: string | null;
  /** False when no receipt can ever arrive (no public callback configured, or no message id). */
  receiptsTracked: boolean;
  /** The desk should not count on the SMS: point to « Afficher le code ». */
  unconfirmed: boolean;
  /** Still inside the confirmation window. */
  awaiting: boolean;
}

/**
 * QA R108-01: what the desk's « Compte portail » card may show and offer, as the server decides it
 * (GET /patients/{id}/portal-activation; 404 only for a patient not registered at the acting hospital). NONE: no
 * invitation at the acting hospital the desk may see;
 * the card then reads nothing more. `availableActions` lists REVEAL_CODE and RESEND_ACTIVATION when their endpoints
 * take them (shared/server-actions.ts `serverAllows`).
 */
export interface PortalActivationState {
  invitation: 'NONE' | 'PENDING' | 'CONFIRMED';
  availableActions?: readonly ServerRowAction[] | null;
  /** The latest activation SMS; null when none was tracked or there is no invitation. */
  sms?: PortalActivationSmsStatus | null;
}

export interface PatientAddressHistoryEntry {
  id: string;
  /** The composed address line as it stood. */
  address?: string;
  city?: string;
  country?: string;
  /** When this address stopped being current. */
  replacedAt: string;
}

/** QA D926: the demographics PATCH /patients/{id} corrects (null or absent = unchanged). */
export interface PatientDemographicsPatch {
  firstName?: string;
  middleName?: string;
  lastName?: string;
  dateOfBirth?: string;
  gender?: string;
  phoneNumberPrimary?: string;
  phoneNumberSecondary?: string;
  email?: string;
  addressLine1?: string;
  addressLine2?: string;
  city?: string;
  state?: string;
  country?: string;
  /** QA D1036: the postal code (the record's `zipCode`). */
  postalCode?: string;
  /** QA D1036: self-reported, correctable. */
  ethnicity?: string;
  /** QA D1036: A, B, AB or O with its Rhesus sign. */
  bloodType?: string;
  emergencyContactName?: string;
  emergencyContactPhone?: string;
  emergencyContactRelationship?: string;
  /** QA r70 D3223: the personal past medical history (doctor, nurse or midwife only). */
  medicalHistorySummary?: string;
}

export interface PatientResponse {
  /**
   * D-SMS-1: only on the answer to an edit that changed the primary phone. False when the record
   * was saved and the linked sign-in account kept its own number (`accountPhoneSyncIssue` says why).
   */
  accountPhoneSynced?: boolean | null;
  accountPhoneSyncIssue?:
    | 'PHONE_ON_ANOTHER_ACCOUNT'
    | 'STAFF_ACCOUNT'
    | 'ACCOUNT_HAS_ITS_OWN_NUMBER'
    | 'ACCOUNT_ACTIVE_VERIFY_REQUIRED'
    | 'NOT_A_SIGN_IN_NUMBER'
    | null;
  nationalUniqueIdMasked?: string | null;
  /** The end of the national health code; the whole code is read through its audited reveal. */
  nationalHealthCodeMasked?: string | null;
  id: string;
  /** QA D504 — the patient's sharing opt-out held back other hospitals' allergies. */
  allergiesWithheld?: boolean;
  /** QA D504 — the opt-out held back other hospitals' rows from every clinical list on this read. */
  recordsWithheld?: boolean;
  firstName: string;
  lastName: string;
  middleName?: string;
  dateOfBirth?: string;
  gender?: string;
  address?: string;
  addressLine1?: string;
  addressLine2?: string;
  city?: string;
  state?: string;
  zipCode?: string;
  country?: string;
  /** Self-reported free text (Tier 2 item 38). */
  ethnicity?: string;
  phoneNumberPrimary?: string;
  phoneNumberSecondary?: string;
  email?: string;
  emergencyContactName?: string;
  emergencyContactPhone?: string;
  emergencyContactRelationship?: string;
  /** The group typed on the chart: declared, never verified. Show it through `bloodGroup`. */
  bloodType?: string;
  /** QA D3901: the declared group beside the laboratory's confirmed one (and the antibody flag on a chart read). */
  bloodGroup?: BloodGroupStatus | null;
  allergies?: string;
  medicalHistorySummary?: string;
  preferredPharmacy?: string;
  careTeamNotes?: string;
  chronicConditions?: string[];
  mrn?: string;
  displayName?: string;
  username?: string;
  hospitalId?: string;
  hospitalName?: string;
  departmentId?: string;
  departmentName?: string;
  organizationId?: string;
  active: boolean;
  /** QA D1488: a death is on record. `active` is the administrative flag, not this. */
  deceased?: boolean;
  deceasedAt?: string | null;
  /** A doctor has disputed the death at this hospital: care is permitted here pending review. */
  deathDisputed?: boolean;
  /**
   * False when the record reaches this facility from another organisation: its identity, contact details and
   * standing are changed by its home facility only, and the server refuses such a change from here.
   */
  demographicsEditable?: boolean;
  /** E8 #54 — every read of this chart needs a live break-the-glass session. */
  chartRestricted?: boolean;
  chartRestrictionReason?: string | null;
  chartRestrictedAt?: string | null;
  createdAt?: string;
  updatedAt?: string;
  /** Non-null iff the patient has a photo (P3 #21). The binary comes from
   *  the authenticated GET /patients/{id}/photo endpoint — fetched as a
   *  blob, never an <img src> URL (those requests carry no bearer token). */
  photoUpdatedAt?: string | null;
  /** Populated by doctor-specific endpoints */
  lastEncounterDate?: string;
  lastLocation?: string;
}

export interface PatientCreateRequest extends NationalUniqueIdChange, NationalHealthCodeChange {
  duplicateReviewReason?: string;
  userId: string;
  hospitalId: string;
  firstName: string;
  lastName: string;
  middleName?: string;
  dateOfBirth?: string;
  gender?: string;
  address?: string;
  addressLine1?: string;
  addressLine2?: string;
  city?: string;
  state?: string;
  zipCode?: string;
  country?: string;
  /** Self-reported free text (Tier 2 item 38). */
  ethnicity?: string;
  phoneNumberPrimary: string;
  phoneNumberSecondary?: string;
  /** Optional — phone-first: most patients register with a phone number only. */
  email?: string;
  /** Id of a confirmed SMS OTP challenge for phoneNumberPrimary (stamps phoneVerifiedAt). */
  phoneVerificationId?: string;
  emergencyContactName?: string;
  emergencyContactPhone?: string;
  emergencyContactRelationship?: string;
  bloodType?: string;
  allergies?: string;
  medicalHistorySummary?: string;
  preferredPharmacy?: string;
  careTeamNotes?: string;
  chronicConditions?: string[];
  organizationId?: string;
  departmentId?: string;
  isActive?: boolean;
}

/* ── Structured chart data ─────────────────────────────────── */

export type AllergySeverity = 'MILD' | 'MODERATE' | 'SEVERE' | 'LIFE_THREATENING' | 'UNKNOWN';
export type AllergyVerificationStatus =
  'UNCONFIRMED' | 'PROVISIONAL' | 'CONFIRMED' | 'REFUTED' | 'ENTERED_IN_ERROR';

export interface PatientAllergy {
  id: string;
  patientId: string;
  hospitalId?: string;
  hospitalName?: string;
  allergenDisplay: string;
  allergenCode?: string;
  category?: string;
  severity?: AllergySeverity;
  verificationStatus?: AllergyVerificationStatus;
  reaction?: string;
  reactionNotes?: string;
  onsetDate?: string;
  lastOccurrenceDate?: string;
  recordedDate?: string;
  active?: boolean;
  /**
   * QA r117 (RT-N): false when the row is history only (deactivated, refuted or
   * entered in error). The server decides; a list of current allergies reads this.
   */
  countsAsCurrent?: boolean;
  /** QA D1242: why and when the entry was deactivated (kept, shown on the inactive row). */
  deactivationReason?: string | null;
  deactivatedAt?: string | null;
  recordedBy?: string;
  createdAt?: string;
  updatedAt?: string;
}

export interface PatientAllergyRequest {
  hospitalId?: string;
  allergenDisplay: string;
  allergenCode?: string;
  category?: string;
  severity?: AllergySeverity;
  verificationStatus?: AllergyVerificationStatus;
  reaction?: string;
  reactionNotes?: string;
  onsetDate?: string;
  active?: boolean;
  /**
   * QA r117 (RT-N): required by the server when an edit marks a current allergy refuted or
   * entered in error; the allergy is then deactivated with this reason.
   */
  reason?: string;
  /**
   * Review of #1833: the stated intent to reactivate an inactive allergy. The server refuses
   * `active: true` on an inactive row without it (a dialog opened before the row was deactivated).
   */
  reactivate?: boolean;
}

export type ProblemStatus = 'ACTIVE' | 'RESOLVED' | 'INACTIVE' | 'RECURRENCE';
export type ProblemSeverity = 'UNKNOWN' | 'MILD' | 'MODERATE' | 'SEVERE' | 'LIFE_THREATENING';

export interface PatientProblem {
  id: string;
  patientId: string;
  hospitalId?: string;
  hospitalName?: string;
  problemCode?: string;
  problemDisplay: string;
  icdVersion?: string;
  status?: ProblemStatus;
  severity?: ProblemSeverity;
  onsetDate?: string;
  resolvedDate?: string;
  recordedBy?: string;
  notes?: string;
  supportingEvidence?: string;
  chronic?: boolean;
  diagnosisCodes?: string[];
  /** When the problem was last recorded or reviewed (server time). */
  lastReviewedAt?: string | null;
  /** QA D1240: removed from the chart as entered in error. */
  enteredInError?: boolean;
  /** QA D2730: the sensitive category set on this entry itself. */
  sensitivityCategory?: SensitivityCategory | null;
  /** QA D2730: what governs: the entry's tag, else the category of the visit it was recorded in. */
  effectiveSensitivityCategory?: SensitivityCategory | null;
}

export interface PatientDiagnosisRequest {
  hospitalId: string;
  /** QA D2730: left out, the entry takes the category of the visit it is recorded in. */
  sensitivityCategory?: SensitivityCategory | null;
  problemDisplay: string;
  problemCode?: string;
  icdVersion?: string;
  status?: ProblemStatus;
  severity?: ProblemSeverity;
  onsetDate?: string;
  notes?: string;
  chronic?: boolean;
  changeReason?: string;
  resolvedDate?: string;
}

export type ChartSectionType =
  | 'DIAGNOSIS'
  | 'PROBLEM'
  | 'ALLERGY'
  | 'MEDICAL_HISTORY'
  | 'SURGICAL_HISTORY'
  | 'SOCIAL_HISTORY'
  | 'FAMILY_HISTORY'
  | 'HOSPITALIZATION'
  | 'IMMUNIZATION'
  | 'CARE_PLAN'
  | 'MEDICATION'
  | 'NOTE'
  | 'OTHER';

export interface ChartUpdateSection {
  sectionType: ChartSectionType;
  display?: string;
  narrative?: string;
  status?: string;
  severity?: string;
  occurredOn?: string;
}

export interface ChartUpdate {
  notifyCareTeam?: boolean;
  id: string;
  patientId: string;
  versionNumber: number;
  updateReason: string;
  summary?: string;
  sectionCount?: number;
  attachmentCount?: number;
  recordedAt: string;
  recordedByName?: string;
  recordedByRole?: string;
  /** E9 #61 — the hospital that recorded the update; equals the active hospital for a local one. */
  hospitalId?: string;
  hospitalName?: string;
  sections?: (ChartUpdateSection & { id: string })[];
}

export interface ChartUpdateRequest {
  hospitalId: string;
  updateReason: string;
  summary?: string;
  notifyCareTeam?: boolean;
  sections?: ChartUpdateSection[];
}

/**
 * Provenance and clinical detail the backend stamps on every timeline row.
 *
 * E8 #50: a clinician must be able to tell, without clicking, which hospital a
 * row came from and who treated the patient. The backend has always sent this;
 * until now the interface declared no `metadata` field, so it arrived on the
 * wire and was discarded here.
 */
export interface TimelineEntryMetadata {
  /** QA D1423: on an ALLERGY entry, false when the allergy was deactivated. */
  active?: boolean;
  /** QA r117 (RT-N): on an ALLERGY entry, false when it is refuted or entered in error too. */
  countsAsCurrent?: boolean;
  /** On an ALLERGY entry, its verification status. */
  verificationStatus?: string;
  /** Hospital the row belongs to — present on local rows too, not just foreign ones. */
  sourceHospitalName?: string;
  sourceHospitalId?: string;
  /** True when the row came from a hospital other than the caller's active one. */
  foreign?: boolean;
  /**
   * Who treated the patient: the attending on an encounter, the prescriber
   * on a prescription, the ORDERING clinician on a lab result. Never the
   * releaser — that is often not a person ("Autoverification") and is not
   * who treated anyone.
   */
  clinician?: string;
  department?: string;
  status?: string;
  [key: string]: unknown;
}

/**
 * E9 #64 — what a read withheld under decision D3: rows recorded at another
 * hospital in a sensitive category, with no live break-the-glass session.
 * Only where and how many; the rows themselves stay behind the declaration.
 */
export interface RestrictedRows {
  hospitalId?: string | null;
  hospitalName?: string | null;
  /** Absent for rows that carry no department (problems). */
  departmentName?: string | null;
  count: number;
}

export interface TimelineEntry {
  entryId: string;
  category: string;
  occurredAt: string;
  summary: string;
  sensitive: boolean;
  metadata?: TimelineEntryMetadata;
}

/**
 * B6 — one row of `GET /patients/{patientId}/lab-results`
 * (PatientLabResultController → PatientLabResultResponseDTO). Field names are
 * copied from that DTO, not guessed.
 *
 * `@JsonInclude(NON_NULL)` on the DTO means every optional below is genuinely
 * absent when null.
 *
 * `value` is NOT a pending test. `PatientLabResultServiceImpl.toResponse`
 * drops `value`, `unit`, `referenceRange`, `performedBy` and `notes` only
 * under `redactUnreleased`, which is the PATIENT path; this staff path always
 * sets them, preliminary analyzer values included. `released` is the only
 * flag that says whether the laboratory has released the row (`status` then
 * reads `PENDING`), and it is what the chart keys its pending rendering on.
 */
export interface PatientLabResult {
  id: string;
  testName: string;
  testCode?: string;
  value?: string;
  unit?: string;
  referenceRange?: string;
  /** QA D5020: an administrator's copy; the value cell reads « Non affiché ». */
  valueWithheld?: boolean;
  /** NORMAL | ABNORMAL | ABNORMAL_LOW | ABNORMAL_HIGH | CRITICAL | PENDING | UNKNOWN (not interpreted, D31). */
  status?: string;
  released: boolean;
  /** QA D1016 (round 18): a released value that replaces an earlier released one. */
  corrected?: boolean;
  /**
   * No configured reference range is in this result's unit, so nothing
   * graded it: a NORMAL status then only means no abnormal flag was recorded.
   */
  unitMismatch?: boolean;
  /** QA D1394: a range applies but the value does not settle a grade against it. */
  gradeUnknown?: boolean;
  collectedAt?: string;
  resultedAt?: string;
  orderedBy?: string;
  performedBy?: string;
  category?: string;
  notes?: string;
  hospitalId?: string;
  hospitalName?: string;
}

/** QA D1380: entries per page of the audited doctor timeline. */
export const DOCTOR_TIMELINE_PAGE_SIZE = 50;

export interface PatientTimeline {
  patientId: string;
  patientName: string;
  accessReason: string;
  entries: TimelineEntry[];
  /** QA D1380: every entry the filters keep, across every page (never the page's length). */
  totalEntries: number;
  /** QA D1380: the 0-based page of entries returned. */
  page?: number | null;
  /** QA D1380: entries per page. */
  pageSize?: number | null;
  generatedAt: string;
  /** E9 #64 — empty in-hospital and under a live break-the-glass session. */
  restrictedRows?: RestrictedRows[];
  /** QA D504 — the patient's sharing opt-out held back other hospitals' allergies. */
  allergiesWithheld?: boolean;
  /** QA D504 — the opt-out held back other hospitals' rows from every clinical list on this read. */
  recordsWithheld?: boolean;
}

/** SMS OTP challenge issued by POST /patients/phone-verification. */
export interface PhoneVerificationChallenge {
  challengeId: string;
  maskedPhone: string | null;
  expiresAt: string;
  verified: boolean;
}

/** Masked cross-hospital match returned by GET /patients/registration-match. */
export interface RegistrationMatch {
  patientId: string;
  fullName: string | null;
  birthYear: number | null;
  gender: string | null;
  maskedPhone: string | null;
  maskedEmail: string | null;
  hospitalCount: number;
  alreadyRegisteredHere: boolean;
  /**
   * PHONE / EMAIL: the typed contact is on file. IDENTITY (QA D1064): the same
   * name and date of birth at another hospital of the organisation, whatever
   * the phone.
   */
  matchedOn: 'PHONE' | 'EMAIL' | 'IDENTITY';
  /**
   * QA D1061: true when the record has the typed name and date of birth, false
   * when it only shares the contact (a parent's phone on a child's
   * registration), null when the request carried no name or date of birth.
   */
  sameIdentity?: boolean | null;
}

/** The registration-match request: a contact, and/or the identity (QA D1064). */
export interface RegistrationMatchQuery {
  email?: string;
  phone?: string;
  hospitalId?: string;
  firstName?: string;
  lastName?: string;
  /** yyyy-MM-dd */
  dateOfBirth?: string;
  /**
   * With the names and date of birth: a record held by another organisation is
   * proposed only when they and the phone or national ID typed all match it.
   */
  nationalUniqueId?: string;
}

export interface AllergyListResult {
  items: PatientAllergy[];
  withheld: boolean;
}

/**
 * QA D504 — a clinical read plus whether the patient's sharing opt-out held
 * other hospitals' rows back from it (`X-Records-Withheld: OTHER_HOSPITALS`).
 */
export interface WithheldResult<T> {
  items: T;
  withheld: boolean;
}

/** QA D504 — reads the opt-out signal off a clinical list response. */
export function recordsWithheld(headers: { get(name: string): string | null }): boolean {
  return headers.get('X-Records-Withheld') === 'OTHER_HOSPITALS';
}

/** How many patients a birth-date or e-mail search asks for (QA D1274). */
const FIELD_SEARCH_SIZE = 20;

/** Every source's patients, each once, in source order (a failed source reads as none). */
function mergeSources(sources: Observable<PatientResponse[]>[]): Observable<PatientResponse[]> {
  if (sources.length === 1) return sources[0];
  return forkJoin(sources).pipe(
    map((lists) => {
      const seen = new Set<string>();
      const out: PatientResponse[] = [];
      for (const p of lists.flat()) {
        if (p && !seen.has(p.id)) {
          seen.add(p.id);
          out.push(p);
        }
      }
      return out;
    }),
  );
}

interface TermSearchParams {
  hospitalId?: string;
  size?: number;
  includeInactive?: boolean;
}

/** The search by birth date or e-mail `term` calls for, or null (a failure reads as no match). */
function fieldSearch(
  patients: Pick<PatientService, 'search'>,
  term: string,
  params: TermSearchParams,
): Observable<PatientResponse[]> | null {
  const dob = birthDateQuery(term);
  const email = dob ? null : emailQuery(term);
  if (!dob && !email) return null;
  return patients
    .search({ ...params, dob: dob ?? undefined, email: email ?? undefined })
    .pipe(catchError(() => of([] as PatientResponse[])));
}

/**
 * QA D1274 (D1253 sibling, round 27): a patient typeahead's search. The term
 * is searched as a name (the server also matches it as an MRN or a phone
 * number) within the hospital scope and, when it is a birth date (ISO,
 * 15/03/2020, 15-03-2020, 15032020) or an e-mail (or a piece of one), by that
 * field too; the results are merged, each patient once. A birth date used to
 * be sent only as a name, and found nobody in any format. A failed source
 * reads as no match.
 */
export function searchPatientsByTerm(
  patients: Pick<PatientService, 'search'>,
  term: string,
  params: TermSearchParams,
): Observable<PatientResponse[]> {
  // A day-first or ISO date is never a name; eight digits are a phone number too.
  const asName =
    birthDateQuery(term) && !isCompactDate(term)
      ? null
      : patients
          .search({ ...params, name: term })
          .pipe(catchError(() => of([] as PatientResponse[])));
  const sources = [asName, fieldSearch(patients, term, params)].filter(
    (o): o is Observable<PatientResponse[]> => o !== null,
  );
  return mergeSources(sources);
}

@Injectable({ providedIn: 'root' })
export class PatientService {
  private readonly http = inject(HttpClient);

  checkNationalUniqueId(nationalUniqueId: string, excludePatientId?: string) {
    return this.http.post<import('../patients/national-unique-id').NationalUniqueIdWarning>(
      '/patients/national-unique-id/check',
      { nationalUniqueId, excludePatientId },
    );
  }

  searchNationalUniqueId(nationalUniqueId: string): Observable<PatientResponse[]> {
    return this.http.post<PatientResponse[]>('/patients/national-unique-id/search', {
      nationalUniqueId,
    });
  }

  revealNationalUniqueId(patientId: string) {
    return this.http.post<{ nationalUniqueId: string | null }>(
      `/patients/national-unique-id/${patientId}/reveal`,
      {},
    );
  }

  /** Whether another patient of the hospital already holds this national health code (in the body, never a URL). */
  checkNationalHealthCode(nationalHealthCode: string, excludePatientId?: string) {
    return this.http.post<NationalHealthCodeWarning>('/patients/national-health-code/check', {
      nationalHealthCode,
      excludePatientId,
    });
  }

  /** The patients of the hospital who hold exactly this national health code: identity only. */
  searchNationalHealthCode(nationalHealthCode: string): Observable<PatientResponse[]> {
    return this.http.post<PatientResponse[]>('/patients/national-health-code/search', {
      nationalHealthCode,
    });
  }

  /** The whole national health code of one patient; the server audits the read. */
  revealNationalHealthCode(patientId: string) {
    return this.http.post<{ nationalHealthCode: string | null }>(
      `/patients/national-health-code/${patientId}/reveal`,
      {},
    );
  }

  bloodGroupCandidates(search: string): Observable<PatientResponse[]> {
    type Candidate = Pick<PatientResponse, 'firstName' | 'lastName' | 'mrn' | 'bloodType'> & {
      patientId: string;
    };
    return this.http
      .post<Candidate[]>('/patients/blood-group-picker', { search })
      .pipe(
        map((rows) =>
          rows.map(({ patientId, ...row }) => ({ ...row, id: patientId, active: true })),
        ),
      );
  }

  list(hospitalId?: string, search?: string): Observable<PatientResponse[]> {
    let params = new HttpParams();
    if (hospitalId) params = params.set('hospitalId', hospitalId);
    // QA D3750: the typed term (a name, a phone number, an MRN…) is posted in the body, never put
    // in the URL; the hospital scope stays in the query. Without a term it is the plain list.
    const term = search?.trim();
    const listed = term
      ? this.http.post<PatientResponse[]>('/patients/term-search', { search: term }, { params })
      : this.http.get<PatientResponse[]>('/patients', { params });
    // QA D1274: a typed birth date or e-mail is also asked of the search that
    // answers it by that field (the 11 hand-written typeaheads call list()).
    const byField = search ? this.fieldMatches(search, hospitalId) : null;
    return byField ? mergeSources([listed, byField]) : listed;
  }

  /** The search by birth date or e-mail a term calls for, or null (failures read as no match). */
  private fieldMatches(term: string, hospitalId?: string): Observable<PatientResponse[]> | null {
    return fieldSearch(this, term, { hospitalId, size: FIELD_SEARCH_SIZE, includeInactive: true });
  }

  /** Superseded addresses, newest move first (Tier 2 item 38). */
  addressHistory(id: string): Observable<PatientAddressHistoryEntry[]> {
    return this.http.get<PatientAddressHistoryEntry[]>(`/patients/${id}/address-history`);
  }

  /** Tier 2 item 44 — the chart's record download (was print-only). */
  /** The FHIR bundle export, for another system to import. Kept for interop; the chart button downloads the PDF. */
  downloadFhirRecord(id: string): Observable<Blob> {
    return this.http.get(`/patients/${id}/fhir-record`, { responseType: 'blob' });
  }

  /** The chart as a printable PDF: same roles, scope and export audit as the FHIR bundle. */
  downloadRecordPdf(id: string): Observable<Blob> {
    return this.http.get(`/patients/${id}/record.pdf`, { responseType: 'blob' });
  }

  /**
   * QA r70 D3206: the patient's pending portal activation code, shown to the desk of the acting hospital to hand
   * over in person (audited server-side; never stored here).
   */
  revealPortalActivationCode(id: string): Observable<PortalActivationCode> {
    return this.http.post<PortalActivationCode>(`/patients/${id}/portal-activation/code`, null);
  }

  /** QA r70 D3206: re-send the patient's portal activation (e-mail and SMS); answers the delivery report. */
  resendPortalActivation(id: string): Observable<NotificationDeliveryStatus[]> {
    return this.http.post<NotificationDeliveryStatus[]>(
      `/patients/${id}/portal-activation/resend`,
      null,
    );
  }

  /**
   * QA R108-01: the desk card's state: the invitation's stage, the actions the server takes now and the latest
   * activation SMS (QA D4712). Replaces the card's read of `/sms-status`, which answered 404 on load for every
   * patient without an invitation at the acting hospital.
   */
  getPortalActivationState(id: string): Observable<PortalActivationState> {
    return this.http.get<PortalActivationState>(`/patients/${id}/portal-activation`);
  }

  getById(id: string, hospitalId?: string): Observable<PatientResponse> {
    let params = new HttpParams();
    if (hospitalId) params = params.set('hospitalId', hospitalId);
    return this.http.get<PatientResponse>(`/patients/${id}`, { params });
  }

  create(req: PatientCreateRequest): Observable<PatientResponse> {
    return this.http.post<PatientResponse>('/patients', req);
  }

  update(id: string, req: Partial<PatientCreateRequest>): Observable<PatientResponse> {
    return this.http.put<PatientResponse>(`/patients/${id}`, req);
  }

  /**
   * QA D926: the desk corrects a chart's identity, contact and guardian.
   * PATCH: a field left out is unchanged; a required one sent blank is refused.
   */
  patchDemographics(
    id: string,
    req: PatientDemographicsPatch & NationalUniqueIdChange & NationalHealthCodeChange,
  ): Observable<PatientResponse> {
    return this.http.patch<PatientResponse>(`/patients/${id}`, req);
  }

  lookup(params: {
    identifier?: string;
    email?: string;
    phone?: string;
    mrn?: string;
    hospitalId?: string;
  }): Observable<PatientResponse[]> {
    // The identifiers travel in the body, never in the URL (logs, history, telemetry).
    let httpParams = new HttpParams();
    if (params.hospitalId) httpParams = httpParams.set('hospitalId', params.hospitalId);
    const body = compactBody({
      identifier: params.identifier,
      email: params.email,
      phone: params.phone,
      mrn: params.mrn,
    });
    return this.http.post<PatientResponse[]>('/patients/lookup', body, { params: httpParams });
  }

  /**
   * Exact email/phone match across ALL hospitals for the registration form.
   * Returns a masked, privacy-minimal projection — link via POST /registrations.
   */
  registrationMatch(params: RegistrationMatchQuery): Observable<RegistrationMatch[]> {
    let httpParams = new HttpParams();
    if (params.hospitalId) httpParams = httpParams.set('hospitalId', params.hospitalId);
    // QA D1061 / D1064: the identity, so a record is told apart from one that
    // only shares the phone, and found at another hospital when the phone differs.
    // What the form has typed travels in the body, never in the URL.
    const body = compactBody({
      email: params.email,
      phone: params.phone,
      firstName: params.firstName,
      lastName: params.lastName,
      dateOfBirth: params.dateOfBirth,
      nationalUniqueId: params.nationalUniqueId,
    });
    return this.http.post<RegistrationMatch[]>('/patients/registration-match', body, {
      params: httpParams,
    });
  }

  /* ── SMS phone verification (IKODDI OTP) ── */

  phoneVerificationAvailability(): Observable<{ available: boolean }> {
    return this.http.get<{ available: boolean }>('/patients/phone-verification/availability');
  }

  requestPhoneVerification(phoneNumber: string): Observable<PhoneVerificationChallenge> {
    return this.http.post<PhoneVerificationChallenge>('/patients/phone-verification', {
      phoneNumber,
    });
  }

  /**
   * QA D4806 (r82): register the patient on the person's existing account (a staff member of another
   * hospital), after the code sent to that account's phone was read back and the identity document checked.
   */
  registerOnExistingAccount(body: {
    identifier: string;
    phoneVerificationId: string;
    documentType: string;
    documentReference: string;
    identityConfirmed: boolean;
    patient: PatientCreateRequest;
  }): Observable<{ id: string }> {
    return this.http.post<{ id: string }>('/patients/existing-account', body);
  }

  confirmPhoneVerification(
    challengeId: string,
    code: string,
  ): Observable<PhoneVerificationChallenge> {
    return this.http.post<PhoneVerificationChallenge>('/patients/phone-verification/confirm', {
      challengeId,
      code,
    });
  }

  /**
   * Hospital-scoped free search (POST /patients/search) — name/MRN/birth date/phone/email in the
   * body, never in the URL; the scope and the page size stay in the query.
   */
  search(params: {
    name?: string;
    mrn?: string;
    /** QA D1274: a birth date, yyyy-mm-dd (birthDateQuery reads the desk's formats). */
    dob?: string;
    phone?: string;
    email?: string;
    hospitalId?: string;
    size?: number;
    /** Also match records that are switched off (an admitted patient still needs care). */
    includeInactive?: boolean;
  }): Observable<PatientResponse[]> {
    let httpParams = new HttpParams();
    if (params.hospitalId) httpParams = httpParams.set('hospitalId', params.hospitalId);
    if (params.size) httpParams = httpParams.set('size', params.size);
    if (params.includeInactive) httpParams = httpParams.set('includeInactive', 'true');
    const body = compactBody({
      name: params.name,
      dob: params.dob,
      mrn: params.mrn,
      phone: params.phone,
      email: params.email,
    });
    return this.http.post<PatientResponse[]>('/patients/search', body, { params: httpParams });
  }

  /* ── Allergies ── */

  /**
   * QA D504 — `withheld` is true when the patient's sharing opt-out keeps other
   * hospitals' allergies out of this list, so the chart never reads an empty
   * list as "no allergies".
   */
  listAllergies(patientId: string, hospitalId?: string): Observable<AllergyListResult> {
    let params = new HttpParams();
    if (hospitalId) params = params.set('hospitalId', hospitalId);
    return this.http
      .get<PatientAllergy[]>(`/patients/${patientId}/allergies`, { params, observe: 'response' })
      .pipe(
        map((res) => ({
          items: res.body ?? [],
          withheld: recordsWithheld(res.headers),
        })),
      );
  }

  addAllergy(patientId: string, req: PatientAllergyRequest): Observable<PatientAllergy> {
    return this.http.post<PatientAllergy>(`/patients/${patientId}/allergies`, req);
  }

  updateAllergy(
    patientId: string,
    allergyId: string,
    req: PatientAllergyRequest,
  ): Observable<PatientAllergy> {
    return this.http.put<PatientAllergy>(`/patients/${patientId}/allergies/${allergyId}`, req);
  }

  deactivateAllergy(
    patientId: string,
    allergyId: string,
    reason: string,
  ): Observable<{ message: string }> {
    return this.http.delete<{ message: string }>(`/patients/${patientId}/allergies/${allergyId}`, {
      body: { reason },
    });
  }

  /* ── Diagnoses / problems ── */

  listDiagnoses(
    patientId: string,
    options?: { hospitalId?: string; includeHistorical?: boolean },
  ): Observable<WithheldResult<PatientProblem[]>> {
    let params = new HttpParams();
    if (options?.hospitalId) params = params.set('hospitalId', options.hospitalId);
    if (options?.includeHistorical) params = params.set('includeHistorical', 'true');
    return this.http
      .get<PatientProblem[]>(`/patients/${patientId}/diagnoses`, { params, observe: 'response' })
      .pipe(map((res) => ({ items: res.body ?? [], withheld: recordsWithheld(res.headers) })));
  }

  addDiagnosis(patientId: string, req: PatientDiagnosisRequest): Observable<PatientProblem> {
    return this.http.post<PatientProblem>(`/patients/${patientId}/diagnoses`, req);
  }

  updateDiagnosis(
    patientId: string,
    diagnosisId: string,
    req: Partial<PatientDiagnosisRequest>,
  ): Observable<PatientProblem> {
    return this.http.put<PatientProblem>(`/patients/${patientId}/diagnoses/${diagnosisId}`, req);
  }

  /** QA D2730: tag one entry of the problem list; null clears the entry's own tag. */
  setDiagnosisSensitivity(
    patientId: string,
    diagnosisId: string,
    category: SensitivityCategory | null,
  ): Observable<SensitivityTag> {
    return this.http.put<SensitivityTag>(
      `/patients/${patientId}/diagnoses/${diagnosisId}/sensitivity`,
      { category },
    );
  }

  deleteDiagnosis(
    patientId: string,
    diagnosisId: string,
    reason: string,
  ): Observable<{ message: string }> {
    return this.http.delete<{ message: string }>(
      `/patients/${patientId}/diagnoses/${diagnosisId}`,
      { body: { reason } },
    );
  }

  /* ── Chart updates ── */

  listChartUpdates(
    patientId: string,
    options?: { hospitalId?: string; page?: number; size?: number },
  ): Observable<WithheldResult<{ content: ChartUpdate[]; totalElements: number }>> {
    let params = new HttpParams();
    if (options?.hospitalId) params = params.set('hospitalId', options.hospitalId);
    if (options?.page !== undefined) params = params.set('page', String(options.page));
    if (options?.size !== undefined) params = params.set('size', String(options.size));
    return this.http
      .get<{ content: ChartUpdate[]; totalElements: number }>(
        `/patients/${patientId}/chart-updates`,
        { params, observe: 'response' },
      )
      .pipe(
        map((res) => ({
          items: res.body ?? { content: [], totalElements: 0 },
          withheld: recordsWithheld(res.headers),
        })),
      );
  }

  createChartUpdate(patientId: string, req: ChartUpdateRequest): Observable<ChartUpdate> {
    return this.http.post<ChartUpdate>(`/patients/${patientId}/chart-updates`, req);
  }

  /* ── Lab results (B6 — staff view of the patient's laboratory record) ── */

  /**
   * `GET /patients/{patientId}/lab-results` — the staff path, so unreleased
   * rows are returned too, carrying `released: false` and `status: 'PENDING'`.
   * Errors are NOT swallowed here: a 403 or an outage must reach the caller's
   * error state rather than render as "this patient has no labs".
   */
  listLabResults(
    patientId: string,
    options?: { hospitalId?: string; limit?: number },
  ): Observable<WithheldResult<PatientLabResult[]>> {
    let params = new HttpParams();
    if (options?.hospitalId) params = params.set('hospitalId', options.hospitalId);
    if (options?.limit !== undefined) params = params.set('limit', String(options.limit));
    return this.http
      .get<PatientLabResult[]>(`/patients/${patientId}/lab-results`, {
        params,
        observe: 'response',
      })
      .pipe(map((res) => ({ items: res.body ?? [], withheld: recordsWithheld(res.headers) })));
  }

  /* ── Doctor timeline (audited access) ── */

  /**
   * One page of the audited timeline (QA D1380): `totalEntries` counts every
   * entry, `page` reads the next ones with the same stated reason.
   */
  getDoctorTimeline(
    patientId: string,
    accessReason: string,
    page = 0,
    maxEvents: number = DOCTOR_TIMELINE_PAGE_SIZE,
  ): Observable<PatientTimeline> {
    return this.http.post<PatientTimeline>(`/patients/${patientId}/doctor-timeline`, {
      accessReason,
      maxEvents,
      page,
    });
  }

  /** E8 #54 — restrict or lift the restriction on a chart (HOSPITAL_ADMIN / SUPER_ADMIN). */
  setChartRestriction(
    id: string,
    restricted: boolean,
    reason?: string,
  ): Observable<PatientResponse> {
    return this.http.post<PatientResponse>(`/patients/${id}/chart-restriction`, {
      restricted,
      reason,
    });
  }
}
