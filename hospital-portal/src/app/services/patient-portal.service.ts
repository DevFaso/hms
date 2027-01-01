import { Injectable, inject } from '@angular/core';
import { currentLocale } from '../shared/i18n/app-locale';
import { HttpClient, HttpResponse } from '@angular/common/http';
import { EMPTY, Observable, map, catchError, of, defer, expand, reduce } from 'rxjs';
import { allRows, PageSlice } from '../shared/all-pages';
import type { AfterVisitSummary as EncounterAfterVisitSummary } from './encounter.service';
import { MobileMoneyOperator } from '../shared/mobile-money-operator';
import type { BloodGroupStatus } from '../shared/blood-group-status/blood-group-status';

/* ── DTOs matching backend PatientPortalController ── */

import { PortalRights } from '../patient-portal/minor-rights';

export interface PatientProfileDTO {
  nationalUniqueIdMasked?: string | null;
  /** The patient id, as the backend sends it. */
  id: string;
  firstName: string;
  lastName: string;
  dateOfBirth: string;
  gender: string;
  email: string;
  /** The record's phone, as the backend names it (the hospital calls this one). */
  phoneNumberPrimary: string;
  /** Structured address fields returned by portal.PatientProfileDTO. */
  addressLine1?: string | null;
  addressLine2?: string | null;
  city?: string | null;
  state?: string | null;
  zipCode?: string | null;
  country?: string | null;
  /** Older profile adapters may still supply a formatted address. */
  address?: string;
  emergencyContactName: string;
  emergencyContactPhone: string;
  emergencyContactRelationship: string;
  insuranceProvider: string;
  insuranceMemberId: string;
  insurancePlan: string;
  bloodType: string;
  /** QA D3901: the declared group beside the laboratory's confirmed one (the newest of any hospital). */
  bloodGroup?: BloodGroupStatus | null;
  allergies: string[];
  preferredLanguage: string;
  primaryCareProvider: string;
  facility: string;
  memberSince: string;
  profileImageUrl: string | null;
  hospitalId?: string;
  hospitalName?: string;
  /** The medical record number at {@link hospitalId}. */
  mrn?: string | null;
  /**
   * QA D841: one entry per hospital the patient is registered at, each with
   * the record number THAT hospital gave them (they quote it at the desk).
   */
  hospitalRecords?: PatientHospitalRecord[];
  /** QA D4269: what the account may do alone, by the patient's age (own profile only). */
  portalRights?: PortalRights | null;
}

/** One hospital registration as the patient profile carries it. */
export interface PatientHospitalRecord {
  hospitalId: string;
  hospitalName?: string | null;
  mrn?: string | null;
}

export interface HealthSummaryDTO {
  profile: PatientProfileDTO;
  recentLabResults: LabResultSummary[];
  currentMedications: MedicationSummary[];
  latestVitals: VitalSignSummary[];
  immunizations: ImmunizationSummary[];
  allergies: string[];
  activeDiagnoses: string[];
  /**
   * QA D1362 (round 31): the server's own count of the patient's current lab
   * results and of their medications (every issued prescription). A card
   * that shows a few rows counts the rest from these, never from the rows it
   * loaded. Null when the server could not count.
   */
  labResultTotal?: number | null;
  medicationTotal?: number | null;
}

/** QA D1213: how many lab results a portal page shows at a time. */
export const LAB_RESULTS_PAGE_SIZE = 20;
/** One page of the history a trend is drawn from: the server's cap (100) less the look-ahead row. */
export const LAB_HISTORY_PAGE_SIZE = 99;
/** The history stops here; a trend needs the ten latest results of one test, not a lifetime of rows. */
export const LAB_HISTORY_MAX_PAGES = 10;

/** The results a trend is drawn from, and whether older ones exist that were not read. */
export interface LabResultHistory {
  items: LabResultSummary[];
  truncated: boolean;
}

/** One page of lab results, and whether an older one exists. */
/** QA D1379: records per `/my-vitals` page. */
export const VITALS_PAGE_SIZE = 10;

/** QA D1379: one page of vital-sign records, flattened, with the server's total of RECORDS. */
export interface VitalsPage {
  items: VitalSignSummary[];
  /** Records on this page (each is one group of readings). */
  records: number;
  total: number;
  page: number;
  size: number;
}

export interface LabResultPage {
  items: LabResultSummary[];
  hasMore: boolean;
}

/** The rows of a page asked for with one look-ahead row (`limit = size + 1`). */
function toLabResultPage(
  rows: LabResultApiResponse[] | null | undefined,
  size: number,
): LabResultPage {
  const mapped = (rows ?? []).map(mapLabResult);
  return { items: mapped.slice(0, size), hasMore: mapped.length > size };
}

export interface LabResultSummary {
  id: string;
  testName: string;
  /** The test's code: results are the same test when they carry the same one. */
  testCode?: string;
  /**
   * The server did not compare the value with the range it sent (another unit,
   * or a value that settles no grade): the range is text, never a scale.
   */
  rangeNotComparable?: boolean;
  result: string;
  referenceRange: string;
  /** PENDING while unreleased, else NORMAL | ABNORMAL | ABNORMAL_LOW | ABNORMAL_HIGH | CRITICAL | UNKNOWN (not interpreted). */
  status: string;
  collectedDate: string;
  /** The lab has released this result; until then the API sends no value at all. */
  released: boolean;
  /** Ordered and awaiting release: show it as expected, never as a normal result. */
  isPending: boolean;
  isAbnormal: boolean;
  /** QA D1016: the laboratory corrected a result it had released; shown as such, never as a new one. */
  corrected?: boolean;
  /**
   * Released, not flagged abnormal, and never compared with a reference range
   * (none is configured in the result's unit): neither normal nor abnormal.
   */
  isUngraded?: boolean;
  unit: string;
  orderedBy: string;
  category: string;
  resultedAt: string;
  /** QA R107-04: the hospital the record came from (the record's own, never the reader's). */
  hospitalName?: string | null;
}

/** Raw shape returned by backend PatientLabResultResponseDTO */
interface LabResultApiResponse {
  id: string;
  testName: string;
  testCode?: string;
  /** Absent entirely while the result is unreleased — the API redacts it. */
  value: string;
  released: boolean;
  unit: string;
  referenceRange: string;
  status: string;
  /** No configured reference range is in the result's unit, so nothing graded it. */
  unitMismatch?: boolean;
  /** QA D1394: a range applies but the value (">1") does not settle a grade against it. */
  gradeUnknown?: boolean;
  collectedAt: string;
  resultedAt: string;
  orderedBy: string;
  category: string;
  /** QA D1016: a released correction of a result the patient may already have read. */
  corrected?: boolean;
  /** E9 provenance: the hospital that resulted the row. */
  hospitalName?: string | null;
}

export interface MedicationSummary {
  stoppedAfterAllergyReview?: boolean;
  id: string;
  medicationName: string;
  dosage: string;
  frequency: string;
  prescribedBy: string;
  startDate: string;
  status: string;
  route: string;
  endDate: string;
  indication: string;
  instructions: string;
  /** QA D1398: as needed (PRN), not on a fixed schedule. */
  asNeeded?: boolean;
  /** QA D1398: the least time, in hours, between two doses of an as-needed medicine. */
  prnMinIntervalHours?: number | null;

  /** Refills the prescriber authorized when writing the prescription. */
  refillsAllowed?: number;
  /** Refills still available under that original authorization. */
  refillsRemaining?: number;
  /** Fills already released by an approved refill request. */
  refillsUsed?: number;
  /** False once the prescription is cancelled, discontinued, or was never signed. */
  refillable?: boolean;
  /**
   * QA D813: why `refillable` is false — CONTROLLED (never renewed from the
   * portal) or NOT_REFILLABLE. The refill request is refused for the same
   * reason, in the same words.
   */
  refillBlockedReason?: 'CONTROLLED' | 'NOT_REFILLABLE' | 'NOT_FILLED_YET' | null;
  /** Where the patient's most recent request stands; absent if they never asked. */
  refillRequestStatus?: RefillRequestStatus;
  refillRequestUpdatedAt?: string;
  /** The provider's note — the reason for a hold or a denial. */
  refillProviderNotes?: string;
  /** True while REQUESTED or PAUSED: a decision is still outstanding. */
  refillRequestOpen?: boolean;
  /** G15: when a fill was marked ready for collection; absent when nothing is waiting. */
  readyForCollectionAt?: string;
  /** G15: the pharmacy where it is waiting. */
  readyForCollectionPharmacyName?: string;
  /** QA R107-04: the hospital the record came from (the record's own, never the reader's). */
  hospitalName?: string | null;
}

export type RefillRequestStatus =
  'REQUESTED' | 'PAUSED' | 'APPROVED' | 'DENIED' | 'DISPENSED' | 'CANCELLED';

export interface VitalSignSummary {
  id: string;
  type: string;
  value: string;
  unit: string;
  recordedAt: string;
  source: string;
  groupId?: string;
  /** QA R116-P5-09: the hospital that took the reading (every other portal page names it). */
  hospitalName?: string | null;
}

/** Raw shape returned by the backend PatientVitalSignResponseDTO. */
interface PatientVitalSignRaw {
  id: string;
  source: string;
  recordedAt: string;
  hospitalName?: string | null;
  temperatureCelsius?: number | null;
  heartRateBpm?: number | null;
  respiratoryRateBpm?: number | null;
  systolicBpMmHg?: number | null;
  diastolicBpMmHg?: number | null;
  spo2Percent?: number | null;
  bloodGlucoseMgDl?: number | null;
  weightKg?: number | null;
}

/** Backend health-summary shape before fields are mapped. */
interface HealthSummaryRaw {
  profile: PatientProfileDTO;
  recentLabResults: LabResultApiResponse[];
  currentMedications: MedicationSummary[];
  recentVitals: PatientVitalSignRaw[];
  immunizations: ImmunizationApiResponse[];
  allergies: string[];
  /**
   * QA D1214: the patient's ACTIVE problems. Display strings today; an object
   * per problem (`{ display | name | problem | description, code }`) is read
   * too, so the backend may send either shape.
   */
  activeDiagnoses: (string | PortalDiagnosisRaw)[] | null;
  chronicConditions: (string | PortalDiagnosisRaw)[] | null;
  /** QA D1362: the server's totals (null when it could not count). */
  labResultTotal?: number | null;
  medicationTotal?: number | null;
}

/** One problem when the backend sends an object rather than a display string. */
interface PortalDiagnosisRaw {
  display?: string | null;
  name?: string | null;
  problem?: string | null;
  description?: string | null;
  code?: string | null;
  icdCode?: string | null;
}

/** The text a patient reads for one problem: its name, with its code when there is one. */
function diagnosisLabel(d: string | PortalDiagnosisRaw | null | undefined): string {
  if (typeof d === 'string') return d.trim();
  if (!d) return '';
  const name = (d.display ?? d.name ?? d.problem ?? d.description ?? '').trim();
  const code = (d.code ?? d.icdCode ?? '').trim();
  if (!name) return code;
  return code && !name.includes(code) ? `${name} (${code})` : name;
}

/**
 * QA D1214 (round 23): "Pathologies actives" was always empty. The mapper
 * read `activeDiagnoses ?? chronicConditions`, so an empty `activeDiagnoses`
 * list hid every chronic condition, and the backend never filled
 * `activeDiagnoses` at all. Every patient-facing surface (my-records, the
 * patient dashboard, the proxy Records tab) goes through this one merge: the
 * active problems and the chronic conditions, blanks dropped, each named once.
 */
export function mergeDiagnoses(
  active: readonly (string | PortalDiagnosisRaw)[] | null | undefined,
  chronic: readonly (string | PortalDiagnosisRaw)[] | null | undefined,
): string[] {
  const seen = new Set<string>();
  const out: string[] = [];
  for (const d of [...(active ?? []), ...(chronic ?? [])]) {
    const label = diagnosisLabel(d);
    const key = label.toLocaleLowerCase();
    if (!label || seen.has(key)) continue;
    seen.add(key);
    out.push(label);
  }
  return out;
}

/**
 * Expand one composite vitals record into individual VitalSignSummary rows —
 * one per non-null reading.
 */
function flattenVitals(raw: PatientVitalSignRaw[]): VitalSignSummary[] {
  const fields: {
    key: keyof PatientVitalSignRaw;
    type: string;
    unit: string;
    format?: (r: PatientVitalSignRaw) => string;
  }[] = [
    {
      key: 'systolicBpMmHg',
      type: 'BLOOD_PRESSURE',
      unit: 'mmHg',
      format: (r) => `${r.systolicBpMmHg}/${r.diastolicBpMmHg}`,
    },
    { key: 'heartRateBpm', type: 'HEART_RATE', unit: 'bpm' },
    { key: 'temperatureCelsius', type: 'TEMPERATURE', unit: '°C' },
    { key: 'respiratoryRateBpm', type: 'RESPIRATORY_RATE', unit: 'breaths/min' },
    { key: 'spo2Percent', type: 'OXYGEN_SATURATION', unit: '%' },
    { key: 'bloodGlucoseMgDl', type: 'BLOOD_GLUCOSE', unit: 'mg/dL' },
    { key: 'weightKg', type: 'WEIGHT', unit: 'kg' },
  ];

  const entries: VitalSignSummary[] = [];
  for (const r of raw) {
    const base = {
      recordedAt: r.recordedAt,
      source: r.source ?? 'NURSE_STATION',
      hospitalName: r.hospitalName ?? null,
    };
    for (const f of fields) {
      if (r[f.key] != null) {
        entries.push({
          id: `${r.id}-${f.type.toLowerCase()}`,
          type: f.type,
          value: f.format ? f.format(r) : `${r[f.key]}`,
          unit: f.unit,
          groupId: r.id,
          ...base,
        });
      }
    }
  }
  return entries;
}

export interface ImmunizationSummary {
  id: string;
  vaccineName: string;
  dateAdministered: string;
  provider: string;
  status: string;
  site: string;
  route: string;
  lotNumber: string;
  manufacturer: string;
  doseNumber: number | null;
  totalDosesInSeries: number | null;
  /** QA R107-04: the hospital the record came from (the record's own, never the reader's). */
  hospitalName?: string | null;
}

/** Raw shape returned by backend ImmunizationResponseDTO */
interface ImmunizationApiResponse {
  id: string;
  vaccineDisplay: string;
  vaccineType: string;
  administrationDate: string;
  administeredByName: string;
  status: string;
  doseNumber: number;
  totalDosesInSeries: number;
  manufacturer: string;
  lotNumber: string;
  site: string;
  route: string;
  /** The hospital that administered the dose. */
  hospitalName?: string | null;
}

export interface PortalAppointment {
  id: string;
  date: string;
  startTime: string;
  endTime: string;
  /** Unformatted "HH:mm" values — needed to prefill the reschedule form. */
  rawStartTime: string;
  rawEndTime: string;
  providerName: string;
  department: string;
  reason: string;
  status: string;
  location: string;
  preCheckedIn: boolean;
  upcoming?: boolean;
}

/** Raw shape returned by backend AppointmentResponseDTO */
interface AppointmentApiResponse {
  id: string;
  appointmentDate: string;
  startTime: string;
  endTime: string;
  staffName: string;
  /** The clinician's USER id — what the chat send API addresses. */
  staffUserId?: string | null;
  departmentName: string;
  reason: string;
  status: string;
  hospitalName: string;
  hospitalAddress: string;
  notes: string;
  preCheckedIn: boolean;
  upcoming?: boolean;
  preCheckinTimestamp: string | null;
}

/**
 * Format "HH:mm:ss" or "HH:mm" in the page's locale (QA D255: a French patient
 * saw "9:00 AM"). `currentLocale()` is LOCALE_ID's source; switching language
 * reloads the page, so the mapped value never goes stale.
 */
export function formatTime(
  raw: string | null | undefined,
  locale: string = currentLocale(),
): string {
  if (!raw) return '';
  const parts = raw.split(':');
  if (parts.length < 2) return raw;
  const h = Number.parseInt(parts[0], 10);
  const m = Number.parseInt(parts[1], 10);
  if (Number.isNaN(h) || Number.isNaN(m)) return raw;
  return new Intl.DateTimeFormat(locale, { hour: '2-digit', minute: '2-digit' }).format(
    new Date(2000, 0, 1, h, m),
  );
}

/** Truncate "HH:mm:ss" → "HH:mm" (the shape `<input type="time">` expects). */
function rawTime(raw: string | null | undefined): string {
  if (!raw) return '';
  const parts = raw.split(':');
  return parts.length < 2 ? raw : `${parts[0]}:${parts[1]}`;
}

function mapAppointment(a: AppointmentApiResponse): PortalAppointment {
  return {
    id: a.id,
    date: a.appointmentDate ?? '',
    startTime: formatTime(a.startTime),
    endTime: formatTime(a.endTime),
    rawStartTime: rawTime(a.startTime),
    rawEndTime: rawTime(a.endTime),
    providerName: a.staffName ?? '',
    department: a.departmentName ?? '',
    reason: a.reason ?? '',
    status: a.status ?? '',
    location: a.hospitalName ?? '',
    preCheckedIn: a.preCheckedIn ?? false,
    upcoming: a.upcoming,
  };
}

/** Statuses the API sends for a released result that is out of range. */
const ABNORMAL_LAB_STATUSES = new Set(['ABNORMAL', 'ABNORMAL_LOW', 'ABNORMAL_HIGH', 'CRITICAL']);

/**
 * The API grades the result — against the hospital's own reference range AND
 * the flag the analyser or technologist recorded — and sends the verdict in
 * `status`. Re-deriving it here from value + reference range was wrong twice
 * over: it missed a result flagged abnormal by the analyser with no range
 * configured, and, once the API stopped sending values for unreleased results,
 * it graded every pending row "not abnormal", which the templates drew as a
 * green check beside a blank value. So: read `status`, and treat a row the lab
 * has not released as pending, never as a result.
 */
function isPendingLabResult(l: LabResultApiResponse): boolean {
  return l.status === 'PENDING' || l.released === false;
}

function mapLabResult(l: LabResultApiResponse): LabResultSummary {
  const pending = isPendingLabResult(l);
  return {
    id: l.id,
    testName: l.testName ?? '',
    testCode: l.testCode ?? '',
    rangeNotComparable: l.unitMismatch === true || l.gradeUnknown === true,
    result: l.value ?? '',
    referenceRange: l.referenceRange ?? '',
    status: l.status ?? '',
    collectedDate: l.collectedAt ?? '',
    released: !pending,
    isPending: pending,
    isAbnormal: !pending && ABNORMAL_LAB_STATUSES.has(l.status),
    corrected: !pending && l.corrected === true,
    // D31: UNKNOWN = released but nothing interpreted it (no range applies,
    // no flag recorded) — never drawn as a green "within normal limits".
    isUngraded:
      !pending &&
      !ABNORMAL_LAB_STATUSES.has(l.status) &&
      (l.unitMismatch === true || l.gradeUnknown === true || l.status === 'UNKNOWN'),
    unit: l.unit ?? '',
    orderedBy: l.orderedBy ?? '',
    category: l.category ?? '',
    resultedAt: l.resultedAt ?? '',
    hospitalName: l.hospitalName ?? null,
  };
}

function mapHealthSummary(d: HealthSummaryRaw | null | undefined): HealthSummaryDTO {
  return {
    profile: d?.profile ?? ({} as PatientProfileDTO),
    latestVitals: flattenVitals(d?.recentVitals ?? []),
    recentLabResults: (d?.recentLabResults ?? []).map(mapLabResult),
    currentMedications: d?.currentMedications ?? [],
    immunizations: (d?.immunizations ?? []).map((im) => ({
      id: im.id,
      vaccineName: im.vaccineDisplay ?? im.vaccineType ?? '',
      dateAdministered: im.administrationDate ?? '',
      provider: im.administeredByName ?? '',
      status: im.status ?? '',
      site: im.site ?? '',
      route: im.route ?? '',
      lotNumber: im.lotNumber ?? '',
      manufacturer: im.manufacturer ?? '',
      doseNumber: im.doseNumber ?? null,
      totalDosesInSeries: im.totalDosesInSeries ?? null,
      hospitalName: im.hospitalName ?? null,
    })),
    allergies: d?.allergies ?? [],
    activeDiagnoses: mergeDiagnoses(d?.activeDiagnoses, d?.chronicConditions),
    labResultTotal: d?.labResultTotal ?? null,
    medicationTotal: d?.medicationTotal ?? null,
  };
}

export interface PortalEncounter {
  id: string;
  date: string;
  type: string;
  providerName: string;
  department: string;
  chiefComplaint: string;
  diagnosisSummary: string;
  /**
   * QA D1910: a note of the visit waits for its author's signature; the
   * patient reads "not finalised" instead of a draft (the server never sends it).
   */
  notePendingSignature: boolean;
  status: string;
  notes: string;
  hospitalName: string;
  appointmentReason: string;
}

/** Raw shape returned by the backend EncounterResponseDTO */
interface EncounterApiResponse {
  id: string;
  encounterDate: string;
  encounterType: string;
  staffName: string;
  staffFullName: string;
  departmentName: string;
  hospitalName: string;
  appointmentReason: string;
  /** QA D981: the reason the visit or stay was opened (an admission's reason too). */
  chiefComplaint?: string;
  notes: string;
  status: string;
  note?: {
    chiefComplaint?: string;
    assessment?: string;
    signedAt?: string | null;
  };
  notePendingSignature?: boolean | null;
}

/** QA D1910: the visit's note when it is signed, else nothing. */
function signedNote(e: EncounterApiResponse): EncounterApiResponse['note'] | undefined {
  return e.note?.signedAt ? e.note : undefined;
}

/**
 * Raw shape of BillingInvoiceResponseDTO as the portal endpoints send it
 * (QA D139: the page used to read `amount`/`balance`/`facility`, which the
 * API never sends, so every invoice showed 0 and no Pay button).
 */
export interface InvoiceApiResponse {
  id: string;
  /** Scorecard M6: the hospital's tax attachment. */
  taxAttachment?: string | null;
  invoiceNumber?: string | null;
  invoiceDate?: string | null;
  dueDate?: string | null;
  totalAmount?: number | null;
  amountPaid?: number | null;
  balanceDue?: number | null;
  /** QA D1466: paid above the total (a copay above the visit total), owed back. */
  refundDue?: number | null;
  status?: string | null;
  /** QA r129 B-07. */
  fullyCredited?: boolean | null;
  hospitalName?: string | null;
  /** QA D1421: a visit is named by its type and date, never by the visit's clinical notes. */
  encounterType?: string | null;
  encounterDate?: string | null;
  notes?: string | null;
  /** QA D421: declared by the patient, not yet confirmed by staff. */
  pendingDeclaredAmount?: number | null;
  /** QA D428: the visit invoice a folded check-in copay was credited to. */
  creditedToInvoiceNumber?: string | null;
  /** Billing-money plan PR 7: what the insurer pays ("Part assureur") and the patient's share ("Part patient"). */
  insuranceCoverageAmount?: number | null;
  patientResponsibilityAmount?: number | null;
  /** Billing-money plan PR 7: the insurer's shares on the detail, a rejected one with the insurer's reason. */
  payerShares?: PortalPayerShare[] | null;
}

/** Billing-money plan PR 7: an insurer's share of my invoice, as I see it. */
export interface PortalPayerShare {
  id: string;
  payerName?: string | null;
  planName?: string | null;
  amount: number;
  status: 'OPEN' | 'CLAIMED' | 'PAID' | 'REJECTED' | 'CANCELLED' | string;
  rejectionReason?: string | null;
  /** Insurer claims PR 3: the part of the share my insurer refused and that is now mine to pay. */
  rejectedAmount?: number | null;
}

export function mapPortalInvoice(api: InvoiceApiResponse): PortalInvoice {
  const total = Number(api.totalAmount ?? 0);
  const paid = Number(api.amountPaid ?? 0);
  return {
    id: api.id,
    invoiceNumber: api.invoiceNumber ?? '',
    date: api.invoiceDate ?? '',
    dueDate: api.dueDate ?? '',
    amount: total,
    paid,
    // QA D202: a cancelled invoice is owed by nobody.
    balance:
      api.status === 'CANCELLED'
        ? 0
        : api.balanceDue != null
          ? Number(api.balanceDue)
          : Math.max(total - paid, 0),
    status: api.status ?? '',
    fullyCredited: api.fullyCredited === true,
    facility: api.hospitalName ?? '',
    taxAttachment: api.taxAttachment ?? null,
    visitType: api.encounterType ?? null,
    visitDate: api.encounterDate ?? null,
    refundDue: Number(api.refundDue ?? 0),
    pending: Number(api.pendingDeclaredAmount ?? 0),
    creditedTo: api.creditedToInvoiceNumber ?? null,
    payerShare: Number(api.insuranceCoverageAmount ?? 0),
    patientShare: Number(api.patientResponsibilityAmount ?? total),
    payerShares: (api.payerShares ?? []).map((share) => ({
      ...share,
      amount: Number(share.amount ?? 0),
    })),
  };
}

/** QA D982: one line of an invoice, as the cashier priced it. */
export interface PortalInvoiceLine {
  id: string;
  itemDescription: string;
  itemCategory?: string | null;
  quantity: number;
  unitPrice: number;
  totalPrice: number;
}

/** QA D982: one payment on an invoice and where it stands. */
export interface PortalInvoicePayment {
  id: string;
  amount: number;
  paymentDate?: string | null;
  paymentMethod?: string | null;
  referenceNumber?: string | null;
  /** Billing plan PR 9: null when not stated or not Mobile Money. */
  mobileMoneyOperator?: MobileMoneyOperator | null;
  status: 'PENDING' | 'CONFIRMED' | 'REJECTED' | 'REVERSED' | string;
  reversalReason?: string | null;
  createdAt?: string | null;
}

/** QA D982: the invoice behind a portal card: its lines and every payment. */
export interface PortalInvoiceDetail {
  invoice: PortalInvoice;
  lines: PortalInvoiceLine[];
  payments: PortalInvoicePayment[];
  /** QA D974: what was discounted, waived or credited. */
  adjustments: {
    id: string;
    type: string;
    amount: number;
    invoiceItemDescription?: string | null;
    /** A credit note's own sequential number; absent for a discount or a waiver. */
    creditNoteNumber?: string | null;
  }[];
  /** Billing-money plan PR 8 (QA D1900): money handed back to me ("Remboursé : 500 F CFA le …"). */
  refunds: PortalInvoiceRefund[];
}

/** Billing-money plan PR 8: a refund handed back to the patient (amount, how, when; never the staff's reasons). */
export interface PortalInvoiceRefund {
  id: string;
  amount: number;
  method?: string | null;
  mobileMoneyOperator?: string | null;
  paidAt?: string | null;
}

export interface PortalInvoice {
  id: string;
  /** Scorecard M6: the hospital's tax attachment; null reads as unknown. */
  taxAttachment?: string | null;
  invoiceNumber: string;
  date: string;
  dueDate: string;
  amount: number;
  paid: number;
  balance: number;
  status: string;
  facility: string;
  /** QA D1421: what titles the card when the invoice is of a visit. */
  visitType?: string | null;
  visitDate?: string | null;
  /** QA D1466: paid above the total (a copay above the visit total), owed back to the patient. */
  refundDue?: number;
  /** QA D421: already declared and awaiting confirmation; it counts against the balance. */
  pending?: number;
  /** QA D428: the invoice a folded check-in copay was credited to. */
  creditedTo?: string | null;
  /** QA r129 B-07: PAID only because credit notes took the whole bill off; nothing was ever paid. */
  fullyCredited?: boolean;
  /** Billing-money plan PR 7: what my insurer pays on it ("Part assureur"); 0 when none. */
  payerShare?: number;
  /** Billing-money plan PR 7: my share of the bill before payments ("Part patient"). */
  patientShare?: number;
  /** Billing-money plan PR 7: my insurer's shares (on the detail), a rejected one with its reason. */
  payerShares?: PortalPayerShare[];
}

/**
 * One primary-care link (CareTeamDTO.PrimaryCareEntry on the backend). The
 * care team the endpoint returns IS the primary-care history: the current
 * provider and every earlier one, with dates. It is also the chat picker's
 * source ({@link PatientPortalService.getMyCareTeamClinicians}).
 */
export interface PrimaryCareEntry {
  id: string;
  hospitalId: string | null;
  hospitalName: string | null;
  doctorUserId: string | null;
  doctorDisplay: string | null;
  /** ISO local date (yyyy-MM-dd). */
  startDate: string | null;
  endDate: string | null;
  current: boolean;
}

/** A clinician holding one of the patient's visits still open (QA D115). */
export interface VisitClinicianEntry {
  userId: string;
  displayName: string | null;
  hospitalId: string | null;
  hospitalName: string | null;
  /** ISO local date-time of the newest open visit with this clinician. */
  visitDate: string | null;
}

/** GET /me/patient/care-team — CareTeamDTO { primaryCare, primaryCares, primaryCareHistory, visitClinicians }. */
export interface CareTeamDTO {
  /** The newest current link (one of `primaryCares`), kept for older clients. */
  primaryCare: PrimaryCareEntry | null;
  /** Every current link, one per hospital that registers the patient, newest first (QA D1850). */
  primaryCares?: PrimaryCareEntry[];
  /** Newest first; includes the current link. */
  primaryCareHistory: PrimaryCareEntry[];
  /** Newest visit first, one entry per clinician. */
  visitClinicians?: VisitClinicianEntry[];
}

/** A clinician a patient can address a chat message to. */
export interface MessageableClinician {
  /** The clinician's user id — the chat send API's `recipientId`. */
  userId: string;
  name: string;
  hospitalName: string | null;
}

/**
 * Keeps only entries that can address a message (a user id and a name),
 * first occurrence wins, so the order of the input is the order shown.
 */
function distinctClinicians(list: MessageableClinician[]): MessageableClinician[] {
  const seen = new Set<string>();
  return list.filter((c) => {
    if (!c.userId || !c.name.trim() || seen.has(c.userId)) return false;
    seen.add(c.userId);
    return true;
  });
}

export interface PortalPrescription {
  stoppedAfterAllergyReview?: boolean;
  id: string;
  medicationName: string;
  dosage: string;
  frequency: string;
  duration: string;
  notes: string;
  prescribedBy: string;
  prescribedDate: string;
  status: string;
  /** QA D1398: as needed (PRN), not on a fixed schedule. */
  asNeeded?: boolean;
  /** QA D1398: the least time, in hours, between two doses. */
  prnMinIntervalHours?: number | null;
  /** G15: when a fill was marked ready for collection; absent when nothing is waiting. */
  readyForCollectionAt?: string;
  /** G15: the pharmacy where it is waiting. */
  readyForCollectionPharmacyName?: string;
  /** QA D2353: what the printable prescription carries (all from the issued prescription). */
  route?: string | null;
  instructions?: string | null;
  quantity?: number | null;
  quantityUnit?: string | null;
  refillsAllowed?: number | null;
  hospitalName?: string | null;
  patientFullName?: string | null;
  signedAt?: string | null;
  encounterId?: string | null;
}

/** Raw shape returned by backend PrescriptionResponseDTO. */
interface PrescriptionApiResponse {
  stoppedAfterAllergyReview?: boolean;
  id: string;
  asNeeded?: boolean;
  prnMinIntervalHours?: number | null;
  medicationName: string;
  medicationDisplayName?: string;
  dosage: string;
  frequency: string;
  duration: string;
  notes: string;
  staffFullName: string;
  status: string;
  createdAt: string;
  readyForCollectionAt?: string;
  readyForCollectionPharmacyName?: string;
  route?: string | null;
  instructions?: string | null;
  quantity?: number | null;
  quantityUnit?: string | null;
  refillsAllowed?: number | null;
  hospitalName?: string | null;
  patientFullName?: string | null;
  signedAt?: string | null;
  encounterId?: string | null;
}

export interface AfterVisitSummary {
  id: string;
  /** The visit the summary closed: its content sections are read from it (2026-11-12). */
  encounterId?: string | null;
  encounterDate: string;
  /** QA r127 A-18: the day the visit began, when it is not the day it was closed (the date above). */
  visitStartDate?: string | null;
  encounterType: string;
  providerName: string;
  hospitalName: string;
  diagnoses: string[];
  treatmentSummary: string;
  disposition: string;
  dischargeCondition: string;
  followUpInstructions: string;
  activityRestrictions: string;
  dietInstructions: string;
  woundCareInstructions: string;
  warningSigns: string;
  patientEducation: string;
  additionalNotes: string;
  followUpDate: string | null;
  medications: { name: string; dosage: string; frequency: string }[];
  status: string;
  /** Provisional platform rule: a note of the visit still waits for its author's signature. */
  pendingSignature?: boolean;
}

/** Raw shape returned by backend DischargeSummaryResponseDTO */
interface DischargeSummaryApiResponse {
  id: string;
  encounterId: string;
  encounterType: string;
  patientName: string;
  hospitalName: string;
  dischargingProviderName: string;
  dischargeDate: string;
  visitStartDate?: string | null;
  dischargeTime: string;
  disposition: string;
  dischargeDiagnosis: string;
  hospitalCourse: string;
  dischargeCondition: string;
  activityRestrictions: string;
  dietInstructions: string;
  woundCareInstructions: string;
  followUpInstructions: string;
  warningSigns: string;
  patientEducationProvided: string;
  medicationReconciliation: { medicationName: string; dosage: string; frequency: string }[];
  // QA D526: the backend sends FollowUpAppointmentDTO (appointmentDate /
  // appointmentTime); "scheduledDate" never existed, so the date was always null.
  followUpAppointments: {
    appointmentType?: string;
    appointmentDate?: string | null;
    appointmentTime?: string | null;
  }[];
  isFinalized: boolean;
  additionalNotes: string;
  pendingSignature?: boolean;
}

/**
 * E9 #66 — the patient's own cross-hospital sharing opt-out (V157). Their
 * own hospital's access is untouched; an emergency access stays possible
 * and is accounted for in the disclosure list.
 */
export interface RecordSharingOptOut {
  patientId: string;
  inForce: boolean;
  optedOutAt: string | null;
  reason: string | null;
  revokedAt: string | null;
}

/**
 * What the backend actually sends on `/me/patient/access-log`.
 *
 * These field names were previously invented rather than read off
 * `AccessLogEntryDTO` — `accessedBy`, `accessType`, `accessedAt` and the
 * rest matched nothing on the wire, so every row in the "Who viewed my
 * records" tab rendered blank. The only spec covering the tab stubbed an
 * empty array, so no test ever rendered a row. Tier 2 item 39.
 */
export type DisclosureCategory =
  | 'EMERGENCY_ACCESS'
  | 'TREATMENT_ACCESS'
  | 'SHARED_WITH_PROVIDER'
  | 'INSURANCE'
  | 'COPY_RELEASED'
  | 'IDENTITY_CHANGE'
  /** QA D3451 (r70): a clinician released one of the patient's results to a parent or guardian. */
  | 'RELEASED_TO_FAMILY'
  /** QA D3451 (r77): the holder of a family-access grant read part of the record. */
  | 'FAMILY_ACCESS';

export interface AccessLogEntry {
  id: string;
  actor: string;
  actorRole: string | null;
  hospitalName: string | null;
  eventType: string;
  entityType: string | null;
  resourceId: string | null;
  description: string | null;
  status: string | null;
  timestamp: string;
  category: DisclosureCategory | null;
  externalDisclosure: boolean;
  /** QA D3451 (r70): on a result released to the family, who received it; absent on other rows. */
  recipientName?: string | null;
  /** How the recipient is related to the patient (PARENT, LEGAL_GUARDIAN). */
  recipientRelationship?: string | null;
  /** The category of the released result (HIV), never its value. */
  resultCategory?: string | null;
  /** QA D3451 (r77): on a family-access read, the part of the record opened (MEDICATIONS, RECORDS, …). */
  accessedSection?: string | null;
  /** QA D6405 (r94): on a family-access read, the patient's own grant it was made under; absent otherwise. */
  grantId?: string | null;
  /** The grant's state today: ACTIVE, EXPIRED or REVOKED. */
  grantStatus?: 'ACTIVE' | 'EXPIRED' | 'REVOKED' | null;
  grantGivenAt?: string | null;
  /** When the grant was withdrawn or ended; null while it is active. */
  grantEndedAt?: string | null;
  grantVerifiedParentOrGuardian?: boolean | null;
  grantGivenAtDesk?: boolean | null;
}

export interface DisclosureAccounting {
  from: string | null;
  to: string | null;
  countsByCategory: Partial<Record<DisclosureCategory, number>>;
  totalEvents: number;
  externalDisclosures: number;
  entries: AccessLogEntry[];
  totalPages: number;
  page: number;
}

export interface MedicationRefill {
  id: string;
  prescriptionId: string;
  medicationName: string;
  preferredPharmacy: string;
  status: RefillRequestStatus;
  requestedAt: string;
  updatedAt: string | null;
  notes: string;
}

export interface RefillRequest {
  prescriptionId: string;
  preferredPharmacy: string;
  notes: string;
}

export interface HomeVitalReading {
  systolicBpMmHg?: number;
  diastolicBpMmHg?: number;
  heartRateBpm?: number;
  respiratoryRateBpm?: number;
  spo2Percent?: number;
  temperatureCelsius?: number;
  bloodGlucoseMgDl?: number;
  weightKg?: number;
  bodyPosition?: string;
  notes?: string;
}

export interface CancelAppointmentRequest {
  appointmentId: string;
  reason: string;
}

export interface RescheduleAppointmentRequest {
  appointmentId: string;
  newDate: string;
  newStartTime: string;
  reason: string;
}

// ── MVP 4: Pre-Visit Questionnaires & Pre-Check-In ────────────────

export interface QuestionnaireQuestion {
  id: string;
  text: string;
  type: 'YES_NO' | 'SCALE' | 'TEXT' | 'MULTI_CHOICE' | 'NUMBER';
  required?: boolean;
  options?: string[];
  min?: number;
  max?: number;
}

export interface QuestionnaireDTO {
  id: string;
  title: string;
  description: string | null;
  questions: string; // JSON string of QuestionnaireQuestion[]
  version: number;
  departmentId: string | null;
  departmentName: string | null;
}

export interface QuestionnaireSubmission {
  questionnaireId: string;
  responses: string; // JSON string of answers
}

export interface PreCheckInRequest {
  appointmentId: string;
  phoneNumber?: string;
  email?: string;
  addressLine1?: string;
  addressLine2?: string;
  city?: string;
  state?: string;
  zipCode?: string;
  country?: string;
  emergencyContactName?: string;
  emergencyContactPhone?: string;
  emergencyContactRelationship?: string;
  insuranceProvider?: string;
  insuranceMemberId?: string;
  insurancePlan?: string;
  questionnaireResponses?: QuestionnaireSubmission[];
  consentAcknowledged?: boolean;
}

export interface PreCheckInResponse {
  appointmentId: string;
  appointmentStatus: string;
  preCheckedIn: boolean;
  preCheckinTimestamp: string;
  questionnaireResponsesSubmitted: number;
  demographicsUpdated: boolean;
}

// ── Self-Scheduling Interfaces ─────────────────────────────────────

export interface BookAppointmentRequest {
  bookingRequestId?: string;
  hospitalId: string;
  departmentId: string;
  staffId?: string;
  date: string; // yyyy-MM-dd
  startTime: string; // HH:mm — the end is set by the clinic's slot rules (QA D1060)
  reason?: string;
  notes?: string;
}

export interface SchedulingHospital {
  id: string;
  name: string;
  address: string;
  /** QA r65 D2731: whom to call when the hospital offers nothing to book online. */
  phoneNumber?: string | null;
}

export interface SchedulingDepartment {
  id: string;
  name: string;
  /** QA r65 D2731: false when the department has no published slot still to come. */
  hasOpenSlots?: boolean;
}

export interface SchedulingProvider {
  id: string;
  name: string;
  fullName?: string;
  /** Bare role token (DOCTOR), or null/absent when the provider has none. */
  role?: string | null;
}

/**
 * QA D1093: one published, free slot a patient may book (or move their visit
 * to). A self-booking takes exactly one of these; the server refuses any other
 * time.
 */
export interface PortalOpenSlot {
  slotId: string;
  staffId: string;
  staffName?: string | null;
  date: string;
  /** 24 h wall-clock time, "HH:mm" or "HH:mm:ss". */
  startTime: string;
  endTime: string;
}

export interface PatientPaymentRequest {
  amount: number;
  paymentMethod: string;
  transactionReference?: string;
  notes?: string;
  /** Billing plan PR 9: the portal asks for it on a Mobile Money declaration. */
  mobileMoneyOperator?: MobileMoneyOperator;
}

export interface ProxyResponse {
  id: string;
  grantorPatientId: string;
  grantorName: string;
  proxyUserId: string;
  proxyUsername: string;
  proxyDisplayName: string;
  relationship: string;
  status: string;
  permissions: string;
  expiresAt: string | null;
  revokedAt: string | null;
  notes: string | null;
  createdAt: string;
  /** QA D4269: a verified parent's or guardian's access, which a 15–17 year old does not withdraw alone. */
  verifiedParentOrGuardian?: boolean;
  /** The server's answer: the signed-in grantor may withdraw this access alone (age rule included). */
  revocableByMe?: boolean;
  /** QA D6503: given by staff at the desk after an in-person check (otherwise by the patient, or at a birth). */
  grantedAtDesk?: boolean;
  /** QA D6503: when staff verified the parent's or guardian's relationship; null when not verified. */
  relationshipVerifiedAt?: string | null;
  /** When the access ended (withdrawn, past its end date, or the 18th birthday); null while open. */
  endedAt?: string | null;
}

export interface ProxyGrantRequest {
  proxyUsername: string;
  relationship: string;
  permissions: string;
  expiresAt?: string;
  notes?: string;
}

/** One education resource assigned to the patient, joined with their progress. */
export interface PatientEducationItem {
  progressId: string;
  comprehensionStatus: string;
  progressPercentage: number | null;
  startedAt: string | null;
  completedAt: string | null;
  lastAccessedAt: string | null;
  rating: number | null;
  feedback: string | null;
  needsClarification: boolean | null;
  clarificationRequest: string | null;
  confirmedUnderstanding: boolean | null;
  resourceId: string;
  title: string;
  description: string | null;
  resourceType: string;
  category: string;
  contentUrl: string | null;
  textContent: string | null;
  thumbnailUrl: string | null;
  videoUrl: string | null;
  estimatedDuration: number | null;
  tags: string[];
  primaryLanguage: string | null;
  isWarningSignContent: boolean | null;
}

/** Patient-writable subset — comprehension status is derived server-side. */
export interface PatientEducationProgressUpdate {
  progressPercentage?: number;
  rating?: number;
  feedback?: string;
  confirmedUnderstanding?: boolean;
  needsClarification?: boolean;
  clarificationRequest?: string;
}

export interface PatientEducationQuestion {
  id: string;
  resourceId: string | null;
  questionText: string;
  isUrgent: boolean | null;
  isAnswered: boolean | null;
  answerText: string | null;
  answeredAt: string | null;
  requiresInPersonDiscussion: boolean | null;
  appointmentScheduled: boolean | null;
  createdAt: string;
}

export interface PatientEducationQuestionSubmit {
  resourceId?: string;
  questionText: string;
  isUrgent?: boolean;
  requiresInPersonDiscussion?: boolean;
}

export type PatientDocumentType =
  | 'LAB_RESULT'
  | 'IMAGING_REPORT'
  | 'DISCHARGE_SUMMARY'
  | 'REFERRAL_LETTER'
  | 'PRESCRIPTION'
  | 'INSURANCE_DOCUMENT'
  | 'INVOICE'
  | 'IMMUNIZATION_RECORD'
  /** QA D961: issued by a doctor from a visit; never uploaded by the patient. */
  | 'MEDICAL_CERTIFICATE'
  | 'OTHER';

export interface PatientDocumentResponse {
  id: string;
  patientId: string;
  uploadedByUserId: string;
  uploadedByDisplayName: string;
  documentType: PatientDocumentType;
  /** QA D1048: issued by a hospital (a medical certificate), not uploaded by the patient. */
  issuedByHospital?: boolean;
  displayName: string;
  fileUrl: string;
  mimeType: string;
  fileSizeBytes: number;
  checksumSha256: string | null;
  collectionDate: string | null;
  notes: string | null;
  createdAt: string;
  /** QA R107-04: the issuing hospital of a document a hospital issued; null for the patient's own upload. */
  hospitalName?: string | null;
}

export interface PortalNotification {
  id: string;
  message: string;
  type: string | null;
  read: boolean;
  recipientUsername: string;
  createdAt: string;
}

export interface NotificationPreference {
  id: string;
  userId: string;
  notificationType: string;
  channel: string;
  enabled: boolean;
}

export interface NotificationPreferenceUpdate {
  notificationType: string;
  channel: string;
  enabled: boolean;
}

// ── Medical & Family History ──────────────────────────────────────

export interface PatientDiagnosisSummary {
  id: string;
  description: string;
  icdCode: string | null;
  status: string;
  diagnosedAt: string;
  diagnosedByName: string | null;
}

export interface SurgicalHistorySummary {
  id: string;
  patientId: string;
  hospitalId: string | null;
  hospitalName: string | null;
  procedureCode: string | null;
  procedureDisplay: string;
  procedureDate: string | null;
  outcome: string | null;
  performedBy: string | null;
  location: string | null;
  notes: string | null;
}

export interface FamilyHistorySummary {
  id: string;
  relationship: string;
  relativeName: string | null;
  relativeGender: string | null;
  relativeLiving: boolean | null;
  relativeAge: number | null;
  relativeAgeAtDeath: number | null;
  causeOfDeath: string | null;
  conditionCode: string | null;
  conditionDisplay: string | null;
  conditionCategory: string | null;
  ageAtOnset: number | null;
  severity: string | null;
  notes: string | null;
  active: boolean | null;
}

export interface SocialHistorySummary {
  id: string;
  tobaccoUse: boolean | null;
  tobaccoType: string | null;
  tobaccoPacksPerDay: number | null;
  tobaccoYearsUsed: number | null;
  tobaccoQuitDate: string | null;
  tobaccoNotes: string | null;
  alcoholUse: boolean | null;
  alcoholFrequency: string | null;
  alcoholDrinksPerWeek: number | null;
  alcoholBingeDrinking: boolean | null;
  alcoholNotes: string | null;
  recreationalDrugUse: boolean | null;
  exerciseFrequency: string | null;
  exerciseType: string | null;
  occupation: string | null;
  employmentStatus: string | null;
  maritalStatus: string | null;
  active: boolean | null;
}

interface ApiWrapper<T> {
  data: T;
  success: boolean;
}

type ApiMaybeWrapped<T> = ApiWrapper<T> | T;

interface PageWrapper<T> {
  content: T[];
  totalElements: number;
  totalPages: number;
  number: number;
}

@Injectable({ providedIn: 'root' })
export class PatientPortalService {
  private readonly http = inject(HttpClient);
  private readonly base = '/me/patient';

  private unwrapData<T>(response: ApiMaybeWrapped<T> | null | undefined): T | null | undefined {
    if (response && typeof response === 'object' && 'data' in response) {
      return (response as ApiWrapper<T>).data;
    }
    return response as T | null | undefined;
  }

  getMyProfile(): Observable<PatientProfileDTO> {
    return this.http
      .get<ApiWrapper<PatientProfileDTO>>(`${this.base}/profile`)
      .pipe(map((r) => r.data));
  }

  /**
   * QA D939: the patient's own contact details on the patient record (PUT
   * /me/patient/profile). The account phone (PUT /users/{id}) is the login
   * contact only; the hospital calls the record's phone.
   */
  updateMyProfile(changes: { phoneNumberPrimary?: string }): Observable<PatientProfileDTO> {
    return this.http
      .put<ApiWrapper<PatientProfileDTO>>(`${this.base}/profile`, changes)
      .pipe(map((r) => r.data));
  }

  getHealthSummary(): Observable<HealthSummaryDTO> {
    return this.http
      .get<ApiWrapper<HealthSummaryRaw>>(`${this.base}/health-summary`)
      .pipe(map((r) => mapHealthSummary(r.data)));
  }

  getMyAppointments(): Observable<PortalAppointment[]> {
    return this.readMyAppointments().pipe(catchError(() => of([])));
  }

  /**
   * The bookings, with a failed read reported as an error, not as an empty list: a background
   * refresh (the hospital's new day) keeps the list on screen when the network is down (Rex on #1686).
   */
  readMyAppointments(): Observable<PortalAppointment[]> {
    return this.http.get<ApiWrapper<AppointmentApiResponse[]>>(`${this.base}/appointments`).pipe(
      // QA D642: chronological, on the raw wire date and 24 h time, before the
      // time is formatted for display. Every list built from this keeps it.
      map((r) =>
        [...(r.data ?? [])]
          .sort((a, b) =>
            `${a.appointmentDate ?? ''}T${a.startTime ?? ''}`.localeCompare(
              `${b.appointmentDate ?? ''}T${b.startTime ?? ''}`,
            ),
          )
          .map(mapAppointment),
      ),
    );
  }

  getMyMedications(): Observable<MedicationSummary[]> {
    return this.readMyMedications().pipe(catchError(() => of([])));
  }

  /**
   * Rex F5 on #1940: my medications, with the error. The home page says the read failed; it never
   * shows « no medicines » for a list it could not read.
   */
  readMyMedications(): Observable<MedicationSummary[]> {
    return this.http
      .get<ApiWrapper<MedicationSummary[]>>(`${this.base}/medications`)
      .pipe(map((r) => r.data ?? []));
  }

  /**
   * QA D1399 (D1347 class): every medication of mine, every page read, active
   * first. `/my-medications` read the list with its default limit: 20 of 249 past
   * medicines and nothing to say so. Errors propagate so the page can say the load
   * failed rather than "no medicines".
   */
  getAllMyMedications(): Observable<MedicationSummary[]> {
    return this.allPortalRows<MedicationSummary>(`${this.base}/medications/page`);
  }

  getMyPrescriptions(): Observable<PortalPrescription[]> {
    return this.http.get<ApiWrapper<PrescriptionApiResponse[]>>(`${this.base}/prescriptions`).pipe(
      map((r) =>
        (r.data ?? []).map((p) => ({
          id: p.id,
          medicationName: p.medicationName ?? p.medicationDisplayName ?? '',
          dosage: p.dosage ?? '',
          frequency: p.frequency ?? '',
          duration: p.duration ?? '',
          notes: p.notes ?? '',
          prescribedBy: p.staffFullName ?? '',
          prescribedDate: p.createdAt ?? '',
          status: p.status ?? '',
          stoppedAfterAllergyReview: p.stoppedAfterAllergyReview,
          asNeeded: p.asNeeded === true,
          prnMinIntervalHours: p.prnMinIntervalHours ?? null,
          readyForCollectionAt: p.readyForCollectionAt ?? undefined,
          readyForCollectionPharmacyName: p.readyForCollectionPharmacyName ?? undefined,
          route: p.route ?? null,
          instructions: p.instructions ?? null,
          quantity: p.quantity ?? null,
          quantityUnit: p.quantityUnit ?? null,
          refillsAllowed: p.refillsAllowed ?? null,
          hospitalName: p.hospitalName ?? null,
          patientFullName: p.patientFullName ?? null,
          signedAt: p.signedAt ?? null,
          encounterId: p.encounterId ?? null,
        })),
      ),
      catchError(() => of([])),
    );
  }

  /** QA D1399: how many lab results my list holds, in all. */
  getMyLabResultTotal(): Observable<number> {
    return this.http
      .get<ApiWrapper<number>>(`${this.base}/lab-results/count`)
      .pipe(map((r) => r.data ?? 0));
  }

  getMyLabResults(limit: number): Observable<LabResultSummary[]> {
    return this.readMyLabResults(limit).pipe(catchError(() => of([])));
  }

  /** Rex F5 on #1940: my latest lab results, with the error (a failed read is not « no results »). */
  readMyLabResults(limit: number): Observable<LabResultSummary[]> {
    return this.http
      .get<ApiWrapper<LabResultApiResponse[]>>(`${this.base}/lab-results`, { params: { limit } })
      .pipe(map((r) => (r.data ?? []).map(mapLabResult)));
  }

  /**
   * QA D1213 (round 23): one page of the patient's lab results, newest first.
   * `/my-lab-results` read `limit=20` once, so a patient with more lost the
   * older ones (a critical K 6,8 among them) with no way to reach them.
   *
   * Contract (`GET /api/me/patient/lab-results?offset={n}&limit={k}`): the
   * patient's CURRENT results (released and pending; superseded rows already
   * removed by the server), newest first; skip the first `offset` of them and
   * return at most `limit`. The list shape is unchanged (the dashboard and
   * the mobile apps read it), and `offset` defaults to 0. The page asks for
   * one row more than it shows: that row only says whether there is more.
   *
   * Errors are not swallowed here (unlike {@link getMyLabResults}): the page
   * says that a load failed, and why, rather than showing "no results".
   */
  getMyLabResultsPage(offset: number, size = LAB_RESULTS_PAGE_SIZE): Observable<LabResultPage> {
    return this.http
      .get<ApiWrapper<LabResultApiResponse[]>>(`${this.base}/lab-results`, {
        params: { offset, limit: size + 1 },
      })
      .pipe(map((r) => toLabResultPage(r.data, size)));
  }

  /**
   * Every lab result the patient can see, newest first: the pages of
   * {@link getMyLabResultsPage} read one after the other. The trend of a
   * result is drawn from these, so it never depends on how many rows the
   * list happens to show. Stops after `maxPages` pages, and then says so:
   * `truncated` is true when older results exist that were not read.
   */
  getAllMyLabResults(maxPages = LAB_HISTORY_MAX_PAGES): Observable<LabResultHistory> {
    const read = (offset: number) =>
      this.getMyLabResultsPage(offset, LAB_HISTORY_PAGE_SIZE).pipe(
        map((page) => ({ page, offset })),
      );
    return read(0).pipe(
      expand(({ page, offset }) =>
        page.hasMore &&
        page.items.length > 0 &&
        offset + page.items.length < LAB_HISTORY_PAGE_SIZE * maxPages
          ? read(offset + page.items.length)
          : EMPTY,
      ),
      // The last page read decides: if it still had more, the read stopped short.
      reduce(
        (all, { page }) => ({ items: [...all.items, ...page.items], truncated: page.hasMore }),
        { items: [], truncated: false } as LabResultHistory,
      ),
    );
  }

  /**
   * QA D1379 (D1347 class): one page of my vital-sign records, newest first,
   * with the server's total. `/my-vitals` used to read `/vitals?limit=10`
   * and show those 10 records as the whole history (45 existed). Errors reach
   * the page, which says the load failed rather than "no readings".
   */
  getMyVitalsPage(page: number, size = VITALS_PAGE_SIZE): Observable<VitalsPage> {
    return this.http
      .get<ApiWrapper<PageSlice<PatientVitalSignRaw>>>(`${this.base}/vitals/history`, {
        params: { page, size },
      })
      .pipe(
        map((r) => {
          const slice = r.data ?? {};
          const records = slice.content ?? [];
          return {
            items: flattenVitals(records),
            records: records.length,
            total: slice.totalElements ?? records.length,
            page: slice.number ?? page,
            size: slice.size ?? size,
          };
        }),
      );
  }

  getMyEncounters(): Observable<PortalEncounter[]> {
    return this.http.get<ApiWrapper<EncounterApiResponse[]>>(`${this.base}/encounters`).pipe(
      map((r) =>
        (r.data ?? []).map((e) => ({
          id: e.id,
          date: e.encounterDate,
          type: e.encounterType ?? '',
          providerName: e.staffName ?? e.staffFullName ?? '',
          department: e.departmentName ?? '',
          // QA D981: the note's complaint, else the visit's own reason (an
          // admission's reason lives there), else the booking reason.
          // QA D1910: a note's text only once it is signed (the server sends
          // no draft; this is the second line of the same rule).
          chiefComplaint:
            signedNote(e)?.chiefComplaint || e.chiefComplaint || e.appointmentReason || '',
          // The doctor's assessment, labelled as such (it is not a coded diagnosis).
          diagnosisSummary: signedNote(e)?.assessment ?? '',
          notePendingSignature: e.notePendingSignature === true,
          status: e.status ?? '',
          notes: e.notes ?? '',
          hospitalName: e.hospitalName ?? '',
          appointmentReason: e.appointmentReason ?? '',
        })),
      ),
      catchError(() => of([])),
    );
  }

  /** Every invoice of mine (QA D1347: was the server's first page). */
  getMyInvoices(): Observable<PortalInvoice[]> {
    return this.readMyInvoices().pipe(catchError(() => of([])));
  }

  /** Rex F5 on #1940: every invoice of mine, with the error (a failed read is not « nothing due »). */
  readMyInvoices(): Observable<PortalInvoice[]> {
    return this.allPortalRows<InvoiceApiResponse>(`${this.base}/billing/invoices`).pipe(
      map((rows) => rows.map(mapPortalInvoice)),
    );
  }

  /**
   * QA D1347: every row of a paged portal endpoint (`ApiWrapper<Page>`), all
   * pages read — never only its first page.
   */
  private allPortalRows<T>(url: string): Observable<T[]> {
    return allRows((page, size) =>
      this.http
        .get<ApiWrapper<PageSlice<T>>>(url, { params: { page, size } })
        .pipe(map((r) => r.data)),
    );
  }

  /** QA D982: one of my invoices with its lines and every payment. */
  getMyInvoiceDetail(invoiceId: string): Observable<PortalInvoiceDetail> {
    return this.http
      .get<
        ApiWrapper<{
          invoice: InvoiceApiResponse;
          items: PortalInvoiceLine[] | null;
          payments: PortalInvoicePayment[] | null;
          adjustments?: PortalInvoiceDetail['adjustments'] | null;
          refunds?: PortalInvoiceRefund[] | null;
        }>
      >(`${this.base}/billing/invoices/${invoiceId}`)
      .pipe(
        map((r) => ({
          invoice: mapPortalInvoice(r.data.invoice),
          lines: (r.data.items ?? []).map((l) => ({
            ...l,
            quantity: Number(l.quantity ?? 0),
            unitPrice: Number(l.unitPrice ?? 0),
            totalPrice: Number(l.totalPrice ?? 0),
          })),
          payments: (r.data.payments ?? []).map((p) => ({ ...p, amount: Number(p.amount ?? 0) })),
          adjustments: (r.data.adjustments ?? []).map((a) => ({
            ...a,
            amount: Number(a.amount ?? 0),
          })),
          refunds: (r.data.refunds ?? []).map((f) => ({ ...f, amount: Number(f.amount ?? 0) })),
        })),
      );
  }

  /** QA D982: my invoice PDF, with the server's file name. */
  getMyInvoicePdf(invoiceId: string): Observable<HttpResponse<Blob>> {
    return this.http.get(`${this.base}/billing/invoices/${invoiceId}/pdf`, {
      responseType: 'blob',
      observe: 'response',
    });
  }

  /** QA D982: the receipt of one of my confirmed payments. */
  getMyReceiptPdf(invoiceId: string, paymentId: string): Observable<HttpResponse<Blob>> {
    return this.http.get(
      `${this.base}/billing/invoices/${invoiceId}/payments/${paymentId}/receipt`,
      {
        responseType: 'blob',
        observe: 'response',
      },
    );
  }

  payInvoice(invoiceId: string, payment: PatientPaymentRequest): Observable<PortalInvoice> {
    return this.http
      .post<ApiWrapper<InvoiceApiResponse>>(
        `${this.base}/billing/invoices/${invoiceId}/pay`,
        payment,
      )
      .pipe(map((r) => mapPortalInvoice(r.data)));
  }

  /**
   * Errors propagate: an outage must not read as "no care team" (the page
   * shows its error state, the dashboard simply leaves the card out).
   */
  getMyCareTeam(): Observable<CareTeamDTO> {
    return this.http.get<ApiWrapper<CareTeamDTO>>(`${this.base}/care-team`).pipe(
      map((r) => ({
        primaryCare: r.data?.primaryCare ?? null,
        // An older server sends only `primaryCare`.
        primaryCares: r.data?.primaryCares ?? (r.data?.primaryCare ? [r.data.primaryCare] : []),
        primaryCareHistory: r.data?.primaryCareHistory ?? [],
        visitClinicians: r.data?.visitClinicians ?? [],
      })),
    );
  }

  /**
   * The patient's primary-care providers, current first, as chat recipients.
   * Errors propagate: the chat picker has to tell "you have no care team"
   * from "the care team could not be loaded".
   */
  getMyCareTeamClinicians(): Observable<MessageableClinician[]> {
    return this.http.get<ApiWrapper<Partial<CareTeamDTO> | null>>(`${this.base}/care-team`).pipe(
      map((r) => {
        const team = r.data;
        const entries = [
          ...(team?.primaryCares ?? []),
          ...(team?.primaryCare ? [team.primaryCare] : []),
          ...(team?.primaryCareHistory ?? []),
        ];
        return distinctClinicians([
          ...entries.map((e) => ({
            userId: e.doctorUserId ?? '',
            name: e.doctorDisplay ?? '',
            hospitalName: e.hospitalName ?? null,
          })),
          // The clinicians of open visits: without them a walk-in patient
          // had nobody to write to (QA D115).
          ...(team?.visitClinicians ?? []).map((v) => ({
            userId: v.userId ?? '',
            name: v.displayName ?? '',
            hospitalName: v.hospitalName ?? null,
          })),
        ]);
      }),
    );
  }

  /**
   * The clinicians of the patient's appointments, as chat recipients — what
   * the native apps offer when starting a conversation. Errors propagate, as
   * for {@link getMyCareTeamClinicians}.
   */
  getMyAppointmentClinicians(): Observable<MessageableClinician[]> {
    return this.http.get<ApiWrapper<AppointmentApiResponse[]>>(`${this.base}/appointments`).pipe(
      map((r) =>
        distinctClinicians(
          (r.data ?? []).map((a) => ({
            userId: a.staffUserId ?? '',
            name: a.staffName ?? '',
            hospitalName: a.hospitalName ?? null,
          })),
        ),
      ),
    );
  }

  getMyImmunizations(): Observable<ImmunizationSummary[]> {
    return this.http.get<ApiWrapper<ImmunizationApiResponse[]>>(`${this.base}/immunizations`).pipe(
      map((r) =>
        (r.data ?? []).map((im) => ({
          id: im.id,
          vaccineName: im.vaccineDisplay ?? im.vaccineType ?? '',
          dateAdministered: im.administrationDate ?? '',
          provider: im.administeredByName ?? '',
          status: im.status ?? '',
          site: im.site ?? '',
          route: im.route ?? '',
          lotNumber: im.lotNumber ?? '',
          manufacturer: im.manufacturer ?? '',
          doseNumber: im.doseNumber ?? null,
          totalDosesInSeries: im.totalDosesInSeries ?? null,
          hospitalName: im.hospitalName ?? null,
        })),
      ),
      catchError(() => of([])),
    );
  }

  // ── After-Visit Summaries ──────────────────────────────────────────

  /** QA D526: the earliest dated follow-up of a summary, as yyyy-MM-dd. */
  private firstFollowUpDate(
    entries: DischargeSummaryApiResponse['followUpAppointments'] | null | undefined,
  ): string | null {
    const dates = (entries ?? [])
      .map((f) => f.appointmentDate ?? f.appointmentTime?.slice(0, 10) ?? null)
      .filter((d): d is string => !!d)
      .sort((a, b) => a.localeCompare(b));
    return dates[0] ?? null;
  }

  getAfterVisitSummaries(): Observable<AfterVisitSummary[]> {
    return this.http
      .get<ApiMaybeWrapped<DischargeSummaryApiResponse[]>>(`${this.base}/after-visit-summaries`)
      .pipe(
        map((response) => {
          const summaries = this.unwrapData(response) ?? [];
          return summaries.map((d) => ({
            id: d.id,
            encounterId: d.encounterId ?? null,
            encounterDate: d.dischargeDate ?? '',
            visitStartDate:
              d.visitStartDate && d.visitStartDate !== d.dischargeDate ? d.visitStartDate : null,
            encounterType: d.encounterType ?? '',
            providerName: d.dischargingProviderName ?? '',
            hospitalName: d.hospitalName ?? '',
            diagnoses: d.dischargeDiagnosis
              ? d.dischargeDiagnosis
                  .split(';')
                  .map((s: string) => s.trim())
                  .filter(Boolean)
              : [],
            treatmentSummary: d.hospitalCourse ?? '',
            disposition: d.disposition ?? '',
            dischargeCondition: d.dischargeCondition ?? '',
            followUpInstructions: d.followUpInstructions ?? '',
            activityRestrictions: d.activityRestrictions ?? '',
            dietInstructions: d.dietInstructions ?? '',
            woundCareInstructions: d.woundCareInstructions ?? '',
            warningSigns: d.warningSigns ?? '',
            patientEducation: d.patientEducationProvided ?? '',
            additionalNotes: d.additionalNotes ?? '',
            followUpDate: this.firstFollowUpDate(d.followUpAppointments),
            medications: (d.medicationReconciliation ?? []).map((m) => ({
              name: m.medicationName ?? '',
              dosage: m.dosage ?? '',
              frequency: m.frequency ?? '',
            })),
            status: d.isFinalized ? 'FINALIZED' : 'DRAFT',
            pendingSignature: d.pendingSignature === true,
          }));
        }),
        catchError(() => of([])),
      );
  }

  /**
   * User decision 2026-11-12: the visit's summary sections (vital signs,
   * tests, allergies, current medicines, assessment and plan, history), read
   * from the patient's own visit. The server answers only for their own visit.
   */
  getVisitSummaryDetail(encounterId: string): Observable<EncounterAfterVisitSummary> {
    return this.http.get<EncounterAfterVisitSummary>(`/encounters/${encounterId}/avs`);
  }

  // ── Record-sharing opt-out (E9 #66) ─────────────────────────────────

  /** The opt-out is patient-scoped on the API; a patient may only read their own (403 otherwise). */
  getMyOptOut(patientId: string): Observable<RecordSharingOptOut> {
    return this.http.get<RecordSharingOptOut>(`/patients/${patientId}/record-sharing/opt-out`);
  }

  optOutOfSharing(patientId: string, reason: string | null): Observable<RecordSharingOptOut> {
    return this.http.post<RecordSharingOptOut>(
      `/patients/${patientId}/record-sharing/opt-out`,
      reason ? { reason } : {},
    );
  }

  revokeOptOut(patientId: string): Observable<RecordSharingOptOut> {
    return this.http.delete<RecordSharingOptOut>(`/patients/${patientId}/record-sharing/opt-out`);
  }

  // ── Access Log ─────────────────────────────────────────────────────

  /**
   * Every access event, with per-category counts across the whole history.
   * The counts are what make the list usable: routine chart opens outnumber
   * everything else, so a flat date-sorted list buries the emergency override
   * or the release to another hospital that the patient came to find.
   *
   * No `catchError(() => of(...))` here, deliberately, and unlike most calls
   * in this service. An empty access log renders as "Nobody has accessed
   * your records yet" — swallowing a 500 into that turns an outage into an
   * affirmative and false statement about who has read the patient's chart.
   * The component distinguishes failure from empty. Tier 2 item 39.
   *
   * This replaced a `getMyAccessLog()` that returned the same events without
   * the counts. Nothing had called it since; it was removed rather than
   * carried, because a normalisation nobody can reach is a claim no screen
   * makes.
   */
  getMyDisclosures(): Observable<DisclosureAccounting> {
    // QA D1347: every entry (all pages), not the 50 newest with nothing to
    // say the older ones exist; the counts are the first page's (they cover
    // the whole window whatever the page).
    return defer(() => {
      let first: DisclosureAccounting | null = null;
      const fetchPage = (page: number, size: number) =>
        this.http
          .get<ApiWrapper<DisclosureAccounting>>(`${this.base}/disclosures`, {
            params: { page, size },
          })
          .pipe(
            // actorRole arrives bare, or null for an unresolvable role:
            // DisclosureAccountingServiceImpl.toEntry normalises every row,
            // legacy spellings included, so the portal no longer maps it.
            map((r) => {
              const d = r.data;
              if (!d) {
                throw new Error('empty disclosure accounting response');
              }
              if (page === 0) first = d;
              return {
                content: d.entries ?? [],
                totalPages: d.totalPages ?? 1,
                number: d.page ?? page,
              };
            }),
          );
      return allRows(fetchPage).pipe(
        map((entries) => ({ ...(first as DisclosureAccounting), entries, page: 0 })),
      );
    });
  }

  // ── Appointment Actions ────────────────────────────────────────────

  cancelAppointment(dto: CancelAppointmentRequest): Observable<unknown> {
    return this.http
      .put<ApiWrapper<unknown>>(`${this.base}/appointments/cancel`, dto)
      .pipe(map((r) => r.data));
  }

  rescheduleAppointment(dto: RescheduleAppointmentRequest): Observable<unknown> {
    return this.http
      .put<ApiWrapper<unknown>>(`${this.base}/appointments/reschedule`, dto)
      .pipe(map((r) => r.data));
  }

  // ── Self-Scheduling ────────────────────────────────────────────────

  bookAppointment(dto: BookAppointmentRequest): Observable<PortalAppointment> {
    return this.http
      .post<ApiWrapper<AppointmentApiResponse>>(`${this.base}/appointments`, dto)
      .pipe(map((r) => mapAppointment(r.data)));
  }

  getSchedulingHospitals(): Observable<SchedulingHospital[]> {
    return this.http.get<ApiWrapper<SchedulingHospital[]>>(`${this.base}/booking/hospitals`).pipe(
      map((r) => r.data ?? []),
      catchError(() => of([])),
    );
  }

  /**
   * QA r65 D2731: a failure is the caller's to show. It used to come back as
   * an empty list, and an empty list now means "this hospital offers no
   * online booking yet", which must never be said because a request failed.
   */
  getSchedulingDepartments(hospitalId: string): Observable<SchedulingDepartment[]> {
    return this.http
      .get<ApiWrapper<SchedulingDepartment[]>>(
        `${this.base}/booking/hospitals/${hospitalId}/departments`,
      )
      .pipe(map((r) => r.data ?? []));
  }

  /** QA D1093: the published, free slots of a day (narrowed to a clinician when one is chosen). */
  getOpenSlots(
    hospitalId: string,
    departmentId: string,
    date: string,
    staffId?: string,
  ): Observable<PortalOpenSlot[]> {
    const params: Record<string, string> = { date };
    if (staffId) params['staffId'] = staffId;
    return this.http
      .get<ApiWrapper<PortalOpenSlot[]>>(
        `${this.base}/booking/hospitals/${hospitalId}/departments/${departmentId}/slots`,
        { params },
      )
      .pipe(map((r) => r.data ?? []));
  }

  /** QA D1093: the published, free slots the patient's own visit can move to on a day. */
  getRescheduleSlots(appointmentId: string, date: string): Observable<PortalOpenSlot[]> {
    return this.http
      .get<ApiWrapper<PortalOpenSlot[]>>(
        `${this.base}/appointments/${appointmentId}/reschedule-slots`,
        {
          params: { date },
        },
      )
      .pipe(map((r) => r.data ?? []));
  }

  getSchedulingProviders(
    hospitalId: string,
    departmentId: string,
  ): Observable<SchedulingProvider[]> {
    return this.http
      .get<ApiWrapper<SchedulingProvider[]>>(
        `${this.base}/booking/hospitals/${hospitalId}/departments/${departmentId}/providers`,
      )
      .pipe(
        // role arrives bare, or null when the provider has no role:
        // PatientPortalServiceImpl.getProvidersForDepartment strips the prefix.
        map((r) => r.data ?? []),
        catchError(() => of([])),
      );
  }

  // ── Home Vitals ────────────────────────────────────────────────────

  recordHomeVital(dto: HomeVitalReading): Observable<VitalSignSummary> {
    return this.http
      .post<ApiWrapper<VitalSignSummary>>(`${this.base}/vitals`, dto)
      .pipe(map((r) => r.data));
  }

  // ── Medication Refills ─────────────────────────────────────────────

  requestRefill(dto: RefillRequest): Observable<MedicationRefill> {
    return this.http
      .post<ApiWrapper<MedicationRefill>>(`${this.base}/refills`, dto)
      .pipe(map((r) => r.data));
  }

  /** Every refill request of mine (QA D1347: was the 50 newest). */
  getMyRefills(): Observable<MedicationRefill[]> {
    return this.allPortalRows<MedicationRefill>(`${this.base}/refills`).pipe(
      catchError(() => of([])),
    );
  }

  cancelRefill(refillId: string): Observable<MedicationRefill> {
    return this.http
      .put<ApiWrapper<MedicationRefill>>(`${this.base}/refills/${refillId}/cancel`, {})
      .pipe(map((r) => r.data));
  }

  // ── Proxy / Family Access ─────────────────────────────────────────

  /** QA D6405: the accesses I gave that were withdrawn or ended, the most recent first. */
  getMyEndedProxies(): Observable<ProxyResponse[]> {
    return this.http.get<ApiWrapper<ProxyResponse[]>>(`${this.base}/proxies/ended`).pipe(
      map((r) => r.data ?? []),
      catchError(() => of([])),
    );
  }

  getMyProxies(): Observable<ProxyResponse[]> {
    return this.http.get<ApiWrapper<ProxyResponse[]>>(`${this.base}/proxies`).pipe(
      map((r) => r.data ?? []),
      catchError(() => of([])),
    );
  }

  grantProxy(dto: ProxyGrantRequest): Observable<ProxyResponse> {
    return this.http
      .post<ApiWrapper<ProxyResponse>>(`${this.base}/proxies`, dto)
      .pipe(map((r) => r.data));
  }

  revokeProxy(proxyId: string): Observable<void> {
    return this.http
      .delete<ApiWrapper<void>>(`${this.base}/proxies/${proxyId}`)
      .pipe(map(() => void 0));
  }

  getMyProxyAccess(): Observable<ProxyResponse[]> {
    return this.http.get<ApiWrapper<ProxyResponse[]>>(`${this.base}/proxy-access`).pipe(
      map((r) => r.data ?? []),
      catchError(() => of([])),
    );
  }

  // ── Patient education (self-service) ───────────────────────────────
  // Backed by /me/patient/education — the staff /patient-education routes
  // exclude ROLE_PATIENT. Only material actually assigned to this patient is
  // readable; anything else 404s.

  getMyEducation(): Observable<PatientEducationItem[]> {
    return this.http.get<ApiWrapper<PatientEducationItem[]>>(`${this.base}/education`).pipe(
      map((r) => r.data ?? []),
      catchError(() => of([])),
    );
  }

  getMyEducationItem(resourceId: string): Observable<PatientEducationItem> {
    return this.http
      .get<ApiWrapper<PatientEducationItem>>(`${this.base}/education/${resourceId}`)
      .pipe(map((r) => r.data));
  }

  updateMyEducationProgress(
    resourceId: string,
    update: PatientEducationProgressUpdate,
  ): Observable<PatientEducationItem> {
    return this.http
      .put<ApiWrapper<PatientEducationItem>>(
        `${this.base}/education/${resourceId}/progress`,
        update,
      )
      .pipe(map((r) => r.data));
  }

  /**
   * The error propagates (no catchError): a failed read must not look like « no questions »,
   * which would hide a patient's saved questions and answers.
   */
  getMyEducationQuestions(): Observable<PatientEducationQuestion[]> {
    return this.http
      .get<ApiWrapper<PatientEducationQuestion[]>>(`${this.base}/education/questions`)
      .pipe(map((r) => r.data ?? []));
  }

  submitMyEducationQuestion(
    dto: PatientEducationQuestionSubmit,
  ): Observable<PatientEducationQuestion> {
    return this.http
      .post<ApiWrapper<PatientEducationQuestion>>(`${this.base}/education/questions`, dto)
      .pipe(map((r) => r.data));
  }

  // ── Proxy data viewing ─────────────────────────────────────────────
  // Errors deliberately propagate (no catchError) so the viewer can render
  // an explicit error state — a 403 (missing scope) must not look like
  // "this patient has no data".

  getProxyAppointments(patientId: string): Observable<PortalAppointment[]> {
    return this.http
      .get<ApiWrapper<AppointmentApiResponse[]>>(
        `${this.base}/proxy-access/${patientId}/appointments`,
      )
      .pipe(map((r) => (r.data ?? []).map(mapAppointment)));
  }

  /** QA D1399 (D1347 class): every medication of the grantor (was active + 50). */
  getProxyMedications(patientId: string): Observable<MedicationSummary[]> {
    return this.allPortalRows<MedicationSummary>(
      `${this.base}/proxy-access/${patientId}/medications/page`,
    );
  }

  /** QA D1399: how many lab results the grantor's list holds, in all. */
  getProxyLabResultTotal(patientId: string): Observable<number> {
    return this.http
      .get<ApiWrapper<number>>(`${this.base}/proxy-access/${patientId}/lab-results/count`)
      .pipe(map((r) => r.data ?? 0));
  }

  /**
   * QA D1213 (sibling): one page of a grantor's lab results for a proxy, with
   * the same contract as {@link getMyLabResultsPage}
   * (`GET /api/me/patient/proxy-access/{patientId}/lab-results?offset=&limit=`).
   */
  getProxyLabResultsPage(
    patientId: string,
    offset: number,
    size = LAB_RESULTS_PAGE_SIZE,
  ): Observable<LabResultPage> {
    return this.http
      .get<ApiWrapper<LabResultApiResponse[]>>(
        `${this.base}/proxy-access/${patientId}/lab-results`,
        { params: { offset, limit: size + 1 } },
      )
      .pipe(map((r) => toLabResultPage(r.data, size)));
  }

  /** Every invoice of the grantor (QA D1347: was the 20 newest). */
  getProxyBilling(patientId: string): Observable<PortalInvoice[]> {
    return this.allPortalRows<InvoiceApiResponse>(
      `${this.base}/proxy-access/${patientId}/billing`,
    ).pipe(map((rows) => rows.map(mapPortalInvoice)));
  }

  getProxyRecords(patientId: string): Observable<HealthSummaryDTO> {
    return this.http
      .get<ApiWrapper<HealthSummaryRaw>>(`${this.base}/proxy-access/${patientId}/records`)
      .pipe(map((r) => mapHealthSummary(r.data)));
  }

  // ── Documents (Phase 3) ────────────────────────────────────────────────

  uploadDocument(
    file: File,
    documentType: PatientDocumentType,
    collectionDate?: string,
    notes?: string,
  ): Observable<PatientDocumentResponse> {
    const formData = new FormData();
    formData.append('file', file);
    formData.append('documentType', documentType);
    if (collectionDate) formData.append('collectionDate', collectionDate);
    if (notes) formData.append('notes', notes);
    return this.http
      .post<ApiWrapper<PatientDocumentResponse>>(`${this.base}/documents`, formData)
      .pipe(map((r) => r.data));
  }

  listDocuments(
    documentType?: PatientDocumentType,
    page = 0,
    size = 20,
  ): Observable<{ content: PatientDocumentResponse[]; totalElements: number }> {
    let url = `${this.base}/documents?page=${page}&size=${size}&sort=createdAt,desc`;
    if (documentType) url += `&documentType=${documentType}`;
    return this.http.get<ApiWrapper<PageWrapper<PatientDocumentResponse>>>(url).pipe(
      map((r) => ({ content: r.data?.content ?? [], totalElements: r.data?.totalElements ?? 0 })),
      catchError(() => of({ content: [], totalElements: 0 })),
    );
  }

  getDocument(documentId: string): Observable<PatientDocumentResponse> {
    return this.http
      .get<ApiWrapper<PatientDocumentResponse>>(`${this.base}/documents/${documentId}`)
      .pipe(
        map((r) => r.data),
        catchError(() => of(null as unknown as PatientDocumentResponse)),
      );
  }

  deleteDocument(documentId: string): Observable<void> {
    return this.http
      .delete<ApiWrapper<void>>(`${this.base}/documents/${documentId}`)
      .pipe(map(() => void 0));
  }

  /** QA D966: the copy of a prescription the pharmacy printed for me (PDF, my own only). */
  getMyPrintedPrescription(prescriptionId: string): Observable<HttpResponse<Blob>> {
    return this.http.get(`${this.base}/prescriptions/${prescriptionId}/printed-copy`, {
      responseType: 'blob',
      observe: 'response',
    });
  }

  /**
   * Document bytes stream only through this authenticated,
   * ownership-checked endpoint — the public /uploads mapping is gone,
   * and a bare href carries no bearer token.
   */
  downloadDocumentBlob(documentId: string): Observable<Blob> {
    return this.http.get(`${this.base}/documents/${documentId}/download`, {
      responseType: 'blob',
    });
  }

  // ── Notifications (Phase 3) ───────────────────────────────────────────

  getMyNotifications(
    read?: boolean,
    page = 0,
    size = 20,
  ): Observable<{ content: PortalNotification[]; totalElements: number }> {
    let url = `${this.base}/notifications?page=${page}&size=${size}`;
    if (read !== undefined) url += `&read=${read}`;
    return this.http
      .get<ApiWrapper<PageWrapper<PortalNotification>>>(url)
      .pipe(
        map((r) => ({ content: r.data?.content ?? [], totalElements: r.data?.totalElements ?? 0 })),
      );
  }

  getUnreadNotificationCount(): Observable<number> {
    return this.http
      .get<ApiWrapper<{ unreadCount: number }>>(`${this.base}/notifications/unread-count`)
      .pipe(
        map((r) => r.data?.unreadCount ?? 0),
        catchError(() => of(0)),
      );
  }

  markNotificationRead(notificationId: string): Observable<void> {
    return this.http
      .put<ApiWrapper<void>>(`${this.base}/notifications/${notificationId}/read`, {})
      .pipe(map(() => void 0));
  }

  markAllNotificationsRead(): Observable<number> {
    return this.http
      .put<ApiWrapper<{ updated: number }>>(`${this.base}/notifications/read-all`, {})
      .pipe(
        map((r) => r.data?.updated ?? 0),
        catchError(() => of(0)),
      );
  }

  getNotificationPreferences(): Observable<NotificationPreference[]> {
    return this.http
      .get<ApiWrapper<NotificationPreference[]>>(`${this.base}/notification-preferences`)
      .pipe(
        map((r) => r.data ?? []),
        catchError(() => of([])),
      );
  }

  updateNotificationPreferences(
    updates: NotificationPreferenceUpdate[],
  ): Observable<NotificationPreference[]> {
    return this.http
      .put<ApiWrapper<NotificationPreference[]>>(`${this.base}/notification-preferences`, updates)
      .pipe(
        map((r) => r.data ?? []),
        catchError(() => of([])),
      );
  }

  // ── MVP 4: Pre-Visit Questionnaires & Pre-Check-In ────────────────

  getQuestionnairesForAppointment(appointmentId: string): Observable<QuestionnaireDTO[]> {
    return this.http
      .get<ApiWrapper<QuestionnaireDTO[]>>(
        `${this.base}/appointments/${appointmentId}/questionnaires`,
      )
      .pipe(
        map((r) => r.data ?? []),
        catchError(() => of([])),
      );
  }

  submitPreCheckIn(appointmentId: string, dto: PreCheckInRequest): Observable<PreCheckInResponse> {
    return this.http
      .post<ApiWrapper<PreCheckInResponse>>(
        `${this.base}/appointments/${appointmentId}/pre-checkin`,
        dto,
      )
      .pipe(map((r) => r.data));
  }

  // ── Medical & Family History ───────────────────────────────────────

  getMyMedicalHistory(): Observable<PatientDiagnosisSummary[]> {
    return this.http
      .get<ApiWrapper<PatientDiagnosisSummary[]>>(`${this.base}/medical-history`)
      .pipe(map((r) => r.data ?? []));
  }

  getMySurgicalHistory(): Observable<SurgicalHistorySummary[]> {
    return this.http
      .get<ApiWrapper<SurgicalHistorySummary[]>>(`${this.base}/surgical-history`)
      .pipe(map((r) => r.data ?? []));
  }

  getMyFamilyHistory(): Observable<FamilyHistorySummary[]> {
    return this.http
      .get<ApiWrapper<FamilyHistorySummary[]>>(`${this.base}/family-history`)
      .pipe(map((r) => r.data ?? []));
  }

  getMySocialHistory(): Observable<SocialHistorySummary | null> {
    return this.http
      .get<ApiWrapper<SocialHistorySummary | null>>(`${this.base}/social-history`)
      .pipe(map((r) => r.data ?? null));
  }
}
