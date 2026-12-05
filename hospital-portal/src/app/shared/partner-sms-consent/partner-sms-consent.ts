/**
 * K4-M3 rule (a) (provisional, 2026-12-05): before a prescription is offered to an outside pharmacy by SMS,
 * staff read two short statements to the patient (free choice of pharmacy; what the SMS carries and its
 * risk) and attest the patient's verbal consent to THAT pharmacy. The server records it for that
 * prescription and that pharmacy, and refuses the SMS without it. Sensitive medicines are refused by the
 * server whatever the consent (rule (b)): the patient takes the printed prescription instead.
 */

export type PartnerSmsConsentLanguage = 'FR' | 'MOORE' | 'DIOULA' | 'FULFULDE' | 'OTHER';

export const PARTNER_SMS_CONSENT_LANGUAGES: readonly PartnerSmsConsentLanguage[] = [
  'FR',
  'MOORE',
  'DIOULA',
  'FULFULDE',
  'OTHER',
];

/** The form state; `patientAgreed` is the attestation itself and never leaves the screen. */
export interface PartnerSmsConsentForm {
  freeChoiceStatementRead: boolean;
  smsRiskStatementRead: boolean;
  patientAgreed: boolean;
  language: PartnerSmsConsentLanguage;
  interpreterUsed: boolean;
  representativeName: string;
  representativeRelationship: string;
}

/** What the server records (PartnerSmsConsentRequestDTO). */
export interface PartnerSmsConsentRequest {
  freeChoiceStatementRead: boolean;
  smsRiskStatementRead: boolean;
  method: 'VERBAL_ATTESTED';
  language: PartnerSmsConsentLanguage;
  interpreterUsed: boolean;
  representativeName?: string;
  representativeRelationship?: string;
}

export function emptyPartnerSmsConsent(): PartnerSmsConsentForm {
  return {
    freeChoiceStatementRead: false,
    smsRiskStatementRead: false,
    patientAgreed: false,
    language: 'FR',
    interpreterUsed: false,
    representativeName: '',
    representativeRelationship: '',
  };
}

/** Both statements read, the patient's agreement attested, and a representative named with their link. */
export function partnerSmsConsentComplete(form: PartnerSmsConsentForm): boolean {
  const hasRepresentative = form.representativeName.trim().length > 0;
  return (
    form.freeChoiceStatementRead &&
    form.smsRiskStatementRead &&
    form.patientAgreed &&
    (!hasRepresentative || form.representativeRelationship.trim().length > 0)
  );
}

export function partnerSmsConsentPayload(form: PartnerSmsConsentForm): PartnerSmsConsentRequest {
  const name = form.representativeName.trim();
  const relationship = form.representativeRelationship.trim();
  return {
    freeChoiceStatementRead: form.freeChoiceStatementRead,
    smsRiskStatementRead: form.smsRiskStatementRead,
    method: 'VERBAL_ATTESTED',
    language: form.language,
    interpreterUsed: form.interpreterUsed,
    ...(name ? { representativeName: name, representativeRelationship: relationship } : {}),
  };
}
