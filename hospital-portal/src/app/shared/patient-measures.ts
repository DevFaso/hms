import { serverDateOrInstant } from './date-utils';

/**
 * QA D1077: which measurements a capture form offers for this patient.
 *
 * - Fundal height is an antenatal measurement: never offered for a patient
 *   recorded as male (the server refuses it too). A patient whose sex is not
 *   known yet keeps the field: the triage nurse may be the first to see her.
 * - Head circumference is a growth measurement: offered on the same rule the
 *   chart's growth tab uses (WHO/CDC growth curves stop at 19, so the growth
 *   surface is for a patient under 20). A patient whose date of birth is not
 *   known keeps the field.
 */
const GROWTH_AGE_LIMIT_YEARS = 20;
const YEAR_MS = 365.25 * 24 * 3600 * 1000;

/** The server's male values (ObstetricEligibility): a form and the server agree on who is male. */
const MALE_VALUES = new Set(['m', 'male', 'homme', 'masculin', 'h']);

export function isRecordedMale(gender: string | null | undefined): boolean {
  return MALE_VALUES.has((gender ?? '').trim().toLowerCase());
}

export function offersFundalHeight(gender: string | null | undefined): boolean {
  return !isRecordedMale(gender);
}

/**
 * QA r127 A-16: the « Grossesse ou post-partum » block of the vitals and triage forms was offered
 * for a woman of 59. It is offered unless the patient is recorded male or is known to be outside
 * the ages at which a pregnancy is plausible. The two ends are the server's own: the youngest age
 * at which it accepts an obstetric record (ObstetricEligibility.MIN_OBSTETRIC_AGE_YEARS) and the
 * last age of its childbearing band (ChildbearingPotential.EXEMPT_FROM_AGE - 1,
 * PregnancyRevealingStudyRule.FAIL_CLOSED_MAX_AGE), both ends included. Display only: the server
 * reads these concerns for a pregnant or postpartum woman, whatever the form showed.
 * A patient whose sex or date of birth is not known keeps the block.
 */
export const MATERNAL_MIN_AGE_YEARS = 8;
export const MATERNAL_MAX_AGE_YEARS = 55;

export function offersMaternalConcerns(
  gender: string | null | undefined,
  dateOfBirth: string | null | undefined,
  today: Date = new Date(),
): boolean {
  if (isRecordedMale(gender)) return false;
  const born = /^(\d{4})-(\d{2})-(\d{2})/.exec(dateOfBirth ?? '');
  if (!born) return true;
  const [year, month, day] = [Number(born[1]), Number(born[2]), Number(born[3])];
  const hadBirthday =
    today.getMonth() + 1 > month || (today.getMonth() + 1 === month && today.getDate() >= day);
  const age = today.getFullYear() - year - (hadBirthday ? 0 : 1);
  if (age < 0) return true;
  return age >= MATERNAL_MIN_AGE_YEARS && age <= MATERNAL_MAX_AGE_YEARS;
}

/** True when the date of birth puts the patient on the growth surface (under 20). */
export function isGrowthAge(
  dateOfBirth: string | null | undefined,
  now: number = Date.now(),
): boolean {
  if (!dateOfBirth) return false;
  const ageMs = now - serverDateOrInstant(dateOfBirth).getTime();
  return ageMs >= 0 && ageMs < GROWTH_AGE_LIMIT_YEARS * YEAR_MS;
}

/** Head circumference is offered unless the patient is known to be past the growth age. */
export function offersHeadCircumference(
  dateOfBirth: string | null | undefined,
  now: number = Date.now(),
): boolean {
  return !dateOfBirth || isGrowthAge(dateOfBirth, now);
}
