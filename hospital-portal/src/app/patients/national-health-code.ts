import type { PatientResponse } from '../services/patient.service';

/** The server's bounds (NationalHealthCode): any text of this many characters is a code. */
export const NATIONAL_HEALTH_CODE_MIN = 4;
export const NATIONAL_HEALTH_CODE_MAX = 64;

/**
 * The code as the server stores and compares it: blanks removed, upper case. No format is checked: the
 * official one is not settled. Empty is an explicit clear; null is a text that cannot be a code (too
 * short or too long).
 */
export function normalizedNationalHealthCode(input: string): string | null {
  const value = input.normalize('NFKC').replace(/\s/gu, '').toUpperCase();
  if (value === '') return '';
  const length = [...value].length;
  return length >= NATIONAL_HEALTH_CODE_MIN && length <= NATIONAL_HEALTH_CODE_MAX ? value : null;
}

export interface NationalHealthCodeChange {
  nationalHealthCode?: string;
  allowNationalHealthCodeDuplicate?: boolean;
  nationalHealthCodeDuplicateReason?: string;
}

/** Identity only: what the desk compares with the patient in front of them. */
export type NationalHealthCodeMatch = Pick<
  PatientResponse,
  'id' | 'firstName' | 'lastName' | 'middleName' | 'dateOfBirth' | 'gender' | 'mrn'
>;

export interface NationalHealthCodeWarning {
  matches: NationalHealthCodeMatch[];
}
