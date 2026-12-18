import type { PatientResponse } from '../services/patient.service';

/**
 * QA R109-03: a record that reaches this facility from another organisation arrives without its
 * emergency contact and street address (the server leaves them out, ForeignOrganisationDemographics),
 * and says so: `contactsWithheld`. The screens then read « Visible only to the patient's home
 * facility », never « No emergency contact recorded », which told the desk to go and collect one.
 *
 * Read here rather than on `PatientResponse` until that interface (services/patient.service.ts)
 * carries the field.
 */
export function contactsWithheld(patient: PatientResponse | null | undefined): boolean {
  return (patient as { contactsWithheld?: boolean } | null | undefined)?.contactsWithheld === true;
}
