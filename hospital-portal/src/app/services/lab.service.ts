import { SensitivityCategory } from '../shared/sensitivity/sensitivity-category';
import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, map } from 'rxjs';

import { allPages, allRows, AllRows } from '../shared/all-pages';

export interface LabOrderResponse {
  id: string;
  labOrderCode: string;
  patientId: string;
  patientFullName: string;
  /** QA D527: no longer sent on lab orders (the worklist does not show it). */
  patientEmail?: string | null;
  /** Lab requests drawer: the patient's MRN at the order's hospital. */
  patientMrn?: string | null;
  /** Lab requests drawer: the patient's date of birth (yyyy-MM-dd), for the age. */
  patientDateOfBirth?: string | null;
  /** Lab requests list and drawer: the clinician who placed the order. */
  orderingStaffName?: string | null;
  /** QA D4148: that clinician's account, so the prescriber is offered « annuler » on their own order. */
  orderingStaffUserId?: string | null;
  hospitalId?: string;
  hospitalName: string;
  /** Laboratory (hospital) performing the test; null when this hospital's own lab does (B1). */
  performingHospitalId?: string | null;
  performingHospitalName?: string | null;
  labTestName: string;
  labTestCode: string;
  /** QA D4176: the test is resulted through the culture and antibiogram workflow. */
  labTestCulture?: boolean;
  /**
   * QA D6501: a doctor, nurse or midwife may enter this test's result (marked point-of-care, and not a
   * culture, a grouping or a compatibility test). Everything else is entered by the laboratory.
   */
  labTestPointOfCare?: boolean;
  /** QA D645/D648: the test definition was deleted; labTestName is the "deleted test" label. */
  labTestDefinitionMissing?: boolean;
  /** Optional newline-separated choices approved on this order's definition. */
  labTestQualitativeChoices?: string | null;
  /** QA D1095: the test definition's unit, prefilled when a result is entered. */
  labTestUnit?: string | null;
  /** r63 D2312: the test's ranges (critical limits included), for the warning at entry. */
  labTestReferenceRanges?: LabResultReferenceRange[];
  /** r63 (NFS panels): the test's components; empty for a single-value test. */
  labTestComponents?: LabTestComponent[];
  orderDatetime: string;
  status: string;
  clinicalIndication: string;
  /**
   * R116-P2-02: a reflex rule added this order on another order's validated result. The prescriber stays
   * the responsible clinician; the order is labelled « Ajout automatique (règle réflexe) ».
   */
  reflexOrder?: boolean;
  /** The order whose validated result fired the rule, and its number (LAB-000037), never shown as an id. */
  reflexParentOrderId?: string | null;
  reflexParentOrderCode?: string | null;
  reflexRuleId?: string | null;
  /**
   * QA R116 RT2-L1: true when the reflex order followed a VALIDATED result of its parent; false for one added
   * before that fix (it fired on a result only typed), which is named without « validé ».
   */
  reflexAfterValidatedResult?: boolean;
  medicalNecessityNote: string;
  notes: string;
  primaryDiagnosisCode: string;
  /** The patient's own diagnosis label for the code; only on the single-order read. */
  primaryDiagnosisLabel?: string | null;
  additionalDiagnosisCodes: string[];
  /** QA D963: ROUTINE, URGENT or STAT (LabOrderResponseDTO.priority). */
  priority?: string | null;
  orderChannel: string;
  /**
   * Why the order was cancelled, or (QA D820) why it was voided as entered in
   * error; absent otherwise.
   */
  cancellationReason?: string | null;
  createdAt: string;
  updatedAt: string;
  /** On a create response: an active order of the same test was found (warned, never blocked). */
  duplicateOfRecentOrder?: boolean | null;
  duplicateMatches?: LabOrderDuplicateMatch[] | null;
  /** Whether the order carried an acknowledgement covering every duplicate found. */
  duplicateAcknowledged?: boolean | null;
}

export interface LabResultResponse {
  labTestPointOfCare?: boolean;
  id: string;
  labOrderId: string | null;
  labOrderCode: string;
  /** QA D963: the order's priority, so the release queue flags STAT and URGENT. */
  orderPriority?: string | null;
  patientId: string | null;
  patientFullName: string;
  /** QA D527: no longer sent (always null); kept so older payloads still type. */
  patientEmail?: string | null;
  hospitalName: string;
  /**
   * The laboratory that ran the order, when it was not this hospital's own
   * (B1); null for an in-house order. Releasing belongs to that laboratory,
   * so the release control reads this to know whether it is ours to offer.
   */
  performingHospitalId?: string | null;
  labTestCode?: string | null;
  labTestName: string;
  resultValue: string;
  resultUnit: string;
  resultDate: string;
  notes: string;
  /** QA D5020: an administrator's copy; the value cell reads « Non affiché ». */
  valueWithheld?: boolean;
  referenceRanges: LabResultReferenceRange[];
  /** Round 18: the range this result was graded against (the patient's sex and age band). */
  gradedReferenceRange?: LabResultReferenceRange | null;
  /** QA D834: the expected answer of a qualitative test, shown where it has no range. */
  expectedResult?: string | null;
  trendHistory?: LabResultTrendPoint[];
  severityFlag: string | null;
  /**
   * Reference ranges exist for the test but none is in this result's unit,
   * so it was NOT graded (severityFlag is UNSPECIFIED), raised no range alert
   * and is never auto-released. Shown as "not graded: units differ".
   */
  unitMismatch?: boolean;
  /**
   * QA D1394: a range applies but the value does not settle a grade against it
   * (">1" on a range ending at 6.5): UNSPECIFIED, no alert, reviewed before release.
   */
  gradeUnknown?: boolean;
  acknowledged: boolean;
  acknowledgedAt: string | null;
  acknowledgedBy: string | null;
  criticalNotifiedAt?: string | null;
  criticalEscalatedAt?: string | null;
  criticalEscalationLevel?: number;
  criticalReadBackAt?: string | null;
  /** Who read the value back; only for a confirmed read-back (criticalReadBackAt set). */
  criticalReadBackBy?: string | null;
  /** What was read back; only for a confirmed read-back (criticalReadBackAt set). */
  criticalReadBackValue?: string | null;
  /** QA D2952: the last refused (mismatched) read-back, kept for the audit; null once one is confirmed. */
  criticalReadBackRefusedValue?: string | null;
  /** QA D2952: who made the last refused read-back. */
  criticalReadBackRefusedBy?: string | null;
  released: boolean;
  releasedAt: string | null;
  releasedByFullName: string | null;
  /** D58: released by the same user who entered it — a single-reviewer release. */
  selfReleased?: boolean;
  /** D81: the released result this one corrects. */
  supersedesResultId?: string | null;
  /** D81: set on a released result once a correction replaced it. */
  supersededByResultId?: string | null;
  /** QA D4143: why this result corrects the one it supersedes. */
  correctionReason?: string | null;
  /** QA D4143: the value this correction replaced (on the single-result read of a correction). */
  supersededResultValue?: string | null;
  supersededResultUnit?: string | null;
  supersededReleasedAt?: string | null;
  /** The user who entered the result, so only a colleague can validate it. */
  enteredByUserId?: string | null;
  returnReason?: string | null;
  workflowVersion?: number;
  signedAt: string | null;
  signedBy: string | null;
  signatureValue: string | null;
  signatureNotes: string | null;
  createdAt: string;
  updatedAt: string;
  /**
   * MSH-10 of the HL7 v2 message that produced the row; null for a result a
   * person entered. Non-null is what "came from an instrument" means.
   */
  sourceMessageControlId?: string | null;
  /**
   * OBX-11 as the analyzer sent it (F final, P preliminary, C corrected, …,
   * HL7 table 0085); null when it did not say, and always for a typed row.
   */
  observationResultStatus?: string | null;
  /** The ordering clinician's name, as recorded on the order. */
  orderedByName?: string | null;
  /** r44, single-result read only: the collected specimen's type and collection time. */
  specimenType?: string | null;
  specimenCollectedAt?: string | null;
  /** Why it was collected before the order was entered; absent when it was not. */
  specimenCollectedBeforeOrderReason?: string | null;
  /** r44, single-result read only: the laboratory an outsourced order was sent to. */
  performingLabName?: string | null;
  /** r63 (NFS panels): the result carries one value per panel component. */
  panel?: boolean;
  /** r63 (NFS panels): each component value, graded against its own range. */
  components?: LabResultComponent[];
  /** r63 D2304: why it was released while the test's QC was rejected, and when. */
  qcOverrideReason?: string | null;
  qcOverrideAt?: string | null;
  /** r63 D2305: the laboratory's communication of a critical result at release. */
  criticalCommunicatedTo?: string | null;
  criticalCommunicatedAt?: string | null;
  criticalCommunicationReadBack?: string | null;
  criticalCommunicatedBy?: string | null;
  /**
   * r65 D2614 (release worklist only): the patient's file number at the
   * ordering hospital, birth date and sex, to check identity on a critical call.
   */
  patientMrn?: string | null;
  patientDateOfBirth?: string | null;
  patientGender?: string | null;
  /** r65 D2613 (release worklist only): the rejected QC run holding this release, if any. */
  qcHold?: LabQcHold | null;
}

/** r65 D2613: the rejected QC run that holds a result's release. */
export interface LabQcHold {
  runId: string;
  qcLevel: string | null;
  recordedAt: string | null;
  recordedBy: string | null;
  sdFlag: string | null;
}

/** r63 (NFS panels): one component value of a panel result. */
export interface LabResultComponent {
  code: string;
  name: string;
  value: string;
  unit: string | null;
  severityFlag: string | null;
  referenceRange?: LabResultReferenceRange | null;
}

/** r63: what a release documents (POST /lab-results/{id}/release body). */
export interface LabResultReleaseRequest {
  workflowVersion: number;
  /** D2305: for a CRITICAL result, who was told, when (ISO local date-time) and the read-back. */
  criticalCommunicatedTo?: string;
  criticalCommunicatedAt?: string;
  criticalReadBack?: string;
  /** D2304: required while the test's latest QC run is rejected. */
  qcOverrideReason?: string;
}

export interface LabResultReferenceRange {
  minValue: number | null;
  maxValue: number | null;
  unit: string | null;
  ageMin: number | null;
  ageMax: number | null;
  gender: string | null;
  notes: string | null;
  criticalLow?: number | null;
  criticalHigh?: number | null;
  /** Round 18: unit of ageMin/ageMax; YEARS when absent. */
  ageUnit?: 'YEARS' | 'MONTHS' | 'DAYS' | null;
  /** Round 18: where the limits come from. */
  source?: string | null;
  /** r44: the result's patient is in this age band (null: age unknown). */
  patientInAgeBand?: boolean | null;
}

export interface LabResultTrendPoint {
  resultDate: string;
  resultValue: string;
  resultUnit: string;
  /** QA D1016/D931 (round 18): the value replaces a released one. */
  corrected?: boolean;
}

export interface LabTestDefinition {
  /** QA r82 D5152: the owning hospital (none for a definition shared by the platform). */
  hospitalId?: string | null;
  culture?: boolean;
  /** QA D3905: a blood-group test, whose order the blood-bank grouping closes. */
  bloodGrouping?: boolean;
  /** QA D6501: a bedside test, whose result doctors, nurses and midwives may enter. */
  pointOfCare?: boolean;
  id: string;
  testCode: string;
  testName: string;
  description: string;
  category: string;
  sampleType: string;
  isActive: boolean;
  approvalStatus:
    | 'DRAFT'
    | 'PENDING_QA_REVIEW'
    | 'PENDING_DIRECTOR_APPROVAL'
    | 'APPROVED'
    | 'ACTIVE'
    | 'REJECTED'
    | 'RETIRED';
  approvedById: string | null;
  approvedAt: string | null;
  /** QA D534: the submitter, never offered the QA pass or the approval. */
  submittedById?: string | null;
  reviewedById: string | null;
  /** QA D722: set for the QA reviewer only - whether the server accepts their approval too. */
  reviewerMayApprove?: boolean | null;
  reviewedAt: string | null;
  rejectionReason: string | null;
  /** QA D1120: the ACTIVE definition this version replaces on activation (null for a first version). */
  supersedesDefinitionId?: string | null;
  /** QA D2730: the sensitive category every result of this test carries; null for none. */
  sensitivityCategory?: SensitivityCategory | null;
  /** QA D1120: 1 for a first definition. */
  versionNumber?: number | null;
  unit: string | null;
  loincCode: string | null;
  loincDisplay: string | null;
  preparationInstructions: string | null;
  /** QA D834: the expected answer of a qualitative test ("Négatif"), which has no numeric range. */
  expectedResult?: string | null;
  qualitativeChoices?: string | null;
  turnaroundTime: number | null;
  referenceRanges?: LabTestReferenceRange[];
  /** r63 (NFS panels): the panel's analytes; empty for a single-value test. */
  components?: LabTestComponent[];
}

/** r63 (NFS panels): one analyte of a panel test, with its own unit and ranges. */
export interface LabTestComponent {
  code: string;
  name: string;
  unit: string | null;
  referenceRanges: LabTestReferenceRange[];
}

export interface LabTestReferenceRange {
  minValue: number | null;
  maxValue: number | null;
  unit: string | null;
  ageMin: number | null;
  ageMax: number | null;
  gender: 'ALL' | 'MALE' | 'FEMALE';
  notes: string | null;
  /** D107: panic limits; a value beyond them grades CRITICAL. */
  criticalLow?: number | null;
  criticalHigh?: number | null;
  /** Round 18: unit of ageMin/ageMax (inclusive bounds); YEARS when absent. */
  ageUnit?: 'YEARS' | 'MONTHS' | 'DAYS' | null;
  /** Round 18: where the limits come from, shown to the approving lab director. */
  source?: string | null;
}

export interface LabTestDefinitionApprovalRequest {
  action: 'SUBMIT_FOR_QA' | 'COMPLETE_QA_REVIEW' | 'APPROVE' | 'ACTIVATE' | 'REJECT' | 'RETIRE';
  rejectionReason?: string;
}

export type ValidationStudyType =
  | 'PRECISION'
  | 'ACCURACY'
  | 'REFERENCE_RANGE'
  | 'METHOD_COMPARISON'
  | 'INTERFERENCE'
  | 'CARRYOVER'
  | 'LINEARITY';

export interface LabTestValidationStudy {
  id: string;
  labTestDefinitionId: string;
  testCode: string;
  testName: string;
  studyType: ValidationStudyType;
  studyDate: string;
  performedByUserId: string | null;
  performedByDisplay: string | null;
  summary: string | null;
  resultData: string | null;
  passed: boolean;
  notes: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface LabTestValidationStudyRequest {
  studyType: ValidationStudyType;
  studyDate: string;
  performedByUserId?: string;
  performedByDisplay?: string;
  summary?: string;
  resultData?: string;
  passed: boolean;
  notes?: string;
}

export type QcEventLevel = 'LOW_CONTROL' | 'HIGH_CONTROL';

export interface LabQcEvent {
  id: string;
  hospitalId: string;
  analyzerId: string | null;
  testDefinitionId: string;
  testDefinitionName: string;
  qcLevel: QcEventLevel;
  measuredValue: number;
  expectedValue: number;
  passed: boolean;
  recordedAt: string;
  recordedById: string | null;
  notes: string | null;
  createdAt: string;
  /** r63 D2304: the control lot, the operator and the target the run was judged against. */
  lotNumber?: string | null;
  recordedByDisplay?: string | null;
  targetMean?: number | null;
  targetSd?: number | null;
  /** WITHIN_2SD, OUTSIDE_2SD or OUTSIDE_3SD; null when no target was set. */
  sdFlag?: 'WITHIN_2SD' | 'OUTSIDE_2SD' | 'OUTSIDE_3SD' | null;
  zScore?: number | null;
  /**
   * The Westgard rule the control broke: 1_3S, 2_2S, R_4S, 4_1S reject the run (rejectedByRule),
   * 1_2S is the warning; null when it broke none.
   */
  westgardRule?: '1_3S' | '2_2S' | 'R_4S' | '4_1S' | '1_2S' | null;
  rejectedByRule?: boolean;
  /**
   * QA r117: false when no target was set for the test and level: the run could not be judged. It is neither
   * accepted nor rejected, and it is not a conforming control for result release.
   */
  evaluable?: boolean;
  /** QA r117: the lot the target was set for, and whether the control's lot differs from it (a warning). */
  targetLotNumber?: string | null;
  lotMismatch?: boolean;
}

/** r63 D2304: a QC run as the technician records it (POST /lab-qc-events). */
export interface LabQcEventRequest {
  hospitalId: string;
  testDefinitionId: string;
  analyzerId?: string;
  qcLevel: QcEventLevel;
  measuredValue: number;
  /** Optional when the director set a target (its mean is used). */
  expectedValue?: number;
  lotNumber?: string;
  /** The operator's decision: true accepts the run, false rejects it. */
  accepted: boolean;
  notes?: string;
}

/** r63 D2304: the lab director's target mean and SD for one test and control level. */
export interface LabQcTarget {
  id: string;
  testDefinitionId: string;
  testDefinitionName: string | null;
  qcLevel: QcEventLevel;
  targetMean: number;
  targetSd: number;
  lotNumber: string | null;
  approvedByDisplay: string | null;
  approvedAt: string | null;
}

export interface LabQcTargetRequest {
  testDefinitionId: string;
  qcLevel: QcEventLevel;
  targetMean: number;
  targetSd: number;
  lotNumber?: string;
}

export interface LabQcSummary {
  testDefinitionId: string;
  testName: string;
  totalEvents: number;
  passedEvents: number;
  failedEvents: number;
  /** QA r117: controls recorded with no target: neither passed nor failed. */
  notEvaluableEvents?: number;
  passRate: number;
  lastEventDate: string | null;
}

export interface LabValidationSummary {
  testDefinitionId: string;
  testName: string;
  testCode: string;
  totalStudies: number;
  passedStudies: number;
  failedStudies: number;
  passRate: number;
  lastStudyDate: string | null;
}

export interface LabOrderRequest {
  patientId: string;
  hospitalId: string;
  encounterId?: string;
  testName: string;
  testCode?: string;
  status: string;
  priority?: string;
  clinicalIndication: string;
  medicalNecessityNote: string;
  notes?: string;
  orderingStaffId: string;
  labTestDefinitionId: string;
  assignmentId: string;
  primaryDiagnosisCode: string;
  orderChannel: string;
  providerSignature: string;
  documentationSharedWithLab?: boolean | null;
  /**
   * The laboratory (hospital) that performs the test. Three states on the
   * wire and they are not the same on an update: absent leaves the routing
   * alone, an explicit null brings the test back in-house, an id routes it
   * there. The order form always sends it explicitly.
   */
  performingHospitalId?: string | null;
  /**
   * The earlier orders (ids from the duplicate-order warning) the orderer saw
   * before choosing "Order anyway"; the server records the acknowledgement
   * only when they cover every duplicate it finds.
   */
  acknowledgedDuplicateOrderIds?: string[];
}

/**
 * An active order of the same test for the same patient at this hospital,
 * placed recently (GET /lab-orders/duplicates): the new order may duplicate it.
 */
export interface LabOrderDuplicateMatch {
  orderId: string;
  labOrderCode?: string;
  labTestName?: string;
  labTestCode?: string;
  priority?: string;
  status?: string;
  orderDatetime?: string;
}

/** A laboratory a clinician may route an order to (GET /lab-orders/performing-labs). */
export interface PerformingLab {
  id: string;
  name: string;
  code?: string;
}

export interface LabResultRequest {
  workflowVersion?: number;
  labOrderId: string;
  assignmentId: string;
  patientId: string;
  resultValue: string;
  resultUnit?: string;
  resultDate: string;
  notes?: string;
  /** D81: the released result on the same order that this new result corrects. */
  supersedesResultId?: string;
  /** QA D4143: required with supersedesResultId: why the released result is corrected. */
  correctionReason?: string;
  /** r63 (NFS panels): one value per component; the server composes resultValue from them. */
  components?: { code: string; value: string }[];
}

export interface LabTestDefinitionRequest {
  culture?: boolean;
  bloodGrouping?: boolean;
  pointOfCare?: boolean;
  testCode: string;
  testName: string;
  category?: string;
  description?: string;
  unit?: string;
  loincCode?: string;
  loincDisplay?: string;
  sampleType?: string;
  preparationInstructions?: string;
  /** QA D834: the expected answer of a qualitative test. */
  expectedResult?: string;
  qualitativeChoices?: string;
  turnaroundTime?: number;
  isActive?: boolean;
  assignmentId?: string;
  referenceRanges?: LabTestReferenceRange[];
  /** r63 (NFS panels): omitted leaves them as they are; [] makes it a single-value test. */
  components?: LabTestComponent[];
  /** QA D2730: the test's sensitive category. Left out, the server keeps the current one. */
  sensitivityCategory?: SensitivityCategory;
  /** QA D2730: true removes the category (leaving the field out never does). */
  clearSensitivityCategory?: boolean;
}

export type LabSpecimenStatus =
  'PENDING' | 'COLLECTED' | 'IN_TRANSIT' | 'RECEIVED' | 'PROCESSING' | 'COMPLETED' | 'REJECTED';

export interface LabSpecimen {
  id: string;
  labOrderId: string;
  accessionNumber: string | null;
  barcodeValue: string | null;
  specimenType: string | null;
  collectedAt: string | null;
  /** Why it was collected before the order was entered; absent when it was not. */
  collectedBeforeOrderReason?: string | null;
  /** Lab requests drawer timeline: who collected it. */
  collectedByName?: string | null;
  receivedAt: string | null;
  /** Lab requests drawer timeline: who received it in the laboratory. */
  receivedByName?: string | null;
  currentLocation: string | null;
  status: LabSpecimenStatus;
  notes: string | null;
  /** QA D962: why the laboratory rejected it (status REJECTED). */
  rejectionReason?: string | null;
  rejectedAt?: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface LabSpecimenRequest {
  specimenType?: string;
  currentLocation?: string;
  collectedAt?: string;
  /** Sent only with a collection time before the order's. */
  collectedBeforeOrderReason?: string;
  notes?: string;
}

export type TrendDirection =
  'INCREASING' | 'DECREASING' | 'STABLE' | 'FLUCTUATING' | 'INSUFFICIENT_DATA';

export interface LabResultComparisonPoint {
  labResultId: string;
  labOrderCode: string;
  resultDate: string;
  resultValue: string;
  resultUnit: string;
  severityFlag: string | null;
  /** QA D1016/D931 (round 18): the value replaces a released one. */
  corrected?: boolean;
}

export interface LabResultComparison {
  testCode: string;
  testName: string;
  patientId: string;
  patientName: string;
  currentResult: LabResultComparisonPoint | null;
  previousResult: LabResultComparisonPoint | null;
  comparison: {
    absoluteChange: string | null;
    percentageChange: number | null;
    trendDirection: TrendDirection | null;
    daysBetween: number | null;
    significanceLevel: string | null;
    crossedThreshold: boolean | null;
    interpretation: string | null;
  } | null;
  trendHistory: LabResultComparisonPoint[];
  referenceRanges: LabResultReferenceRange[];
}

export interface LabReflexRule {
  id: string;
  triggerTestDefinitionId: string;
  triggerTestDefinitionName: string;
  /** The hospital that defines the trigger test and maintains the rule; null for a shared test (super-admin only). */
  triggerHospitalId?: string | null;
  condition: string;
  reflexTestDefinitionId: string;
  reflexTestDefinitionName: string;
  active: boolean;
  description: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface LabReflexRuleRequest {
  triggerTestDefinitionId: string;
  condition: string;
  reflexTestDefinitionId: string;
  active: boolean;
  description?: string;
}

interface ApiWrapper<T> {
  data: T;
  success: boolean;
}

interface PageResponse<T> {
  content: T[];
  totalElements: number;
  totalPages: number;
  number: number;
}

/**
 * A page of results, exported because the release worklist pages through one
 * and shows its total — see {@link LabService.listPendingRelease}.
 */
export type LabResultPage = PageResponse<LabResultResponse>;

/** QA r70 (C5): how a critical result reached the clinician who acknowledges it. */
export type CriticalAckChannel = 'IN_APP' | 'PHONE' | 'IN_PERSON';

/** QA r70 (C5): a hospital's steps of the critical-result ladder, in minutes after the first notice. */
export interface CriticalEscalationSettings {
  hospitalId: string;
  coverAfterMinutes: number;
  leadAfterMinutes: number;
  unresolvedAfterMinutes: number;
  usesDefaults: boolean;
  medicalLeadUserId: string | null;
  doctors: { userId: string; name: string }[];
}

export interface CriticalEscalationSettingsUpdate {
  coverAfterMinutes: number;
  leadAfterMinutes: number;
  unresolvedAfterMinutes: number;
  medicalLeadUserId: string | null;
}

@Injectable({ providedIn: 'root' })
export class LabService {
  private readonly http = inject(HttpClient);

  /**
   * The lab orders in scope. QA D1347: without `page` this is EVERY order the
   * request matches (all pages read, `size` is only the transfer size); with
   * `page` it is that one page, for a caller that says so on screen.
   */
  listOrders(params?: {
    patientId?: string;
    page?: number;
    size?: number;
  }): Observable<LabOrderResponse[]> {
    if (params?.page !== undefined) {
      return this.listOrdersPage(params.page, params.size, params.patientId).pipe(
        map((page) => page?.content ?? []),
      );
    }
    return this.listAllOrders(params?.patientId).pipe(map((all) => all.rows));
  }

  /** Every order in scope and the server's own count of them (QA D1347). */
  listAllOrders(patientId?: string): Observable<AllRows<LabOrderResponse>> {
    return allPages((page, size) => this.listOrdersPage(page, size, patientId));
  }

  private listOrdersPage(
    page: number,
    size: number | undefined,
    patientId?: string,
  ): Observable<PageResponse<LabOrderResponse> | undefined> {
    let httpParams = new HttpParams().set('page', String(page));
    if (patientId) httpParams = httpParams.set('patientId', patientId);
    if (size !== undefined) httpParams = httpParams.set('size', String(size));
    return this.http
      .get<ApiWrapper<PageResponse<LabOrderResponse>>>('/lab-orders', { params: httpParams })
      .pipe(map((res) => res?.data));
  }

  getOrder(id: string): Observable<LabOrderResponse> {
    return this.http
      .get<ApiWrapper<LabOrderResponse>>(`/lab-orders/${id}`)
      .pipe(map((res) => res.data));
  }

  /**
   * Every lab result in scope and the server's own count (QA D1347: was one page of 200).
   * QA D1361: read page by page, so the pages must share one total order -
   * newest result first, then the id, which no two results share. (The
   * server closes any order with the id too; the sort is sent so the order
   * does not hang on the endpoint's default.)
   */
  myCorrections(): Observable<LabResultResponse[]> {
    return this.http.get<LabResultResponse[]>('/lab-results/my-corrections');
  }

  listAllResults(): Observable<AllRows<LabResultResponse>> {
    return allPages((page, size) =>
      this.http
        .get<ApiWrapper<PageResponse<LabResultResponse>>>('/lab-results', {
          params: new HttpParams()
            .set('page', String(page))
            .set('size', String(size))
            .append('sort', 'resultDate,desc')
            .append('sort', 'id,desc'),
        })
        .pipe(map((res) => res?.data)),
    );
  }

  /**
   * The results of one order, graded by the server (LabResultMapper), for the
   * lab requests drawer. A reader outside the laboratory gets released rows only.
   */
  listOrderResults(labOrderId: string): Observable<LabResultResponse[]> {
    // QA D1347: every page (an order's corrections included), in one total order.
    return allPages((page, size) =>
      this.http
        .get<ApiWrapper<PageResponse<LabResultResponse>>>('/lab-results', {
          params: new HttpParams()
            .set('labOrderId', labOrderId)
            .set('page', String(page))
            .set('size', String(size))
            .append('sort', 'resultDate,desc')
            .append('sort', 'id,desc'),
        })
        .pipe(map((res) => res?.data)),
    ).pipe(map((all) => all.rows));
  }

  getResult(id: string): Observable<LabResultResponse> {
    return this.http.get<LabResultResponse>(`/lab-results/${id}`);
  }

  /**
   * B14 — the release worklist: every result of the acting hospital that
   * nobody has released yet, oldest first (the endpoint's own default sort).
   *
   * <p>Unlike {@link listAllResults} this keeps the whole page rather than its
   * content: the worklist counts what is waiting and pages through it, and a
   * total that has been thrown away cannot be shown.
   */
  returnForCorrection(
    id: string,
    reason: string,
    workflowVersion: number,
  ): Observable<LabResultResponse> {
    return this.http.post<LabResultResponse>(`/lab-results/${id}/return`, {
      workflowVersion,
      reason: reason.trim(),
    });
  }

  listPendingRelease(page: number, size: number): Observable<LabResultPage> {
    const params = new HttpParams().set('page', String(page)).set('size', String(size));
    return this.http
      .get<ApiWrapper<LabResultPage>>('/lab-results/pending-release', { params })
      .pipe(map((res) => res.data));
  }

  /** Active hospitals other than the caller's own whose laboratory can perform an order. */
  listPerformingLabs(): Observable<PerformingLab[]> {
    return this.http
      .get<ApiWrapper<PerformingLab[]>>('/lab-orders/performing-labs')
      .pipe(map((res) => res?.data ?? []));
  }

  /**
   * The duplicate-order warning before submitting. Empty when there is none;
   * a failed check is treated as none (the warning never blocks an order).
   */
  checkDuplicates(
    patientId: string,
    labTestDefinitionId: string,
    hospitalId?: string,
  ): Observable<LabOrderDuplicateMatch[]> {
    const params: Record<string, string> = { patientId, labTestDefinitionId };
    if (hospitalId) params['hospitalId'] = hospitalId;
    return this.http
      .get<ApiWrapper<LabOrderDuplicateMatch[]>>('/lab-orders/duplicates', { params })
      .pipe(map((res) => res?.data ?? []));
  }

  createOrder(req: LabOrderRequest): Observable<LabOrderResponse> {
    return this.http
      .post<ApiWrapper<LabOrderResponse>>('/lab-orders', req)
      .pipe(map((res) => res.data));
  }

  listTestDefinitions(): Observable<LabTestDefinition[]> {
    return this.http
      .get<ApiWrapper<LabTestDefinition[]>>('/lab-test-definitions')
      .pipe(map((res) => res?.data ?? []));
  }

  searchTestDefinitions(params: {
    keyword?: string;
    approvalStatus?: LabTestDefinition['approvalStatus'];
    page?: number;
    size?: number;
  }): Observable<{ content: LabTestDefinition[]; totalElements: number; totalPages?: number }> {
    let httpParams = new HttpParams();
    if (params.keyword) httpParams = httpParams.set('keyword', params.keyword);
    if (params.approvalStatus) httpParams = httpParams.set('approvalStatus', params.approvalStatus);
    if (params.page !== undefined) httpParams = httpParams.set('page', String(params.page));
    if (params.size !== undefined) httpParams = httpParams.set('size', String(params.size));
    return this.http
      .get<ApiWrapper<PageResponse<LabTestDefinition>>>('/lab-test-definitions/search', {
        params: httpParams,
      })
      .pipe(
        map((res) => ({
          content: res?.data?.content ?? [],
          totalElements: res?.data?.totalElements ?? 0,
          totalPages: res?.data?.totalPages ?? 0,
        })),
      );
  }

  updateOrder(id: string, req: Partial<LabOrderRequest>): Observable<LabOrderResponse> {
    return this.http
      .put<ApiWrapper<LabOrderResponse>>(`/lab-orders/${id}`, req)
      .pipe(map((res) => res.data));
  }

  deleteOrder(id: string): Observable<void> {
    return this.http.delete<void>(`/lab-orders/${id}`);
  }

  /**
   * QA D820: void an order entered in error, a COMPLETED one included. Never
   * a delete: the order reads ENTERED_IN_ERROR with the reason, and its
   * results stop appearing anywhere.
   */
  /**
   * QA D4148: cancel an order, with a reason. The prescriber cancels their own order while nothing was
   * collected for it; after that it is the laboratory manager's or director's.
   */
  cancelOrder(id: string, reason: string): Observable<LabOrderResponse> {
    return this.http
      .post<ApiWrapper<LabOrderResponse>>(`/lab-orders/${id}/transition`, {
        status: 'CANCELLED',
        reason,
      })
      .pipe(map((res) => res.data));
  }

  voidOrder(id: string, reason: string): Observable<LabOrderResponse> {
    return this.http
      .post<ApiWrapper<LabOrderResponse>>(`/lab-orders/${id}/void`, { reason })
      .pipe(map((res) => res.data));
  }

  // ── Lab Result CRUD ──────────────────────────────────────────────────

  createResult(req: LabResultRequest): Observable<LabResultResponse> {
    return this.http.post<LabResultResponse>('/lab-results', req);
  }

  updateResult(id: string, req: LabResultRequest): Observable<LabResultResponse> {
    return this.http.put<LabResultResponse>(`/lab-results/${id}`, req);
  }

  deleteResult(id: string): Observable<string> {
    return this.http.delete('/lab-results/' + id, { responseType: 'text' });
  }

  /**
   * A different reviewer is mandatory, even for older clients.
   */
  releaseResult(
    id: string,
    _selfRelease = false,
    ungradedConfirmed = false,
    release: LabResultReleaseRequest,
  ): Observable<LabResultResponse> {
    let params = new HttpParams();
    // The legacy positional argument is retained for callers, never transmitted.
    // QA D1092: the releaser confirms they reviewed a value no range could grade.
    if (ungradedConfirmed) params = params.set('ungradedConfirmed', 'true');
    // r63: the body documents a critical result's communication and a QC override.
    return this.http.post<LabResultResponse>(
      `/lab-results/${id}/release`,
      release,
      params.keys().length ? { params } : {},
    );
  }

  // ── Lab Test Definition CRUD ─────────────────────────────────────────

  createTestDefinition(req: LabTestDefinitionRequest): Observable<LabTestDefinition> {
    return this.http
      .post<ApiWrapper<LabTestDefinition>>('/lab-test-definitions', req)
      .pipe(map((res) => res.data));
  }

  updateTestDefinition(id: string, req: LabTestDefinitionRequest): Observable<LabTestDefinition> {
    return this.http
      .put<ApiWrapper<LabTestDefinition>>(`/lab-test-definitions/${id}`, req)
      .pipe(map((res) => res.data));
  }

  /**
   * QA D1120: a new DRAFT version of an ACTIVE definition, linked to it. It is
   * approved like any definition and replaces the active one on activation.
   */
  createTestDefinitionVersion(id: string): Observable<LabTestDefinition> {
    return this.http
      .post<ApiWrapper<LabTestDefinition>>(`/lab-test-definitions/${id}/new-version`, {})
      .pipe(map((res) => res.data));
  }

  deleteTestDefinition(id: string): Observable<string> {
    return this.http
      .delete<ApiWrapper<string>>(`/lab-test-definitions/${id}`)
      .pipe(map((res) => res.data));
  }

  submitApprovalAction(
    id: string,
    req: LabTestDefinitionApprovalRequest,
  ): Observable<LabTestDefinition> {
    return this.http
      .post<ApiWrapper<LabTestDefinition>>(`/lab-test-definitions/${id}/approval`, req)
      .pipe(map((res) => res.data));
  }

  getValidationStudies(definitionId: string): Observable<LabTestValidationStudy[]> {
    return this.http
      .get<ApiWrapper<LabTestValidationStudy[]>>(
        `/lab-test-definitions/${definitionId}/validation-studies`,
      )
      .pipe(map((res) => res?.data ?? []));
  }

  createValidationStudy(
    definitionId: string,
    req: LabTestValidationStudyRequest,
  ): Observable<LabTestValidationStudy> {
    return this.http
      .post<ApiWrapper<LabTestValidationStudy>>(
        `/lab-test-definitions/${definitionId}/validation-studies`,
        req,
      )
      .pipe(map((res) => res.data));
  }

  updateValidationStudy(
    id: string,
    req: LabTestValidationStudyRequest,
  ): Observable<LabTestValidationStudy> {
    return this.http
      .put<ApiWrapper<LabTestValidationStudy>>(`/lab-test-validation-studies/${id}`, req)
      .pipe(map((res) => res.data));
  }

  deleteValidationStudy(id: string): Observable<void> {
    return this.http.delete<void>(`/lab-test-validation-studies/${id}`);
  }

  /**
   * Every QC event of the definition, oldest first. QA D1347: this read the
   * 150 OLDEST once, so a definition with more lost its recent runs.
   */
  getQcEventsByDefinition(definitionId: string): Observable<LabQcEvent[]> {
    return allRows((page, size) =>
      this.http
        .get<ApiWrapper<PageResponse<LabQcEvent>>>('/lab-qc-events', {
          params: new HttpParams()
            .set('testDefinitionId', definitionId)
            .set('page', String(page))
            .set('size', String(size))
            .set('sort', 'recordedAt,asc'),
        })
        .pipe(map((res) => res?.data)),
    );
  }

  /** r63 D2304: record a QC run (control level, value, lot, accept/reject). */
  recordQcEvent(req: LabQcEventRequest): Observable<LabQcEvent> {
    return this.http
      .post<ApiWrapper<LabQcEvent>>('/lab-qc-events', req)
      .pipe(map((res) => res.data));
  }

  /** r63 D2304: the acting hospital's QC targets, optionally for one test. */
  getQcTargets(testDefinitionId?: string): Observable<LabQcTarget[]> {
    const params = testDefinitionId
      ? new HttpParams().set('testDefinitionId', testDefinitionId)
      : new HttpParams();
    return this.http
      .get<ApiWrapper<LabQcTarget[]>>('/lab-qc-targets', { params })
      .pipe(map((res) => res?.data ?? []));
  }

  /** r63 D2304: set (and thereby approve) a QC target. Lab director only. */
  saveQcTarget(req: LabQcTargetRequest): Observable<LabQcTarget> {
    return this.http
      .put<ApiWrapper<LabQcTarget>>('/lab-qc-targets', req)
      .pipe(map((res) => res.data));
  }

  getQcSummary(): Observable<LabQcSummary[]> {
    return this.http
      .get<ApiWrapper<LabQcSummary[]>>('/lab-qc-events/summary')
      .pipe(map((res) => res?.data ?? []));
  }

  getValidationSummary(): Observable<LabValidationSummary[]> {
    return this.http
      .get<ApiWrapper<LabValidationSummary[]>>('/lab-test-validation-studies/summary')
      .pipe(map((res) => res?.data ?? []));
  }

  exportTestDefinitionsCsv(): Observable<Blob> {
    return this.http.get('/lab-test-definitions/export', { responseType: 'blob' });
  }

  exportTestDefinitionsPdf(): Observable<Blob> {
    return this.http.get('/lab-test-definitions/export/pdf', { responseType: 'blob' });
  }

  updateReferenceRanges(
    id: string,
    ranges: LabTestReferenceRange[],
  ): Observable<LabTestDefinition> {
    return this.http
      .put<ApiWrapper<LabTestDefinition>>(`/lab-test-definitions/${id}/reference-ranges`, ranges)
      .pipe(map((res) => res.data));
  }

  // ── Specimens ────────────────────────────────────────────────────────

  listSpecimens(orderId: string): Observable<LabSpecimen[]> {
    return this.http
      .get<ApiWrapper<LabSpecimen[]>>(`/lab-orders/${orderId}/specimens`)
      .pipe(map((res) => res?.data ?? []));
  }

  createSpecimen(orderId: string, req: LabSpecimenRequest): Observable<LabSpecimen> {
    return this.http
      .post<ApiWrapper<LabSpecimen>>(`/lab-orders/${orderId}/specimens`, req)
      .pipe(map((res) => res.data));
  }

  receiveSpecimen(specimenId: string): Observable<LabSpecimen> {
    return this.http
      .post<ApiWrapper<LabSpecimen>>(`/lab-specimens/${specimenId}/receive`, null)
      .pipe(map((res) => res.data));
  }

  /** QA D962: reject a specimen with a reason; the order goes back to awaiting collection. */
  rejectSpecimen(specimenId: string, reason: string): Observable<LabSpecimen> {
    return this.http
      .post<ApiWrapper<LabSpecimen>>(`/lab-specimens/${specimenId}/reject`, { reason })
      .pipe(map((res) => res.data));
  }

  // ── Result sign / acknowledge / critical / comparison ────────────────

  signResult(
    id: string,
    req: { workflowVersion: number; signature?: string; notes?: string },
  ): Observable<LabResultResponse> {
    return this.http.post<LabResultResponse>(`/lab-results/${id}/sign`, req);
  }

  acknowledgeResult(id: string): Observable<void> {
    return this.http.post<void>(`/lab-results/${id}/acknowledge`, null);
  }

  /**
   * Read back a critical value (P0 #5).
   *
   * <p>Deliberately separate from acknowledgeResult. Acknowledge sends no body,
   * so it records only that somebody clicked; a read-back sends what the
   * clinician heard and the server checks it, which is what catches a
   * transcription error. A mismatch comes back 400 and is recorded.
   */
  readBackCriticalValue(
    id: string,
    repeatedValue: string,
    channel?: CriticalAckChannel,
  ): Observable<LabResultResponse> {
    // QA r70 (C5): the channel is sent only when the clinician said one; the server records IN_APP otherwise.
    return this.http.post<LabResultResponse>(`/lab-results/${id}/critical-read-back`, {
      repeatedValue,
      ...(channel ? { channel } : {}),
    });
  }

  /** QA r70 (C5): a hospital's steps of the critical-result escalation ladder. */
  criticalEscalationSettings(hospitalId: string): Observable<CriticalEscalationSettings> {
    return this.http.get<CriticalEscalationSettings>(
      `/hospitals/${hospitalId}/critical-result-escalation`,
    );
  }

  saveCriticalEscalationSettings(
    hospitalId: string,
    body: CriticalEscalationSettingsUpdate,
  ): Observable<CriticalEscalationSettings> {
    return this.http.put<CriticalEscalationSettings>(
      `/hospitals/${hospitalId}/critical-result-escalation`,
      body,
    );
  }

  compareResult(id: string): Observable<LabResultComparison> {
    return this.http.get<LabResultComparison>(`/lab-results/${id}/compare`);
  }

  compareSequential(
    patientId: string,
    testDefinitionId: string,
  ): Observable<LabResultComparison[]> {
    return this.http.get<LabResultComparison[]>(
      `/lab-results/patient/${patientId}/test/${testDefinitionId}/compare-sequential`,
    );
  }

  criticalResults(hospitalId: string, since?: string): Observable<LabResultResponse[]> {
    let params = new HttpParams();
    if (since) params = params.set('since', since);
    return this.http.get<LabResultResponse[]>(`/lab-results/hospital/${hospitalId}/critical`, {
      params,
    });
  }

  criticalUnacknowledged(hospitalId: string): Observable<LabResultResponse[]> {
    return this.http.get<LabResultResponse[]>(
      `/lab-results/hospital/${hospitalId}/critical/unacknowledged`,
    );
  }

  // ── Reflex rules ─────────────────────────────────────────────────────

  listReflexRules(): Observable<LabReflexRule[]> {
    return this.http
      .get<ApiWrapper<LabReflexRule[]>>('/lab-reflex-rules')
      .pipe(map((res) => res?.data ?? []));
  }

  createReflexRule(req: LabReflexRuleRequest): Observable<LabReflexRule> {
    return this.http
      .post<ApiWrapper<LabReflexRule>>('/lab-reflex-rules', req)
      .pipe(map((res) => res.data));
  }

  updateReflexRule(
    id: string,
    req: LabReflexRuleRequest | Pick<LabReflexRuleRequest, 'active'>,
  ): Observable<LabReflexRule> {
    return this.http
      .put<ApiWrapper<LabReflexRule>>(`/lab-reflex-rules/${id}`, req)
      .pipe(map((res) => res.data));
  }
}
