/**
 * QA D3901 (r77, High): the patient's blood group as the server shows it — the group typed on the chart
 * (`declared`, never verified) beside the laboratory's current grouping at this hospital (`confirmed`, with where
 * and when). Built by the server's PatientBloodGroupStatusService; every response that carries the typed group
 * carries this beside it (BloodGroupDisplayGuardTest).
 */
export interface BloodGroupStatus {
  declared?: string | null;
  confirmed?: string | null;
  confirmedAt?: string | null;
  confirmedHospitalName?: string | null;
  /** Both exist and differ: the confirmed group is shown, with a warning. */
  discrepancy?: boolean;
  /**
   * QA R116-P5-06: the confirmed group was typed by ANOTHER hospital's laboratory (shared on the patient's
   * rules): shown as typed there, to re-check before any transfusion.
   */
  confirmedElsewhere?: boolean | null;
  /** A positive antibody screen or an identified antibody, at any hospital. Null when the read did not look. */
  alloImmunised?: boolean | null;
  /** The antibody identified (« anti-E »); null while a positive screen is not yet identified. */
  antibodySpecificities?: string | null;
  /** V380: received O RhD positive red cells in an emergency while at risk, at any hospital. Permanent. */
  rhdPositiveExposed?: boolean | null;
  rhdPositiveExposedAt?: string | null;
  /** The bag was given (true), or is out with no administration on record (false). */
  rhdPositiveExposureConfirmed?: boolean | null;
  /** QA D4151: a severe or life-threatening transfusion reaction is on record at this hospital. Permanent. */
  severeTransfusionReaction?: boolean | null;
  /** The newest such reaction: its type (ACUTE_HEMOLYTIC, ...) and when it began. */
  severeTransfusionReactionType?: string | null;
  severeTransfusionReactionAt?: string | null;
  /** QA D4151 review: the hospital that holds the reaction's record (it follows the patient). */
  severeTransfusionReactionHospitalName?: string | null;
}

/** What a screen shows: the confirmed group when there is one, else the declared one (labelled so). */
export function shownBloodGroup(
  status: BloodGroupStatus | null | undefined,
  declared?: string | null,
): string | null {
  return status?.confirmed || status?.declared || declared || null;
}

/**
 * QA D4950 (r82): a safety flag that follows the patient across hospitals — an antibody, a severe transfusion
 * reaction, an emergency RhD positive exposure — is shown even where this hospital has no group on file. A screen
 * that hides the blood-group line, or calls the chart « empty », when no group is typed or confirmed asks this
 * first (`scripts/blood-group-status.test.mjs`).
 */
export function hasBloodSafetyFlag(status: BloodGroupStatus | null | undefined): boolean {
  return (
    status?.alloImmunised === true ||
    status?.severeTransfusionReaction === true ||
    status?.rhdPositiveExposed === true
  );
}

/** The blood-group line has something to show: a group (typed or confirmed) or a safety flag. */
export function hasBloodGroupContent(
  status: BloodGroupStatus | null | undefined,
  declared?: string | null,
): boolean {
  return !!shownBloodGroup(status, declared) || hasBloodSafetyFlag(status);
}
