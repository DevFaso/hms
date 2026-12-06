/**
 * QA D530: the laboratory reports glucose in mmol/L; the vitals modal asked
 * for mg/dL, so a nurse copying "5,6" from a lab slip recorded 5.6 mg/dL.
 * The bedside entry is in mmol/L like the lab; the API field stays mg/dL.
 */
export const GLUCOSE_MG_DL_PER_MMOL_L = 18.016;

/** mmol/L → whole mg/dL (the API's integer field). */
export function glucoseMmolToMgDl(mmol: number): number {
  return Math.round(mmol * GLUCOSE_MG_DL_PER_MMOL_L);
}

/** mg/dL → mmol/L, one decimal. */
export function glucoseMgDlToMmol(mgDl: number): number {
  return Math.round((mgDl / GLUCOSE_MG_DL_PER_MMOL_L) * 10) / 10;
}

/**
 * QA D6100: the units a bedside glucose may be typed in. French laboratories
 * report glycaemia in g/L as often as in mmol/L, so the vitals form offers
 * both (and mg/dL); the API field stays whole mg/dL. Symbols, the same in
 * every language. 1 g/L = 100 mg/dL (a power of ten); mmol/L uses the molar
 * mass above (the server grades lab results with the same constant).
 */
export type GlucoseEntryUnit = 'MMOL_L' | 'G_L' | 'MG_DL';

export const GLUCOSE_ENTRY_UNITS: readonly GlucoseEntryUnit[] = ['MMOL_L', 'G_L', 'MG_DL'];

export const GLUCOSE_ENTRY_UNIT_LABELS: Readonly<Record<GlucoseEntryUnit, string>> = {
  MMOL_L: 'mmol/L',
  G_L: 'g/L',
  MG_DL: 'mg/dL',
};

/** A value typed in `unit` → whole mg/dL (the API's integer field). */
export function glucoseToMgDl(value: number, unit: GlucoseEntryUnit): number {
  if (unit === 'MMOL_L') return glucoseMmolToMgDl(value);
  if (unit === 'G_L') return Math.round(value * 100);
  return Math.round(value);
}

/** Whole mg/dL → `unit`: mmol/L to one decimal, g/L to two, mg/dL whole. */
export function glucoseFromMgDl(mgDl: number, unit: GlucoseEntryUnit): number {
  if (unit === 'MMOL_L') return glucoseMgDlToMmol(mgDl);
  if (unit === 'G_L') return Math.round(mgDl) / 100;
  return Math.round(mgDl);
}
