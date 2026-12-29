/**
 * Wire shapes for the DHIS2 ADX export admin surface mounted at
 * {@code /admin/integrations/dhis2}. Mirrors the response DTOs on the
 * backend exactly — secrets are never carried over the wire.
 */

export type Dhis2AuthMode = 'PAT' | 'BASIC';

export type Dhis2PeriodType = 'MONTHLY' | 'WEEKLY' | 'YEARLY';

export type Dhis2RunStatus = 'PENDING' | 'SUCCESS' | 'PARTIAL' | 'FAILED';

export type Dhis2OutboxStatus = 'PENDING' | 'SENT' | 'FAILED';

export interface Dhis2FacilityConfig {
  id: string;
  hospitalId: string;
  baseUrl: string;
  authMode: Dhis2AuthMode;
  authSecretEnvVar: string;
  authSecretConfigured: boolean;
  defaultPeriodType: Dhis2PeriodType;
  defaultDatasetUid: string | null;
  /** The hospital's organisation unit in DHIS2; `null` when none is entered (an export needs one). */
  dhis2OrgUnitUid: string | null;
  lastExportAt: string | null;
  active: boolean;
  createdAt: string;
  updatedAt: string;
}

export interface Dhis2FacilityConfigRequest {
  baseUrl: string;
  authMode: Dhis2AuthMode;
  authSecretEnvVar: string;
  defaultPeriodType: Dhis2PeriodType;
  defaultDatasetUid?: string | null;
  /** Saved with the form. Absent or `null`, the hospital keeps the one it has. */
  dhis2OrgUnitUid?: string | null;
  /** `true` removes the hospital's organisation unit: the only way to remove it. */
  clearDhis2OrgUnit?: boolean;
  active?: boolean;
}

export interface Dhis2DataElementMapping {
  id: string;
  hospitalId: string;
  hmsConceptSystem: string;
  hmsConceptCode: string;
  dhis2DataElementUid: string;
  dhis2CategoryOptionComboUid: string | null;
  periodType: Dhis2PeriodType;
  datasetUid: string;
  active: boolean;
  createdAt: string;
  updatedAt: string;
}

export interface Dhis2DataElementMappingRequest {
  hmsConceptSystem: string;
  hmsConceptCode: string;
  dhis2DataElementUid: string;
  dhis2CategoryOptionComboUid?: string | null;
  periodType: Dhis2PeriodType;
  datasetUid: string;
  active?: boolean;
}

export interface Dhis2ExportRun {
  id: string;
  hospitalId: string;
  datasetUid: string;
  periodIso: string;
  triggeredByStaffId: string | null;
  startedAt: string;
  completedAt: string | null;
  status: Dhis2RunStatus;
  valueCount: number;
  skippedCount: number;
  httpStatus: number | null;
  errorMessage: string | null;
  requestId: string;
}

export interface Dhis2TriggerRequest {
  hospitalId: string;
  datasetUid: string;
  periodType: Dhis2PeriodType;
  periodIso: string;
}

export interface Dhis2Page<T> {
  content: T[];
  totalElements: number;
  totalPages: number;
  number: number;
  size: number;
}

/** DHIS2 11-char UID validator (letter + 10 alphanumeric). */
export const DHIS2_UID_REGEX = /^[A-Za-z][A-Za-z0-9]{10}$/;

/**
 * QA DF-09: something was typed in an identifier field and it is not a DHIS2 identifier. A form
 * refused for that says the format, not « fill in the required fields ». Blank is not malformed.
 */
export function dhis2UidMalformed(...values: (string | null | undefined)[]): boolean {
  return values.some((value) => !!value && !DHIS2_UID_REGEX.test(value));
}

/** DHIS2-canonical period token validator (matches the backend pattern). */
export const DHIS2_PERIOD_REGEX = /^(\d{4}(\d{2})?|\d{4}W\d{1,2})$/;

/** Upper-snake-case env-var name (matches the backend pattern). */
export const ENV_VAR_REGEX = /^[A-Z][A-Z0-9_]*$/;

/**
 * What a mapping sends, as the server names it: a (system, code) pair. Mirrors
 * `Dhis2Indicators` on the backend.
 */
export const DHIS2_SYSTEM_VACCINE = 'http://hl7.org/fhir/sid/cvx';
export const DHIS2_SYSTEM_INDICATOR = 'urn:e-keneya:dhis2:indicator';
export const DHIS2_SYSTEM_DISEASE = 'urn:e-keneya:dhis2:surveillance-disease';
export const DHIS2_SYSTEM_DIAGNOSIS = 'http://hl7.org/fhir/sid/icd-10';

/** The figures counted once per hospital and period (the mapping's code is the name itself). */
export const DHIS2_FIXED_INDICATORS = [
  'CONSULTATIONS',
  'DEATHS',
  'STILLBIRTHS',
  'DELIVERIES',
] as const;
export type Dhis2FixedIndicator = (typeof DHIS2_FIXED_INDICATORS)[number];

/** The listed diseases of the surveillance page (their names are `MORBIDITY.DISEASE.<key>`). */
export const DHIS2_DISEASES = [
  'MALARIA',
  'CHOLERA',
  'MENINGOCOCCAL_MENINGITIS',
  'MEASLES',
  'YELLOW_FEVER',
  'VIRAL_HAEMORRHAGIC_FEVER',
  'DENGUE',
  'PLAGUE',
  'POLIOMYELITIS',
  'ANTHRAX',
  'RABIES',
  'SMALLPOX',
  'SARS',
  'NOVEL_INFLUENZA',
] as const;

/** What the administrator chooses in "what to send". `OTHER` is a row of a system this screen does not offer. */
export type Dhis2MappingKind = 'VACCINE' | Dhis2FixedIndicator | 'DISEASE' | 'DIAGNOSIS' | 'OTHER';

/** The kinds offered when adding a mapping, in the order of the list. */
export const DHIS2_MAPPING_KINDS: Exclude<Dhis2MappingKind, 'OTHER'>[] = [
  'VACCINE',
  ...DHIS2_FIXED_INDICATORS,
  'DISEASE',
  'DIAGNOSIS',
];

/** An ICD-10 code as the server reads it: case and the dot are ignored. */
const DHIS2_ICD10 = /^[A-Z]\d{2}[0-9A-Z]{0,4}$/;

/**
 * Whether the export can count a stored mapping. The server leaves out, and
 * counts as skipped, a row that names no fixed indicator, no listed disease or
 * no ICD-10 code (rows saved before these were checked). Vaccine and other
 * systems are not judged here.
 */
export function dhis2MappingCountable(system: string, code: string): boolean {
  const value = (code ?? '').trim();
  switch (system) {
    case DHIS2_SYSTEM_INDICATOR:
      return (DHIS2_FIXED_INDICATORS as readonly string[]).includes(value);
    case DHIS2_SYSTEM_DISEASE:
      return (DHIS2_DISEASES as readonly string[]).includes(value);
    case DHIS2_SYSTEM_DIAGNOSIS:
      return DHIS2_ICD10.test(value.toUpperCase().replace(/\./g, ''));
    default:
      return true;
  }
}

/** Which kind a stored (system, code) pair is. */
export function dhis2MappingKind(system: string, code: string): Dhis2MappingKind {
  switch (system) {
    case DHIS2_SYSTEM_VACCINE:
      return 'VACCINE';
    case DHIS2_SYSTEM_DISEASE:
      return 'DISEASE';
    case DHIS2_SYSTEM_DIAGNOSIS:
      return 'DIAGNOSIS';
    case DHIS2_SYSTEM_INDICATOR:
      return (DHIS2_FIXED_INDICATORS as readonly string[]).includes(code)
        ? (code as Dhis2FixedIndicator)
        : 'OTHER';
    default:
      return 'OTHER';
  }
}
